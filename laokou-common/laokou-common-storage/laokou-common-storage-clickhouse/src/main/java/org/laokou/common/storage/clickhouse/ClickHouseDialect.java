/*
 * Copyright (c) 2022-2026 KCloud-Platform-IoT Author or Authors. All Rights Reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 */

package org.laokou.common.storage.clickhouse;

import org.laokou.common.i18n.common.exception.BizException;
import org.laokou.common.storage.model.AddColumnRequest;
import org.laokou.common.storage.model.ColumnDefinition;
import org.laokou.common.storage.model.ColumnRole;
import org.laokou.common.storage.model.StorageConfig;
import org.laokou.common.storage.model.TableDefinition;
import org.laokou.common.storage.util.IdentifierValidator;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * ClickHouse 方言与 DDL 构建器：支持 {@code MergeTree} 引擎族、智能 {@code ORDER BY} /
 * {@code PARTITION BY}、 {@code LowCardinality(String)} 标签压缩、{@code Nullable} 约束以及分布式
 * {@code ON CLUSTER} 语法.
 *
 * @author laokou
 */
public final class ClickHouseDialect {

	private static final int DEFAULT_DECIMAL_PRECISION = 18;

	private static final int DEFAULT_DECIMAL_SCALE = 4;

	private static final Pattern SAFE_ENGINE_EXPR = Pattern.compile("^[a-zA-Z][a-zA-Z0-9_(),'\"\\s./\\-]{0,255}$");

	private static final Pattern SAFE_CLAUSE_EXPR = Pattern.compile("^[a-zA-Z0-9_`(),'\"\\s.+\\-]{1,255}$");

	private ClickHouseDialect() {
	}

	public static String quoteIdentifier(String identifier) {
		return "`" + identifier + "`";
	}

	/**
	 * 构建创建数据库语句（支持可选 ON CLUSTER）.
	 */
	public static String buildCreateDatabaseSql(String dbName, String cluster) {
		String safeDb = quoteIdentifier(IdentifierValidator.requireIdentifier(dbName, "数据库名"));
		StringBuilder sql = new StringBuilder("CREATE DATABASE IF NOT EXISTS ").append(safeDb);
		appendOnCluster(sql, cluster);
		return sql.toString();
	}

	/**
	 * 将统一逻辑字段映射为 ClickHouse 物理类型（自动处理 TAG 的 LowCardinality 优化与非键列的 Nullable 包装）.
	 */
	public static String mapColumnType(ColumnDefinition column, boolean keyColumn, boolean nativeJson) {
		if (column == null || column.getType() == null) {
			throw new BizException("B_Storage_ColumnTypeNull", "ClickHouse 字段类型不能为空");
		}
		String baseType = switch (column.getType()) {
			case BOOLEAN -> "Bool";
			case TINYINT -> "Int8";
			case SMALLINT -> "Int16";
			case INT -> "Int32";
			case BIGINT -> "Int64";
			case FLOAT -> "Float32";
			case DOUBLE -> "Float64";
			case DECIMAL -> {
				int precision = (column.getLength() != null && column.getLength() > 0) ? column.getLength()
						: DEFAULT_DECIMAL_PRECISION;
				int scale = (column.getScale() != null && column.getScale() >= 0) ? column.getScale()
						: DEFAULT_DECIMAL_SCALE;
				yield "Decimal(" + precision + ", " + scale + ")";
			}
			case VARCHAR -> column.getEffectiveRole() == ColumnRole.TAG ? "LowCardinality(String)" : "String";
			case TEXT, BINARY -> "String";
			case TIMESTAMP -> "DateTime64(3)";
			case DATE -> "Date32";
			case JSON -> nativeJson ? "JSON" : "String";
		};
		if (!keyColumn && column.isNullable() && column.getEffectiveRole() != ColumnRole.TIME
				&& !baseType.startsWith("LowCardinality(") && !"JSON".equals(baseType)) {
			return "Nullable(" + baseType + ")";
		}
		return baseType;
	}

