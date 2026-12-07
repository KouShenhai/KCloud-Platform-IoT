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

package org.laokou.common.storage.elasticsearch;

import co.elastic.clients.elasticsearch.ElasticsearchAsyncClient;
import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch._types.ErrorCause;
import co.elastic.clients.elasticsearch._types.Refresh;
import co.elastic.clients.elasticsearch._types.mapping.Property;
import co.elastic.clients.elasticsearch.core.BulkRequest;
import co.elastic.clients.elasticsearch.core.BulkResponse;
import co.elastic.clients.elasticsearch.core.bulk.BulkResponseItem;
import co.elastic.clients.elasticsearch.indices.CreateIndexRequest;
import co.elastic.clients.elasticsearch.indices.CreateIndexResponse;
import co.elastic.clients.elasticsearch.indices.ElasticsearchIndicesClient;
import co.elastic.clients.elasticsearch.indices.PutMappingRequest;
import co.elastic.clients.elasticsearch.indices.PutMappingResponse;
import co.elastic.clients.transport.endpoints.BooleanResponse;
import org.apache.hc.core5.http.Header;
import org.apache.hc.core5.http.HttpHost;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.laokou.common.elasticsearch.config.ElasticsearchAutoConfig;
import org.laokou.common.elasticsearch.config.Rest5ClientBuilderCustomizer;
import org.laokou.common.elasticsearch.config.SpringElasticsearchProperties;
import org.laokou.common.i18n.common.exception.BizException;
import org.laokou.common.storage.StorageManager;
import org.laokou.common.storage.config.StorageCoreAutoConfiguration;
import org.laokou.common.storage.elasticsearch.config.ElasticsearchStorageAutoConfiguration;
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
import org.springframework.boot.ssl.DefaultSslBundleRegistry;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;

/**
 * Elasticsearch 存储模块单元测试：覆盖自定义连接解析与构建、Mapping 映射、Bulk 写入及 laokou-common-elasticsearch
 * 兼容性.
 *
 * @author laokou
 */
class ElasticsearchStorageTest {

	@Test
	void testConfigResolverHostsAuthIndexAndSpringPropertiesBridge() {
		StorageConfig multiNodeCfg = StorageConfig.builder()
			.id("es-1")
			.type(StorageType.ELASTICSEARCH)
			.endpoint("127.0.0.1:9200,https://es-node2:9201,es-node3?protocol=http&refresh=wait_for")
			.dbName("IoT_Prod")
			.username("elastic")
			.password("laokou123")
			.build();

		HttpHost[] hosts = ElasticsearchConfigResolver.resolveHttpHosts(multiNodeCfg);
		Assertions.assertEquals(3, hosts.length);
		Assertions.assertEquals("http", hosts[0].getSchemeName());
		Assertions.assertEquals("127.0.0.1", hosts[0].getHostName());
		Assertions.assertEquals(9200, hosts[0].getPort());
		Assertions.assertEquals("https", hosts[1].getSchemeName());
		Assertions.assertEquals("es-node2", hosts[1].getHostName());
		Assertions.assertEquals(9201, hosts[1].getPort());
		Assertions.assertEquals("http", hosts[2].getSchemeName());
		Assertions.assertEquals("es-node3", hosts[2].getHostName());
		Assertions.assertEquals(9200, hosts[2].getPort());

		// Basic auth header
		Header[] basicHeaders = ElasticsearchConfigResolver.resolveDefaultHeaders(multiNodeCfg);
		Assertions.assertEquals(1, basicHeaders.length);
		Assertions.assertTrue(basicHeaders[0].getValue().startsWith("Basic "));

		// ApiKey auth header
		StorageConfig apiKeyCfg = multiNodeCfg.toBuilder().properties(Map.of("apiKey", "my-api-key")).build();
		Header[] apiKeyHeaders = ElasticsearchConfigResolver.resolveDefaultHeaders(apiKeyCfg);
		Assertions.assertEquals("ApiKey my-api-key", apiKeyHeaders[0].getValue());

		// Index name normalization with dbName prefix
		Assertions.assertEquals("iot_prod_p_1001",
				ElasticsearchConfigResolver.resolveIndexName(multiNodeCfg, "P_1001"));
		Assertions.assertEquals("iot_prod_p_1001",
				ElasticsearchConfigResolver.resolveIndexName(multiNodeCfg, "iot_prod_p_1001"));

		// Refresh resolution
		Assertions.assertEquals(Refresh.WaitFor, ElasticsearchConfigResolver.resolveRefresh(multiNodeCfg, Map.of()));
		Assertions.assertEquals(Refresh.True,
				ElasticsearchConfigResolver.resolveRefresh(multiNodeCfg, Map.of("refresh", "true")));

		// Bidirectional SpringElasticsearchProperties conversion
		SpringElasticsearchProperties springProps = ElasticsearchConfigResolver.toSpringProperties(multiNodeCfg);
		Assertions.assertEquals(Set.of("http://127.0.0.1:9200", "https://es-node2:9201", "http://es-node3:9200"),
				springProps.getUris());
		Assertions.assertEquals("elastic", springProps.getUsername());
		Assertions.assertEquals("laokou123", springProps.getPassword());

		StorageConfig convertedBack = ElasticsearchConfigResolver.toStorageConfig("es-spring", springProps);
		Assertions.assertEquals(StorageType.ELASTICSEARCH, convertedBack.getType());
		Assertions.assertEquals("es-spring", convertedBack.getId());
		Assertions.assertEquals(3, ElasticsearchConfigResolver.resolveHttpHosts(convertedBack).length);
	}

