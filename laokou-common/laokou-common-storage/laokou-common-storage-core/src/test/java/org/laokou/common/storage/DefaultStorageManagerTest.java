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

package org.laokou.common.storage;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.laokou.common.i18n.common.exception.BizException;
import org.laokou.common.storage.config.StorageCoreAutoConfiguration;
import org.laokou.common.storage.model.StorageConfig;
import org.laokou.common.storage.model.StorageType;
import org.laokou.common.storage.util.BatchExecutionHelper;
import org.laokou.common.storage.util.IdentifierValidator;
import org.mockito.Mockito;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

import java.util.List;
import java.util.Set;

/**
 * 多数据源管理器与标识符校验单元测试.
 *
 * @author laokou
 */
class DefaultStorageManagerTest {

	@Test
	void testMultiDataSourceLifecycleAndRefresh() {
		StorageClient client1 = Mockito.mock(StorageClient.class);
		Mockito.when(client1.isOpen()).thenReturn(true);
		Mockito.when(client1.getType()).thenReturn(StorageType.MYSQL);

		StorageClient client2 = Mockito.mock(StorageClient.class);
		Mockito.when(client2.isOpen()).thenReturn(true);
		Mockito.when(client2.getType()).thenReturn(StorageType.MYSQL);

		StorageProvider mysqlProvider = Mockito.mock(StorageProvider.class);
		Mockito.when(mysqlProvider.supportedTypes()).thenReturn(Set.of(StorageType.MYSQL));
		Mockito.when(mysqlProvider.createClient(Mockito.any())).thenReturn(client1, client2);

		DefaultStorageManager manager = new DefaultStorageManager(List.of(mysqlProvider));
		Assertions.assertTrue(manager.supportsType("MySQL"));
		Assertions.assertFalse(manager.supportsType(StorageType.ORACLE));

		StorageConfig cfg1 = StorageConfig.builder()
			.id("ds-1")
			.type(StorageType.MYSQL)
			.endpoint("127.0.0.1:3306")
			.dbName("iot")
			.build();

		StorageClient registered = manager.register(cfg1);
		Assertions.assertSame(client1, registered);
		Mockito.verify(client1).open();
		Assertions.assertTrue(manager.contains("ds-1"));
		Assertions.assertSame(client1, manager.getOrRegister(cfg1));

		// 热刷新时打开新客户端并关闭旧客户端
		StorageClient refreshed = manager.refresh(cfg1);
		Assertions.assertSame(client2, refreshed);
		Mockito.verify(client2).open();
		Mockito.verify(client1).close();
		Assertions.assertSame(client2, manager.get("ds-1"));

		manager.remove("ds-1");
		Mockito.verify(client2).close();
		Assertions.assertFalse(manager.contains("ds-1"));
	}

	@Test
	void testRefreshFailureKeepsPreviousClientAlive() {
		StorageClient healthyClient = Mockito.mock(StorageClient.class);
		Mockito.when(healthyClient.isOpen()).thenReturn(true);
		Mockito.when(healthyClient.getType()).thenReturn(StorageType.TDENGINE);

		StorageClient brokenClient = Mockito.mock(StorageClient.class);
		Mockito.doThrow(new BizException("B_Storage_OpenFailed", "connect error")).when(brokenClient).open();

		StorageProvider provider = Mockito.mock(StorageProvider.class);
		Mockito.when(provider.supportedTypes()).thenReturn(Set.of(StorageType.TDENGINE));
		Mockito.when(provider.createClient(Mockito.any())).thenReturn(healthyClient, brokenClient);

		DefaultStorageManager manager = new DefaultStorageManager(List.of(provider));
		StorageConfig cfg = StorageConfig.builder()
			.id("td-1")
			.type(StorageType.TDENGINE)
			.endpoint("127.0.0.1:6041")
			.dbName("iot")
			.build();

		manager.register(cfg);
		Assertions.assertThrows(BizException.class, () -> manager.refresh(cfg));
		Mockito.verify(brokenClient).close();
		Mockito.verify(healthyClient, Mockito.never()).close();
		Assertions.assertSame(healthyClient, manager.get("td-1"));
		manager.close();
		Mockito.verify(healthyClient).close();
	}

	@Test
	void testUnsupportedTypeAndConnectionProbeWithoutId() {
		StorageProvider provider = Mockito.mock(StorageProvider.class);
		Mockito.when(provider.supportedTypes()).thenReturn(Set.of(StorageType.TIMESCALEDB));
		DefaultStorageManager manager = new DefaultStorageManager(List.of(provider));

		StorageConfig probeCfg = StorageConfig.builder()
			.type(StorageType.TIMESCALEDB)
			.endpoint("127.0.0.1:5432")
			.dbName("iot")
			.build();
		manager.testConnection(probeCfg);
		Mockito.verify(provider).testConnection(probeCfg);
		Assertions.assertTrue(manager.getRegisteredSourceIds().isEmpty());

		StorageConfig unknownCfg = StorageConfig.builder()
			.type(StorageType.ORACLE)
			.endpoint("127.0.0.1:1521")
			.dbName("orcl")
			.build();
		Assertions.assertThrows(BizException.class, () -> manager.testConnection(unknownCfg));
	}

	@Test
	void testIdentifierValidatorRejectsSqlInjection() {
		Assertions.assertEquals("device_data_01", IdentifierValidator.requireIdentifier("device_data_01", "表名"));
		Assertions.assertThrows(BizException.class,
				() -> IdentifierValidator.requireIdentifier("device; DROP TABLE users;--", "表名"));
		Assertions.assertThrows(BizException.class, () -> IdentifierValidator.requirePath("root.iot..bad", "设备路径"));
	}

	@Test
	void testSpringAutoConfigurationCollectsProviders() {
		StorageProvider customProvider = Mockito.mock(StorageProvider.class);
		Mockito.when(customProvider.supportedTypes()).thenReturn(Set.of(StorageType.MYSQL));
		try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
			context.registerBean("customProvider", StorageProvider.class, () -> customProvider);
			context.register(StorageCoreAutoConfiguration.class);
			context.refresh();
			StorageManager manager = context.getBean(StorageManager.class);
			Assertions.assertTrue(manager.supportsType(StorageType.MYSQL));
			Assertions.assertFalse(manager.supportsType(StorageType.ORACLE));
		}
	}

	@Test
	void testBatchExecutionHelperParallelVirtualThreads() {
		List<Integer> items = List.of(1, 2, 3, 4, 5, 6, 7, 8, 9, 10);
		List<List<Integer>> chunks = BatchExecutionHelper.partition(items, 2);
		Assertions.assertEquals(5, chunks.size());

		int total = BatchExecutionHelper.executeChunks(chunks, 4, List::size);
		Assertions.assertEquals(10, total);
	}

}
