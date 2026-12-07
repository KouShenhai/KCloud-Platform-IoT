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
import com.mongodb.WriteConcern;
import com.mongodb.client.model.TimeSeriesGranularity;
import org.laokou.common.i18n.common.exception.BizException;
import org.laokou.common.storage.model.StorageConfig;
import org.laokou.common.storage.model.TableDefinition;
import org.laokou.common.storage.model.TableType;

import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * MongoDB 配置解析器：负责解析标准/自定义连接串、数据库名、认证库、时序集合参数与写入确认级别.
 *
 * @author laokou
 */
public final class MongoDBConfigResolver {

	public static final int DEFAULT_PORT = 27017;

	public static final String DEFAULT_DATABASE = "default";

	public static final String DEFAULT_AUTH_SOURCE = "admin";

	public static final long DEFAULT_SOCKET_TIMEOUT_MS = 30000L;

	private MongoDBConfigResolver() {
	}

	/**
	 * 构建标准 MongoDB {@link ConnectionString}：
	 * <ul>
	 * <li>若 endpoint 已以 {@code mongodb://} 或 {@code mongodb+srv://} 开头则直接复用（必要时自动补齐凭据与
	 * authSource）；</li>
	 * <li>否则支持单节点（{@code 127.0.0.1:27017}、{@code 127.0.0.1}）与副本集多节点（{@code h1:27017,h2:27017}）。</li>
	 * </ul>
	 */
	public static ConnectionString resolveConnectionString(StorageConfig config) {
		if (config == null || config.getEndpoint() == null || config.getEndpoint().isBlank()) {
			throw new BizException("B_Storage_EndpointEmpty", "MongoDB 连接地址不能为空");
		}
		String raw = config.getEndpoint().trim();
		String lower = raw.toLowerCase(Locale.ROOT);
		String uri;
		if (lower.startsWith("mongodb://") || lower.startsWith("mongodb+srv://")) {
			uri = injectCredentialsIfMissing(raw, config);
		}
		else {
			uri = buildUriFromHostEndpoint(raw, config);
		}
		try {
			return new ConnectionString(uri);
		}
		catch (IllegalArgumentException ex) {
			throw new BizException("B_Storage_InvalidEndpoint", "非法的 MongoDB 连接地址：" + config.getEndpoint(), ex);
		}
	}

