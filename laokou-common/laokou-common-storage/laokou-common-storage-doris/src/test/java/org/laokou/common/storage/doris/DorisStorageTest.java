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

package org.laokou.common.storage.doris;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.laokou.common.i18n.common.exception.BizException;
import org.laokou.common.storage.StorageManager;
import org.laokou.common.storage.config.StorageCoreAutoConfiguration;
import org.laokou.common.storage.doris.config.DorisStorageAutoConfiguration;
import org.laokou.common.storage.model.AddColumnRequest;
import org.laokou.common.storage.model.ColumnDefinition;
import org.laokou.common.storage.model.ColumnRole;
import org.laokou.common.storage.model.ColumnType;
import org.laokou.common.storage.model.StorageConfig;
import org.laokou.common.storage.model.StorageType;
import org.laokou.common.storage.model.TableDefinition;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.GZIPInputStream;

/**
 * Apache Doris 存储模块单元测试：覆盖 OLAP 建表/扩列方言、FE 307 → BE 200 Stream Load 完整重定向链路与自动装配.
 *
 * @author laokou
 */
class DorisStorageTest {

	@Test
	void testDorisDialectJdbcUrlAndOlapDdl() {
		DorisDialect dialect = new DorisDialect();
		StorageConfig cfg = StorageConfig.builder()
			.id("doris-1")
			.type(StorageType.DORIS)
			.endpoint("127.0.0.1?httpPort=8030&timezone=Asia/Shanghai")
			.dbName("iot_db")
			.username("root")
			.password("")
			.build();

		String jdbcUrl = dialect.buildJdbcUrl(cfg);
		Assertions.assertTrue(jdbcUrl.startsWith("jdbc:mysql://127.0.0.1:9030/iot_db?"));
		Assertions.assertEquals("http://127.0.0.1:8030/api/iot_db/p_1001/_stream_load",
				DorisStreamLoadClient.resolveStreamLoadUrl(cfg, "p_1001"));

		// DUPLICATE KEY model: Key columns (ts + TAGs) must be ordered first
		TableDefinition table = TableDefinition.builder()
			.name("p_1001")
			.comment("传感器数据表")
			.timeColumn("ts")
			.tags(List.of(
					ColumnDefinition.builder()
						.name("device_sn")
						.type(ColumnType.VARCHAR)
						.length(64)
						.role(ColumnRole.TAG)
						.nullable(false)
						.build(),
					ColumnDefinition.builder()
						.name("device_id")
						.type(ColumnType.BIGINT)
						.role(ColumnRole.TAG)
						.nullable(false)
						.build()))
			.columns(
					List.of(ColumnDefinition.builder().name("temperature").type(ColumnType.FLOAT).comment("温度").build(),
							ColumnDefinition.builder()
								.name("ts")
								.type(ColumnType.TIMESTAMP)
								.role(ColumnRole.TIME)
								.nullable(false)
								.build(),
							ColumnDefinition.builder().name("payload").type(ColumnType.JSON).build()))
			.properties(Map.of("replicationNum", 1, "autoPartition", true))
			.build();

		List<String> createSqls = dialect.buildCreateTableSql(table);
		Assertions.assertEquals(1, createSqls.size());
		String ddl = createSqls.get(0);
		// ts, device_sn, device_id must precede temperature & payload
		int tsIdx = ddl.indexOf("`ts` DATETIME(3)");
		int snIdx = ddl.indexOf("`device_sn` VARCHAR(64)");
		int tempIdx = ddl.indexOf("`temperature` FLOAT");
		Assertions.assertTrue(tsIdx > 0 && snIdx > tsIdx && tempIdx > snIdx);
		Assertions.assertTrue(ddl.contains("ENGINE = OLAP DUPLICATE KEY(`ts`, `device_sn`, `device_id`)"));
		Assertions.assertTrue(ddl.contains("AUTO PARTITION BY RANGE (date_trunc(`ts`, 'day')) ()"));
		Assertions.assertTrue(ddl.contains("DISTRIBUTED BY HASH(`device_sn`) BUCKETS AUTO"));
		Assertions.assertTrue(ddl.contains("PROPERTIES (\"replication_num\" = \"1\")"));

		// UNIQUE KEY model when primaryKey is specified
		TableDefinition uniqueTable = TableDefinition.builder()
			.name("device_latest")
			.columns(List.of(ColumnDefinition.builder().name("value").type(ColumnType.DOUBLE).build(),
					ColumnDefinition.builder()
						.name("device_id")
						.type(ColumnType.BIGINT)
						.primaryKey(true)
						.nullable(false)
						.build()))
			.properties(Map.of("buckets", 8))
			.build();
		String uniqueDdl = dialect.buildCreateTableSql(uniqueTable).get(0);
		Assertions.assertTrue(uniqueDdl.contains("UNIQUE KEY(`device_id`)"));
		Assertions.assertTrue(uniqueDdl.contains("DISTRIBUTED BY HASH(`device_id`) BUCKETS 8"));

		// Add column DDL
		List<String> alterSqls = dialect.buildAddColumnsSql(AddColumnRequest.builder()
			.tableName("p_1001")
			.columns(List.of(ColumnDefinition.builder().name("humidity").type(ColumnType.DOUBLE).comment("湿度").build()))
			.build());
		Assertions.assertEquals(1, alterSqls.size());
		Assertions.assertEquals("ALTER TABLE `p_1001` ADD COLUMN `humidity` DOUBLE NULL COMMENT '湿度'",
				alterSqls.get(0));
	}

