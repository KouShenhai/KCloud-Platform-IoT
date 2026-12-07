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

package org.laokou.common.storage.iotdb;

import org.apache.tsfile.enums.ColumnCategory;
import org.apache.tsfile.write.record.Tablet;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.laokou.common.storage.StorageClient;
import org.laokou.common.storage.model.AddColumnRequest;
import org.laokou.common.storage.model.BatchInsertRequest;
import org.laokou.common.storage.model.ColumnDefinition;
import org.laokou.common.storage.model.ColumnRole;
import org.laokou.common.storage.model.ColumnType;
import org.laokou.common.storage.model.StorageConfig;
import org.laokou.common.storage.model.StorageType;
import org.laokou.common.storage.model.TableDefinition;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * IoTDB 双模式（表模型 Table Model + 树模型 Tree Model）单元测试.
 *
 * @author laokou
 */
class IoTDBStorageTest {

	@Test
	void testModelResolutionAndDualClientCreation() {
		IoTDBStorageProvider provider = new IoTDBStorageProvider();

		// 默认 iotdb -> 表模型
		StorageConfig defaultCfg = StorageConfig.builder()
			.type(StorageType.IOTDB)
			.endpoint("127.0.0.1:6667,127.0.0.2")
			.dbName("iot_db")
			.build();
		Assertions.assertEquals(IoTDBModel.TABLE, IoTDBConfigResolver.resolveModel(defaultCfg));
		Assertions.assertEquals(List.of("127.0.0.1:6667", "127.0.0.2:6667"),
				IoTDBConfigResolver.resolveNodeUrls(defaultCfg));
		StorageClient tableClient = provider.createClient(defaultCfg);
		Assertions.assertInstanceOf(IoTDBTableStorageClient.class, tableClient);

		// type=iotdb-tree -> 树模型
		StorageConfig treeTypeCfg = defaultCfg.toBuilder().type(StorageType.IOTDB_TREE).build();
		Assertions.assertEquals(IoTDBModel.TREE, IoTDBConfigResolver.resolveModel(treeTypeCfg));
		Assertions.assertInstanceOf(IoTDBTreeStorageClient.class, provider.createClient(treeTypeCfg));

		// properties.model=tree -> 树模型
		StorageConfig propTreeCfg = defaultCfg.toBuilder().properties(Map.of("model", "tree")).build();
		Assertions.assertEquals(IoTDBModel.TREE, IoTDBConfigResolver.resolveModel(propTreeCfg));

		// endpoint?model=tree -> 树模型
		StorageConfig queryTreeCfg = defaultCfg.toBuilder().endpoint("127.0.0.1:6667?model=tree").build();
		Assertions.assertEquals(IoTDBModel.TREE, IoTDBConfigResolver.resolveModel(queryTreeCfg));
		Assertions.assertEquals(List.of("127.0.0.1:6667"), IoTDBConfigResolver.resolveNodeUrls(queryTreeCfg));
	}

	@Test
	void testTableModelSqlBuilder() {
		TableDefinition table = TableDefinition.builder()
			.name("device_telemetry")
			.comment("设备遥测表")
			.tags(List
				.of(ColumnDefinition.builder().name("device_id").type(ColumnType.VARCHAR).role(ColumnRole.TAG).build()))
			.columns(List.of(
					ColumnDefinition.builder()
						.name("model")
						.type(ColumnType.VARCHAR)
						.role(ColumnRole.ATTRIBUTE)
						.build(),
					ColumnDefinition.builder().name("temperature").type(ColumnType.FLOAT).comment("温度").build(),
					ColumnDefinition.builder().name("status").type(ColumnType.BOOLEAN).build()))
			.properties(Map.of("ttl", 31536000000L))
			.build();

		String createSql = IoTDBTableSqlBuilder.buildCreateTableSql(table);
		Assertions.assertEquals(
				"CREATE TABLE IF NOT EXISTS \"device_telemetry\" (\"time\" TIMESTAMP TIME, \"device_id\" STRING TAG, \"model\" STRING ATTRIBUTE, \"temperature\" FLOAT FIELD COMMENT '温度', \"status\" BOOLEAN FIELD) COMMENT '设备遥测表' WITH (TTL=31536000000)",
				createSql);

		List<String> alterSqls = IoTDBTableSqlBuilder.buildAddColumnsSql(AddColumnRequest.builder()
			.tableName("device_telemetry")
			.columns(List.of(
					ColumnDefinition.builder().name("region").type(ColumnType.VARCHAR).role(ColumnRole.TAG).build(),
					ColumnDefinition.builder().name("humidity").type(ColumnType.DOUBLE).comment("湿度").build()))
			.build());
		Assertions.assertEquals(2, alterSqls.size());
		Assertions.assertEquals("ALTER TABLE \"device_telemetry\" ADD COLUMN IF NOT EXISTS \"region\" STRING TAG",
				alterSqls.get(0));
		Assertions.assertEquals(
				"ALTER TABLE \"device_telemetry\" ADD COLUMN IF NOT EXISTS \"humidity\" DOUBLE FIELD COMMENT '湿度'",
				alterSqls.get(1));
	}

