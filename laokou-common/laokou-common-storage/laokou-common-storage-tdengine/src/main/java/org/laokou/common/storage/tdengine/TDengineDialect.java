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

package org.laokou.common.storage.tdengine;

import org.laokou.common.i18n.common.exception.BizException;
import org.laokou.common.storage.jdbc.AbstractJdbcDialect;
import org.laokou.common.storage.model.AddColumnRequest;
import org.laokou.common.storage.model.ColumnDefinition;
import org.laokou.common.storage.model.ColumnRole;
import org.laokou.common.storage.model.ColumnType;
import org.laokou.common.storage.model.StorageConfig;
import org.laokou.common.storage.model.StorageType;
import org.laokou.common.storage.model.TableDefinition;
import org.laokou.common.storage.model.TableType;
import org.laokou.common.storage.util.IdentifierValidator;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Date;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * TDengine 存储方言实现，原生支持超级表（STABLE）、子表（USING TAGS）、普通表以及动态增加列与 TAG.
 *
 * @author laokou
 */
public class TDengineDialect extends AbstractJdbcDialect {

	private static final String WS_DRIVER = "com.taosdata.jdbc.ws.WebSocketDriver";

	private static final String NATIVE_DRIVER = "com.taosdata.jdbc.TSDBDriver";

	private static final String RS_DRIVER = "com.taosdata.jdbc.rs.RestfulDriver";

	private static final int DEFAULT_NCHAR_LENGTH = 64;

	private static final int DEFAULT_TEXT_LENGTH = 1024;

	private static final int DEFAULT_BINARY_LENGTH = 256;

	private static final String DEFAULT_TIME_COLUMN = "ts";

	@Override
	public String getType() {
		return StorageType.TDENGINE;
	}

	@Override
	public String getDriverClassName(StorageConfig config) {
		String protocol = config != null ? config.getPropertyAsString("protocol", "ws").toLowerCase(Locale.ROOT) : "ws";
		return switch (protocol) {
			case "native" -> NATIVE_DRIVER;
			case "rs", "restful" -> RS_DRIVER;
			default -> WS_DRIVER;
		};
	}

	@Override
	public String buildJdbcUrl(StorageConfig config) {
		String endpoint = requireEndpoint(config);
		if (isFullJdbcUrl(endpoint)) {
			return endpoint;
		}
		String dbName = requireDbName(config);
		String timezone = config.getPropertyAsString("timezone", "Asia/Shanghai");
		String protocol = config.getPropertyAsString("protocol", "ws").toLowerCase(Locale.ROOT);
		boolean compression = config.getPropertyAsBoolean("compression", true);
		return switch (protocol) {
			case "native" -> "jdbc:TAOS://" + endpoint + "/" + dbName + "?charset=UTF-8&timezone=" + timezone;
			case "rs", "restful" -> "jdbc:TAOS-RS://" + endpoint + "/" + dbName + "?charset=UTF-8&timezone=" + timezone;
			default -> "jdbc:TAOS-WS://" + endpoint + "/" + dbName
					+ "?varcharAsString=true&batchErrorIgnore=true&enableCompression=" + compression + "&timezone="
					+ timezone;
		};
	}

	@Override
	public String getValidationQuery() {
		return "SELECT server_status()";
	}

	@Override
	public String quoteIdentifier(String identifier) {
		return "`" + identifier + "`";
	}

	@Override
	public String mapColumnType(ColumnDefinition column) {
		return switch (column.getType()) {
			case BOOLEAN -> "BOOL";
			case TINYINT -> "TINYINT";
			case SMALLINT -> "SMALLINT";
			case INT -> "INT";
			case BIGINT -> "BIGINT";
			case FLOAT -> "FLOAT";
			case DOUBLE, DECIMAL -> "DOUBLE";
			case VARCHAR -> "NCHAR(" + resolveLength(column, DEFAULT_NCHAR_LENGTH) + ")";
			case TEXT -> "NCHAR(" + resolveLength(column, DEFAULT_TEXT_LENGTH) + ")";
			case TIMESTAMP, DATE -> "TIMESTAMP";
			case BINARY -> "VARBINARY(" + resolveLength(column, DEFAULT_BINARY_LENGTH) + ")";
			case JSON -> column.getEffectiveRole() == ColumnRole.TAG ? "JSON"
					: "NCHAR(" + resolveLength(column, DEFAULT_TEXT_LENGTH) + ")";
		};
	}

