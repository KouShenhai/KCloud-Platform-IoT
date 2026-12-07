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

package org.laokou.common.storage.sqlserver;

import org.laokou.common.storage.jdbc.AbstractJdbcDialect;
import org.laokou.common.storage.model.AddColumnRequest;
import org.laokou.common.storage.model.ColumnDefinition;
import org.laokou.common.storage.model.StorageConfig;
import org.laokou.common.storage.model.StorageType;
import org.laokou.common.storage.model.TableDefinition;
import org.laokou.common.storage.util.IdentifierValidator;

import java.util.ArrayList;
import java.util.List;

/**
 * SQL Server 存储方言实现.
 *
 * @author laokou
 */
public class SqlServerDialect extends AbstractJdbcDialect {

	private static final String DRIVER_CLASS_NAME = "com.microsoft.sqlserver.jdbc.SQLServerDriver";

	@Override
	public String getType() {
		return StorageType.SQLSERVER;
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
		boolean encrypt = config.getPropertyAsBoolean("encrypt", false);
		boolean trustCert = config.getPropertyAsBoolean("trustServerCertificate", true);
		return "jdbc:sqlserver://" + endpoint + ";databaseName=" + dbName + ";encrypt=" + encrypt
				+ ";trustServerCertificate=" + trustCert;
	}

	@Override
	public String getValidationQuery() {
		return "SELECT 1";
	}

	@Override
	public String quoteIdentifier(String identifier) {
		return "[" + identifier + "]";
	}

	@Override
	public String mapColumnType(ColumnDefinition column) {
		return switch (column.getType()) {
			case BOOLEAN -> "BIT";
			case TINYINT -> "TINYINT";
			case SMALLINT -> "SMALLINT";
			case INT -> "INT";
			case BIGINT -> "BIGINT";
			case FLOAT -> "REAL";
			case DOUBLE -> "FLOAT";
			case DECIMAL -> "DECIMAL(" + resolveLength(column, DEFAULT_DECIMAL_PRECISION) + ", "
					+ resolveScale(column, DEFAULT_DECIMAL_SCALE) + ")";
			case VARCHAR -> "NVARCHAR(" + resolveLength(column, DEFAULT_VARCHAR_LENGTH) + ")";
			case TEXT, JSON -> "NVARCHAR(MAX)";
			case TIMESTAMP -> "DATETIME2(3)";
			case DATE -> "DATE";
			case BINARY -> "VARBINARY(MAX)";
		};
	}

	@Override
	public List<String> buildCreateTableSql(TableDefinition table) {
		validateTableDefinition(table);
		List<ColumnDefinition> allColumns = requireNonEmptyColumns(table);
		String rawTableName = table.getName().trim();
		String safeTable = quoteIdentifier(rawTableName);

		StringBuilder createSql = new StringBuilder();
		if (table.isIfNotExists()) {
			createSql.append("IF OBJECT_ID(N'")
				.append(IdentifierValidator.escapeSqlString(safeTable))
				.append("', N'U') IS NULL ");
		}
		createSql.append("CREATE TABLE ").append(safeTable).append(" (");
		for (int i = 0; i < allColumns.size(); i++) {
			if (i > 0) {
				createSql.append(", ");
			}
			createSql.append(buildColumnClause(allColumns.get(i)));
		}
		List<String> primaryKeys = collectPrimaryKeyColumns(allColumns);
		if (!primaryKeys.isEmpty()) {
			createSql.append(", PRIMARY KEY (").append(String.join(", ", primaryKeys)).append(")");
		}
		createSql.append(")");
		return List.of(createSql.toString());
	}

	@Override
	public List<String> buildAddColumnsSql(AddColumnRequest request) {
		validateAddColumnRequest(request);
		String rawTableName = request.getTableName().trim();
		String safeTable = quoteIdentifier(rawTableName);
		List<String> statements = new ArrayList<>();
		for (ColumnDefinition col : request.getColumns()) {
			String rawColName = col.getName().trim();
			StringBuilder sql = new StringBuilder();
			if (request.isIfNotExists()) {
				sql.append("IF COL_LENGTH(N'")
					.append(IdentifierValidator.escapeSqlString(safeTable))
					.append("', N'")
					.append(IdentifierValidator.escapeSqlString(rawColName))
					.append("') IS NULL ");
			}
			sql.append("ALTER TABLE ").append(safeTable).append(" ADD ").append(buildColumnClause(col));
			statements.add(sql.toString());
		}
		return statements;
	}

	private String buildColumnClause(ColumnDefinition col) {
		StringBuilder sb = new StringBuilder();
		sb.append(quoteIdentifier(col.getName().trim())).append(" ").append(mapColumnType(col));
		if (!col.isNullable() || col.isPrimaryKey()) {
			sb.append(" NOT NULL");
		}
		sb.append(formatDefaultClause(col));
		return sb.toString();
	}

}