	@Test
	void testMappingBuilderAndDocumentNormalization() {
		TableDefinition table = TableDefinition.builder()
			.name("p_1001")
			.timeColumn("ts")
			.tags(List.of(
					ColumnDefinition.builder()
						.name("device_sn")
						.type(ColumnType.VARCHAR)
						.length(64)
						.role(ColumnRole.TAG)
						.build(),
					ColumnDefinition.builder().name("device_id").type(ColumnType.BIGINT).role(ColumnRole.TAG).build()))
			.columns(List.of(
					ColumnDefinition.builder().name("ts").type(ColumnType.TIMESTAMP).role(ColumnRole.TIME).build(),
					ColumnDefinition.builder().name("temperature").type(ColumnType.FLOAT).build(),
					ColumnDefinition.builder().name("ratio").type(ColumnType.DECIMAL).length(18).scale(2).build(),
					ColumnDefinition.builder().name("remark").type(ColumnType.TEXT).build(),
					ColumnDefinition.builder().name("online").type(ColumnType.BOOLEAN).build(),
					ColumnDefinition.builder().name("payload").type(ColumnType.JSON).build(),
					ColumnDefinition.builder().name("raw_bin").type(ColumnType.BINARY).build()))
			.properties(Map.of("shards", 3, "replicas", 0, "refreshInterval", "5s", "alias", "p_1001_alias"))
			.build();

		StorageConfig cfg = StorageConfig.builder()
			.id("es-1")
			.type(StorageType.ELASTICSEARCH)
			.endpoint("http://127.0.0.1:9200")
			.build();

		CreateIndexRequest createReq = ElasticsearchMappingBuilder.buildCreateIndexRequest("p_1001", table, cfg);
		Assertions.assertEquals("p_1001", createReq.index());
		Assertions.assertEquals("3", createReq.settings().numberOfShards());
		Assertions.assertEquals("0", createReq.settings().numberOfReplicas());
		Assertions.assertTrue(createReq.aliases().containsKey("p_1001_alias"));

		Map<String, Property> props = createReq.mappings().properties();
		Assertions.assertTrue(props.get("ts").isDate());
		Assertions.assertTrue(props.get("device_sn").isKeyword());
		Assertions.assertTrue(props.get("device_id").isLong());
		Assertions.assertTrue(props.get("temperature").isFloat());
		Assertions.assertTrue(props.get("ratio").isScaledFloat());
		Assertions.assertEquals(100.0D, props.get("ratio").scaledFloat().scalingFactor());
		Assertions.assertTrue(props.get("remark").isText());
		Assertions.assertTrue(props.get("online").isBoolean());
		Assertions.assertTrue(props.get("payload").isText());
		Assertions.assertTrue(props.get("raw_bin").isBinary());

		// PutMappingRequest
		PutMappingRequest putReq = ElasticsearchMappingBuilder.buildPutMappingRequest("p_1001",
				AddColumnRequest.builder()
					.tableName("p_1001")
					.columns(List.of(ColumnDefinition.builder().name("humidity").type(ColumnType.DOUBLE).build()))
					.build(),
				cfg);
		Assertions.assertEquals(List.of("p_1001"), putReq.index());
		Assertions.assertTrue(putReq.properties().get("humidity").isDouble());

		// Document value normalization
		Instant now = Instant.parse("2026-12-07T08:00:00Z");
		Map<String, Object> row = new LinkedHashMap<>();
		row.put("_id", "doc-1");
		row.put("ts", now);
		row.put("day", LocalDate.of(2026, 12, 7));
		row.put("raw_bin", "hello".getBytes(StandardCharsets.UTF_8));
		row.put("payload", Map.of("k", "v"));

		Map<String, ColumnDefinition> defs = Map.of("payload",
				ColumnDefinition.builder().name("payload").type(ColumnType.JSON).build());
		Map<String, Object> doc = ElasticsearchMappingBuilder.normalizeDocument(row, List.of(), Map.of("tenant_id", 1L),
				defs, "text");
		Assertions.assertFalse(doc.containsKey("_id"));
		Assertions.assertEquals("2026-12-07T08:00:00Z", doc.get("ts"));
		Assertions.assertEquals("2026-12-07", doc.get("day"));
		Assertions.assertEquals(Base64.getEncoder().encodeToString("hello".getBytes(StandardCharsets.UTF_8)),
				doc.get("raw_bin"));
		Assertions.assertEquals("{\"k\":\"v\"}", doc.get("payload"));
		Assertions.assertEquals(1L, doc.get("tenant_id"));
	}

