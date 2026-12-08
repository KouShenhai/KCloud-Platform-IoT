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

package org.laokou.iot.storage;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.laokou.common.mqtt.client.message.UpReportPropertiesDeviceMessage;
import org.laokou.common.storage.StorageClient;
import org.laokou.common.storage.StorageManager;
import org.laokou.common.storage.model.AddColumnRequest;
import org.laokou.common.storage.model.BatchInsertRequest;
import org.laokou.common.storage.model.ColumnDefinition;
import org.laokou.common.storage.model.ColumnRole;
import org.laokou.common.storage.model.ColumnType;
import org.laokou.common.storage.model.StorageConfig;
import org.laokou.common.storage.model.StorageType;
import org.laokou.common.storage.model.TableDefinition;
import org.laokou.common.storage.model.TableType;
import org.laokou.iot.thing.model.gatewayimpl.database.dataobject.ThingModelDO;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 按产品/物模型动态拆列建表、增量扩列与 MQTT 批量遥测入库测试.
 *
 * @author laokou
 */
class ProductStorageServiceTest {

	@Test
	void testThingModelTypeMappingAndSchemaBuilding() {
		ThingModelDO ratioModel = new ThingModelDO();
		ratioModel.setCode("spindleRatio");
		ratioModel.setName("主轴倍率");
		ratioModel.setDataType("int");
		ratioModel.setSpec("{\"min\":\"0\",\"max\":\"100\",\"step\":\"0.01\",\"unit\":\"percent\"}");

		ThingModelDO piecesModel = new ThingModelDO();
		piecesModel.setCode("workPieces");
		piecesModel.setName("工件计数");
		piecesModel.setDataType("int");
		piecesModel.setSpec("{\"min\":\"0\",\"max\":\"100000\",\"step\":\"\"}");

		ThingModelDO programNameModel = new ThingModelDO();
		programNameModel.setCode("programName");
		programNameModel.setName("程序名称");
		programNameModel.setDataType("text");
		programNameModel.setSpec("{\"length\":\"30\"}");

		ThingModelDO alarmModel = new ThingModelDO();
		alarmModel.setCode("alarmState");
		alarmModel.setName("报警状态");
		alarmModel.setDataType("boolean");

		List<ColumnDefinition> cols = ProductStorageSchemaBuilder
			.toThingModelColumns(List.of(ratioModel, piecesModel, programNameModel, alarmModel));
		Assertions.assertEquals(4, cols.size());
		Assertions.assertEquals(ColumnType.DECIMAL, cols.get(0).getType());
		Assertions.assertEquals(2, cols.get(0).getScale());
		Assertions.assertEquals(ColumnType.INT, cols.get(1).getType());
		Assertions.assertEquals(ColumnType.VARCHAR, cols.get(2).getType());
		Assertions.assertEquals(30, cols.get(2).getLength());
		Assertions.assertEquals(ColumnType.BOOLEAN, cols.get(3).getType());

		ProductSchemaMeta schema = new ProductSchemaMeta(1L, "三菱数控机床", 1L, "iot_product_1", cols,
				Set.of("spindleRatio", "workPieces", "programName", "alarmState"));

		// TDengine -> SUPER_TABLE
		StorageConfig tdCfg = StorageConfig.builder()
			.id("1")
			.type(StorageType.TDENGINE)
			.endpoint("127.0.0.1:6041")
			.build();
		TableDefinition tdTable = ProductStorageSchemaBuilder.buildTableDefinition(schema, tdCfg);
		Assertions.assertEquals(TableType.SUPER_TABLE, tdTable.getTableType());
		Assertions.assertEquals("iot_product_1", tdTable.getName());
		Assertions.assertEquals(4, tdTable.getTags().size());
		Assertions.assertEquals(5, tdTable.getColumns().size());

		// TimescaleDB -> HYPERTABLE
		StorageConfig tsCfg = StorageConfig.builder()
			.id("2")
			.type(StorageType.TIMESCALEDB)
			.endpoint("127.0.0.1:5432")
			.build();
		TableDefinition tsTable = ProductStorageSchemaBuilder.buildTableDefinition(schema, tsCfg);
		Assertions.assertEquals(TableType.HYPERTABLE, tsTable.getTableType());
		Assertions.assertEquals("ts", tsTable.getTimeColumn());
	}