	/**
	 * 构建 ClickHouse 建表 DDL 语句（默认 MergeTree 引擎 + 按月分区 + 标签与时间列排序键）.
	 */
	public static String buildCreateTableSql(TableDefinition table, StorageConfig config) {
		if (table == null) {
			throw new BizException("B_Storage_TableNull", "表定义不能为空");
		}
		String safeTable = quoteIdentifier(IdentifierValidator.requireIdentifier(table.getName(), "表名"));
		List<ColumnDefinition> allColumns = table.getAllColumns();
		if (allColumns.isEmpty()) {
			throw new BizException("B_Storage_ColumnsEmpty", "建表字段列表不能为空");
		}
		Map<String, Object> tableProps = table.getEffectiveProperties();
		String cluster = resolveStringProp(tableProps, "cluster", ClickHouseConfigResolver.resolveCluster(config));
		boolean nativeJson = Boolean.TRUE.equals(tableProps.get("nativeJson"))
				|| ClickHouseConfigResolver.resolveBooleanOption(config, "nativeJson", false);

		List<String> orderByCols = resolveOrderByColumns(table, allColumns);
		Set<String> keyColSet = new LinkedHashSet<>(orderByCols);
		String timeCol = table.resolveTimeColumn();
		if (timeCol != null && !timeCol.isBlank()) {
			keyColSet.add(timeCol.trim());
		}

		StringBuilder sql = new StringBuilder("CREATE TABLE ");
		if (table.isIfNotExists()) {
			sql.append("IF NOT EXISTS ");
		}
		sql.append(safeTable);
		appendOnCluster(sql, cluster);
		sql.append(" (");
		for (int i = 0; i < allColumns.size(); i++) {
			if (i > 0) {
				sql.append(", ");
			}
			ColumnDefinition col = allColumns.get(i);
			String colName = IdentifierValidator.requireIdentifier(col.getName(), "字段名");
			boolean isKey = keyColSet.contains(colName) || col.isPrimaryKey()
					|| col.getEffectiveRole() == ColumnRole.TAG || col.getEffectiveRole() == ColumnRole.TIME;
			sql.append(buildColumnClause(col, isKey, nativeJson));
		}
		sql.append(")");

		String engine = resolveEngine(tableProps, config);
		sql.append(" ENGINE = ").append(engine);

		String partitionBy = resolvePartitionBy(tableProps, timeCol);
		if (partitionBy != null && !partitionBy.isBlank()) {
			sql.append(" PARTITION BY ").append(partitionBy);
		}

		String explicitOrderBy = resolveStringProp(tableProps, "orderBy", null);
		if (explicitOrderBy != null) {
			sql.append(" ORDER BY ").append(validateClauseExpression(explicitOrderBy, "ORDER BY"));
		}
		else if (!orderByCols.isEmpty()) {
			List<String> quotedKeys = new ArrayList<>(orderByCols.size());
			for (String key : orderByCols) {
				quotedKeys.add(quoteIdentifier(key));
			}
			sql.append(" ORDER BY (").append(String.join(", ", quotedKeys)).append(")");
		}
		else {
			sql.append(" ORDER BY tuple()");
		}

		String ttl = resolveStringProp(tableProps, "ttl", null);
		if (ttl != null) {
			sql.append(" TTL ").append(validateClauseExpression(ttl, "TTL"));
		}

		if (table.getComment() != null && !table.getComment().isBlank()) {
			sql.append(" COMMENT '").append(IdentifierValidator.escapeSqlString(table.getComment())).append("'");
		}
		return sql.toString();
	}

	/**
	 * 构建 ClickHouse 幂等动态扩列 DDL 语句集合（原生支持 ADD COLUMN IF NOT EXISTS）.
	 */
	public static List<String> buildAddColumnsSql(AddColumnRequest request, StorageConfig config) {
		if (request == null) {
			throw new BizException("B_Storage_AddColumnRequestNull", "增加字段请求不能为空");
		}
		String safeTable = quoteIdentifier(IdentifierValidator.requireIdentifier(request.getTableName(), "表名"));
		List<ColumnDefinition> columns = request.getColumns();
		if (columns == null || columns.isEmpty()) {
			throw new BizException("B_Storage_ColumnsEmpty", "待增加的字段列表不能为空");
		}
		Map<String, Object> props = request.getEffectiveProperties();
		String cluster = resolveStringProp(props, "cluster", ClickHouseConfigResolver.resolveCluster(config));
		boolean nativeJson = Boolean.TRUE.equals(props.get("nativeJson"))
				|| ClickHouseConfigResolver.resolveBooleanOption(config, "nativeJson", false);

		List<String> statements = new ArrayList<>(columns.size());
		for (ColumnDefinition col : columns) {
			if (col == null) {
				continue;
			}
			IdentifierValidator.requireIdentifier(col.getName(), "字段名");
			StringBuilder sql = new StringBuilder("ALTER TABLE ").append(safeTable);
			appendOnCluster(sql, cluster);
			sql.append(" ADD COLUMN ");
			if (request.isIfNotExists()) {
				sql.append("IF NOT EXISTS ");
			}
			boolean isKey = col.getEffectiveRole() == ColumnRole.TAG || col.getEffectiveRole() == ColumnRole.TIME;
			sql.append(buildColumnClause(col, isKey, nativeJson));
			statements.add(sql.toString());
		}
		return statements;
	}

