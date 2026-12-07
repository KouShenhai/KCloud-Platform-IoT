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
import com.mongodb.MongoClientSettings;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import org.laokou.common.i18n.common.exception.BizException;
import org.laokou.common.storage.model.StorageConfig;

import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * 自定义 MongoDB 连接工厂：支持基于 {@link StorageConfig} 或自定义连接串创建完全隔离的 {@link MongoClient}.
 *
 * @author laokou
 */
public class MongoDBConnectionFactory {

	/**
	 * 基于统一存储配置创建隔离的 {@link MongoClient}.
	 */
	public MongoClient createClient(StorageConfig config) {
		return createClient(config, null);
	}

	/**
	 * 基于统一存储配置及自定义 {@link MongoClientSettings.Builder} 回调创建 {@link MongoClient}.
	 */
	public MongoClient createClient(StorageConfig config, Consumer<MongoClientSettings.Builder> customizer) {
		if (config == null) {
			throw new BizException("B_Storage_ConfigNull", "MongoDB 数据源配置不能为空");
		}
		ConnectionString connectionString = MongoDBConfigResolver.resolveConnectionString(config);
		StorageConfig.PoolConfig pool = config.getEffectivePool();
		long connectTimeoutMs = Math.max(1000L, pool.getConnectionTimeoutMs());
		long socketTimeoutMs = MongoDBConfigResolver.resolveSocketTimeoutMs(config);

		MongoClientSettings.Builder builder = MongoClientSettings.builder()
			.applyConnectionString(connectionString)
			.writeConcern(MongoDBConfigResolver.resolveWriteConcern(config))
			.applyToConnectionPoolSettings(poolBuilder -> poolBuilder.minSize(Math.max(0, pool.getMinimumIdle()))
				.maxSize(Math.max(1, pool.getMaximumPoolSize()))
				.maxWaitTime(connectTimeoutMs, TimeUnit.MILLISECONDS)
				.maxConnectionIdleTime(Math.max(0L, pool.getIdleTimeoutMs()), TimeUnit.MILLISECONDS)
				.maxConnectionLifeTime(Math.max(0L, pool.getMaxLifetimeMs()), TimeUnit.MILLISECONDS))
			.applyToSocketSettings(socketBuilder -> socketBuilder
				.connectTimeout((int) Math.min(Integer.MAX_VALUE, connectTimeoutMs), TimeUnit.MILLISECONDS)
				.readTimeout((int) Math.min(Integer.MAX_VALUE, socketTimeoutMs), TimeUnit.MILLISECONDS))
			.applyToClusterSettings(
					clusterBuilder -> clusterBuilder.serverSelectionTimeout(connectTimeoutMs, TimeUnit.MILLISECONDS));

		if (customizer != null) {
			customizer.accept(builder);
		}
		return MongoClients.create(builder.build());
	}

	/**
	 * 基于标准 MongoDB 连接串快捷创建 {@link MongoClient}.
	 */
	public MongoClient createClient(String connectionString) {
		if (connectionString == null || connectionString.isBlank()) {
			throw new BizException("B_Storage_EndpointEmpty", "MongoDB 连接串不能为空");
		}
		return MongoClients.create(new ConnectionString(connectionString.trim()));
	}

}