	@Override
	public List<String> buildCreateTableSql(TableDefinition table) {
		validateTableDefinition(table);
		TableType tableType = table.getEffectiveTableType();
		return switch (tableType) {
			case SUPER_TABLE -> List.of(buildCreateSuperTableSql(table));
			case SUB_TABLE -> List.of(buildCreateSubTableSql(table));
			default -> List.of(buildCreateNormalTableSql(table));
		};
	}

	@Override
	public List<String> buildAddColumnsSql(AddColumnRequest request) {
		validateAddColumnRequest(request);
		String safeTable = quoteIdentifier(request.getTableName().trim());
		boolean isSuperTable = request.getEffectiveTableType() == TableType.SUPER_TABLE;
		List<String> statements = new ArrayList<>();
		for (ColumnDefinition col : request.getColumns()) {
			String safeCol = quoteIdentifier(col.getName().trim());
			String physicalType = mapColumnType(col);
			if (isSuperTable) {
				if (col.getEffectiveRole() == ColumnRole.TAG) {
					statements.add("ALTER STABLE " + safeTable + " ADD TAG " + safeCol + " " + physicalType);
				}
				else {
					statements.add("ALTER STABLE " + safeTable + " ADD COLUMN " + safeCol + " " + physicalType);
				}
			}
			else {
				statements.add("ALTER TABLE " + safeTable + " ADD COLUMN " + safeCol + " " + physicalType);
			}
		}
		return statements;
	}

	/**
	 * 构建 TDengine 原生参数绑定（Stmt2 列式二进制协议）预处理 SQL.
	 */
	public String buildStmt2InsertSql(String tableName, String superTableName, List<String> tagKeys,
			List<String> columns) {
		if (columns == null || columns.isEmpty()) {
			throw new BizException("B_Storage_InsertColumnsEmpty", "批量插入列不能为空");
		}
		StringBuilder sql = new StringBuilder("INSERT INTO ");
		if (superTableName != null && !superTableName.isBlank()) {
			String safeSuper = quoteIdentifier(IdentifierValidator.requireIdentifier(superTableName, "超级表名"));
			sql.append("? USING ").append(safeSuper);
			if (tagKeys != null && !tagKeys.isEmpty()) {
				List<String> quotedTags = new ArrayList<>(tagKeys.size());
				List<String> placeholders = new ArrayList<>(tagKeys.size());
				for (String tagKey : tagKeys) {
					quotedTags.add(quoteIdentifier(IdentifierValidator.requireIdentifier(tagKey, "TAG名")));
					placeholders.add("?");
				}
				sql.append(" (")
					.append(String.join(", ", quotedTags))
					.append(") TAGS (")
					.append(String.join(", ", placeholders))
					.append(")");
			}
		}
		else {
			sql.append(quoteIdentifier(IdentifierValidator.requireIdentifier(tableName, "表名")));
		}
		List<String> quotedCols = new ArrayList<>(columns.size());
		List<String> colPlaceholders = new ArrayList<>(columns.size());
		for (String col : columns) {
			quotedCols.add(quoteIdentifier(IdentifierValidator.requireIdentifier(col, "字段名")));
			colPlaceholders.add("?");
		}
		sql.append(" (")
			.append(String.join(", ", quotedCols))
			.append(") VALUES (")
			.append(String.join(", ", colPlaceholders))
			.append(")");
		return sql.toString();
	}

