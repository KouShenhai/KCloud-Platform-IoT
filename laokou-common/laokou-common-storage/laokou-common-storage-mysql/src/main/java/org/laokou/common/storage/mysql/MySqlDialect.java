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

package org.laokou.common.storage.mysql;

import com.zaxxer.hikari.HikariConfig;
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
 * MySQL 存储方言实现.
 *
 * @author laokou
 */
public class MySqlDialect extends AbstractJdbcDialect {

	private static final String DRIVER_CLASS_NAME = "com.mysql.cj.jdbc.Driver";

	@Override
	public String getType() {
		return StorageType.MYSQL;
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
		String timezone = config.getPropertyAsString("timezone", "Asia/Shanghai");
		return "jdbc:mysql://" + endpoint + "/" + dbName
				+ "?useUnicode=true&characterEncoding=utf8&useSSL=false&allowPublicKeyRetrieval=true"
				+ "&rewriteBatchedStatements=true&cachePrepStmts=true&prepStmtCacheSize=256"
				+ "&prepStmtCacheSqlLimit=2048&useServerPrepStmts=false&useLocalSessionState=true"
				+ "&elideSetAutoCommits=true&maintainTimeStats=false&allowLoadLocalInfile=true&serverTimezone="
				+ timezone;
	}

	@Override
	public void configureHikari(HikariConfig hikariConfig, StorageConfig config) {
		hikariConfig.addDataSourceProperty("rewriteBatchedStatements", "true");
		hikariConfig.addDataSourceProperty("cachePrepStmts", "true");
		hikariConfig.addDataSourceProperty("prepStmtCacheSize", "256");
		hikariConfig.addDataSourceProperty("prepStmtCacheSqlLimit", "2048");
		hikariConfig.addDataSourceProperty("allowLoadLocalInfile", "true");
	}

	@Override
	public String getValidationQuery() {
		return "SELECT 1";
	}

	@Override
	public String quoteIdentifier(String identifier) {
		return "`" + identifier + "`";
	}

	@Override
	public String mapColumnType(ColumnDefinition column) {
		return switch (column.getType()) {
			case BOOLEAN -> "TINYINT(1)";
			case TINYINT -> "TINYINT";
			case SMALLINT -> "SMALLINT";
			case INT -> "INT";
			case BIGINT -> "BIGINT";
			case FLOAT -> "FLOAT";
			case DOUBLE -> "DOUBLE";
			case DECIMAL -> "DECIMAL(" + resolveLength(column, DEFAULT_DECIMAL_PRECISION) + ", "
					+ resolveScale(column, DEFAULT_DECIMAL_SCALE) + ")";
			case VARCHAR -> "VARCHAR(" + resolveLength(column, DEFAULT_VARCHAR_LENGTH) + ")";
			case TEXT -> "TEXT";
			case TIMESTAMP -> "DATETIME(3)";
			case DATE -> "DATE";
			case BINARY -> "LONGBLOB";
			case JSON -> "JSON";
		};
	}

	@Override
	public List<String> buildCreateTableSql(TableDefinition table) {
		validateTableDefinition(table);
		List<ColumnDefinition> allColumns = requireNonEmptyColumns(table);
		StringBuilder sql = new StringBuilder("CREATE TABLE ");
		if (table.isIfNotExists()) {
			sql.append("IF NOT EXISTS ");
		}
		sql.append(quoteIdentifier(table.getName().trim())).append(" (");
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
		Object engineObj = table.getEffectiveProperties().get("engine");
		String engine = engineObj != null ? IdentifierValidator.requireIdentifier(String.valueOf(engineObj), "存储引擎")
				: "InnoDB";
		Object charsetObj = table.getEffectiveProperties().get("charset");
		String charset = charsetObj != null ? IdentifierValidator.requireIdentifier(String.valueOf(charsetObj), "字符集")
				: "utf8mb4";
		sql.append(" ENGINE=").append(engine).append(" DEFAULT CHARSET=").append(charset);
		if (table.getComment() != null && !table.getComment().isBlank()) {
			sql.append(" COMMENT='").append(IdentifierValidator.escapeSqlString(table.getComment())).append("'");
		}
		return List.of(sql.toString());
	}

	@Override
	public List<String> buildAddColumnsSql(AddColumnRequest request) {
		validateAddColumnRequest(request);
		String safeTable = quoteIdentifier(request.getTableName().trim());
		List<String> statements = new ArrayList<>();
		for (ColumnDefinition col : request.getColumns()) {
			statements.add("ALTER TABLE " + safeTable + " ADD COLUMN " + buildColumnClause(col));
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
		if (col.getComment() != null && !col.getComment().isBlank()) {
			sb.append(" COMMENT '").append(IdentifierValidator.escapeSqlString(col.getComment())).append("'");
		}
		return sb.toString();
	}

}
