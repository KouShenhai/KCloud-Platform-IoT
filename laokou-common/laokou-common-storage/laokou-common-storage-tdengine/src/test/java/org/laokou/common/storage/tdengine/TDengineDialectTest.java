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

import com.taosdata.jdbc.TaosPrepareStatement;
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
import org.mockito.Mockito;

import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * TDengine 方言测试（超级表、子表、普通表、加列/加TAG、批量多行写入 SQL）.
 *
 * @author laokou
 */
class TDengineDialectTest {

	private final TDengineDialect dialect = new TDengineDialect();

	@Test
	void testCreateSuperTableAndSubTableAndAlterStable() {
		StorageConfig cfg = StorageConfig.builder()
			.type(StorageType.TDENGINE)
			.endpoint("127.0.0.1:6041")
			.dbName("iot")
			.build();
		Assertions.assertEquals(
				"jdbc:TAOS-WS://127.0.0.1:6041/iot?varcharAsString=true&batchErrorIgnore=true&enableCompression=true&timezone=Asia/Shanghai",
				dialect.buildJdbcUrl(cfg));
		Assertions.assertEquals("SELECT server_status()", dialect.getValidationQuery());

		// 1. 创建超级表（自动补齐首列 ts TIMESTAMP）
		TableDefinition stable = TableDefinition.builder()
			.name("st_meter")
			.tableType(TableType.SUPER_TABLE)
			.comment("智能电表超级表")
			.columns(List.of(ColumnDefinition.builder().name("voltage").type(ColumnType.FLOAT).build(),
					ColumnDefinition.builder().name("current").type(ColumnType.DOUBLE).build()))
			.tags(List.of(
					ColumnDefinition.builder()
						.name("device_sn")
						.type(ColumnType.VARCHAR)
						.length(64)
						.role(ColumnRole.TAG)
						.build(),
					ColumnDefinition.builder().name("group_id").type(ColumnType.INT).role(ColumnRole.TAG).build()))
			.build();
		List<String> createStableSql = dialect.buildCreateTableSql(stable);
		Assertions.assertEquals(1, createStableSql.size());
		Assertions.assertEquals(
				"CREATE STABLE IF NOT EXISTS `st_meter` (`ts` TIMESTAMP, `voltage` FLOAT, `current` DOUBLE) TAGS (`device_sn` NCHAR(64), `group_id` INT) COMMENT '智能电表超级表'",
				createStableSql.get(0));

		// 2. 创建子表
		Map<String, Object> tagValues = new LinkedHashMap<>();
		tagValues.put("device_sn", "DEV-001");
		tagValues.put("group_id", 10);
		TableDefinition subTable = TableDefinition.builder()
			.name("d_001")
			.tableType(TableType.SUB_TABLE)
			.superTableName("st_meter")
			.tagValues(tagValues)
			.build();
		Assertions.assertEquals(
				"CREATE TABLE IF NOT EXISTS `d_001` USING `st_meter` (`device_sn`, `group_id`) TAGS ('DEV-001', 10)",
				dialect.buildCreateTableSql(subTable).get(0));

		// 3. 超级表新增普通列和 TAG 列
		List<String> alterSqls = dialect.buildAddColumnsSql(AddColumnRequest.builder()
			.tableName("st_meter")
			.tableType(TableType.SUPER_TABLE)
			.columns(List.of(ColumnDefinition.builder().name("power").type(ColumnType.DOUBLE).build(),
					ColumnDefinition.builder()
						.name("region")
						.type(ColumnType.VARCHAR)
						.length(32)
						.role(ColumnRole.TAG)
						.build()))
			.build());
		Assertions.assertEquals(2, alterSqls.size());
		Assertions.assertEquals("ALTER STABLE `st_meter` ADD COLUMN `power` DOUBLE", alterSqls.get(0));
		Assertions.assertEquals("ALTER STABLE `st_meter` ADD TAG `region` NCHAR(32)", alterSqls.get(1));

		// 4. 自动建子表的多行批量插入 SQL
		Map<String, Object> row1 = new LinkedHashMap<>();
		row1.put("ts", 1700000000000L);
		row1.put("voltage", 220.5F);
		row1.put("current", 1.25D);
		Map<String, Object> row2 = new LinkedHashMap<>();
		row2.put("ts", 1700000001000L);
		row2.put("voltage", 221.0F);
		row2.put("current", 1.30D);

		String insertSql = dialect.buildMultiRowInsertSql("d_001", "st_meter", tagValues,
				List.of("ts", "voltage", "current"), List.of(row1, row2));
		Assertions.assertEquals(
				"INSERT INTO `d_001` USING `st_meter` (`device_sn`, `group_id`) TAGS ('DEV-001', 10) (`ts`, `voltage`, `current`) VALUES (1700000000000, 220.5, 1.25), (1700000001000, 221.0, 1.3)",
				insertSql);
	}

	@Test
	void testNativeStmt2SqlAndColumnarBinder() throws SQLException {
		String stmt2Sql = dialect.buildStmt2InsertSql("d_001", "st_meter", List.of("device_sn", "group_id"),
				List.of("ts", "voltage", "remark"));
		Assertions.assertEquals(
				"INSERT INTO ? USING `st_meter` (`device_sn`, `group_id`) TAGS (?, ?) (`ts`, `voltage`, `remark`) VALUES (?, ?, ?)",
				stmt2Sql);

		TaosPrepareStatement mockStmt = Mockito.mock(TaosPrepareStatement.class);
		Map<String, Object> tags = new LinkedHashMap<>();
		tags.put("device_sn", "DEV-001");
		tags.put("group_id", 10);

		Map<String, Object> r1 = new LinkedHashMap<>();
		r1.put("ts", 1700000000000L);
		r1.put("voltage", 220.5F);
		r1.put("remark", "ok");
		Map<String, Object> r2 = new LinkedHashMap<>();
		r2.put("ts", 1700000001000L);
		r2.put("voltage", 221.0F);
		r2.put("remark", "normal");

		TDengineColumnarBinder.bindTableChunk(mockStmt, "d_001", true, List.of("device_sn", "group_id"), tags,
				List.of("ts", "voltage", "remark"), List.of(), "ts", List.of(r1, r2));

		Mockito.verify(mockStmt).setTableName("d_001");
		Mockito.verify(mockStmt).setTagNString(0, "DEV-001");
		Mockito.verify(mockStmt).setTagInt(1, 10);
		Mockito.verify(mockStmt).setTimestamp(0, List.of(1700000000000L, 1700000001000L));
		Mockito.verify(mockStmt).setFloat(1, List.of(220.5F, 221.0F));
		Mockito.verify(mockStmt).setNString(2, List.of("ok", "normal"), 6);
		Mockito.verify(mockStmt).columnDataAddBatch();
	}

}
