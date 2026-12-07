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

package org.laokou.common.storage.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 统一存储数据源配置.
 *
 * @author laokou
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class StorageConfig {

	/**
	 * 数据源唯一标识（用于多数据源管理）.
	 */
	private String id;

	/**
	 * 数据源名称.
	 */
	private String name;

	// @formatter:off
	/**
	 * 数据源类型（mysql / timescaledb / oracle / sqlserver / tdengine / iotdb / iotdb-table / iotdb-tree / elasticsearch / influxdb / mongodb / clickhouse / doris / hbase）.
	 */
	// @formatter:on
	private String type;

	/**
	 * 连接地址（支持 host:port、多节点 host1:port1,host2:port2、HTTP/HTTPS URL 或完整 JDBC URL）.
	 */
	private String endpoint;

	/**
	 * 数据库名 / ServiceName / SID / IoTDB Database / Elasticsearch 索引前缀 / InfluxDB Bucket（支持
	 * org/bucket）.
	 */
	private String dbName;

	/**
	 * 用户名.
	 */
	private String username;

	/**
	 * 密码.
	 */
	private String password;

	/**
	 * 连接池配置.
	 */
	@Builder.Default
	private PoolConfig pool = new PoolConfig();

	/**
	 * 数据源扩展参数（如 schema、timezone、protocol、connectMode、model 等）.
	 */
	@Builder.Default
	private Map<String, Object> properties = new LinkedHashMap<>();

	public PoolConfig getEffectivePool() {
		return pool != null ? pool : new PoolConfig();
	}

	public Map<String, Object> getEffectiveProperties() {
		return properties != null ? properties : Collections.emptyMap();
	}

	public String getPropertyAsString(String key, String defaultValue) {
		Object value = getEffectiveProperties().get(key);
		if (value == null) {
			return defaultValue;
		}
		String str = String.valueOf(value).trim();
		return str.isEmpty() ? defaultValue : str;
	}

	public boolean getPropertyAsBoolean(String key, boolean defaultValue) {
		Object value = getEffectiveProperties().get(key);
		if (value == null) {
			return defaultValue;
		}
		if (value instanceof Boolean boolVal) {
			return boolVal;
		}
		return Boolean.parseBoolean(String.valueOf(value).trim());
	}

	public int getPropertyAsInt(String key, int defaultValue) {
		Object value = getEffectiveProperties().get(key);
		if (value == null) {
			return defaultValue;
		}
		if (value instanceof Number numVal) {
			return numVal.intValue();
		}
		try {
			return Integer.parseInt(String.valueOf(value).trim());
		}
		catch (NumberFormatException ex) {
			return defaultValue;
		}
	}

	@Data
	@Builder(toBuilder = true)
	@NoArgsConstructor
	@AllArgsConstructor
	public static class PoolConfig {

		/**
		 * 最小空闲连接数.
		 */
		@Builder.Default
		private int minimumIdle = 4;

		/**
		 * 最大连接数（高并发写入场景建议按并发度调大）.
		 */
		@Builder.Default
		private int maximumPoolSize = 32;

		/**
		 * 获取连接超时时间（毫秒）.
		 */
		@Builder.Default
		private long connectionTimeoutMs = 10000L;

		/**
		 * 空闲连接存活时间（毫秒）.
		 */
		@Builder.Default
		private long idleTimeoutMs = 300000L;

		/**
		 * 连接最大生命周期（毫秒）.
		 */
		@Builder.Default
		private long maxLifetimeMs = 900000L;

		/**
		 * 连接保活间隔（毫秒）.
		 */
		@Builder.Default
		private long keepaliveTimeMs = 60000L;

		/**
		 * 测试连接超时时间（秒）.
		 */
		@Builder.Default
		private int testTimeoutSeconds = 5;

	}

}
