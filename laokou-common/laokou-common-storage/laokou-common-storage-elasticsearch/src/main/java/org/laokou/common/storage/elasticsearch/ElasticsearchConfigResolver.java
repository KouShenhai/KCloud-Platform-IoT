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

import co.elastic.clients.elasticsearch._types.Refresh;
import com.google.common.net.HttpHeaders;
import org.apache.hc.client5.http.auth.StandardAuthScheme;
import org.apache.hc.core5.http.Header;
import org.apache.hc.core5.http.HttpHost;
import org.apache.hc.core5.http.message.BasicHeader;
import org.laokou.common.core.util.Base64Utils;
import org.laokou.common.elasticsearch.annotation.Constants;
import org.laokou.common.elasticsearch.config.Protocol;
import org.laokou.common.elasticsearch.config.SpringElasticsearchProperties;
import org.laokou.common.i18n.common.constant.StringConstants;
import org.laokou.common.i18n.common.exception.BizException;
import org.laokou.common.storage.model.StorageConfig;
import org.laokou.common.storage.model.StorageType;
import org.laokou.common.storage.util.IdentifierValidator;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Elasticsearch 配置解析器：解析单节点/多节点地址、认证头（Basic / ApiKey / Bearer）、TLS/超时/索引前缀与
 * {@link SpringElasticsearchProperties} 双向适配.
 *
 * @author laokou
 */
public final class ElasticsearchConfigResolver {

	public static final int DEFAULT_PORT = 9200;

	public static final long DEFAULT_CONNECTION_TIMEOUT_MS = 15000L;

	public static final long DEFAULT_SOCKET_TIMEOUT_MS = 30000L;

	public static final String DEFAULT_VERSION = "9.5.7";

	public static final String DEFAULT_CLIENT_VERSION = "9.5.7";

	private static final Pattern INVALID_INDEX_CHARS = Pattern.compile("[\\\\/*?\"<>| ,#]");

	private ElasticsearchConfigResolver() {
	}

	/**
	 * 从 {@link StorageConfig} 解析所有节点 {@link HttpHost}.
	 * 支持单节点（127.0.0.1:9200、https://es:9200）与多节点（http://es1:9200,http://es2:9200），并自动剥离查询参数.
	 */
	public static HttpHost[] resolveHttpHosts(StorageConfig config) {
		List<String> uris = resolveUris(config);
		String defaultScheme = resolveDefaultScheme(config);
		List<HttpHost> hosts = new ArrayList<>(uris.size());
		for (String rawUri : uris) {
			URI uri = parseNodeUri(rawUri, defaultScheme);
			String host = uri.getHost();
			if (host == null || host.isBlank()) {
				throw new BizException("B_Storage_InvalidEndpoint", "非法的 Elasticsearch 节点地址：" + rawUri);
			}
			String scheme = uri.getScheme() != null ? uri.getScheme().toLowerCase(Locale.ROOT) : defaultScheme;
			int port = uri.getPort() > 0 ? uri.getPort() : DEFAULT_PORT;
			hosts.add(new HttpHost(scheme, host, port));
		}
		return hosts.toArray(HttpHost[]::new);
	}

	/**
	 * 从 {@link StorageConfig} 解析标准化节点 URI 集合（如 http://127.0.0.1:9200）.
	 */
	public static Set<String> resolveNormalizedUris(StorageConfig config) {
		HttpHost[] hosts = resolveHttpHosts(config);
		Set<String> result = new LinkedHashSet<>(hosts.length);
		for (HttpHost host : hosts) {
			result.add(host.getSchemeName() + "://" + host.getHostName() + ":" + host.getPort());
		}
		return result;
	}

