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

package org.laokou.common.storage.influxdb;

import com.influxdb.client.BucketsApi;
import com.influxdb.client.InfluxDBClient;
import com.influxdb.client.InfluxDBClientOptions;
import com.influxdb.client.OrganizationsApi;
import com.influxdb.client.WriteApiBlocking;
import com.influxdb.client.domain.Bucket;
import com.influxdb.client.domain.Organization;
import com.influxdb.client.domain.WritePrecision;
import com.influxdb.client.write.Point;
import com.influxdb.exceptions.InfluxException;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.laokou.common.i18n.common.exception.BizException;
import org.laokou.common.storage.StorageManager;
import org.laokou.common.storage.config.StorageCoreAutoConfiguration;
import org.laokou.common.storage.influxdb.config.InfluxDBStorageAutoConfiguration;
import org.laokou.common.storage.influxdb.config.SpringInfluxDBProperties;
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
import org.springframework.core.env.MapPropertySource;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * InfluxDB 存储模块单元测试：覆盖配置解析、认证模式、Line Protocol 转换、多数据源生命周期及 Spring 自动装配.
 *
 * @author laokou
 */
class InfluxDBStorageTest {

	@Test
	void testConfigResolverUrlOrgBucketAndAuthModes() {
		// 1. org/bucket in dbName + username="token" -> TOKEN auth
		StorageConfig tokenCfg = StorageConfig.builder()
			.id("influx-1")
			.type(StorageType.INFLUXDB)
			.endpoint("127.0.0.1:8086?precision=us")
			.dbName("laokou/iot_bucket")
			.username("token")
			.password("my-secret-token")
			.build();

		Assertions.assertEquals("http://127.0.0.1:8086", InfluxDBConfigResolver.resolveUrl(tokenCfg));
		Assertions.assertEquals("laokou", InfluxDBConfigResolver.resolveOrg(tokenCfg));
		Assertions.assertEquals("iot_bucket", InfluxDBConfigResolver.resolveBucket(tokenCfg));
		Assertions.assertEquals(InfluxDBClientOptions.AuthScheme.TOKEN,
				InfluxDBConfigResolver.resolveAuthScheme(tokenCfg));
		Assertions.assertEquals("my-secret-token", InfluxDBConfigResolver.resolveToken(tokenCfg));
		Assertions.assertEquals(WritePrecision.US, InfluxDBConfigResolver.resolvePrecision(tokenCfg, null));

		// 2. Username/Password auth + default port
		StorageConfig userPassCfg = StorageConfig.builder()
			.id("influx-2")
			.type(StorageType.INFLUXDB)
			.endpoint("https://influx.internal")
			.dbName("telemetry")
			.username("admin")
			.password("admin123")
			.properties(Map.of("org", "corp"))
			.build();

		Assertions.assertEquals("https://influx.internal:8086", InfluxDBConfigResolver.resolveUrl(userPassCfg));
		Assertions.assertEquals("corp", InfluxDBConfigResolver.resolveOrg(userPassCfg));
		Assertions.assertEquals("telemetry", InfluxDBConfigResolver.resolveBucket(userPassCfg));
		Assertions.assertEquals(InfluxDBClientOptions.AuthScheme.SESSION,
				InfluxDBConfigResolver.resolveAuthScheme(userPassCfg));

		// 3. SpringInfluxDBProperties bridge
		SpringInfluxDBProperties springProps = new SpringInfluxDBProperties();
		springProps.setType(SpringInfluxDBProperties.Type.TOKEN);
		springProps.setUrl("http://127.0.0.1:8086");
		springProps.setToken("spring-token");
		springProps.setOrg("my-org");
		springProps.setBucket("my-bucket");

		StorageConfig fromSpring = InfluxDBConfigResolver.toStorageConfig("default", springProps);
		Assertions.assertEquals(StorageType.INFLUXDB, fromSpring.getType());
		Assertions.assertEquals("my-org", InfluxDBConfigResolver.resolveOrg(fromSpring));
		Assertions.assertEquals("my-bucket", InfluxDBConfigResolver.resolveBucket(fromSpring));
		Assertions.assertEquals("spring-token", InfluxDBConfigResolver.resolveToken(fromSpring));
	}

