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

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.laokou.common.storage.model.AddColumnRequest;
import org.laokou.common.storage.model.ColumnDefinition;
import org.laokou.common.storage.model.ColumnRole;
import org.laokou.common.storage.model.ColumnType;
import org.laokou.common.storage.model.StorageConfig;
import org.laokou.common.storage.model.StorageType;
import org.laokou.common.storage.model.TableDefinition;
import org.laokou.common.storage.model.TableType;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * TimescaleDB 方言测试（关系表 + Hypertable 超表）.
 *
 * @author laokou
 */
class TimescaleDbDialectTest {

	private final TimescaleDbDialect dialect = new TimescaleDbDialect();

	@Test
	void testHypertableAndAddColumnSql() {
		StorageConfig cfg = StorageConfig.builder()
			.type(StorageType.TIMESCALEDB)
			.endpoint("127.0.0.1:5432")
			.dbName("iot")
			.properties(Map.of("schema", "public"))
			.build();
		Assertions.assertEquals("jdbc:postgresql://127.0.0.1:5432/iot?reWriteBatchedInserts=true&currentSchema=public",
				dialect.buildJdbcUrl(cfg));

		TableDefinition table = TableDefinition.builder()
			.name("sensor_metrics")
			.tableType(TableType.HYPERTABLE)
			.comment("传感器时序表")
			.columns(List.of(
					ColumnDefinition.builder()
						.name("ts")
						.type(ColumnType.TIMESTAMP)
						.role(ColumnRole.TIME)
						.nullable(false)
						.build(),
					ColumnDefinition.builder().name("device_id").type(ColumnType.VARCHAR).length(64).build(),
					ColumnDefinition.builder().name("temperature").type(ColumnType.DOUBLE).comment("温度").build()))
			.properties(Map.of("chunkTimeInterval", "7 days"))
			.build();

		List<String> sqls = dialect.buildCreateTableSql(table);
		Assertions.assertEquals(4, sqls.size());
		Assertions.assertEquals(
				"CREATE TABLE IF NOT EXISTS \"sensor_metrics\" (\"ts\" TIMESTAMPTZ NOT NULL, \"device_id\" VARCHAR(64), \"temperature\" DOUBLE PRECISION)",
				sqls.get(0));
		Assertions.assertEquals("COMMENT ON TABLE \"sensor_metrics\" IS '传感器时序表'", sqls.get(1));
		Assertions.assertEquals("COMMENT ON COLUMN \"sensor_metrics\".\"temperature\" IS '温度'", sqls.get(2));
		Assertions.assertEquals(
				"SELECT create_hypertable('sensor_metrics', 'ts', if_not_exists => TRUE, chunk_time_interval => INTERVAL '7 days')",
				sqls.get(3));

		List<String> addSqls = dialect.buildAddColumnsSql(AddColumnRequest.builder()
			.tableName("sensor_metrics")
			.columns(List.of(ColumnDefinition.builder().name("payload").type(ColumnType.JSON).build()))
			.build());
		Assertions.assertEquals(1, addSqls.size());
		Assertions.assertEquals("ALTER TABLE \"sensor_metrics\" ADD COLUMN IF NOT EXISTS \"payload\" JSONB",
				addSqls.get(0));
	}

	@Test
	void testNativeCopyFormatterAndStreamingInputStream() throws IOException {
		List<String> cols = List.of("ts", "device_id", "temp", "online", "raw", "note");
		Assertions.assertEquals(
				"COPY \"sensor_metrics\" (\"ts\", \"device_id\", \"temp\", \"online\", \"raw\", \"note\") FROM STDIN WITH (FORMAT TEXT, NULL '\\N')",
				TimescaleDbCopyFormatter.buildCopySql("sensor_metrics", cols));

		Map<String, Object> row1 = new LinkedHashMap<>();
		row1.put("ts", Instant.parse("2026-12-07T02:00:00Z"));
		row1.put("device_id", "dev\\01\tA");
		row1.put("temp", 26.5D);
		row1.put("online", true);
		row1.put("raw", new byte[] { 0x0A, (byte) 0xFF });
		row1.put("note", "line1\nline2");

		Map<String, Object> row2 = new LinkedHashMap<>();
		row2.put("ts", Instant.parse("2026-12-07T02:00:01Z"));
		row2.put("device_id", "dev_02");
		row2.put("temp", null);
		row2.put("online", false);
		row2.put("raw", null);
		row2.put("note", null);

		try (InputStream stream = TimescaleDbCopyFormatter.createCopyInputStream(cols, List.of(row1, row2))) {
			String payload = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
			String expected = "2026-12-07T02:00:00Z\tdev\\\\01\\tA\t26.5\tt\t\\\\x0aff\tline1\\nline2\n"
					+ "2026-12-07T02:00:01Z\tdev_02\t\\N\tf\t\\N\t\\N\n";
			Assertions.assertEquals(expected, payload);
		}
	}

}
