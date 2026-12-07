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

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.laokou.common.storage.model.AddColumnRequest;
import org.laokou.common.storage.model.ColumnDefinition;
import org.laokou.common.storage.model.ColumnType;
import org.laokou.common.storage.model.StorageConfig;
import org.laokou.common.storage.model.StorageType;
import org.laokou.common.storage.model.TableDefinition;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * SQL Server 方言 SQL 构建测试.
 *
 * @author laokou
 */
class SqlServerDialectTest {

	private final SqlServerDialect dialect = new SqlServerDialect();

	@Test
	void testUrlAndDdl() {
		StorageConfig cfg = StorageConfig.builder()
			.type(StorageType.SQLSERVER)
			.endpoint("127.0.0.1:1433")
			.dbName("iot_db")
			.build();
		Assertions.assertEquals(
				"jdbc:sqlserver://127.0.0.1:1433;databaseName=iot_db;encrypt=false;trustServerCertificate=true",
				dialect.buildJdbcUrl(cfg));

		TableDefinition table = TableDefinition.builder()
			.name("iot_device")
			.columns(List.of(
					ColumnDefinition.builder()
						.name("id")
						.type(ColumnType.BIGINT)
						.primaryKey(true)
						.nullable(false)
						.build(),
					ColumnDefinition.builder().name("name").type(ColumnType.VARCHAR).length(100).build(),
					ColumnDefinition.builder().name("ts").type(ColumnType.TIMESTAMP).build()))
			.build();

		List<String> createSqls = dialect.buildCreateTableSql(table);
		Assertions.assertEquals(1, createSqls.size());
		Assertions.assertEquals(
				"IF OBJECT_ID(N'[iot_device]', N'U') IS NULL CREATE TABLE [iot_device] ([id] BIGINT NOT NULL, [name] NVARCHAR(100), [ts] DATETIME2(3), PRIMARY KEY ([id]))",
				createSqls.get(0));

		List<String> addSqls = dialect.buildAddColumnsSql(AddColumnRequest.builder()
			.tableName("iot_device")
			.columns(List.of(ColumnDefinition.builder().name("online").type(ColumnType.BOOLEAN).build()))
			.build());
		Assertions.assertEquals(1, addSqls.size());
		Assertions.assertEquals(
				"IF COL_LENGTH(N'[iot_device]', N'online') IS NULL ALTER TABLE [iot_device] ADD [online] BIT",
				addSqls.get(0));
	}

	@Test
	void testSqlServerBulkDataAdapter() {
		Instant now = Instant.parse("2026-12-07T02:00:00Z");
		Map<String, Object> row = new LinkedHashMap<>();
		row.put("id", 100L);
		row.put("temp", new BigDecimal("23.45"));
		row.put("ts", now);
		row.put("online", true);

		SqlServerBulkDataAdapter adapter = new SqlServerBulkDataAdapter(List.of("id", "temp", "ts", "online"),
				List.of(row), List.of(ColumnDefinition.builder().name("id").type(ColumnType.BIGINT).build(),
						ColumnDefinition.builder().name("temp").type(ColumnType.DECIMAL).length(10).scale(2).build()));

		Assertions.assertEquals(Set.of(1, 2, 3, 4), adapter.getColumnOrdinals());
		Assertions.assertEquals(Types.BIGINT, adapter.getColumnType(1));
		Assertions.assertEquals(Types.DECIMAL, adapter.getColumnType(2));
		Assertions.assertEquals(10, adapter.getPrecision(2));
		Assertions.assertEquals(2, adapter.getScale(2));
		Assertions.assertEquals(Types.TIMESTAMP, adapter.getColumnType(3));
		Assertions.assertEquals(Types.BIT, adapter.getColumnType(4));

		Assertions.assertTrue(adapter.next());
		Object[] data = adapter.getRowData();
		Assertions.assertEquals(100L, data[0]);
		Assertions.assertEquals(new BigDecimal("23.45"), data[1]);
		Assertions.assertEquals(Timestamp.from(now), data[2]);
		Assertions.assertEquals(true, data[3]);
		Assertions.assertFalse(adapter.next());
	}

}
