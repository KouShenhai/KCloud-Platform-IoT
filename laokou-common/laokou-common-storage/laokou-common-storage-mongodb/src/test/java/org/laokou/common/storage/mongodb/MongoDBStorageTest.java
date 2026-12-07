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

package org.laokou.common.storage.mongodb;

import com.mongodb.ConnectionString;
import com.mongodb.MongoException;
import com.mongodb.WriteConcern;
import com.mongodb.client.ListCollectionNamesIterable;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoCursor;
import com.mongodb.client.MongoDatabase;
import com.mongodb.client.model.CreateCollectionOptions;
import com.mongodb.client.model.InsertManyOptions;
import com.mongodb.client.model.TimeSeriesGranularity;
import org.bson.Document;
import org.bson.conversions.Bson;
import org.bson.types.Binary;
import org.bson.types.Decimal128;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.laokou.common.i18n.common.exception.BizException;
import org.laokou.common.storage.StorageManager;
import org.laokou.common.storage.config.StorageCoreAutoConfiguration;
import org.laokou.common.storage.model.AddColumnRequest;
import org.laokou.common.storage.model.BatchInsertRequest;
import org.laokou.common.storage.model.ColumnDefinition;
import org.laokou.common.storage.model.ColumnRole;
import org.laokou.common.storage.model.ColumnType;
import org.laokou.common.storage.model.StorageConfig;
import org.laokou.common.storage.model.StorageType;
import org.laokou.common.storage.model.TableDefinition;
import org.laokou.common.storage.model.TableType;
import org.laokou.common.storage.mongodb.config.MongoDBStorageAutoConfiguration;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * MongoDB 存储模块单元测试：覆盖连接串构建、BSON 转换、时序集合建表、批量插入与自动装配.
 *
 * @author laokou
 */
class MongoDBStorageTest {

	@Test
	void testConfigResolverBuildsConnectionStringAndOptions() {
		StorageConfig cfg = StorageConfig.builder()
			.id("mongo-1")
			.type(StorageType.MONGODB)
			.endpoint("127.0.0.1:27017,127.0.0.2?authSource=iot_auth&timeSeries=true&granularity=minutes")
			.dbName("iot_db")
			.username("root")
			.password("p@ss/word")
			.properties(Map.of("writeConcern", "majority", "replicaSet", "rs0"))
			.build();

		ConnectionString cs = MongoDBConfigResolver.resolveConnectionString(cfg);
		Assertions.assertEquals(List.of("127.0.0.1:27017", "127.0.0.2:27017"), cs.getHosts());
		Assertions.assertEquals("iot_db", MongoDBConfigResolver.resolveDatabaseName(cfg));
		Assertions.assertEquals("root", cs.getUsername());
		Assertions.assertEquals("rs0", cs.getRequiredReplicaSetName());
		Assertions.assertEquals(WriteConcern.MAJORITY, MongoDBConfigResolver.resolveWriteConcern(cfg));
		Assertions.assertTrue(MongoDBConfigResolver.isTimeSeriesCollection(null, cfg));
		Assertions.assertEquals(TimeSeriesGranularity.MINUTES, MongoDBConfigResolver.resolveGranularity(null, cfg));

		// Full URI preserved
		StorageConfig uriCfg = StorageConfig.builder()
			.id("mongo-2")
			.type(StorageType.MONGODB)
			.endpoint("mongodb://127.0.0.1:27017/telemetry?directConnection=true")
			.username("admin")
			.password("laokou123")
			.build();
		ConnectionString uriCs = MongoDBConfigResolver.resolveConnectionString(uriCfg);
		Assertions.assertEquals("telemetry", MongoDBConfigResolver.resolveDatabaseName(uriCfg));
		Assertions.assertEquals("admin", uriCs.getUsername());
	}

	@Test
	void testDocumentConverterHandlesBsonTypesAndJson() {
		Instant ts = Instant.ofEpochMilli(1700000000000L);
		Map<String, Object> row = new LinkedHashMap<>();
		row.put("ts", ts);
		row.put("device_sn", "DEV-01");
		row.put("ratio", new BigDecimal("88.50"));
		row.put("raw", "abc".getBytes(StandardCharsets.UTF_8));
		row.put("extra", "{\"unit\":\"C\"}");

		List<ColumnDefinition> defs = List.of(
				ColumnDefinition.builder().name("ts").type(ColumnType.TIMESTAMP).role(ColumnRole.TIME).build(),
				ColumnDefinition.builder().name("device_sn").type(ColumnType.VARCHAR).role(ColumnRole.TAG).build(),
				ColumnDefinition.builder().name("ratio").type(ColumnType.DECIMAL).build(),
				ColumnDefinition.builder().name("raw").type(ColumnType.BINARY).build(),
				ColumnDefinition.builder().name("extra").type(ColumnType.JSON).build());

		List<Document> docs = MongoDBDocumentConverter.toDocuments(BatchInsertRequest.builder()
			.tableName("p_1")
			.timeColumn("ts")
			.columnDefinitions(defs)
			.rows(List.of(row))
			.build(), true, "ts", "device_sn");

		Assertions.assertEquals(1, docs.size());
		Document doc = docs.get(0);
		Assertions.assertEquals(Date.from(ts), doc.get("ts"));
		Assertions.assertInstanceOf(Decimal128.class, doc.get("ratio"));
		Assertions.assertInstanceOf(Binary.class, doc.get("raw"));
		Assertions.assertInstanceOf(Document.class, doc.get("extra"));
		Assertions.assertEquals("C", ((Document) doc.get("extra")).getString("unit"));
	}