	@Test
	void testBatchSaveAndIncrementalAddColumnDiff() {
		StorageManager storageManager = Mockito.mock(StorageManager.class);
		StorageClient mockClient = Mockito.mock(StorageClient.class);
		ProductStorageMetadataCache metadataCache = Mockito.mock(ProductStorageMetadataCache.class);

		StorageConfig tsSource = StorageConfig.builder()
			.id("10")
			.type(StorageType.TIMESCALEDB)
			.endpoint("127.0.0.1:5432")
			.dbName("iot")
			.build();
		Mockito.when(storageManager.supportsType(StorageType.TIMESCALEDB)).thenReturn(true);
		Mockito.when(storageManager.getOrRegister(tsSource)).thenReturn(mockClient);
		Mockito.when(storageManager.batchInsert(Mockito.eq("10"), Mockito.any())).thenReturn(1);

		DeviceMeta dev1 = new DeviceMeta(101L, "CNC-001", "机床1号", 1L, 1L, 1L, 1L);
		Mockito.when(metadataCache.batchGetDevicesBySn(Mockito.anyCollection())).thenReturn(Map.of("CNC-001", dev1));
		Mockito.when(metadataCache.getTenantSources(1L)).thenReturn(List.of(tsSource));

		ColumnDefinition ratioCol = ColumnDefinition.builder()
			.name("spindleRatio")
			.type(ColumnType.DECIMAL)
			.length(18)
			.scale(2)
			.build();
		ProductSchemaMeta v1Schema = new ProductSchemaMeta(1L, "三菱数控机床", 1L, "iot_product_1", List.of(ratioCol),
				Set.of("spindleRatio"));
		Mockito.when(metadataCache.getProductSchema(1L)).thenReturn(Optional.of(v1Schema));

		UpReportPropertiesDeviceMessage msg = new UpReportPropertiesDeviceMessage();
		msg.setDeviceSn("CNC-001");
		msg.setGatewaySn("KEG10000");
		msg.setTimestamp(1700000000000L);
		Map<String, Object> props = new LinkedHashMap<>();
		props.put("spindleRatio", "85.50");
		props.put("unknownExtraKey", "ignored");
		msg.setProperties(props);

		ProductStorageService service = new ProductStorageService(storageManager, metadataCache);

		// 第 1 批：首次同步执行 createTable + addColumns，然后批量写入
		service.saveDevicePropertiesBatch(List.of(msg));
		Mockito.verify(mockClient, Mockito.times(1)).createTable(Mockito.any(TableDefinition.class));
		Mockito.verify(mockClient, Mockito.times(1)).addColumns(Mockito.any(AddColumnRequest.class));

		ArgumentCaptor<BatchInsertRequest> insertCaptor = ArgumentCaptor.forClass(BatchInsertRequest.class);
		Mockito.verify(storageManager, Mockito.times(1)).batchInsert(Mockito.eq("10"), insertCaptor.capture());
		BatchInsertRequest capturedReq = insertCaptor.getValue();
		Assertions.assertEquals("iot_product_1", capturedReq.getTableName());
		Assertions.assertEquals(1, capturedReq.getRows().size());
		Assertions.assertEquals(new BigDecimal("85.50"), capturedReq.getRows().get(0).get("spindleRatio"));
		Assertions.assertFalse(capturedReq.getRows().get(0).containsKey("unknownExtraKey"));

		// 第 2 批（相同表结构）：热路径零 DDL
		service.saveDevicePropertiesBatch(List.of(msg));
		Mockito.verify(mockClient, Mockito.times(1)).createTable(Mockito.any(TableDefinition.class));
		Mockito.verify(mockClient, Mockito.times(1)).addColumns(Mockito.any(AddColumnRequest.class));
		Mockito.verify(storageManager, Mockito.times(2)).batchInsert(Mockito.eq("10"), Mockito.any());

		// 物模型新增字段后：仅对差量新增字段执行一次 addColumns，不重复建表
		ColumnDefinition speedCol = ColumnDefinition.builder().name("spindleSpeed").type(ColumnType.INT).build();
		ProductSchemaMeta v2Schema = new ProductSchemaMeta(1L, "三菱数控机床", 1L, "iot_product_1",
				List.of(ratioCol, speedCol), Set.of("spindleRatio", "spindleSpeed"));
		Mockito.when(metadataCache.getProductSchema(1L)).thenReturn(Optional.of(v2Schema));

		service.syncProductSchema(1L);
		Mockito.verify(mockClient, Mockito.times(1)).createTable(Mockito.any(TableDefinition.class));
		ArgumentCaptor<AddColumnRequest> addCaptor = ArgumentCaptor.forClass(AddColumnRequest.class);
		Mockito.verify(mockClient, Mockito.times(2)).addColumns(addCaptor.capture());
		AddColumnRequest diffReq = addCaptor.getAllValues().get(1);
		Assertions.assertEquals(1, diffReq.getColumns().size());
		Assertions.assertEquals("spindleSpeed", diffReq.getColumns().get(0).getName());
	}

