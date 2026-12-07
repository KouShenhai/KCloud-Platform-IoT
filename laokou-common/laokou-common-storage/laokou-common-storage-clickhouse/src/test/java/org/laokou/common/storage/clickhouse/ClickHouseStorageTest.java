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

package org.laokou.common.storage.clickhouse;

import com.clickhouse.client.api.Client;
import com.clickhouse.client.api.command.CommandResponse;
import com.clickhouse.client.api.insert.InsertResponse;
import com.clickhouse.client.api.insert.InsertSettings;
import com.clickhouse.data.ClickHouseFormat;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.laokou.common.i18n.common.exception.BizException;
import org.laokou.common.storage.StorageManager;
import org.laokou.common.storage.clickhouse.config.ClickHouseStorageAutoConfiguration;
import org.laokou.common.storage.config.StorageCoreAutoConfiguration;
import org.laokou.common.storage.model.AddColumnRequest;
import org.laokou.common.storage.model.BatchInsertRequest;
import org.laokou.common.storage.model.ColumnDefinition;
import org.laokou.common.storage.model.ColumnRole;
import org.laokou.common.storage.model.ColumnType;
import org.laokou.common.storage.model.StorageConfig;
import org.laokou.common.storage.model.StorageType;
import org.laokou.common.storage.model.TableDefinition;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * ClickHouse 存储模块单元测试：覆盖端点解析、MergeTree DDL 生成、JSONEachRow 格式化与 Client v2 写入流程.
 *
 * @author laokou
 */
class ClickHouseStorageTest {

	@Test
	void testConfigResolverAndDialectDdl() {
		StorageConfig cfg = StorageConfig.builder()
			.id("ch-1")
			.type(StorageType.CLICKHOUSE)
			.endpoint("127.0.0.1:8123,https://ch2,ch3?cluster=ck_cluster&asyncInsert=true")
			.dbName("iot_db")
			.username("root")
			.password("laokou123")
			.build();

		List<String> endpoints = ClickHouseConfigResolver.resolveEndpoints(cfg);
		Assertions.assertEquals(List.of("http://127.0.0.1:8123", "https://ch2:8443", "http://ch3:8123"), endpoints);
		Assertions.assertEquals("ck_cluster", ClickHouseConfigResolver.resolveCluster(cfg));
		Assertions.assertTrue(ClickHouseConfigResolver.resolveAsyncInsert(cfg, null));

		// Create database SQL with ON CLUSTER
		Assertions.assertEquals("CREATE DATABASE IF NOT EXISTS `iot_db` ON CLUSTER `ck_cluster`",
				ClickHouseDialect.buildCreateDatabaseSql("iot_db", "ck_cluster"));

		// Create table SQL with MergeTree, PARTITION BY, ORDER BY, LowCardinality &
		// Nullable
		TableDefinition table = TableDefinition.builder()
			.name("p_1001")
			.comment("机床遥测表")
			.timeColumn("ts")
			.tags(List.of(
					ColumnDefinition.builder().name("device_sn").type(ColumnType.VARCHAR).role(ColumnRole.TAG).build(),
					ColumnDefinition.builder().name("device_id").type(ColumnType.BIGINT).role(ColumnRole.TAG).build()))
			.columns(List.of(
					ColumnDefinition.builder().name("ts").type(ColumnType.TIMESTAMP).role(ColumnRole.TIME).build(),
					ColumnDefinition.builder().name("temperature").type(ColumnType.FLOAT).comment("温度").build(),
					ColumnDefinition.builder().name("ratio").type(ColumnType.DECIMAL).length(18).scale(2).build(),
					ColumnDefinition.builder().name("online").type(ColumnType.BOOLEAN).build()))
			.build();

		String createSql = ClickHouseDialect.buildCreateTableSql(table, cfg);
		Assertions.assertTrue(createSql.startsWith("CREATE TABLE IF NOT EXISTS `p_1001` ON CLUSTER `ck_cluster` ("));
		Assertions.assertTrue(createSql.contains("`ts` DateTime64(3)"));
		Assertions.assertTrue(createSql.contains("`device_sn` LowCardinality(String)"));
		Assertions.assertTrue(createSql.contains("`device_id` Int64"));
		Assertions.assertTrue(createSql.contains("`temperature` Nullable(Float32) COMMENT '温度'"));
		Assertions.assertTrue(createSql.contains("`ratio` Nullable(Decimal(18, 2))"));
		Assertions.assertTrue(createSql.contains("ENGINE = MergeTree()"));
		Assertions.assertTrue(createSql.contains("PARTITION BY toYYYYMM(`ts`)"));
		Assertions.assertTrue(createSql.contains("ORDER BY (`device_sn`, `device_id`, `ts`)"));
		Assertions.assertTrue(createSql.endsWith("COMMENT '机床遥测表'"));

		// Add column SQL
		List<String> alterSqls = ClickHouseDialect.buildAddColumnsSql(AddColumnRequest.builder()
			.tableName("p_1001")
			.columns(List.of(ColumnDefinition.builder().name("humidity").type(ColumnType.DOUBLE).comment("湿度").build()))
			.build(), cfg);
		Assertions.assertEquals(1, alterSqls.size());
		Assertions.assertEquals(
				"ALTER TABLE `p_1001` ON CLUSTER `ck_cluster` ADD COLUMN IF NOT EXISTS `humidity` Nullable(Float64) COMMENT '湿度'",
				alterSqls.get(0));
	}

