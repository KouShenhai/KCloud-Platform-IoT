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

package org.laokou.common.storage.hbase;

import org.apache.hadoop.conf.Configuration;
import org.apache.hadoop.hbase.HBaseConfiguration;
import org.apache.hadoop.hbase.HConstants;
import org.apache.hadoop.hbase.client.Connection;
import org.apache.hadoop.hbase.client.ConnectionFactory;
import org.laokou.common.i18n.common.exception.BizException;
import org.laokou.common.storage.model.StorageConfig;

import java.io.IOException;
import java.util.Map;
import java.util.function.Consumer;

/**
 * 自定义 HBase 连接工厂：支持按 {@link StorageConfig} 或自定义 {@link Configuration} 创建隔离的 HBase
 * {@link Connection}，兼容 ZooKeeper 注册中心与 MasterRegistry 直连模式，并透传 {@code hbase.*} /
 * {@code zookeeper.*} / {@code hadoop.*} 扩展配置.
 *
 * @author laokou
 */
public class HBaseConnectionFactory {

	private static final String MASTER_REGISTRY_CLASS = "org.apache.hadoop.hbase.client.MasterRegistry";

	private static final String REGISTRY_IMPL_KEY = "hbase.client.registry.impl";

	private static final String MASTERS_KEY = "hbase.masters";

	/**
	 * 基于 {@link StorageConfig} 构建隔离的 Hadoop/HBase {@link Configuration}.
	 * @param config 数据源配置
	 * @param probeMode true 时收紧重试与超时参数以实现快速连通性探测
	 */
	public Configuration buildConfiguration(StorageConfig config, boolean probeMode) {
		if (config == null) {
			throw new BizException("B_Storage_ConfigNull", "HBase 数据源配置不能为空");
		}
		Configuration conf = HBaseConfiguration.create();
		if (HBaseConfigResolver.isMasterRegistry(config)) {
			conf.set(REGISTRY_IMPL_KEY, MASTER_REGISTRY_CLASS);
			conf.set(MASTERS_KEY, HBaseConfigResolver.resolveMasterAddresses(config));
		}
		else {
			HBaseConfigResolver.ZooKeeperEndpoint zk = HBaseConfigResolver.resolveZooKeeperEndpoint(config);
			conf.set(HConstants.ZOOKEEPER_QUORUM, zk.quorum());
			conf.setInt(HConstants.ZOOKEEPER_CLIENT_PORT, zk.clientPort());
			conf.set(HConstants.ZOOKEEPER_ZNODE_PARENT, zk.znodeParent());
		}

		StorageConfig.PoolConfig pool = config.getEffectivePool();
		int testTimeoutMs = Math.max(1000, pool.getTestTimeoutSeconds() * 1000);
		int rpcTimeoutMs = probeMode ? testTimeoutMs : HBaseConfigResolver.resolveIntOption(config, "rpcTimeoutMs",
				HBaseConfigResolver.DEFAULT_RPC_TIMEOUT_MS);
		int opTimeoutMs = probeMode ? testTimeoutMs : HBaseConfigResolver.resolveIntOption(config, "operationTimeoutMs",
				HBaseConfigResolver.DEFAULT_OPERATION_TIMEOUT_MS);
		int retries = probeMode ? 1 : HBaseConfigResolver.resolveIntOption(config, "retries", 3);
		int zkRecoveryRetry = probeMode ? 1 : HBaseConfigResolver.resolveIntOption(config, "zkRecoveryRetry", 3);

		conf.setInt(HConstants.HBASE_RPC_TIMEOUT_KEY, rpcTimeoutMs);
		conf.setInt(HConstants.HBASE_CLIENT_OPERATION_TIMEOUT, opTimeoutMs);
		conf.setInt(HConstants.HBASE_CLIENT_SCANNER_TIMEOUT_PERIOD, opTimeoutMs);
		conf.setInt(HConstants.HBASE_CLIENT_RETRIES_NUMBER, retries);
		conf.setInt("zookeeper.recovery.retry", zkRecoveryRetry);
		conf.setInt("zookeeper.recovery.retry.intervalmill", probeMode ? 200 : 1000);
		conf.setInt("hbase.client.ipc.pool.size", Math.max(1, HBaseConfigResolver.resolveIntOption(config,
				"ipcPoolSize", Math.min(16, Math.max(2, pool.getMaximumPoolSize() / 2)))));

		// 透传自定义 hbase.* / zookeeper.* / hadoop.* 参数（支持 Kerberos、SASL 等企业级集群特性）
		for (Map.Entry<String, Object> entry : config.getEffectiveProperties().entrySet()) {
			String key = entry.getKey();
			Object val = entry.getValue();
			if (key != null && val != null
					&& (key.startsWith("hbase.") || key.startsWith("zookeeper.") || key.startsWith("hadoop."))) {
				conf.set(key, String.valueOf(val));
			}
		}
		return conf;
	}

	/**
	 * 基于统一存储配置创建 HBase {@link Connection}.
	 */
	public Connection createConnection(StorageConfig config) throws IOException {
		return createConnection(config, false, null);
	}

	/**
	 * 基于统一存储配置创建 HBase {@link Connection}（支持快速探测模式与 {@link Configuration} 定制回调）.
	 */
	public Connection createConnection(StorageConfig config, boolean probeMode, Consumer<Configuration> customizer)
			throws IOException {
		Configuration conf = buildConfiguration(config, probeMode);
		if (customizer != null) {
			customizer.accept(conf);
		}
		return createConnection(conf);
	}

	/**
	 * 基于原生 Hadoop/HBase {@link Configuration} 创建 {@link Connection}.
	 */
	public Connection createConnection(Configuration configuration) throws IOException {
		return ConnectionFactory.createConnection(configuration);
	}

}
