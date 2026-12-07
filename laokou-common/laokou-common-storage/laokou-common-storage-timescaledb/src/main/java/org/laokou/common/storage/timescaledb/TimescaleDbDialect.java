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

package org.laokou.common.storage.timescaledb;

import com.zaxxer.hikari.HikariConfig;
import org.laokou.common.i18n.common.exception.BizException;
import org.laokou.common.storage.jdbc.AbstractJdbcDialect;
import org.laokou.common.storage.model.AddColumnRequest;
import org.laokou.common.storage.model.ColumnDefinition;
import org.laokou.common.storage.model.StorageConfig;
import org.laokou.common.storage.model.StorageType;
import org.laokou.common.storage.model.TableDefinition;
import org.laokou.common.storage.model.TableType;
import org.laokou.common.storage.util.IdentifierValidator;

import java.util.ArrayList;
import java.util.List;

/**
 * TimescaleDB（PostgreSQL 时序扩展）存储方言实现，同时支持关系型普通表与时序超表（Hypertable）.
 *
 * @author laokou
 */
public class TimescaleDbDialect extends AbstractJdbcDialect {

	private static final String DRIVER_CLASS_NAME = "org.postgresql.Driver";

	@Override
	public String getType() {
		return StorageType.TIMESCALEDB;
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
		StringBuilder url = new StringBuilder("jdbc:postgresql://").append(endpoint)
			.append("/")
			.append(dbName)
			.append("?reWriteBatchedInserts=true");
		String schema = config.getPropertyAsString("schema", null);
		if (schema != null) {
			url.append("&currentSchema=").append(IdentifierValidator.requireIdentifier(schema, "Schema"));
		}
		return url.toString();
	}

	@Override
	public void configureHikari(HikariConfig hikariConfig, StorageConfig config) {
		hikariConfig.addDataSourceProperty("prepareThreshold", "3");
		hikariConfig.addDataSourceProperty("tcpKeepAlive", "true");
	}

	@Override
	public String getValidationQuery() {
		return "SELECT 1";
	}

	@Override
	public String quoteIdentifier(String identifier) {
		return "\"" + identifier + "\"";
	}

	@Override
	public String mapColumnType(ColumnDefinition column) {
		return switch (column.getType()) {
			case BOOLEAN -> "BOOLEAN";
			case TINYINT, SMALLINT -> "SMALLINT";
			case INT -> "INTEGER";
			case BIGINT -> "BIGINT";
			case FLOAT -> "REAL";
			case DOUBLE -> "DOUBLE PRECISION";
			case DECIMAL -> "NUMERIC(" + resolveLength(column, DEFAULT_DECIMAL_PRECISION) + ", "
					+ resolveScale(column, DEFAULT_DECIMAL_SCALE) + ")";
			case VARCHAR -> "VARCHAR(" + resolveLength(column, DEFAULT_VARCHAR_LENGTH) + ")";
			case TEXT -> "TEXT";
			case TIMESTAMP -> "TIMESTAMPTZ";
			case DATE -> "DATE";
			case BINARY -> "BYTEA";
			case JSON -> "JSONB";
		};
	}

	@Override
	public List<String> buildCreateTableSql(TableDefinition table) {
		validateTableDefinition(table);
		List<ColumnDefinition> allColumns = requireNonEmptyColumns(table);
		String rawTableName = table.getName().trim();
		String safeTable = quoteIdentifier(rawTableName);
		List<String> statements = new ArrayList<>();

		StringBuilder createSql = new StringBuilder("CREATE TABLE ");
		if (table.isIfNotExists()) {
			createSql.append("IF NOT EXISTS ");
		}
		createSql.append(safeTable).append(" (");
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
		statements.add(createSql.toString());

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

		boolean isHypertable = table.getEffectiveTableType() == TableType.HYPERTABLE
				|| Boolean.TRUE.equals(table.getEffectiveProperties().get("hypertable"));
		if (isHypertable) {
			String timeCol = table.resolveTimeColumn();
			if (timeCol == null || timeCol.isBlank()) {
				throw new BizException("B_Storage_HypertableTimeColumnRequired",
						"TimescaleDB 创建超表必须指定时间列（timeColumn 或 role=TIME 的列）");
			}
			String safeTimeCol = IdentifierValidator.requireIdentifier(timeCol, "时间列名");
			StringBuilder hyperSql = new StringBuilder("SELECT create_hypertable('")
				.append(IdentifierValidator.escapeSqlString(rawTableName))
				.append("', '")
				.append(IdentifierValidator.escapeSqlString(safeTimeCol))
				.append("', if_not_exists => TRUE");
			Object chunkInterval = table.getEffectiveProperties().get("chunkTimeInterval");
			if (chunkInterval != null && !String.valueOf(chunkInterval).isBlank()) {
				String safeInterval = IdentifierValidator.requireDefaultExpression(String.valueOf(chunkInterval));
				hyperSql.append(", chunk_time_interval => INTERVAL '")
					.append(IdentifierValidator.escapeSqlString(safeInterval))
					.append("'");
			}
			hyperSql.append(")");
			statements.add(hyperSql.toString());
		}

		return statements;
	}

	@Override
	public List<String> buildAddColumnsSql(AddColumnRequest request) {
		validateAddColumnRequest(request);
		String safeTable = quoteIdentifier(request.getTableName().trim());
		List<String> statements = new ArrayList<>();
		for (ColumnDefinition col : request.getColumns()) {
			StringBuilder sql = new StringBuilder("ALTER TABLE ").append(safeTable).append(" ADD COLUMN ");
			if (request.isIfNotExists()) {
				sql.append("IF NOT EXISTS ");
			}
			sql.append(buildColumnClause(col));
			statements.add(sql.toString());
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
		if (!col.isNullable() || col.isPrimaryKey()) {
			sb.append(" NOT NULL");
		}
		sb.append(formatDefaultClause(col));
		return sb.toString();
	}

}