	@Test
	void testStreamLoadHandlesFe307RedirectWithAuthAndGzip() throws IOException {
		AtomicReference<String> receivedAuth = new AtomicReference<>();
		AtomicReference<String> receivedBody = new AtomicReference<>();
		AtomicReference<String> receivedFormat = new AtomicReference<>();

		// Simulated BE HTTP server
		HttpServer beServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		beServer.createContext("/api/iot_db/p_1/_stream_load", exchange -> {
			receivedAuth.set(exchange.getRequestHeaders().getFirst("Authorization"));
			receivedFormat.set(exchange.getRequestHeaders().getFirst("format"));
			byte[] raw = exchange.getRequestBody().readAllBytes();
			String compress = exchange.getRequestHeaders().getFirst("compress_type");
			if ("gz".equalsIgnoreCase(compress)) {
				try (GZIPInputStream gzis = new GZIPInputStream(new ByteArrayInputStream(raw))) {
					receivedBody.set(new String(gzis.readAllBytes(), StandardCharsets.UTF_8));
				}
			}
			else {
				receivedBody.set(new String(raw, StandardCharsets.UTF_8));
			}
			byte[] resp = "{\"Status\":\"Success\",\"Message\":\"OK\",\"NumberLoadedRows\":2}"
				.getBytes(StandardCharsets.UTF_8);
			exchange.getResponseHeaders().add("Content-Type", "application/json");
			exchange.sendResponseHeaders(200, resp.length);
			exchange.getResponseBody().write(resp);
			exchange.close();
		});
		beServer.start();
		int bePort = beServer.getAddress().getPort();

		// Simulated FE HTTP server returning 307 redirect to BE
		HttpServer feServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		feServer.createContext("/api/iot_db/p_1/_stream_load", exchange -> {
			exchange.getRequestBody().readAllBytes();
			exchange.getResponseHeaders()
				.add("Location", "http://127.0.0.1:" + bePort + "/api/iot_db/p_1/_stream_load");
			exchange.sendResponseHeaders(307, -1);
			exchange.close();
		});
		feServer.createContext("/api/iot_db/p_fail/_stream_load", exchange -> {
			exchange.getRequestBody().readAllBytes();
			byte[] resp = "{\"Status\":\"Fail\",\"Message\":\"too many filtered rows\"}"
				.getBytes(StandardCharsets.UTF_8);
			exchange.sendResponseHeaders(200, resp.length);
			exchange.getResponseBody().write(resp);
			exchange.close();
		});
		feServer.start();
		int fePort = feServer.getAddress().getPort();

		try {
			StorageConfig cfg = StorageConfig.builder()
				.id("doris-test")
				.type(StorageType.DORIS)
				.endpoint("127.0.0.1:9030")
				.dbName("iot_db")
				.username("root")
				.password("laokou123")
				.properties(Map.of("httpPort", fePort, "gzip", true, "timezone", "UTC"))
				.build();

			DorisStreamLoadClient streamClient = new DorisStreamLoadClient(5000L);
			Map<String, Object> r1 = new LinkedHashMap<>();
			r1.put("ts", Instant.parse("2026-12-07T08:00:00.123Z"));
			r1.put("device_sn", "D-1");
			r1.put("temp", 25.5F);
			Map<String, Object> r2 = new LinkedHashMap<>();
			r2.put("ts", Instant.parse("2026-12-07T08:00:01.000Z"));
			r2.put("device_sn", "D-2");
			r2.put("temp", 26.5F);

			int loaded = streamClient.loadChunk(cfg, "p_1", List.of("ts", "device_sn", "temp"), List.of(r1, r2),
					Map.of(), Map.of());
			Assertions.assertEquals(2, loaded);
			Assertions.assertNotNull(receivedAuth.get());
			Assertions.assertTrue(receivedAuth.get().startsWith("Basic "));
			Assertions.assertEquals("json", receivedFormat.get());
			Assertions.assertTrue(receivedBody.get().contains("\"ts\":\"2026-12-07 08:00:00.123\""));
			Assertions.assertTrue(receivedBody.get().contains("\"device_sn\":\"D-2\""));

			// Fail status throws BizException
			Assertions.assertThrows(BizException.class, () -> streamClient.loadChunk(cfg, "p_fail",
					List.of("ts", "device_sn", "temp"), List.of(r1), Map.of(), Map.of()));
		}
		finally {
			feServer.stop(0);
			beServer.stop(0);
		}
	}

	@Test
	void testAutoConfigurationRegistersDorisProvider() {
		try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
			context.register(StorageCoreAutoConfiguration.class, DorisStorageAutoConfiguration.class);
			context.refresh();
			StorageManager manager = context.getBean(StorageManager.class);
			Assertions.assertTrue(manager.supportsType(StorageType.DORIS));
		}
	}

}
