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

import org.laokou.common.i18n.common.exception.BizException;
import org.laokou.common.storage.model.StorageConfig;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * ClickHouse 配置解析器：负责解析单/多节点 HTTP(S) 地址、数据库名、集群名、压缩、异步写入与超时参数.
 *
 * @author laokou
 */
public final class ClickHouseConfigResolver {

	public static final int DEFAULT_HTTP_PORT = 8123;

	public static final int DEFAULT_HTTPS_PORT = 8443;

	public static final String DEFAULT_DATABASE = "default";

	public static final String DEFAULT_USERNAME = "default";

	public static final long DEFAULT_SOCKET_TIMEOUT_MS = 60000L;

	private ClickHouseConfigResolver() {
	}

	/**
	 * 解析 ClickHouse HTTP/HTTPS 端点列表（支持 host:8123、host、http(s)://host:port、多节点逗号分隔及
	 * jdbc:clickhouse:// 前缀自动剥离）.
	 */
	public static List<String> resolveEndpoints(StorageConfig config) {
		if (config == null || config.getEndpoint() == null || config.getEndpoint().isBlank()) {
			throw new BizException("B_Storage_EndpointEmpty", "ClickHouse 连接地址不能为空");
		}
		String raw = config.getEndpoint().trim();
		int queryIdx = raw.indexOf('?');
		if (queryIdx >= 0) {
			raw = raw.substring(0, queryIdx);
		}
		if (raw.toLowerCase(Locale.ROOT).startsWith("jdbc:clickhouse://")) {
			raw = raw.substring("jdbc:clickhouse://".length());
		}
		else if (raw.toLowerCase(Locale.ROOT).startsWith("jdbc:ch://")) {
			raw = raw.substring("jdbc:ch://".length());
		}
		String defaultScheme = resolveDefaultScheme(config);
		List<String> endpoints = new ArrayList<>();
		for (String part : raw.split(",")) {
			String item = part.trim();
			if (item.isEmpty()) {
				continue;
			}
			String lower = item.toLowerCase(Locale.ROOT);
			if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
				item = defaultScheme + "://" + item;
			}
			URI uri;
			try {
				uri = URI.create(item);
			}
			catch (IllegalArgumentException ex) {
				throw new BizException("B_Storage_InvalidEndpoint", "非法的 ClickHouse 节点地址：" + part, ex);
			}
			String host = uri.getHost();
			if (host == null || host.isBlank()) {
				throw new BizException("B_Storage_InvalidEndpoint", "非法的 ClickHouse 节点地址：" + part);
			}
			String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
			int defaultPort = "https".equals(scheme) ? DEFAULT_HTTPS_PORT : DEFAULT_HTTP_PORT;
			int port = uri.getPort() > 0 ? uri.getPort() : defaultPort;
			endpoints.add(scheme + "://" + host + ":" + port);
		}
		if (endpoints.isEmpty()) {
			throw new BizException("B_Storage_EndpointEmpty", "未解析出有效的 ClickHouse 节点地址");
		}
		return endpoints;
	}

	public static Map<String, String> resolveQueryParams(String endpoint) {
		if (endpoint == null || !endpoint.contains("?")) {
			return Map.of();
		}
		Map<String, String> params = new LinkedHashMap<>();
		String query = endpoint.substring(endpoint.indexOf('?') + 1);
		for (String pair : query.split("&")) {
			if (pair.isBlank()) {
				continue;
			}
			int eqIdx = pair.indexOf('=');
			if (eqIdx > 0) {
				String key = URLDecoder.decode(pair.substring(0, eqIdx).trim(), StandardCharsets.UTF_8);
				String val = URLDecoder.decode(pair.substring(eqIdx + 1).trim(), StandardCharsets.UTF_8);
				if (!key.isEmpty() && !val.isEmpty()) {
					params.put(key, val);
				}
			}
		}
		return params;
	}

	public static String resolveOption(StorageConfig config, String key, String defaultValue) {
		if (config == null) {
			return defaultValue;
		}
		String propVal = config.getPropertyAsString(key, null);
		if (propVal != null) {
			return propVal;
		}
		String queryVal = resolveQueryParams(config.getEndpoint()).get(key);
		if (queryVal != null && !queryVal.isBlank()) {
			return queryVal.trim();
		}
		return defaultValue;
	}

	public static boolean resolveBooleanOption(StorageConfig config, String key, boolean defaultValue) {
		String val = resolveOption(config, key, null);
		return val != null ? Boolean.parseBoolean(val) : defaultValue;
	}

	public static int resolveIntOption(StorageConfig config, String key, int defaultValue) {
		String val = resolveOption(config, key, null);
		if (val == null) {
			return defaultValue;
		}
		try {
			return Integer.parseInt(val.trim());
		}
		catch (NumberFormatException ex) {
			return defaultValue;
		}
	}

	public static long resolveLongOption(StorageConfig config, String key, long defaultValue) {
		String val = resolveOption(config, key, null);
		if (val == null) {
			return defaultValue;
		}
		try {
			return Long.parseLong(val.trim());
		}
		catch (NumberFormatException ex) {
			return defaultValue;
		}
	}

	public static String resolveDatabase(StorageConfig config) {
		if (config != null && config.getDbName() != null && !config.getDbName().isBlank()) {
			return config.getDbName().trim();
		}
		String optDb = resolveOption(config, "database", null);
		if (optDb != null) {
			return optDb;
		}
		return DEFAULT_DATABASE;
	}

	public static String resolveUsername(StorageConfig config) {
		if (config != null && config.getUsername() != null && !config.getUsername().isBlank()) {
			return config.getUsername().trim();
		}
		return DEFAULT_USERNAME;
	}

	public static String resolvePassword(StorageConfig config) {
		return (config != null && config.getPassword() != null) ? config.getPassword() : "";
	}

	public static String resolveCluster(StorageConfig config) {
		return resolveOption(config, "cluster", null);
	}

	public static boolean resolveCompress(StorageConfig config) {
		return resolveBooleanOption(config, "compress", true);
	}

	public static boolean resolveAsyncInsert(StorageConfig config, Map<String, Object> requestProps) {
		if (requestProps != null && requestProps.get("asyncInsert") != null) {
			return Boolean.parseBoolean(String.valueOf(requestProps.get("asyncInsert")).trim());
		}
		return resolveBooleanOption(config, "asyncInsert", false);
	}

	public static boolean resolveWaitForAsyncInsert(StorageConfig config, Map<String, Object> requestProps) {
		if (requestProps != null && requestProps.get("waitForAsyncInsert") != null) {
			return Boolean.parseBoolean(String.valueOf(requestProps.get("waitForAsyncInsert")).trim());
		}
		return resolveBooleanOption(config, "waitForAsyncInsert", true);
	}

	public static long resolveSocketTimeoutMs(StorageConfig config) {
		return Math.max(1000L, resolveLongOption(config, "socketTimeoutMs", DEFAULT_SOCKET_TIMEOUT_MS));
	}

	private static String resolveDefaultScheme(StorageConfig config) {
		String protocol = resolveOption(config, "protocol", null);
		if ("https".equalsIgnoreCase(protocol) || resolveBooleanOption(config, "ssl", false)) {
			return "https";
		}
		return "http";
	}

}