	@Test
	void testCustomConnectionFactoryCreatesIsolatedConnectionAndTemplates() {
		AtomicBoolean customizerInvoked = new AtomicBoolean(false);
		Rest5ClientBuilderCustomizer customizer = builder -> customizerInvoked.set(true);
		ElasticsearchConnectionFactory factory = new ElasticsearchConnectionFactory();

		StorageConfig customCfg = StorageConfig.builder()
			.id("es-custom")
			.type(StorageType.ELASTICSEARCH)
			.endpoint("https://127.0.0.1:9200")
			.username("elastic")
			.password("secret")
			.properties(Map.of("connectionTimeoutMs", 5000, "socketTimeoutMs", 12000))
			.build();

		try (ElasticsearchConnection conn = factory.createConnection(customCfg, List.of(customizer))) {
			Assertions.assertTrue(customizerInvoked.get());
			Assertions.assertFalse(conn.isClosed());
			Assertions.assertNotNull(conn.restClient());
			Assertions.assertNotNull(conn.transport());
			Assertions.assertNotNull(conn.client());
			Assertions.assertNotNull(conn.asyncClient());
			Assertions.assertNotNull(conn.documentTemplate());
			Assertions.assertNotNull(conn.indexTemplate());
			Assertions.assertNotNull(conn.searchTemplate());
		}

		// From SpringElasticsearchProperties directly
		SpringElasticsearchProperties springProps = new SpringElasticsearchProperties();
		springProps.setUris(Set.of("http://127.0.0.1:9200"));
		try (ElasticsearchConnection conn = factory.createConnection(springProps)) {
			Assertions.assertNotNull(conn.indexTemplate());
			Assertions.assertFalse(conn.isClosed());
		}
	}