	private static String buildColumnClause(ColumnDefinition col, boolean keyColumn, boolean nativeJson) {
		String colName = IdentifierValidator.requireIdentifier(col.getName(), "字段名");
		StringBuilder sb = new StringBuilder();
		sb.append(quoteIdentifier(colName)).append(" ").append(mapColumnType(col, keyColumn, nativeJson));
		if (col.getDefaultValue() != null && !col.getDefaultValue().isBlank()) {
			sb.append(" DEFAULT ").append(IdentifierValidator.requireDefaultExpression(col.getDefaultValue()));
		}
		if (col.getComment() != null && !col.getComment().isBlank()) {
			sb.append(" COMMENT '").append(IdentifierValidator.escapeSqlString(col.getComment())).append("'");
		}
		return sb.toString();
	}

	private static List<String> resolveOrderByColumns(TableDefinition table, List<ColumnDefinition> allColumns) {
		Set<String> orderCols = new LinkedHashSet<>();
		for (ColumnDefinition col : allColumns) {
			if (col.isPrimaryKey()) {
				orderCols.add(IdentifierValidator.requireIdentifier(col.getName(), "主键字段"));
			}
		}
		if (!orderCols.isEmpty()) {
			return new ArrayList<>(orderCols);
		}
		for (ColumnDefinition tag : table.getEffectiveTags()) {
			orderCols.add(IdentifierValidator.requireIdentifier(tag.getName(), "标签字段"));
		}
		String timeCol = table.resolveTimeColumn();
		if (timeCol != null && !timeCol.isBlank()) {
			orderCols.add(IdentifierValidator.requireIdentifier(timeCol, "时间字段"));
		}
		return new ArrayList<>(orderCols);
	}

	private static String resolveEngine(Map<String, Object> tableProps, StorageConfig config) {
		String engine = resolveStringProp(tableProps, "engine",
				ClickHouseConfigResolver.resolveOption(config, "engine", "MergeTree()"));
		if (!SAFE_ENGINE_EXPR.matcher(engine).matches()) {
			throw new BizException("B_Storage_InvalidEngine", "非法的 ClickHouse 存储引擎表达式：" + engine);
		}
		if (!engine.contains("(")) {
			return engine + "()";
		}
		return engine;
	}

	private static String resolvePartitionBy(Map<String, Object> tableProps, String timeCol) {
		String explicit = resolveStringProp(tableProps, "partitionBy", null);
		if (explicit != null) {
			if ("none".equalsIgnoreCase(explicit)) {
				return null;
			}
			return validateClauseExpression(explicit, "PARTITION BY");
		}
		if (timeCol != null && !timeCol.isBlank()) {
			return "toYYYYMM(" + quoteIdentifier(IdentifierValidator.requireIdentifier(timeCol, "时间字段")) + ")";
		}
		return null;
	}

	private static void appendOnCluster(StringBuilder sql, String cluster) {
		if (cluster != null && !cluster.isBlank()) {
			sql.append(" ON CLUSTER ").append(quoteIdentifier(IdentifierValidator.requireIdentifier(cluster, "集群名")));
		}
	}

	private static String validateClauseExpression(String expr, String label) {
		String trimmed = expr.trim();
		if (!SAFE_CLAUSE_EXPR.matcher(trimmed).matches() || trimmed.contains("--") || trimmed.contains("/*")) {
			throw new BizException("B_Storage_InvalidClause", "非法的 ClickHouse " + label + " 表达式：" + trimmed);
		}
		return trimmed;
	}

	private static String resolveStringProp(Map<String, Object> props, String key, String defaultValue) {
		if (props == null) {
			return defaultValue;
		}
		Object val = props.get(key);
		if (val == null) {
			return defaultValue;
		}
		String str = String.valueOf(val).trim();
		return str.isEmpty() ? defaultValue : str;
	}

}