	@Test
	void testBuildTableAndTreeTablets() {
		Map<String, Object> row1 = new LinkedHashMap<>();
		row1.put("ts", 1700000000000L);
		row1.put("device_id", "dev_01");
		row1.put("temperature", 25.5F);
		row1.put("online", true);

		Map<String, Object> row2 = new LinkedHashMap<>();
		row2.put("ts", 1700000001000L);
		row2.put("device_id", "dev_02");
		row2.put("temperature", 26.8F);
		row2.put("online", null);

		// 1. 表模型 Tablet 构建验证
		BatchInsertRequest tableReq = BatchInsertRequest.builder()
			.tableName("device_telemetry")
			.timeColumn("ts")
			.tagValues(Map.of("region", "cn-east"))
			.columnDefinitions(List.of(
					ColumnDefinition.builder().name("device_id").type(ColumnType.VARCHAR).role(ColumnRole.TAG).build(),
					ColumnDefinition.builder().name("temperature").type(ColumnType.FLOAT).build(),
					ColumnDefinition.builder().name("online").type(ColumnType.BOOLEAN).build()))
			.rows(List.of(row1, row2))
			.build();

		List<Tablet> tableTablets = IoTDBTabletBuilder.buildTableTablets(tableReq);
		Assertions.assertEquals(1, tableTablets.size());
		Tablet tableTablet = tableTablets.get(0);
		Assertions.assertEquals("device_telemetry", tableTablet.getTableName());
		Assertions.assertEquals(2, tableTablet.getRowSize());
		Assertions.assertEquals(1700000000000L, tableTablet.getTimestamp(0));
		Assertions.assertEquals(1700000001000L, tableTablet.getTimestamp(1));
		Assertions.assertEquals(
				List.of(ColumnCategory.TAG, ColumnCategory.TAG, ColumnCategory.FIELD, ColumnCategory.FIELD),
				tableTablet.getColumnTypes());

		// 2. 树模型多设备合批 Tablet 构建验证（多设备合批进单次 RPC 且检测有序性）
		BatchInsertRequest treeReq = BatchInsertRequest.builder()
			.tableName("meter")
			.timeColumn("ts")
			.deviceIdColumn("device_id")
			.rows(List.of(row1, row2))
			.build();
		List<IoTDBTabletBuilder.TreeTabletBatch> treeBatches = IoTDBTabletBuilder.buildTreeTabletBatches("iot",
				treeReq);
		Assertions.assertEquals(1, treeBatches.size());
		IoTDBTabletBuilder.TreeTabletBatch packedBatch = treeBatches.get(0);
		Assertions.assertEquals(2, packedBatch.totalRows());
		Assertions.assertTrue(packedBatch.sorted());
		Assertions.assertTrue(packedBatch.tablets().containsKey("root.iot.meter.dev_01"));
		Assertions.assertEquals(1, packedBatch.tablets().get("root.iot.meter.dev_01").getRowSize());
		Assertions.assertTrue(packedBatch.tablets().containsKey("root.iot.meter.dev_02"));
		Assertions.assertEquals(1, packedBatch.tablets().get("root.iot.meter.dev_02").getRowSize());

		// 3. 树模型乱序时间戳检测验证
		Map<String, Object> outOfOrderRow = new LinkedHashMap<>();
		outOfOrderRow.put("ts", 1699999999000L);
		outOfOrderRow.put("device_id", "dev_01");
		outOfOrderRow.put("temperature", 24.0F);
		outOfOrderRow.put("online", true);
		List<IoTDBTabletBuilder.TreeTabletBatch> unsortedBatches = IoTDBTabletBuilder.buildTreeTabletBatches("iot",
				BatchInsertRequest.builder()
					.tableName("meter")
					.timeColumn("ts")
					.deviceIdColumn("device_id")
					.rows(List.of(row1, outOfOrderRow))
					.build());
		Assertions.assertEquals(1, unsortedBatches.size());
		Assertions.assertFalse(unsortedBatches.get(0).sorted());
	}

}