	/**
	 * 构建 TDengine 多行批量写入 SQL（支持 USING 超级表自动建子表写入）.
	 */
	public String buildMultiRowInsertSql(String tableName, String superTableName, Map<String, Object> tagValues,
			List<String> columns, List<Map<String, Object>> rows) {
		String safeTable = quoteIdentifier(IdentifierValidator.requireIdentifier(tableName, "表名"));
		if (columns == null || columns.isEmpty()) {
			throw new BizException("B_Storage_InsertColumnsEmpty", "批量插入列不能为空");
		}
		StringBuilder sql = new StringBuilder("INSERT INTO ").append(safeTable);
		if (superTableName != null && !superTableName.isBlank()) {
			String safeSuper = quoteIdentifier(IdentifierValidator.requireIdentifier(superTableName, "超级表名"));
			sql.append(" USING ").append(safeSuper);
			if (tagValues != null && !tagValues.isEmpty()) {
				List<String> tagKeys = new ArrayList<>();
				List<String> tagLiterals = new ArrayList<>();
				for (Map.Entry<String, Object> entry : tagValues.entrySet()) {
					tagKeys.add(quoteIdentifier(IdentifierValidator.requireIdentifier(entry.getKey(), "TAG名")));
					tagLiterals.add(formatLiteral(entry.getValue()));
				}
				sql.append(" (").append(String.join(", ", tagKeys)).append(")");
				sql.append(" TAGS (").append(String.join(", ", tagLiterals)).append(")");
			}
		}
		sql.append(" (");
		for (int i = 0; i < columns.size(); i++) {
			if (i > 0) {
				sql.append(", ");
			}
			sql.append(quoteIdentifier(IdentifierValidator.requireIdentifier(columns.get(i), "字段名")));
		}
		sql.append(") VALUES ");
		for (int r = 0; r < rows.size(); r++) {
			if (r > 0) {
				sql.append(", ");
			}
			Map<String, Object> row = rows.get(r);
			sql.append("(");
			for (int c = 0; c < columns.size(); c++) {
				if (c > 0) {
					sql.append(", ");
				}
				Object val = row != null ? row.get(columns.get(c)) : null;
				sql.append(formatLiteral(val));
			}
			sql.append(")");
		}
		return sql.toString();
	}

	private String buildCreateSuperTableSql(TableDefinition table) {
		List<ColumnDefinition> metricColumns = prepareOrderedMetricColumns(table);
		List<ColumnDefinition> tagColumns = table.getEffectiveTags();
		if (tagColumns.isEmpty()) {
			throw new BizException("B_Storage_TagsEmpty", "TDengine 创建超级表必须至少包含一个 TAG 列");
		}
		for (ColumnDefinition tag : tagColumns) {
			validateColumnDefinition(tag);
		}
		StringBuilder sql = new StringBuilder("CREATE STABLE ");
		if (table.isIfNotExists()) {
			sql.append("IF NOT EXISTS ");
		}
		sql.append(quoteIdentifier(table.getName().trim())).append(" (");
		appendColumns(sql, metricColumns);
		sql.append(") TAGS (");
		appendColumns(sql, tagColumns);
		sql.append(")");
		if (table.getComment() != null && !table.getComment().isBlank()) {
			sql.append(" COMMENT '").append(IdentifierValidator.escapeSqlString(table.getComment())).append("'");
		}
		return sql.toString();
	}

	private String buildCreateSubTableSql(TableDefinition table) {
		String superTableName = IdentifierValidator.requireIdentifier(table.getSuperTableName(), "超级表名");
		StringBuilder sql = new StringBuilder("CREATE TABLE ");
		if (table.isIfNotExists()) {
			sql.append("IF NOT EXISTS ");
		}
		sql.append(quoteIdentifier(table.getName().trim())).append(" USING ").append(quoteIdentifier(superTableName));
		Map<String, Object> tagValues = table.getTagValues();
		if (tagValues == null || tagValues.isEmpty()) {
			throw new BizException("B_Storage_TagValuesEmpty", "TDengine 创建子表必须指定 TAGS 值");
		}
		List<String> tagKeys = new ArrayList<>();
		List<String> tagLiterals = new ArrayList<>();
		for (Map.Entry<String, Object> entry : tagValues.entrySet()) {
			tagKeys.add(quoteIdentifier(IdentifierValidator.requireIdentifier(entry.getKey(), "TAG名")));
			tagLiterals.add(formatLiteral(entry.getValue()));
		}
		sql.append(" (")
			.append(String.join(", ", tagKeys))
			.append(") TAGS (")
			.append(String.join(", ", tagLiterals))
			.append(")");
		return sql.toString();
	}