	@Test
	@SuppressWarnings("unchecked")
	void testStorageClientLifecycleDdlAndBulkInsert() throws IOException {
		ElasticsearchClient mockEsClient = Mockito.mock(ElasticsearchClient.class);
		ElasticsearchAsyncClient mockAsyncClient = Mockito.mock(ElasticsearchAsyncClient.class);
		ElasticsearchIndicesClient mockIndicesClient = Mockito.mock(ElasticsearchIndicesClient.class);
		Mockito.when(mockEsClient.indices()).thenReturn(mockIndicesClient);

		ElasticsearchConnection mockConn = new ElasticsearchConnection(null, null, mockEsClient, mockAsyncClient);
		ElasticsearchConnectionFactory mockFactory = Mockito.mock(ElasticsearchConnectionFactory.class);
		Mockito.when(mockFactory.createConnection(Mockito.any(StorageConfig.class))).thenReturn(mockConn);

		StorageConfig config = StorageConfig.builder()
			.id("es-iot")
			.type(StorageType.ELASTICSEARCH)
			.endpoint("http://127.0.0.1:9200")
			.dbName("iot")
			.build();

		ElasticsearchStorageProvider provider = new ElasticsearchStorageProvider(mockFactory);
		Assertions.assertTrue(provider.supports("Elasticsearch"));
		ElasticsearchStorageClient client = (ElasticsearchStorageClient) provider.createClient(config);

		// 1. testConnection success & failure
		Mockito.when(mockEsClient.ping()).thenReturn(new BooleanResponse(true));
		Assertions.assertDoesNotThrow(client::testConnection);

		// Recreate connection for open() because testConnection closed mockConn
		ElasticsearchConnection openConn = new ElasticsearchConnection(null, null, mockEsClient, mockAsyncClient);
		Mockito.when(mockFactory.createConnection(Mockito.any(StorageConfig.class))).thenReturn(openConn);

		client.open();
		Assertions.assertTrue(client.isOpen());
		Assertions.assertSame(mockEsClient, client.getElasticsearchClient());
		Assertions.assertSame(mockAsyncClient, client.getElasticsearchAsyncClient());
		Assertions.assertNotNull(client.getDocumentTemplate());
		Assertions.assertNotNull(client.getIndexTemplate());
		Assertions.assertNotNull(client.getSearchTemplate());
		Assertions.assertEquals("iot_p_1", client.resolveIndexName("p_1"));

		// 2. createTable (when index does not exist)
		Mockito.when(mockIndicesClient.exists(Mockito.any(Function.class))).thenReturn(new BooleanResponse(false));
		CreateIndexResponse createResp = Mockito.mock(CreateIndexResponse.class);
		Mockito.when(mockIndicesClient.create(Mockito.any(CreateIndexRequest.class))).thenReturn(createResp);

		TableDefinition table = TableDefinition.builder()
			.name("p_1")
			.columns(List.of(
					ColumnDefinition.builder().name("ts").type(ColumnType.TIMESTAMP).role(ColumnRole.TIME).build(),
					ColumnDefinition.builder().name("temp").type(ColumnType.FLOAT).build()))
			.build();
		client.createTable(table);

		ArgumentCaptor<CreateIndexRequest> createCaptor = ArgumentCaptor.forClass(CreateIndexRequest.class);
		Mockito.verify(mockIndicesClient, Mockito.times(1)).create(createCaptor.capture());
		Assertions.assertEquals("iot_p_1", createCaptor.getValue().index());

		// 3. addColumns -> putMapping
		PutMappingResponse putResp = Mockito.mock(PutMappingResponse.class);
		Mockito.when(mockIndicesClient.putMapping(Mockito.any(PutMappingRequest.class))).thenReturn(putResp);
		client.addColumns(AddColumnRequest.builder()
			.tableName("p_1")
			.columns(List.of(ColumnDefinition.builder().name("humidity").type(ColumnType.DOUBLE).build()))
			.build());
		ArgumentCaptor<PutMappingRequest> putCaptor = ArgumentCaptor.forClass(PutMappingRequest.class);
		Mockito.verify(mockIndicesClient, Mockito.times(1)).putMapping(putCaptor.capture());
		Assertions.assertEquals(List.of("iot_p_1"), putCaptor.getValue().index());

		// 4. batchInsert -> bulk API (2 chunks)
		BulkResponse okBulkResp = Mockito.mock(BulkResponse.class);
		Mockito.when(okBulkResp.errors()).thenReturn(false);
		Mockito.when(mockEsClient.bulk(Mockito.any(BulkRequest.class))).thenReturn(okBulkResp);

		Map<String, Object> r1 = Map.of("ts", Instant.ofEpochMilli(1700000000000L), "temp", 25.5F);
		Map<String, Object> r2 = Map.of("ts", Instant.ofEpochMilli(1700000001000L), "temp", 26.5F);
		Map<String, Object> r3 = Map.of("ts", Instant.ofEpochMilli(1700000002000L), "temp", 27.5F);
		int inserted = client
			.batchInsert(BatchInsertRequest.builder().tableName("p_1").batchSize(2).rows(List.of(r1, r2, r3)).build());
		Assertions.assertEquals(3, inserted);
		Mockito.verify(mockEsClient, Mockito.times(2)).bulk(Mockito.any(BulkRequest.class));

		// 5. batchInsert error handling
		BulkResponse errBulkResp = Mockito.mock(BulkResponse.class);
		BulkResponseItem errItem = Mockito.mock(BulkResponseItem.class);
		ErrorCause errorCause = Mockito.mock(ErrorCause.class);
		Mockito.when(errorCause.type()).thenReturn("mapper_parsing_exception");
		Mockito.when(errorCause.reason()).thenReturn("failed to parse field");
		Mockito.when(errItem.error()).thenReturn(errorCause);
		Mockito.when(errBulkResp.errors()).thenReturn(true);
		Mockito.when(errBulkResp.items()).thenReturn(List.of(errItem));
		Mockito.when(mockEsClient.bulk(Mockito.any(BulkRequest.class))).thenReturn(errBulkResp);

		Assertions.assertThrows(BizException.class,
				() -> client.batchInsert(BatchInsertRequest.builder().tableName("p_1").rows(List.of(r1)).build()));

		client.close();
		Assertions.assertFalse(client.isOpen());
	}

	@Test
	void testAutoConfigurationCoexistsWithCommonElasticsearch() {
		try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
			context.register(DefaultSslBundleRegistry.class, ElasticsearchAutoConfig.class,
					StorageCoreAutoConfiguration.class, ElasticsearchStorageAutoConfiguration.class);
			context.refresh();

			StorageManager manager = context.getBean(StorageManager.class);
			Assertions.assertTrue(manager.supportsType(StorageType.ELASTICSEARCH));
			ElasticsearchConnectionFactory factory = context.getBean(ElasticsearchConnectionFactory.class);
			Assertions.assertNotNull(factory);

			// Verify custom ES connection still creates cleanly alongside global
			// ElasticsearchAutoConfig
			StorageConfig customCfg = StorageConfig.builder()
				.id("custom-es")
				.type(StorageType.ELASTICSEARCH)
				.endpoint("http://127.0.0.1:9201")
				.username("custom-user")
				.password("custom-pass")
				.build();
			try (ElasticsearchConnection conn = factory.createConnection(customCfg)) {
				Assertions.assertNotNull(conn.documentTemplate());
				Assertions.assertNotNull(conn.indexTemplate());
				Assertions.assertNotNull(conn.searchTemplate());
			}
		}
	}

}