	@Test
	@SuppressWarnings("unchecked")
	void testStorageClientLifecycleTimeSeriesAndBatchInsert() {
		MongoClient mockClient = Mockito.mock(MongoClient.class);
		MongoDatabase mockDb = Mockito.mock(MongoDatabase.class);
		MongoCollection<Document> mockCollection = Mockito.mock(MongoCollection.class);
		ListCollectionNamesIterable mockNames = Mockito.mock(ListCollectionNamesIterable.class);
		MongoCursor<String> emptyCursor = Mockito.mock(MongoCursor.class);

		Mockito.when(emptyCursor.hasNext()).thenReturn(false);
		Mockito.when(mockNames.iterator()).thenReturn(emptyCursor);
		Mockito.when(mockClient.getDatabase("iot")).thenReturn(mockDb);
		Mockito.when(mockDb.listCollectionNames()).thenReturn(mockNames);
		Mockito.when(mockDb.getCollection("p_1")).thenReturn(mockCollection);
		Mockito.when(mockDb.runCommand(Mockito.any(Bson.class))).thenReturn(new Document("ok", 1));

		MongoDBConnectionFactory mockFactory = Mockito.mock(MongoDBConnectionFactory.class);
		Mockito.when(mockFactory.createClient(Mockito.any(StorageConfig.class))).thenReturn(mockClient);

		StorageConfig cfg = StorageConfig.builder()
			.id("mongo-iot")
			.type(StorageType.MONGODB)
			.endpoint("127.0.0.1:27017")
			.dbName("iot")
			.build();

		MongoDBStorageProvider provider = new MongoDBStorageProvider(mockFactory);
		Assertions.assertTrue(provider.supports("MongoDB"));
		MongoDBStorageClient client = (MongoDBStorageClient) provider.createClient(cfg);

		// 1. testConnection
		Assertions.assertDoesNotThrow(client::testConnection);

		// 2. open & createTable (Time Series collection via HYPERTABLE)
		client.open();
		Assertions.assertTrue(client.isOpen());
		Assertions.assertSame(mockClient, client.getMongoClient());
		Assertions.assertSame(mockDb, client.getDatabase());

		TableDefinition tsTable = TableDefinition.builder()
			.name("p_1")
			.tableType(TableType.HYPERTABLE)
			.timeColumn("ts")
			.tags(List
				.of(ColumnDefinition.builder().name("device_sn").type(ColumnType.VARCHAR).role(ColumnRole.TAG).build()))
			.columns(List.of(
					ColumnDefinition.builder().name("ts").type(ColumnType.TIMESTAMP).role(ColumnRole.TIME).build(),
					ColumnDefinition.builder().name("temp").type(ColumnType.FLOAT).build()))
			.properties(Map.of("expireAfterSeconds", 86400L))
			.build();
		client.createTable(tsTable);

		ArgumentCaptor<CreateCollectionOptions> optsCaptor = ArgumentCaptor.forClass(CreateCollectionOptions.class);
		Mockito.verify(mockDb, Mockito.times(1)).createCollection(Mockito.eq("p_1"), optsCaptor.capture());
		Assertions.assertNotNull(optsCaptor.getValue().getTimeSeriesOptions());
		Assertions.assertEquals("ts", optsCaptor.getValue().getTimeSeriesOptions().getTimeField());
		Assertions.assertEquals("device_sn", optsCaptor.getValue().getTimeSeriesOptions().getMetaField());

		// 3. addColumns (schema-less no-op + optional index)
		client.addColumns(AddColumnRequest.builder()
			.tableName("p_1")
			.columns(List.of(ColumnDefinition.builder().name("humidity").type(ColumnType.DOUBLE).build()))
			.build());

		// 4. batchInsert (2 chunks)
		Map<String, Object> r1 = Map.of("ts", Instant.ofEpochMilli(1700000000000L), "device_sn", "D1", "temp", 21.5F);
		Map<String, Object> r2 = Map.of("ts", Instant.ofEpochMilli(1700000001000L), "device_sn", "D2", "temp", 22.5F);
		Map<String, Object> r3 = Map.of("ts", Instant.ofEpochMilli(1700000002000L), "device_sn", "D3", "temp", 23.5F);
		int inserted = client
			.batchInsert(BatchInsertRequest.builder().tableName("p_1").batchSize(2).rows(List.of(r1, r2, r3)).build());
		Assertions.assertEquals(3, inserted);
		Mockito.verify(mockCollection, Mockito.times(2))
			.insertMany(Mockito.anyList(), Mockito.any(InsertManyOptions.class));

		// 5. write error wrapped in BizException
		Mockito.doThrow(new MongoException("bulk error"))
			.when(mockCollection)
			.insertMany(Mockito.anyList(), Mockito.any(InsertManyOptions.class));
		Assertions.assertThrows(BizException.class,
				() -> client.batchInsert(BatchInsertRequest.builder().tableName("p_1").rows(List.of(r1)).build()));

		client.close();
		Assertions.assertFalse(client.isOpen());
	}

	@Test
	void testAutoConfigurationRegistersMongoDBProvider() {
		try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
			context.register(StorageCoreAutoConfiguration.class, MongoDBStorageAutoConfiguration.class);
			context.refresh();
			StorageManager manager = context.getBean(StorageManager.class);
			Assertions.assertTrue(manager.supportsType(StorageType.MONGODB));
		}
	}

}
