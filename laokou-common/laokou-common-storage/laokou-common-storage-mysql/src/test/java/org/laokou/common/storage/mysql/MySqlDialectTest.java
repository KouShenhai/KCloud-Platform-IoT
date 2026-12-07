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

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.laokou.common.storage.model.AddColumnRequest;
import org.laokou.common.storage.model.ColumnDefinition;
import org.laokou.common.storage.model.ColumnType;
import org.laokou.common.storage.model.StorageConfig;
import org.laokou.common.storage.model.StorageType;
import org.laokou.common.storage.model.TableDefinition;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * MySQL 方言 SQL 构建测试.
 *
 * @author laokou
 */
class MySqlDialectTest {

	private final MySqlDialect dialect = new MySqlDialect();

	@Test
	void testBuildUrlAndDdl() {
		StorageConfig cfg = StorageConfig.builder()
			.type(StorageType.MYSQL)
			.endpoint("127.0.0.1:3306")
			.dbName("iot_db")
			.build();
		Assertions.assertTrue(dialect.buildJdbcUrl(cfg).startsWith("jdbc:mysql://127.0.0.1:3306/iot_db?"));
		Assertions.assertTrue(dialect.buildJdbcUrl(cfg).contains("rewriteBatchedStatements=true"));
		Assertions.assertTrue(dialect.buildJdbcUrl(cfg).contains("allowLoadLocalInfile=true"));

		TableDefinition table = TableDefinition.builder()
			.name("iot_device_data")
			.comment("设备数据表")
			.columns(List.of(
					ColumnDefinition.builder()
						.name("id")
						.type(ColumnType.BIGINT)
						.primaryKey(true)
						.nullable(false)
						.comment("主键")
						.build(),
					ColumnDefinition.builder()
						.name("temp")
						.type(ColumnType.DECIMAL)
						.length(10)
						.scale(2)
						.comment("温度")
						.build(),
					ColumnDefinition.builder().name("ts").type(ColumnType.TIMESTAMP).nullable(false).build()))
			.build();

		List<String> createSqls = dialect.buildCreateTableSql(table);
		Assertions.assertEquals(1, createSqls.size());
		Assertions.assertEquals(
				"CREATE TABLE IF NOT EXISTS `iot_device_data` (`id` BIGINT NOT NULL COMMENT '主键', `temp` DECIMAL(10, 2) COMMENT '温度', `ts` DATETIME(3) NOT NULL, PRIMARY KEY (`id`)) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='设备数据表'",
				createSqls.get(0));

		List<String> addSqls = dialect.buildAddColumnsSql(AddColumnRequest.builder()
			.tableName("iot_device_data")
			.columns(List.of(ColumnDefinition.builder().name("humidity").type(ColumnType.FLOAT).comment("湿度").build()))
			.build());
		Assertions.assertEquals(1, addSqls.size());
		Assertions.assertEquals("ALTER TABLE `iot_device_data` ADD COLUMN `humidity` FLOAT COMMENT '湿度'",
				addSqls.get(0));
	}

	@Test
	void testLocalInfileFormatter() throws IOException {
		List<String> cols = List.of("id", "name", "online", "ts");
		Assertions.assertEquals(
				"LOAD DATA LOCAL INFILE 'laokou_storage_stream.tsv' INTO TABLE `iot_device_data` CHARACTER SET utf8mb4 FIELDS TERMINATED BY '\\t' ESCAPED BY '\\\\' LINES TERMINATED BY '\\n' (`id`, `name`, `online`, `ts`)",
				MySqlLocalInfileFormatter.buildLoadDataSql("iot_device_data", cols));

		Map<String, Object> row = new LinkedHashMap<>();
		row.put("id", 1L);
		row.put("name", "a\tb\nc");
		row.put("online", true);
		row.put("ts", LocalDateTime.of(2026, 12, 7, 10, 30, 0, 123_000_000));

		try (InputStream stream = MySqlLocalInfileFormatter.createLocalInfileStream(cols, List.of(row))) {
			String payload = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
			Assertions.assertEquals("1\ta\\tb\\nc\t1\t2026-12-07 10:30:00.123\n", payload);
		}
	}

}