	@Test
	void testPointConverterBuildsLineProtocolWithTagsFieldsAndTimestamp() {
		List<ColumnDefinition> defs = List.of(
				ColumnDefinition.builder().name("ts").type(ColumnType.TIMESTAMP).role(ColumnRole.TIME).build(),
				ColumnDefinition.builder().name("device_sn").type(ColumnType.VARCHAR).role(ColumnRole.TAG).build(),
				ColumnDefinition.builder().name("device_id").type(ColumnType.BIGINT).role(ColumnRole.TAG).build(),
				ColumnDefinition.builder().name("temperature").type(ColumnType.FLOAT).build(),
				ColumnDefinition.builder().name("ratio").type(ColumnType.DECIMAL).build(),
				ColumnDefinition.builder().name("count").type(ColumnType.INT).build(),
				ColumnDefinition.builder().name("online").type(ColumnType.BOOLEAN).build(),
				ColumnDefinition.builder().name("label").type(ColumnType.VARCHAR).build());

		Map<String, Object> row1 = new LinkedHashMap<>();
		row1.put("ts", Instant.ofEpochMilli(1700000000000L));
		row1.put("device_sn", "CNC-001");
		row1.put("device_id", 101L);
		row1.put("temperature", 25.5F);
		row1.put("ratio", new BigDecimal("85.25"));
		row1.put("count", 42);
		row1.put("online", true);
		row1.put("label", "ok");

		// Row with only tags & no fields should be skipped
		Map<String, Object> emptyFieldRow = new LinkedHashMap<>();
		emptyFieldRow.put("ts", Instant.ofEpochMilli(1700000001000L));
		emptyFieldRow.put("device_sn", "CNC-002");
		emptyFieldRow.put("device_id", 102L);

		BatchInsertRequest req = BatchInsertRequest.builder()
			.tableName("p_1001")
			.timeColumn("ts")
			.tagValues(Map.of("region", "cn-east"))
			.columnDefinitions(defs)
			.rows(List.of(row1, emptyFieldRow))
			.build();

		List<Point> points = InfluxDBPointConverter.toPoints(req, WritePrecision.MS, Map.of());
		Assertions.assertEquals(1, points.size());
		String line = points.get(0).toLineProtocol();
		Assertions.assertTrue(line.startsWith("p_1001,"));
		Assertions.assertTrue(line.contains("device_sn=CNC-001"));
		Assertions.assertTrue(line.contains("device_id=101"));
		Assertions.assertTrue(line.contains("region=cn-east"));
		Assertions.assertTrue(line.contains("count=42i"));
		Assertions.assertTrue(line.contains("online=true"));
		Assertions.assertTrue(line.contains("temperature=25.5"));
		Assertions.assertTrue(line.contains("ratio=85.25"));
		Assertions.assertTrue(line.contains("label=\"ok\""));
		Assertions.assertTrue(line.endsWith(" 1700000000000"));
	}

	@Test
	void testConnectionFactoryCreatesRealClients() {
		InfluxDBConnectionFactory factory = new InfluxDBConnectionFactory();
		StorageConfig tokenCfg = StorageConfig.builder()
			.id("influx-token")
			.type(StorageType.INFLUXDB)
			.endpoint("http://127.0.0.1:8086")
			.dbName("laokou/iot")
			.properties(Map.of("token", "test-token", "gzip", true))
			.build();

		try (InfluxDBClient client = factory.createClient(tokenCfg)) {
			Assertions.assertNotNull(client);
			Assertions.assertTrue(client.isGzipEnabled());
		}

		SpringInfluxDBProperties userProps = new SpringInfluxDBProperties();
		userProps.setType(SpringInfluxDBProperties.Type.USERNAME_PASSWORD);
		userProps.setUrl("http://127.0.0.1:8086");
		userProps.setUsername("admin");
		userProps.setPassword("secret");
		userProps.setOrg("laokou");
		userProps.setBucket("iot");
		try (InfluxDBClient client = factory.createClient(userProps)) {
			Assertions.assertNotNull(client);
		}
	}

