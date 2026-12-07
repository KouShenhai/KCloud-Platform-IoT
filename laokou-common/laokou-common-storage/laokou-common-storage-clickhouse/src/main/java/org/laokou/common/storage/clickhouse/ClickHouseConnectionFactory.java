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
import org.laokou.common.i18n.common.exception.BizException;
import org.laokou.common.storage.model.StorageConfig;

import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.function.Consumer;

/**
 * 自定义 ClickHouse 连接工厂：基于官方 Java Client v2（{@link Client}）创建隔离的高并发连接池实例.
 *
 * @author laokou
 */
public class ClickHouseConnectionFactory {

	/**
	 * 基于统一存储配置创建 {@link Client}（使用配置中指定的默认数据库）.
	 */
	public Client createClient(StorageConfig config) {
		return createClient(config, ClickHouseConfigResolver.resolveDatabase(config), null);
	}

	/**
	 * 基于统一存储配置与指定默认库、自定义回调创建 {@link Client}.
	 */
	public Client createClient(StorageConfig config, String database, Consumer<Client.Builder> customizer) {
		if (config == null) {
			throw new BizException("B_Storage_ConfigNull", "ClickHouse 数据源配置不能为空");
		}
		List<String> endpoints = ClickHouseConfigResolver.resolveEndpoints(config);
		StorageConfig.PoolConfig pool = config.getEffectivePool();
		boolean compress = ClickHouseConfigResolver.resolveCompress(config);

		Client.Builder builder = new Client.Builder();
		for (String endpoint : endpoints) {
			builder.addEndpoint(endpoint);
		}
		String accessToken = ClickHouseConfigResolver.resolveOption(config, "accessToken", null);
		if (accessToken != null && !accessToken.isBlank()) {
			builder.setAccessToken(accessToken);
		}
		else {
			builder.setUsername(ClickHouseConfigResolver.resolveUsername(config))
				.setPassword(ClickHouseConfigResolver.resolvePassword(config));
		}
		if (database != null && !database.isBlank()) {
			builder.setDefaultDatabase(database.trim());
		}
		builder.enableConnectionPool(true)
			.setMaxConnections(Math.max(1, pool.getMaximumPoolSize()))
			.setConnectTimeout(Math.max(1000L, pool.getConnectionTimeoutMs()), ChronoUnit.MILLIS)
			.setSocketTimeout(ClickHouseConfigResolver.resolveSocketTimeoutMs(config), ChronoUnit.MILLIS)
			.setKeepAliveTimeout(Math.max(5000L, pool.getKeepaliveTimeMs()), ChronoUnit.MILLIS)
			.setConnectionTTL(Math.max(60000L, pool.getMaxLifetimeMs()), ChronoUnit.MILLIS)
			.compressClientRequest(compress)
			.compressServerResponse(compress)
			.setMaxRetries(Math.max(0, ClickHouseConfigResolver.resolveIntOption(config, "maxRetries", 3)));

		String timezone = ClickHouseConfigResolver.resolveOption(config, "timezone", null);
		if (timezone != null && !timezone.isBlank()) {
			builder.useTimeZone(timezone);
		}
		if (customizer != null) {
			customizer.accept(builder);
		}
		return builder.build();
	}

}