	@Test
	void testBuildTDengineMultiSubTableInsertRequest() {
		ColumnDefinition tempCol = ColumnDefinition.builder().name("spindleTemperature").type(ColumnType.INT).build();
		ProductSchemaMeta schema = new ProductSchemaMeta(1L, "三菱数控机床", 1L, "iot_product_1", List.of(tempCol),
				Set.of("spindleTemperature"));
		StorageConfig tdSource = StorageConfig.builder()
			.id("1")
			.type(StorageType.TDENGINE)
			.endpoint("127.0.0.1:6041")
			.dbName("kcloud_platform_iot")
			.build();
		DeviceMeta dev = new DeviceMeta(200L, "CNC-200", "机床200", 1L, 1L, 1L, 1L);
		UpReportPropertiesDeviceMessage msg = new UpReportPropertiesDeviceMessage();
		msg.setDeviceSn("CNC-200");
		msg.setGatewaySn("KEG10000");
		msg.setTimestamp(1700000000000L);
		msg.setProperties(Map.of("spindleTemperature", 68));

		BatchInsertRequest req = ProductStorageSchemaBuilder.buildBatchInsertRequest(schema, tdSource, List.of(msg),
				Map.of("CNC-200", dev));
		Assertions.assertEquals("iot_product_1", req.getSuperTableName());
		Assertions.assertEquals("d_1", req.getTableName());
		Assertions.assertEquals(ProductStorageSchemaBuilder.SUB_TABLE_KEY, req.getDeviceIdColumn());
		Assertions.assertEquals(List.of("ts", "spindleTemperature"), req.getColumns());
		Assertions.assertEquals("200", req.getRows().get(0).get(ProductStorageSchemaBuilder.SUB_TABLE_KEY));
		Assertions.assertEquals(68, req.getRows().get(0).get("spindleTemperature"));
	}