	@Test
	@SuppressWarnings("unchecked")
	void testStorageClientLifecycleCreateBucketAndBatchInsert() {
		InfluxDBClient mockClient = Mockito.mock(InfluxDBClient.class);
		BucketsApi mockBucketsApi = Mockito.mock(BucketsApi.class);
		OrganizationsApi mockOrgsApi = Mockito.mock(OrganizationsApi.class);
		WriteApiBlocking mockWriteApi = Mockito.mock(WriteApiBlocking.class);

		Mockito.when(mockClient.ping()).thenReturn(Boolean.TRUE);
		Mockito.when(mockClient.getBucketsApi()).thenReturn(mockBucketsApi);
		Mockito.when(mockClient.getOrganizationsApi()).thenReturn(mockOrgsApi);
		Mockito.when(mockClient.getWriteApiBlocking()).thenReturn(mockWriteApi);

		InfluxDBConnectionFactory mockFactory = Mockito.mock(InfluxDBConnectionFactory.class);
		Mockito.when(mockFactory.createClient(Mockito.any(StorageConfig.class))).thenReturn(mockClient);

		StorageConfig config = StorageConfig.builder()
			.id("influx-iot")
			.type(StorageType.INFLUXDB)
			.endpoint("http://127.0.0.1:8086")
			.dbName("laokou/iot_bucket")
			.properties(Map.of("token", "demo-token"))
			.build();

		InfluxDBStorageProvider provider = new InfluxDBStorageProvider(mockFactory);
		Assertions.assertTrue(provider.supports("InfluxDB"));
		InfluxDBStorageClient client = (InfluxDBStorageClient) provider.createClient(config);

		// 1. testConnection
		Assertions.assertDoesNotThrow(client::testConnection);

		// 2. open & createTable (auto-create missing bucket)
		client.open();
		Assertions.assertTrue(client.isOpen());
		Assertions.assertSame(mockClient, client.getInfluxDBClient());

		Organization org = new Organization();
		org.setName("laokou");
		Mockito.when(mockBucketsApi.findBucketByName("iot_bucket")).thenReturn(null);
		Mockito.when(mockOrgsApi.findOrganizations()).thenReturn(List.of(org));
		Mockito.when(mockBucketsApi.createBucket("iot_bucket", org)).thenReturn(new Bucket());

		TableDefinition table = TableDefinition.builder()
			.name("p_1")
			.tags(List
				.of(ColumnDefinition.builder().name("device_sn").type(ColumnType.VARCHAR).role(ColumnRole.TAG).build()))
			.columns(List.of(
					ColumnDefinition.builder().name("ts").type(ColumnType.TIMESTAMP).role(ColumnRole.TIME).build(),
					ColumnDefinition.builder().name("temp").type(ColumnType.FLOAT).build()))
			.build();
		client.createTable(table);
		Mockito.verify(mockBucketsApi, Mockito.times(1)).createBucket("iot_bucket", org);

		// 3. addColumns updates cached schema metadata
		client.addColumns(AddColumnRequest.builder()
			.tableName("p_1")
			.columns(List.of(ColumnDefinition.builder().name("humidity").type(ColumnType.DOUBLE).build()))
			.build());

		// 4. batchInsert writes chunks using cached TAG/FIELD metadata even without
		// explicit columnDefinitions
		Map<String, Object> r1 = Map.of("ts", 1700000000000L, "device_sn", "D-1", "temp", 22.5F, "humidity", 55.0D);
		Map<String, Object> r2 = Map.of("ts", 1700000001000L, "device_sn", "D-2", "temp", 23.0F, "humidity", 56.0D);
		Map<String, Object> r3 = Map.of("ts", 1700000002000L, "device_sn", "D-3", "temp", 24.0F, "humidity", 57.0D);

		int written = client
			.batchInsert(BatchInsertRequest.builder().tableName("p_1").batchSize(2).rows(List.of(r1, r2, r3)).build());
		Assertions.assertEquals(3, written);

		ArgumentCaptor<List<Point>> pointsCaptor = ArgumentCaptor.forClass(List.class);
		Mockito.verify(mockWriteApi, Mockito.times(2))
			.writePoints(Mockito.eq("iot_bucket"), Mockito.eq("laokou"), pointsCaptor.capture());
		List<Point> firstChunk = pointsCaptor.getAllValues().get(0);
		Assertions.assertEquals(2, firstChunk.size());
		Assertions.assertTrue(firstChunk.get(0).toLineProtocol().contains("device_sn=D-1"));

		// 5. Write error wrapped into BizException
		Mockito.doThrow(new InfluxException("write failed"))
			.when(mockWriteApi)
			.writePoints(Mockito.eq("iot_bucket"), Mockito.eq("laokou"), Mockito.anyList());
		Assertions.assertThrows(BizException.class,
				() -> client.batchInsert(BatchInsertRequest.builder().tableName("p_1").rows(List.of(r1)).build()));

		client.close();
		Assertions.assertFalse(client.isOpen());
	}

	@Test
	void testAutoConfigurationSupportsDynamicManagerAndOptionalDefaultClient() {
		// 1. Without spring.influx-db.url: StorageManager supports influxdb, no default
		// InfluxDBClient created
		try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
			context.register(StorageCoreAutoConfiguration.class, InfluxDBStorageAutoConfiguration.class);
			context.refresh();
			StorageManager manager = context.getBean(StorageManager.class);
			Assertions.assertTrue(manager.supportsType(StorageType.INFLUXDB));
			Assertions.assertEquals(0, context.getBeansOfType(InfluxDBClient.class).size());
		}

		// 2. With spring.influx-db.url: default InfluxDBClient bean is also created
		// (backward compatible)
		try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
			context.getEnvironment()
				.getPropertySources()
				.addFirst(new MapPropertySource("test",
						Map.of("spring.influx-db.url", "http://127.0.0.1:8086", "spring.influx-db.token", "test-token",
								"spring.influx-db.org", "laokou", "spring.influx-db.bucket", "iot")));
			context.register(StorageCoreAutoConfiguration.class, InfluxDBStorageAutoConfiguration.class);
			context.refresh();
			Assertions.assertNotNull(context.getBean(InfluxDBClient.class));
		}
	}

}
