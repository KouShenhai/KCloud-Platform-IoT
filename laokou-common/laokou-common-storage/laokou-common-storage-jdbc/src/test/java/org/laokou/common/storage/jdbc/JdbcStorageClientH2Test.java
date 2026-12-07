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

package org.laokou.common.storage.jdbc;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.laokou.common.storage.model.AddColumnRequest;
import org.laokou.common.storage.model.BatchInsertRequest;
import org.laokou.common.storage.model.ColumnDefinition;
import org.laokou.common.storage.model.ColumnType;
import org.laokou.common.storage.model.StorageConfig;
import org.laokou.common.storage.model.TableDefinition;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 基于 H2 内存数据库的 JDBC 存储客户端端到端测试（连接测试、建表、加字段、分批批量写入）.
 *
 * @author laokou
 */
class JdbcStorageClientH2Test {

	@Test
	void testCreateTableAddColumnAndBatchInsertWithH2() {
		StorageConfig config = StorageConfig.builder()
			.id("h2-test")
			.type("h2")
			.endpoint("jdbc:h2:mem:storage_test_db;DB_CLOSE_DELAY=-1")
			.username("sa")
			.password("")
			.build();

		JdbcStorageClient client = new JdbcStorageClient(config, new H2TestDialect());
		client.testConnection();

		client.open();
		try {
			Assertions.assertTrue(client.isOpen());

			TableDefinition table = TableDefinition.builder()
				.name("device_telemetry")
				.columns(List.of(
						ColumnDefinition.builder()
							.name("id")
							.type(ColumnType.BIGINT)
							.primaryKey(true)
							.nullable(false)
							.build(),
						ColumnDefinition.builder().name("device_sn").type(ColumnType.VARCHAR).length(64).build(),
						ColumnDefinition.builder()
							.name("temperature")
							.type(ColumnType.DECIMAL)
							.length(10)
							.scale(2)
							.build(),
						ColumnDefinition.builder().name("report_time").type(ColumnType.TIMESTAMP).build()))
				.build();
			client.createTable(table);

			client.addColumns(AddColumnRequest.builder()
				.tableName("device_telemetry")
				.columns(List.of(ColumnDefinition.builder().name("online").type(ColumnType.BOOLEAN).build()))
				.build());

			List<Map<String, Object>> rows = new ArrayList<>();
			for (int i = 1; i <= 50; i++) {
				Map<String, Object> row = new LinkedHashMap<>();
				row.put("id", (long) i);
				row.put("device_sn", "SN-00" + i);
				row.put("temperature", new BigDecimal("25.50").add(BigDecimal.valueOf(i)));
				row.put("report_time", Instant.now());
				row.put("online", i % 2 == 0);
				rows.add(row);
			}

			int inserted = client.batchInsert(BatchInsertRequest.builder()
				.tableName("device_telemetry")
				.batchSize(10)
				.parallelism(4)
				.rows(rows)
				.build());
			Assertions.assertEquals(50, inserted);

			Integer total = client.getJdbcTemplate()
				.queryForObject("SELECT COUNT(1) FROM \"device_telemetry\"", Integer.class);
			Assertions.assertEquals(50, total);
		}
		finally {
			client.close();
			Assertions.assertFalse(client.isOpen());
		}
	}

	private static final class H2TestDialect extends AbstractJdbcDialect {

		@Override
		public String getType() {
			return "h2";
		}

		@Override
		public String getDriverClassName(StorageConfig config) {
			return "org.h2.Driver";
		}

		@Override
		public String buildJdbcUrl(StorageConfig config) {
			return config.getEndpoint();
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
				case BIGINT -> "BIGINT";
				case DECIMAL -> "DECIMAL(" + resolveLength(column, 18) + ", " + resolveScale(column, 4) + ")";
				case VARCHAR -> "VARCHAR(" + resolveLength(column, 255) + ")";
				case TIMESTAMP -> "TIMESTAMP";
				default -> "VARCHAR(255)";
			};
		}

		@Override
		public List<String> buildCreateTableSql(TableDefinition table) {
			validateTableDefinition(table);
			List<ColumnDefinition> cols = requireNonEmptyColumns(table);
			StringBuilder sql = new StringBuilder("CREATE TABLE IF NOT EXISTS ")
				.append(quoteIdentifier(table.getName()))
				.append(" (");
			for (int i = 0; i < cols.size(); i++) {
				if (i > 0) {
					sql.append(", ");
				}
				ColumnDefinition col = cols.get(i);
				sql.append(quoteIdentifier(col.getName())).append(" ").append(mapColumnType(col));
				if (col.isPrimaryKey()) {
					sql.append(" PRIMARY KEY");
				}
			}
			sql.append(")");
			return List.of(sql.toString());
		}

		@Override
		public List<String> buildAddColumnsSql(AddColumnRequest request) {
			validateAddColumnRequest(request);
			List<String> list = new ArrayList<>();
			for (ColumnDefinition col : request.getColumns()) {
				list.add("ALTER TABLE " + quoteIdentifier(request.getTableName()) + " ADD COLUMN IF NOT EXISTS "
						+ quoteIdentifier(col.getName()) + " " + mapColumnType(col));
			}
			return list;
		}

	}

}