	private String buildCreateNormalTableSql(TableDefinition table) {
		List<ColumnDefinition> orderedColumns = prepareOrderedMetricColumns(table);
		StringBuilder sql = new StringBuilder("CREATE TABLE ");
		if (table.isIfNotExists()) {
			sql.append("IF NOT EXISTS ");
		}
		sql.append(quoteIdentifier(table.getName().trim())).append(" (");
		appendColumns(sql, orderedColumns);
		sql.append(")");
		if (table.getComment() != null && !table.getComment().isBlank()) {
			sql.append(" COMMENT '").append(IdentifierValidator.escapeSqlString(table.getComment())).append("'");
		}
		return sql.toString();
	}

	/**
	 * TDengine 要求表的第一列必须是 TIMESTAMP 类型：自动将指定时间列置于首位，若未声明则自动补全 ts TIMESTAMP.
	 */
	private List<ColumnDefinition> prepareOrderedMetricColumns(TableDefinition table) {
		List<ColumnDefinition> metricColumns = table.getMetricColumns();
		if (metricColumns.isEmpty()) {
			throw new BizException("B_Storage_ColumnsEmpty", "建表字段列表不能为空");
		}
		for (ColumnDefinition col : metricColumns) {
			validateColumnDefinition(col);
		}
		String timeColName = table.resolveTimeColumn();
		ColumnDefinition timeCol = null;
		List<ColumnDefinition> remaining = new ArrayList<>();
		for (ColumnDefinition col : metricColumns) {
			boolean matchesTime = (timeColName != null && timeColName.equalsIgnoreCase(col.getName().trim()))
					|| col.getEffectiveRole() == ColumnRole.TIME;
			if (timeCol == null && matchesTime) {
				timeCol = col.toBuilder().type(ColumnType.TIMESTAMP).role(ColumnRole.TIME).build();
			}
			else {
				remaining.add(col);
			}
		}
		List<ColumnDefinition> ordered = new ArrayList<>(metricColumns.size() + 1);
		if (timeCol != null) {
			ordered.add(timeCol);
			ordered.addAll(remaining);
		}
		else if (metricColumns.get(0).getType() == ColumnType.TIMESTAMP) {
			ordered.addAll(metricColumns);
		}
		else {
			ordered.add(ColumnDefinition.builder()
				.name(DEFAULT_TIME_COLUMN)
				.type(ColumnType.TIMESTAMP)
				.role(ColumnRole.TIME)
				.build());
			ordered.addAll(metricColumns);
		}
		return ordered;
	}

	private void appendColumns(StringBuilder sql, List<ColumnDefinition> columns) {
		for (int i = 0; i < columns.size(); i++) {
			if (i > 0) {
				sql.append(", ");
			}
			ColumnDefinition col = columns.get(i);
			sql.append(quoteIdentifier(col.getName().trim())).append(" ").append(mapColumnType(col));
		}
	}

	private String formatLiteral(Object value) {
		if (value == null) {
			return "NULL";
		}
		if (value instanceof Boolean boolVal) {
			return boolVal ? "true" : "false";
		}
		if (value instanceof Number numVal) {
			return numVal.toString();
		}
		if (value instanceof Instant instant) {
			return String.valueOf(instant.toEpochMilli());
		}
		if (value instanceof Timestamp ts) {
			return String.valueOf(ts.getTime());
		}
		if (value instanceof Date date) {
			return String.valueOf(date.getTime());
		}
		if (value instanceof LocalDateTime ldt) {
			return String.valueOf(ldt.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli());
		}
		if (value instanceof OffsetDateTime odt) {
			return String.valueOf(odt.toInstant().toEpochMilli());
		}
		if (value instanceof ZonedDateTime zdt) {
			return String.valueOf(zdt.toInstant().toEpochMilli());
		}
		if (value instanceof LocalDate ld) {
			return String.valueOf(ld.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli());
		}
		if (value instanceof byte[] bytes) {
			return "'\\x" + HexFormat.of().formatHex(bytes) + "'";
		}
		String str = String.valueOf(value).replace("\\", "\\\\").replace("'", "\\'");
		return "'" + str + "'";
	}

}
