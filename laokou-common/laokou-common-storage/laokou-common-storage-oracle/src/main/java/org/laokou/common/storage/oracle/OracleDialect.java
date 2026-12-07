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

package org.laokou.common.storage.oracle;

import com.zaxxer.hikari.HikariConfig;
import org.laokou.common.i18n.common.exception.BizException;
import org.laokou.common.storage.jdbc.AbstractJdbcDialect;
import org.laokou.common.storage.model.AddColumnRequest;
import org.laokou.common.storage.model.BatchInsertRequest;
import org.laokou.common.storage.model.ColumnDefinition;
import org.laokou.common.storage.model.StorageConfig;
import org.laokou.common.storage.model.StorageType;
import org.laokou.common.storage.model.TableDefinition;
import org.laokou.common.storage.util.IdentifierValidator;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Oracle 存储方言实现.
 *
 * @author laokou
 */
public class OracleDialect extends AbstractJdbcDialect {

	private static final String DRIVER_CLASS_NAME = "oracle.jdbc.OracleDriver";

	@Override
	public String getType() {
		return StorageType.ORACLE;
	}

	@Override
	public String getDriverClassName(StorageConfig config) {
		return DRIVER_CLASS_NAME;
	}

	@Override
	public String buildJdbcUrl(StorageConfig config) {
		String endpoint = requireEndpoint(config);
		if (isFullJdbcUrl(endpoint)) {
			return endpoint;
		}
		String dbName = requireDbName(config);
		String connectMode = config.getPropertyAsString("connectMode", "service").toLowerCase(Locale.ROOT);
		if ("sid".equals(connectMode)) {
			return "jdbc:oracle:thin:@" + endpoint + ":" + dbName;
		}
		return "jdbc:oracle:thin:@//" + endpoint + "/" + dbName;
	}

	@Override
	public void configureHikari(HikariConfig hikariConfig, StorageConfig config) {
		hikariConfig.addDataSourceProperty("oracle.jdbc.implicitStatementCacheSize", "100");
		hikariConfig.addDataSourceProperty("oracle.jdbc.defaultRowPrefetch", "100");
		hikariConfig.addDataSourceProperty("oracle.jdbc.defaultExecuteBatch", "1000");
	}

	/**
	 * 构建 Oracle 直接路径批量插入 SQL（{@code APPEND_VALUES} 提示直接写入高水位线之上，吞吐最高；注意会持有表级 TM
	 * 锁，高并发多写入场景建议使用默认数组绑定模式）.
	 */
	public String buildDirectPathInsertSql(String tableName, List<String> columns) {
		String safeTable = quoteIdentifier(IdentifierValidator.requireIdentifier(tableName, "表名"));
		if (columns == null || columns.isEmpty()) {
			throw new BizException("B_Storage_InsertColumnsEmpty", "批量插入列不能为空");
		}
		StringBuilder colBuilder = new StringBuilder();
		StringBuilder placeholderBuilder = new StringBuilder();
		for (int i = 0; i < columns.size(); i++) {
			if (i > 0) {
				colBuilder.append(", ");
				placeholderBuilder.append(", ");
			}
			colBuilder.append(quoteIdentifier(IdentifierValidator.requireIdentifier(columns.get(i), "字段名")));
			placeholderBuilder.append("?");
		}
		return "INSERT /*+ APPEND_VALUES */ INTO " + safeTable + " (" + colBuilder + ") VALUES (" + placeholderBuilder
				+ ")";
	}

	@Override
	public String buildBatchInsertSql(String tableName, List<String> columns, BatchInsertRequest request) {
		boolean directPath = request != null && (Boolean.TRUE.equals(request.getEffectiveProperties().get("directPath"))
				|| "direct_path".equalsIgnoreCase(request.getWriteMode()));
		if (directPath) {
			return buildDirectPathInsertSql(tableName, columns);
		}
		return super.buildBatchInsertSql(tableName, columns, request);
	}

