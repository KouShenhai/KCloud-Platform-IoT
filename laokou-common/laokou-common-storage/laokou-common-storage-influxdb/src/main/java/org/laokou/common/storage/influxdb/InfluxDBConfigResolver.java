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

import com.influxdb.client.InfluxDBClientOptions;
import com.influxdb.client.domain.WritePrecision;
import org.laokou.common.i18n.common.exception.BizException;
import org.laokou.common.storage.influxdb.config.SpringInfluxDBProperties;
import org.laokou.common.storage.model.StorageConfig;
import org.laokou.common.storage.model.StorageType;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * InfluxDB 配置解析器：解析连接 URL、认证方式（Token / Username+Password / v1）、Org、Bucket、时间精度与超时参数.
 *
 * @author laokou
 */
public final class InfluxDBConfigResolver {

	public static final int DEFAULT_PORT = 8086;

	public static final long DEFAULT_CONNECT_TIMEOUT_MS = 10000L;

	public static final long DEFAULT_READ_TIMEOUT_MS = 30000L;

	public static final long DEFAULT_WRITE_TIMEOUT_MS = 30000L;

	private InfluxDBConfigResolver() {
	}

	/**
	 * 解析并规范化 InfluxDB HTTP/HTTPS 服务地址（支持 127.0.0.1:8086、127.0.0.1、http(s)://host:port
	 * 并剥离查询参数）.
	 */
	public static String resolveUrl(StorageConfig config) {
		if (config == null || config.getEndpoint() == null || config.getEndpoint().isBlank()) {
			throw new BizException("B_Storage_EndpointEmpty", "InfluxDB 连接地址不能为空");
		}
		String raw = config.getEndpoint().trim();
		int queryIdx = raw.indexOf('?');
		if (queryIdx >= 0) {
			raw = raw.substring(0, queryIdx);
		}
		raw = raw.trim();
		if (raw.isEmpty()) {
			throw new BizException("B_Storage_EndpointEmpty", "InfluxDB 连接地址不能为空");
		}
		String lower = raw.toLowerCase(Locale.ROOT);
		if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
			String scheme = resolveBooleanOption(config, "ssl", false)
					|| "https".equalsIgnoreCase(resolveOption(config, "protocol", "http")) ? "https" : "http";
			raw = scheme + "://" + raw;
		}
		URI uri;
		try {
			uri = URI.create(raw);
		}
		catch (IllegalArgumentException ex) {
			throw new BizException("B_Storage_InvalidEndpoint", "非法的 InfluxDB 连接地址：" + config.getEndpoint(), ex);
		}
		String host = uri.getHost();
		if (host == null || host.isBlank()) {
			throw new BizException("B_Storage_InvalidEndpoint", "非法的 InfluxDB 连接地址：" + config.getEndpoint());
		}
		String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
		int port = uri.getPort() > 0 ? uri.getPort() : DEFAULT_PORT;
		String path = uri.getPath();
		String normalizedPath = (path != null && !path.isBlank() && !"/".equals(path))
				? (path.endsWith("/") ? path.substring(0, path.length() - 1) : path) : "";
		return scheme + "://" + host + ":" + port + normalizedPath;
	}

	/**
	 * 从 endpoint 中解析查询参数（如 ?org=laokou&bucket=iot&token=xxx&precision=ms）.
	 */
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
	 * 解析 InfluxDB Organization（优先级：properties.org > endpoint?org= > dbName 中 org/bucket
	 * 前半段）.
	 */
	public static String resolveOrg(StorageConfig config) {
		String org = resolveOption(config, "org", null);
		if (org != null) {
			return org;
		}
		if (config != null && config.getDbName() != null) {
			String dbName = config.getDbName().trim();
			int slashIdx = dbName.indexOf('/');
			if (slashIdx > 0) {
				String candidate = dbName.substring(0, slashIdx).trim();
				if (!candidate.isEmpty()) {
					return candidate;
				}
			}
		}
		String authType = resolveOption(config, "authType", null);
		if ("token".equalsIgnoreCase(authType) && config != null && config.getUsername() != null
				&& !config.getUsername().isBlank() && !"token".equalsIgnoreCase(config.getUsername().trim())) {
			return config.getUsername().trim();
		}
		return null;
	}

	/**
	 * 解析 InfluxDB Bucket（优先级：properties.bucket > endpoint?bucket= > dbName 中 org/bucket
	 * 后半段或 dbName）.
	 */
	public static String resolveBucket(StorageConfig config) {
		String bucket = resolveOption(config, "bucket", null);
		if (bucket != null) {
			return bucket;
		}
		if (config != null && config.getDbName() != null && !config.getDbName().isBlank()) {
			String dbName = config.getDbName().trim();
			int slashIdx = dbName.indexOf('/');
			if (slashIdx >= 0 && slashIdx < dbName.length() - 1) {
				String candidate = dbName.substring(slashIdx + 1).trim();
				if (!candidate.isEmpty()) {
					return candidate;
				}
			}
			else if (slashIdx < 0) {
				return dbName;
			}
		}
		return null;
	}

	/**
	 * 判断认证模式：TOKEN 或 SESSION（用户名/密码）.
	 * <ul>
	 * <li>显式配置 token 或 authType=token 时采用 TOKEN 认证；</li>
	 * <li>显式配置 authType=username_password/basic/session 时采用 SESSION 认证；</li>
	 * <li>未显式指定时：若 username 为空或为 "token" 且 password 非空，自动采用 TOKEN 认证（以 password 为
	 * Token）。</li>
	 * </ul>
	 */
	public static InfluxDBClientOptions.AuthScheme resolveAuthScheme(StorageConfig config) {
		String explicitToken = resolveOption(config, "token", null);
		if (explicitToken != null) {
			return InfluxDBClientOptions.AuthScheme.TOKEN;
		}
		String authType = resolveOption(config, "authType", null);
		if (authType != null) {
			String lower = authType.trim().toLowerCase(Locale.ROOT);
			if ("token".equals(lower)) {
				return InfluxDBClientOptions.AuthScheme.TOKEN;
			}
			if ("username_password".equals(lower) || "basic".equals(lower) || "session".equals(lower)) {
				return InfluxDBClientOptions.AuthScheme.SESSION;
			}
		}
		if (config != null) {
			String username = config.getUsername();
			String password = config.getPassword();
			boolean hasUser = username != null && !username.isBlank();
			boolean hasPass = password != null && !password.isEmpty();
			if ((!hasUser || "token".equalsIgnoreCase(username.trim())) && hasPass) {
				return InfluxDBClientOptions.AuthScheme.TOKEN;
			}
			if (hasUser && hasPass) {
				return InfluxDBClientOptions.AuthScheme.SESSION;
			}
		}
		return null;
	}

	/**
	 * 解析 Token 值（优先 properties/query.token，其次回退 password）.
	 */
	public static String resolveToken(StorageConfig config) {
		String explicitToken = resolveOption(config, "token", null);
		if (explicitToken != null) {
			return explicitToken;
		}
		if (config != null && config.getPassword() != null && !config.getPassword().isEmpty()) {
			return config.getPassword();
		}
		return null;
	}

	/**
	 * 解析写入时间精度（默认 {@link WritePrecision#MS}）.
	 */
	public static WritePrecision resolvePrecision(StorageConfig config, Map<String, Object> requestProps) {
		Object reqVal = requestProps != null ? requestProps.get("precision") : null;
		String raw = reqVal != null ? String.valueOf(reqVal).trim() : resolveOption(config, "precision", "ms");
		if (raw == null || raw.isBlank()) {
			return WritePrecision.MS;
		}
		return switch (raw.trim().toLowerCase(Locale.ROOT)) {
			case "ns", "nanosecond", "nanoseconds" -> WritePrecision.NS;
			case "us", "microsecond", "microseconds" -> WritePrecision.US;
			case "s", "sec", "second", "seconds" -> WritePrecision.S;
			default -> WritePrecision.MS;
		};
	}

	public static boolean isV1Mode(StorageConfig config) {
		String version = resolveOption(config, "version", null);
		return version != null && ("1".equals(version.trim()) || "v1".equalsIgnoreCase(version.trim()));
	}

	public static String resolveRetentionPolicy(StorageConfig config) {
		return resolveOption(config, "retentionPolicy", "autogen");
	}

	public static int resolveRetentionSeconds(StorageConfig config, Map<String, Object> tableProps) {
		if (tableProps != null && tableProps.get("retentionSeconds") != null) {
			Object val = tableProps.get("retentionSeconds");
			if (val instanceof Number num) {
				return Math.max(0, num.intValue());
			}
			try {
				return Math.max(0, Integer.parseInt(String.valueOf(val).trim()));
			}
			catch (NumberFormatException ex) {
				return 0;
			}
		}
		return (int) Math.max(0L, Math.min(Integer.MAX_VALUE, resolveLongOption(config, "retentionSeconds", 0L)));
	}

	public static boolean resolveGzip(StorageConfig config) {
		return resolveBooleanOption(config, "gzip", true);
	}

	public static boolean resolveTrustAllSsl(StorageConfig config) {
		return resolveBooleanOption(config, "trustAllSsl", false);
	}

	public static long resolveConnectTimeoutMs(StorageConfig config) {
		long defaultMs = config != null && config.getEffectivePool().getConnectionTimeoutMs() > 0
				? config.getEffectivePool().getConnectionTimeoutMs() : DEFAULT_CONNECT_TIMEOUT_MS;
		return Math.max(1000L, resolveLongOption(config, "connectTimeoutMs", defaultMs));
	}

	public static long resolveReadTimeoutMs(StorageConfig config) {
		return Math.max(1000L, resolveLongOption(config, "readTimeoutMs", DEFAULT_READ_TIMEOUT_MS));
	}

	public static long resolveWriteTimeoutMs(StorageConfig config) {
		return Math.max(1000L, resolveLongOption(config, "writeTimeoutMs", DEFAULT_WRITE_TIMEOUT_MS));
	}

	/**
	 * 将 {@link SpringInfluxDBProperties} 转换为 {@link StorageConfig}（兼容原
	 * laokou-common-influxdb 配置）.
	 */
	public static StorageConfig toStorageConfig(String id, SpringInfluxDBProperties props) {
		if (props == null) {
			throw new BizException("B_Storage_ConfigNull", "SpringInfluxDBProperties 不能为空");
		}
		if (props.getUrl() == null || props.getUrl().isBlank()) {
			throw new BizException("B_Storage_EndpointEmpty", "InfluxDB url 不能为空");
		}
		Map<String, Object> ext = new LinkedHashMap<>();
		SpringInfluxDBProperties.Type authType = props.getType() != null ? props.getType()
				: SpringInfluxDBProperties.Type.TOKEN;
		ext.put("authType", authType.name().toLowerCase(Locale.ROOT));
		if (props.getToken() != null && !props.getToken().isBlank()) {
			ext.put("token", props.getToken());
		}
		if (props.getOrg() != null && !props.getOrg().isBlank()) {
			ext.put("org", props.getOrg());
		}
		if (props.getBucket() != null && !props.getBucket().isBlank()) {
			ext.put("bucket", props.getBucket());
		}
		ext.put("gzip", props.isGzip());
		ext.put("connectTimeoutMs", props.getConnectTimeoutMs());
		ext.put("readTimeoutMs", props.getReadTimeoutMs());
		ext.put("writeTimeoutMs", props.getWriteTimeoutMs());
		return StorageConfig.builder()
			.id(id)
			.name(id)
			.type(StorageType.INFLUXDB)
			.endpoint(props.getUrl())
			.dbName(props.getBucket())
			.username(props.getUsername())
			.password(props.getPassword())
			.properties(ext)
			.build();
	}

}