	/**
	 * 从 {@link StorageConfig} 提取所有扩展参数（合并 endpoint 查询参数与 properties，properties 优先级更高）.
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
				String value = URLDecoder.decode(pair.substring(eqIdx + 1).trim(), StandardCharsets.UTF_8);
				if (!key.isEmpty() && !value.isEmpty()) {
					params.put(key, value);
				}
			}
		}
		return params;
	}

	/**
	 * 读取扩展属性（优先级：StorageConfig.properties > endpoint 查询参数 > 默认值）.
	 */
	public static String resolveOption(StorageConfig config, String key, String defaultValue) {
		if (config == null) {
			return defaultValue;
		}
		String propVal = config.getPropertyAsString(key, null);
		if (propVal != null) {
			return propVal;
		}
		Map<String, String> queryParams = resolveQueryParams(config.getEndpoint());
		String queryVal = queryParams.get(key);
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

	/**
	 * 解析默认 HTTP 请求头（优先支持 apiKey / apiKeyId+apiKeySecret / bearerToken / Basic Auth）.
	 */
	public static Header[] resolveDefaultHeaders(StorageConfig config) {
		List<Header> headers = new ArrayList<>(2);
		String apiKey = resolveOption(config, "apiKey", null);
		String apiKeyId = resolveOption(config, "apiKeyId", null);
		String apiKeySecret = resolveOption(config, "apiKeySecret", null);
		String bearerToken = resolveOption(config, "bearerToken", null);
		if (apiKey != null) {
			headers.add(new BasicHeader(HttpHeaders.AUTHORIZATION, "ApiKey " + apiKey));
		}
		else if (apiKeyId != null && apiKeySecret != null) {
			String encoded = Base64Utils
				.encodeToString((apiKeyId + ":" + apiKeySecret).getBytes(StandardCharsets.UTF_8));
			headers.add(new BasicHeader(HttpHeaders.AUTHORIZATION, "ApiKey " + encoded));
		}
		else if (bearerToken != null) {
			headers.add(new BasicHeader(HttpHeaders.AUTHORIZATION, "Bearer " + bearerToken));
		}
		else if (config != null && config.getUsername() != null && !config.getUsername().isBlank()
				&& config.getPassword() != null && !config.getPassword().isEmpty()) {
			String username = config.getUsername().trim();
			if ("apikey".equalsIgnoreCase(username)) {
				headers.add(new BasicHeader(HttpHeaders.AUTHORIZATION, "ApiKey " + config.getPassword()));
			}
			else if ("bearer".equalsIgnoreCase(username)) {
				headers.add(new BasicHeader(HttpHeaders.AUTHORIZATION, "Bearer " + config.getPassword()));
			}
			else {
				String encoded = Base64Utils
					.encodeToString((username + ":" + config.getPassword()).getBytes(StandardCharsets.UTF_8));
				headers.add(new BasicHeader(HttpHeaders.AUTHORIZATION,
						StandardAuthScheme.BASIC + StringConstants.SPACE + encoded));
			}
		}
		return headers.toArray(Header[]::new);
	}

	/**
	 * 解析并规范化 Elasticsearch 索引名（强制小写，可选使用 indexPrefix 或 dbName 作为命名空间前缀）.
	 */
	public static String resolveIndexName(StorageConfig config, String tableName) {
		String safeTable = IdentifierValidator.requireIdentifier(tableName, "索引名/表名");
		String normalizedTable = safeTable.toLowerCase(Locale.ROOT);
		String prefix = resolveOption(config, "indexPrefix", null);
		if (prefix == null && config != null && config.getDbName() != null && !config.getDbName().isBlank()
				&& resolveBooleanOption(config, "useDbNameAsPrefix", true)) {
			prefix = config.getDbName().trim();
		}
		String indexName;
		if (prefix != null && !prefix.isBlank()) {
			String normalizedPrefix = IdentifierValidator.requireIdentifier(prefix, "索引前缀").toLowerCase(Locale.ROOT);
			String fullPrefix = normalizedPrefix.endsWith("_") || normalizedPrefix.endsWith("-") ? normalizedPrefix
					: normalizedPrefix + "_";
			indexName = normalizedTable.startsWith(fullPrefix) ? normalizedTable : fullPrefix + normalizedTable;
		}
		else {
			indexName = normalizedTable;
		}
		validateIndexName(indexName);
		return indexName;
	}

	/**
	 * 解析批量写入的刷新策略（默认 {@link Refresh#False} 以保障高并发写入吞吐，支持 true / wait_for / false）.
	 */
	public static Refresh resolveRefresh(StorageConfig config, Map<String, Object> requestProps) {
		Object reqVal = requestProps != null ? requestProps.get("refresh") : null;
		String raw = reqVal != null ? String.valueOf(reqVal).trim() : resolveOption(config, "refresh", "false");
		if (raw == null || raw.isBlank()) {
			return Refresh.False;
		}
		String lower = raw.toLowerCase(Locale.ROOT);
		if ("true".equals(lower)) {
			return Refresh.True;
		}
		if ("wait_for".equals(lower) || "waitfor".equals(lower)) {
			return Refresh.WaitFor;
		}
		return Refresh.False;
	}

	public static long resolveConnectionTimeoutMs(StorageConfig config) {
		long defaultMs = config != null && config.getEffectivePool().getConnectionTimeoutMs() > 0
				? config.getEffectivePool().getConnectionTimeoutMs() : DEFAULT_CONNECTION_TIMEOUT_MS;
		return Math.max(1000L, resolveLongOption(config, "connectionTimeoutMs", defaultMs));
	}

	public static long resolveSocketTimeoutMs(StorageConfig config) {
		return Math.max(1000L, resolveLongOption(config, "socketTimeoutMs", DEFAULT_SOCKET_TIMEOUT_MS));
	}

	public static int resolveMaxConnPerRoute(StorageConfig config) {
		int poolMax = config != null ? Math.max(1, config.getEffectivePool().getMaximumPoolSize()) : 32;
		return Math.max(1, resolveIntOption(config, "maxConnPerRoute", poolMax));
	}

	public static int resolveMaxConnTotal(StorageConfig config) {
		int perRoute = resolveMaxConnPerRoute(config);
		return Math.max(perRoute, resolveIntOption(config, "maxConnTotal", Math.max(perRoute * 2, 64)));
	}

	public static boolean resolveSocketKeepAlive(StorageConfig config) {
		return resolveBooleanOption(config, "socketKeepAlive", true);
	}

	public static String resolvePathPrefix(StorageConfig config) {
		String pathPrefix = resolveOption(config, "pathPrefix", null);
		if (pathPrefix != null) {
			return pathPrefix;
		}
		List<String> uris = resolveUris(config);
		if (!uris.isEmpty()) {
			URI uri = parseNodeUri(uris.get(0), resolveDefaultScheme(config));
			String path = uri.getPath();
			if (path != null && !path.isBlank() && !"/".equals(path)) {
				return path;
			}
		}
		return null;
	}

	public static String resolveProxy(StorageConfig config) {
		return resolveOption(config, "proxy", null);
	}

	public static String resolveSslBundle(StorageConfig config) {
		return resolveOption(config, "sslBundle", null);
	}

	public static String resolveVersion(StorageConfig config) {
		return resolveOption(config, "version", DEFAULT_VERSION);
	}

	public static String resolveClientVersion(StorageConfig config) {
		return resolveOption(config, "clientVersion", DEFAULT_CLIENT_VERSION);
	}

	/**
	 * 将 {@link StorageConfig} 转换为 {@link SpringElasticsearchProperties}（兼容
	 * laokou-common-elasticsearch 配置对象）.
	 */
	public static SpringElasticsearchProperties toSpringProperties(StorageConfig config) {
		SpringElasticsearchProperties props = new SpringElasticsearchProperties();
		props.setUris(resolveNormalizedUris(config));
		props.setUsername(config.getUsername());
		props.setPassword(config.getPassword());
		props.setConnectionTimeout(Duration.ofMillis(resolveConnectionTimeoutMs(config)));
		props.setSocketTimeout(Duration.ofMillis(resolveSocketTimeoutMs(config)));
		props.setSocketKeepAlive(resolveSocketKeepAlive(config));
		props.setPathPrefix(resolvePathPrefix(config));
		props.setProxy(resolveProxy(config));
		props.setVersion(resolveVersion(config));
		props.setClientVersion(resolveClientVersion(config));
		String sslBundle = resolveSslBundle(config);
		if (sslBundle != null) {
			props.getRestClient().getSsl().setBundle(sslBundle);
		}
		return props;
	}

	/**
	 * 将 {@link SpringElasticsearchProperties} 转换为 {@link StorageConfig}（支持直接复用 Spring
	 * 配置接入多数据源体系）.
	 */
	public static StorageConfig toStorageConfig(String id, SpringElasticsearchProperties props) {
		if (props == null) {
			throw new BizException("B_Storage_ConfigNull", "SpringElasticsearchProperties 不能为空");
		}
		Set<String> uris = props.getUris();
		if (uris == null || uris.isEmpty()) {
			throw new BizException("B_Storage_EndpointEmpty", "Elasticsearch uris 不能为空");
		}
		String endpoint = String.join(",", uris);
		Map<String, Object> ext = new LinkedHashMap<>();
		if (props.getConnectionTimeout() != null) {
			ext.put("connectionTimeoutMs", props.getConnectionTimeout().toMillis());
		}
		if (props.getSocketTimeout() != null) {
			ext.put("socketTimeoutMs", props.getSocketTimeout().toMillis());
		}
		ext.put("socketKeepAlive", props.isSocketKeepAlive());
		if (props.getPathPrefix() != null && !props.getPathPrefix().isBlank()) {
			ext.put("pathPrefix", props.getPathPrefix());
		}
		if (props.getProxy() != null && !props.getProxy().isBlank()) {
			ext.put("proxy", props.getProxy());
		}
		if (props.getVersion() != null && !props.getVersion().isBlank()) {
			ext.put("version", props.getVersion());
		}
		if (props.getClientVersion() != null && !props.getClientVersion().isBlank()) {
			ext.put("clientVersion", props.getClientVersion());
		}
		String bundle = props.getRestClient().getSsl().getBundle();
		if (bundle != null && !bundle.isBlank()) {
			ext.put("sslBundle", bundle);
		}
		return StorageConfig.builder()
			.id(id)
			.name(id)
			.type(StorageType.ELASTICSEARCH)
			.endpoint(endpoint)
			.username(props.getUsername())
			.password(props.getPassword())
			.properties(ext)
			.build();
	}

	private static List<String> resolveUris(StorageConfig config) {
		if (config == null || config.getEndpoint() == null || config.getEndpoint().isBlank()) {
			throw new BizException("B_Storage_EndpointEmpty", "Elasticsearch 连接地址不能为空");
		}
		String raw = config.getEndpoint().trim();
		int queryIdx = raw.indexOf('?');
		if (queryIdx >= 0) {
			raw = raw.substring(0, queryIdx);
		}
		List<String> uris = new ArrayList<>();
		for (String part : raw.split(",")) {
			String item = part.trim();
			if (!item.isEmpty()) {
				uris.add(item);
			}
		}
		if (uris.isEmpty()) {
			throw new BizException("B_Storage_EndpointEmpty", "未解析出有效的 Elasticsearch 节点地址");
		}
		return uris;
	}

	private static String resolveDefaultScheme(StorageConfig config) {
		String protocol = resolveOption(config, "protocol", null);
		if (protocol != null) {
			String lower = protocol.trim().toLowerCase(Locale.ROOT);
			if (Protocol.HTTPS.getCode().equals(lower)) {
				return Protocol.HTTPS.getCode();
			}
			if (Protocol.HTTP.getCode().equals(lower)) {
				return Protocol.HTTP.getCode();
			}
		}
		boolean ssl = resolveBooleanOption(config, "ssl", false);
		return ssl ? Protocol.HTTPS.getCode() : Protocol.HTTP.getCode();
	}

	private static URI parseNodeUri(String rawNode, String defaultScheme) {
		String candidate = rawNode.trim();
		String lower = candidate.toLowerCase(Locale.ROOT);
		if (!lower.startsWith(Constants.HTTP_SCHEME) && !lower.startsWith(Constants.HTTPS_SCHEME)) {
			candidate = defaultScheme + "://" + candidate;
		}
		try {
			return URI.create(candidate);
		}
		catch (IllegalArgumentException ex) {
			throw new BizException("B_Storage_InvalidEndpoint", "非法的 Elasticsearch 节点地址：" + rawNode, ex);
		}
	}

	private static void validateIndexName(String indexName) {
		if (indexName.isEmpty() || indexName.startsWith("-") || indexName.startsWith("_") || indexName.startsWith("+")
				|| ".".equals(indexName) || "..".equals(indexName) || INVALID_INDEX_CHARS.matcher(indexName).find()) {
			throw new BizException("B_Storage_InvalidIdentifier", "非法的 Elasticsearch 索引名：" + indexName);
		}
	}

}