	@Override
	public String getValidationQuery() {
		return "SELECT 1 FROM DUAL";
	}

	@Override
	public String quoteIdentifier(String identifier) {
		return "\"" + identifier + "\"";
	}

	@Override
	public String mapColumnType(ColumnDefinition column) {
		return switch (column.getType()) {
			case BOOLEAN -> "NUMBER(1)";
			case TINYINT -> "NUMBER(3)";
			case SMALLINT -> "NUMBER(5)";
			case INT -> "NUMBER(10)";
			case BIGINT -> "NUMBER(19)";
			case FLOAT -> "BINARY_FLOAT";
			case DOUBLE -> "BINARY_DOUBLE";
			case DECIMAL -> "NUMBER(" + resolveLength(column, DEFAULT_DECIMAL_PRECISION) + ", "
					+ resolveScale(column, DEFAULT_DECIMAL_SCALE) + ")";
			case VARCHAR -> "VARCHAR2(" + resolveLength(column, DEFAULT_VARCHAR_LENGTH) + " CHAR)";
			case TEXT, JSON -> "CLOB";
			case TIMESTAMP -> "TIMESTAMP(3)";
			case DATE -> "DATE";
			case BINARY -> "BLOB";
		};
	}

	@Override
	public List<String> buildCreateTableSql(TableDefinition table) {
		validateTableDefinition(table);
		List<ColumnDefinition> allColumns = requireNonEmptyColumns(table);
		String safeTable = quoteIdentifier(table.getName().trim());
		List<String> statements = new ArrayList<>();

		StringBuilder sql = new StringBuilder("CREATE TABLE ").append(safeTable).append(" (");
		for (int i = 0; i < allColumns.size(); i++) {
			if (i > 0) {
				sql.append(", ");
			}
			sql.append(buildColumnClause(allColumns.get(i)));
		}
		List<String> primaryKeys = collectPrimaryKeyColumns(allColumns);
		if (!primaryKeys.isEmpty()) {
			sql.append(", PRIMARY KEY (").append(String.join(", ", primaryKeys)).append(")");
		}
		sql.append(")");
		statements.add(sql.toString());

		if (table.getComment() != null && !table.getComment().isBlank()) {
			statements.add("COMMENT ON TABLE " + safeTable + " IS '"
					+ IdentifierValidator.escapeSqlString(table.getComment()) + "'");
		}
		for (ColumnDefinition col : allColumns) {
			if (col.getComment() != null && !col.getComment().isBlank()) {
				statements.add("COMMENT ON COLUMN " + safeTable + "." + quoteIdentifier(col.getName().trim()) + " IS '"
						+ IdentifierValidator.escapeSqlString(col.getComment()) + "'");
			}
		}
		return statements;
	}

	@Override
	public List<String> buildAddColumnsSql(AddColumnRequest request) {
		validateAddColumnRequest(request);
		String safeTable = quoteIdentifier(request.getTableName().trim());
		List<String> statements = new ArrayList<>();
		for (ColumnDefinition col : request.getColumns()) {
			statements.add("ALTER TABLE " + safeTable + " ADD (" + buildColumnClause(col) + ")");
			if (col.getComment() != null && !col.getComment().isBlank()) {
				statements.add("COMMENT ON COLUMN " + safeTable + "." + quoteIdentifier(col.getName().trim()) + " IS '"
						+ IdentifierValidator.escapeSqlString(col.getComment()) + "'");
			}
		}
		return statements;
	}

	private String buildColumnClause(ColumnDefinition col) {
		StringBuilder sb = new StringBuilder();
		sb.append(quoteIdentifier(col.getName().trim())).append(" ").append(mapColumnType(col));
		// Oracle 语法要求 DEFAULT 位于 NOT NULL 之前
		sb.append(formatDefaultClause(col));
		if (!col.isNullable() || col.isPrimaryKey()) {
			sb.append(" NOT NULL");
		}
		return sb.toString();
	}

}