	@Test
	void testBuildElasticsearchAndInfluxDBSchemaAndBatchInsertRequests() {
		ColumnDefinition tempCol = ColumnDefinition.builder().name("temperature").type(ColumnType.FLOAT).build();
		// ColumnDefinition metaCol =
		// ColumnDefinition.builder().name("extraMeta").type(ColumnType.JSON).build();
		// ProductSchemaMeta schema = new ProductSchemaMeta(2L, "温湿度传感器", 1L, "p_2",
		// List.of(tempCol, metaCol),
		// Set.of("temperature", "extraMeta"));

		DeviceMeta dev = new DeviceMeta(300L, "TH-300", "传感器300", 2L, 1L, 1L, 1L);
		UpReportPropertiesDeviceMessage msg = new UpReportPropertiesDeviceMessage();
		msg.setDeviceSn("TH-300");
		msg.setGatewaySn("KEG20000");
		msg.setTimestamp(1700000000000L);
		msg.setProperties(Map.of("temperature", 23.5F, "extraMeta", Map.of("unit", "C")));

		// 1. Elasticsearch
		StorageConfig esSource = StorageConfig.builder()
			.id("es-1")
			.type(StorageType.ELASTICSEARCH)
			.endpoint("http://127.0.0.1:9200")
			.dbName("iot")
			.build();
		TableDefinition esTable = ProductStorageSchemaBuilder.buildTableDefinition(null, esSource);
		Assertions.assertEquals(TableType.NORMAL, esTable.getTableType());
		Assertions.assertEquals("p_2", esTable.getName());
		BatchInsertRequest esReq = ProductStorageSchemaBuilder.buildBatchInsertRequest(null, esSource, List.of(msg),
				Map.of("TH-300", dev));
		Assertions.assertEquals("p_2", esReq.getTableName());
		Assertions.assertEquals("ts", esReq.getTimeColumn());
		Assertions.assertEquals(1, esReq.getRows().size());
		Assertions.assertEquals("{\"unit\":\"C\"}", esReq.getRows().get(0).get("extraMeta"));

		// 2. InfluxDB
		StorageConfig influxSource = StorageConfig.builder()
			.id("influx-1")
			.type(StorageType.INFLUXDB)
			.endpoint("http://127.0.0.1:8086")
			.dbName("laokou/iot")
			.build();
		TableDefinition influxTable = ProductStorageSchemaBuilder.buildTableDefinition(null, influxSource);
		Assertions.assertEquals(TableType.NORMAL, influxTable.getTableType());
		Assertions.assertEquals(4, influxTable.getTags().size());
		BatchInsertRequest influxReq = ProductStorageSchemaBuilder.buildBatchInsertRequest(null, influxSource,
				List.of(msg), Map.of("TH-300", dev));
		Assertions.assertEquals("p_2", influxReq.getTableName());
		Assertions.assertEquals("ts", influxReq.getTimeColumn());
		Assertions.assertEquals(ColumnRole.TIME, influxReq.getColumnDefinitions().get(0).getEffectiveRole());
		Assertions.assertEquals(ColumnRole.TAG, influxReq.getColumnDefinitions().get(1).getEffectiveRole());
		Assertions.assertEquals(23.5F, influxReq.getRows().getFirst().get("temperature"));

		// 3. MongoDB / ClickHouse / Doris / HBase
		for (String type : List.of(StorageType.MONGODB, StorageType.CLICKHOUSE, StorageType.DORIS, StorageType.HBASE)) {
			StorageConfig cfg = StorageConfig.builder()
				.id(type + "-1")
				.type(type)
				.endpoint("127.0.0.1:9000")
				.dbName("iot")
				.build();
			TableDefinition tableDef = ProductStorageSchemaBuilder.buildTableDefinition(null, cfg);
			Assertions.assertEquals(TableType.NORMAL, tableDef.getTableType());
			Assertions.assertEquals("ts", tableDef.getTimeColumn());
			Assertions.assertEquals(4, tableDef.getTags().size());
			BatchInsertRequest insertReq = ProductStorageSchemaBuilder.buildBatchInsertRequest(null, cfg, List.of(msg),
					Map.of("TH-300", dev));
			Assertions.assertEquals("p_2", insertReq.getTableName());
			Assertions.assertEquals(1, insertReq.getRows().size());
			Assertions.assertEquals(23.5F, insertReq.getRows().get(0).get("temperature"));
		}
	}

}