	@Test
	void testJsonEachRowFormatterAndRealClientCreation() {
		Map<String, Object> row1 = new LinkedHashMap<>();
		row1.put("ts", Instant.parse("2026-12-07T08:00:00.123Z"));
		row1.put("device_sn", "CNC-01");
		row1.put("temp", 26.5F);
		row1.put("nullField", null);

		byte[] payload = ClickHouseJsonEachRowFormatter.formatToBytes(List.of("ts", "device_sn", "temp", "nullField"),
				List.of(row1), Map.of("tenant_id", 1L));
		String ndjson = new String(payload, StandardCharsets.UTF_8);
		Assertions.assertTrue(ndjson.contains("\"tenant_id\":1"));
		Assertions.assertTrue(ndjson.contains("\"ts\":\"2026-12-07T08:00:00.123Z\""));
		Assertions.assertTrue(ndjson.contains("\"device_sn\":\"CNC-01\""));
		Assertions.assertFalse(ndjson.contains("nullField"));

		// Verify real Client v2 builds & closes cleanly
		ClickHouseConnectionFactory factory = new ClickHouseConnectionFactory();
		StorageConfig realCfg = StorageConfig.builder()
			.id("ch-real")
			.type(StorageType.CLICKHOUSE)
			.endpoint("http://127.0.0.1:8123")
			.dbName("default")
			.username("default")
			.password("")
			.build();
		try (Client realClient = factory.createClient(realCfg)) {
			Assertions.assertNotNull(realClient);
			Assertions.assertEquals("default", realClient.getDefaultDatabase());
		}
	}

	@Test
	void testStorageClientLifecycleDdlAndBatchInsert() {
		Client mockClient = Mockito.mock(Client.class);
		CommandResponse mockCmdResp = Mockito.mock(CommandResponse.class);
		InsertResponse mockInsertResp = Mockito.mock(InsertResponse.class);
		Mockito.when(mockInsertResp.getWrittenRows()).thenReturn(2L);
		Mockito.when(mockClient.ping(Mockito.anyLong())).thenReturn(true);
		Mockito.when(mockClient.execute(Mockito.anyString()))
			.thenReturn(CompletableFuture.completedFuture(mockCmdResp));
		Mockito
			.when(mockClient.insert(Mockito.eq("p_1"), Mockito.any(InputStream.class),
					Mockito.eq(ClickHouseFormat.JSONEachRow), Mockito.any(InsertSettings.class)))
			.thenReturn(CompletableFuture.completedFuture(mockInsertResp));

		ClickHouseConnectionFactory mockFactory = Mockito.mock(ClickHouseConnectionFactory.class);
		Mockito.when(mockFactory.createClient(Mockito.any(StorageConfig.class))).thenReturn(mockClient);
		Mockito.when(mockFactory.createClient(Mockito.any(StorageConfig.class), Mockito.anyString(), Mockito.isNull()))
			.thenReturn(mockClient);

		StorageConfig cfg = StorageConfig.builder()
			.id("ch-iot")
			.type(StorageType.CLICKHOUSE)
			.endpoint("127.0.0.1:8123")
			.dbName("iot_db")
			.build();

		ClickHouseStorageProvider provider = new ClickHouseStorageProvider(mockFactory);
		Assertions.assertTrue(provider.supports("ClickHouse"));
		ClickHouseStorageClient client = (ClickHouseStorageClient) provider.createClient(cfg);

		// 1. testConnection
		Assertions.assertDoesNotThrow(client::testConnection);

		// 2. open (auto creates database)
		client.open();
		Assertions.assertTrue(client.isOpen());
		Assertions.assertSame(mockClient, client.getClickHouseClient());
		Mockito.verify(mockClient, Mockito.times(1)).execute("CREATE DATABASE IF NOT EXISTS `iot_db`");

		// 3. createTable & addColumns
		TableDefinition table = TableDefinition.builder()
			.name("p_1")
			.timeColumn("ts")
			.columns(List.of(
					ColumnDefinition.builder().name("ts").type(ColumnType.TIMESTAMP).role(ColumnRole.TIME).build(),
					ColumnDefinition.builder().name("temp").type(ColumnType.FLOAT).build()))
			.build();
		client.createTable(table);
		client.addColumns(AddColumnRequest.builder()
			.tableName("p_1")
			.columns(List.of(ColumnDefinition.builder().name("humidity").type(ColumnType.DOUBLE).build()))
			.build());

		// 4. batchInsert (2 chunks)
		Map<String, Object> r1 = Map.of("ts", Instant.ofEpochMilli(1700000000000L), "temp", 25.0F);
		Map<String, Object> r2 = Map.of("ts", Instant.ofEpochMilli(1700000001000L), "temp", 26.0F);
		Map<String, Object> r3 = Map.of("ts", Instant.ofEpochMilli(1700000002000L), "temp", 27.0F);
		int inserted = client
			.batchInsert(BatchInsertRequest.builder().tableName("p_1").batchSize(2).rows(List.of(r1, r2, r3)).build());
		Assertions.assertEquals(4, inserted); // 2 chunks * mock writtenRows(2)
		ArgumentCaptor<InsertSettings> settingsCaptor = ArgumentCaptor.forClass(InsertSettings.class);
		Mockito.verify(mockClient, Mockito.times(2))
			.insert(Mockito.eq("p_1"), Mockito.any(InputStream.class), Mockito.eq(ClickHouseFormat.JSONEachRow),
					settingsCaptor.capture());

		// 5. ping failure
		Mockito.when(mockClient.ping(Mockito.anyLong())).thenReturn(false);
		Assertions.assertThrows(BizException.class, client::testConnection);

		client.close();
		Assertions.assertFalse(client.isOpen());
	}

	@Test
	void testAutoConfigurationRegistersClickHouseProvider() {
		try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
			context.register(StorageCoreAutoConfiguration.class, ClickHouseStorageAutoConfiguration.class);
			context.refresh();
			StorageManager manager = context.getBean(StorageManager.class);
			Assertions.assertTrue(manager.supportsType(StorageType.CLICKHOUSE));
		}
	}

}