	/**
	 * 解析数据库名（优先级：config.dbName > 连接串中的 database > 默认值 "default"）.
	 */
	public static String resolveDatabaseName(StorageConfig config) {
		if (config != null && config.getDbName() != null && !config.getDbName().isBlank()) {
			return config.getDbName().trim();
		}
		ConnectionString cs = resolveConnectionString(config);
		if (cs.getDatabase() != null && !cs.getDatabase().isBlank()) {
			return cs.getDatabase();
		}
		return DEFAULT_DATABASE;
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

	/**
	 * 判断是否启用 MongoDB 5.0+ 时序集合（Time Series Collection）.
	 */
	public static boolean isTimeSeriesCollection(TableDefinition table, StorageConfig config) {
		if (table != null) {
			Object prop = table.getEffectiveProperties().get("timeSeries");
			if (prop != null) {
				return Boolean.parseBoolean(String.valueOf(prop).trim());
			}
			if (table.getEffectiveTableType() == TableType.HYPERTABLE) {
				return true;
			}
		}
		return resolveBooleanOption(config, "timeSeries", false);
	}

	public static TimeSeriesGranularity resolveGranularity(TableDefinition table, StorageConfig config) {
		Object prop = table != null ? table.getEffectiveProperties().get("granularity") : null;
		String raw = prop != null ? String.valueOf(prop).trim() : resolveOption(config, "granularity", "seconds");
		if (raw == null || raw.isBlank()) {
			return TimeSeriesGranularity.SECONDS;
		}
		return switch (raw.trim().toLowerCase(Locale.ROOT)) {
			case "minutes", "minute" -> TimeSeriesGranularity.MINUTES;
			case "hours", "hour" -> TimeSeriesGranularity.HOURS;
			default -> TimeSeriesGranularity.SECONDS;
		};
	}

	public static long resolveExpireAfterSeconds(TableDefinition table, StorageConfig config) {
		if (table != null && table.getEffectiveProperties().get("expireAfterSeconds") != null) {
			Object val = table.getEffectiveProperties().get("expireAfterSeconds");
			if (val instanceof Number num) {
				return Math.max(0L, num.longValue());
			}
			try {
				return Math.max(0L, Long.parseLong(String.valueOf(val).trim()));
			}
			catch (NumberFormatException ex) {
				return 0L;
			}
		}
		return Math.max(0L, resolveLongOption(config, "expireAfterSeconds", 0L));
	}

	public static boolean resolveOrdered(StorageConfig config, Map<String, Object> requestProps) {
		if (requestProps != null && requestProps.get("ordered") != null) {
			return Boolean.parseBoolean(String.valueOf(requestProps.get("ordered")).trim());
		}
		return resolveBooleanOption(config, "ordered", false);
	}

	public static WriteConcern resolveWriteConcern(StorageConfig config) {
		String raw = resolveOption(config, "writeConcern", "w1");
		if (raw == null || raw.isBlank()) {
			return WriteConcern.W1;
		}
		return switch (raw.trim().toLowerCase(Locale.ROOT)) {
			case "majority" -> WriteConcern.MAJORITY;
			case "unacknowledged", "w0" -> WriteConcern.UNACKNOWLEDGED;
			case "acknowledged" -> WriteConcern.ACKNOWLEDGED;
			case "journaled" -> WriteConcern.JOURNALED;
			default -> WriteConcern.W1;
		};
	}

	public static long resolveSocketTimeoutMs(StorageConfig config) {
		return Math.max(1000L, resolveLongOption(config, "socketTimeoutMs", DEFAULT_SOCKET_TIMEOUT_MS));
	}

	private static String buildUriFromHostEndpoint(String rawEndpoint, StorageConfig config) {
		String hostPart = rawEndpoint;
		String rawQuery = "";
		int queryIdx = rawEndpoint.indexOf('?');
		if (queryIdx >= 0) {
			hostPart = rawEndpoint.substring(0, queryIdx);
			rawQuery = rawEndpoint.substring(queryIdx + 1);
		}
		int slashIdx = hostPart.indexOf('/');
		String pathDb = null;
		if (slashIdx >= 0) {
			pathDb = hostPart.substring(slashIdx + 1).trim();
			hostPart = hostPart.substring(0, slashIdx);
		}
		List<String> nodes = new ArrayList<>();
		for (String part : hostPart.split(",")) {
			String node = part.trim();
			if (node.isEmpty()) {
				continue;
			}
			if (!node.contains(":")) {
				node = node + ":" + DEFAULT_PORT;
			}
			nodes.add(node);
		}
		if (nodes.isEmpty()) {
			throw new BizException("B_Storage_EndpointEmpty", "未解析出有效的 MongoDB 节点地址");
		}
		StringBuilder uri = new StringBuilder("mongodb://");
		boolean hasAuth = config.getUsername() != null && !config.getUsername().isBlank();
		if (hasAuth) {
			uri.append(urlEncode(config.getUsername().trim()));
			if (config.getPassword() != null) {
				uri.append(":").append(urlEncode(config.getPassword()));
			}
			uri.append("@");
		}
		uri.append(String.join(",", nodes));
		String db = (config.getDbName() != null && !config.getDbName().isBlank()) ? config.getDbName().trim() : pathDb;
		if (db != null && !db.isBlank()) {
			uri.append("/").append(urlEncode(db));
		}
		else {
			uri.append("/");
		}

		// 保留标准 MongoDB 连接串参数（过滤自定义扩展参数）
		Map<String, String> mongoQuery = new LinkedHashMap<>();
		if (!rawQuery.isBlank()) {
			for (Map.Entry<String, String> entry : resolveQueryParams("?" + rawQuery).entrySet()) {
				if (isStandardMongoQueryParam(entry.getKey())) {
					mongoQuery.put(entry.getKey(), entry.getValue());
				}
			}
		}
		if (hasAuth && !mongoQuery.containsKey("authSource")) {
			mongoQuery.put("authSource", resolveOption(config, "authSource", DEFAULT_AUTH_SOURCE));
		}
		String replicaSet = config.getPropertyAsString("replicaSet", null);
		if (replicaSet != null && !mongoQuery.containsKey("replicaSet")) {
			mongoQuery.put("replicaSet", replicaSet);
		}
		if (!mongoQuery.isEmpty()) {
			uri.append("?");
			boolean first = true;
			for (Map.Entry<String, String> entry : mongoQuery.entrySet()) {
				if (!first) {
					uri.append("&");
				}
				uri.append(urlEncode(entry.getKey())).append("=").append(urlEncode(entry.getValue()));
				first = false;
			}
		}
		return uri.toString();
	}

	private static String injectCredentialsIfMissing(String uri, StorageConfig config) {
		int schemeEnd = uri.indexOf("://") + 3;
		int slashIdx = uri.indexOf('/', schemeEnd);
		int authorityEnd = slashIdx >= 0 ? slashIdx : uri.length();
		String authority = uri.substring(schemeEnd, authorityEnd);
		if (authority.contains("@") || config.getUsername() == null || config.getUsername().isBlank()) {
			return uri;
		}
		StringBuilder sb = new StringBuilder();
		sb.append(uri, 0, schemeEnd);
		sb.append(urlEncode(config.getUsername().trim()));
		if (config.getPassword() != null) {
			sb.append(":").append(urlEncode(config.getPassword()));
		}
		sb.append("@").append(uri.substring(schemeEnd));
		String result = sb.toString();
		if (!result.toLowerCase(Locale.ROOT).contains("authsource=")) {
			String authSource = resolveOption(config, "authSource", DEFAULT_AUTH_SOURCE);
			result = result + (result.contains("?") ? "&" : "?") + "authSource=" + urlEncode(authSource);
		}
		return result;
	}

	private static boolean isStandardMongoQueryParam(String key) {
		return switch (key) {
			case "authSource", "authMechanism", "replicaSet", "tls", "ssl", "directConnection", "readPreference",
					"retryWrites", "retryReads", "w", "journal", "connectTimeoutMS", "socketTimeoutMS",
					"serverSelectionTimeoutMS", "maxPoolSize", "minPoolSize", "compressors", "appName" ->
				true;
			default -> false;
		};
	}

	private static String urlEncode(String value) {
		return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
	}

}
