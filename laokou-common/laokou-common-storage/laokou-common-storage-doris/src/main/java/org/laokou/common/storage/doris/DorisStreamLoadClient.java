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

import lombok.extern.slf4j.Slf4j;
import org.laokou.common.i18n.common.exception.BizException;
import org.laokou.common.i18n.util.JacksonUtils;
import org.laokou.common.storage.model.StorageConfig;
import org.laokou.common.storage.util.IdentifierValidator;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.Collection;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.zip.GZIPOutputStream;

/**
 * Apache Doris 原生 HTTP Stream Load 高并发批量导入客户端：
 * <ul>
 * <li>采用 JSON Lines（{@code format: json} + {@code read_json_by_line: true}）与可选 GZIP
 * 压缩内存直传；</li>
 * <li>显式处理 Doris FE → BE 的 {@code 307 Temporary Redirect} 跳转，并在跨端口重定向时完整保留 Basic Auth
 * 鉴权头与请求体。</li>
 * </ul>
 *
 * @author laokou
 */
@Slf4j
public class DorisStreamLoadClient {

	private static final DateTimeFormatter DORIS_DATETIME_FORMATTER = DateTimeFormatter
		.ofPattern("yyyy-MM-dd HH:mm:ss.SSS");

	private static final int MAX_REDIRECTS = 3;

	private final HttpClient httpClient;

	public DorisStreamLoadClient(long connectTimeoutMs) {
		this.httpClient = HttpClient.newBuilder()
			.version(HttpClient.Version.HTTP_1_1)
			.followRedirects(HttpClient.Redirect.NEVER)
			.connectTimeout(Duration.ofMillis(Math.max(1000L, connectTimeoutMs)))
			.build();
	}

	/**
	 * 解析 Doris FE HTTP Stream Load 入口 URL（支持 properties.feHttpUrl /
	 * properties.httpEndpoint / properties.httpPort，默认 8030）.
	 */
	public static String resolveStreamLoadUrl(StorageConfig config, String tableName) {
		String safeDb = IdentifierValidator.requireIdentifier(config.getDbName(), "数据库名");
		String safeTable = IdentifierValidator.requireIdentifier(tableName, "表名");
		String feBaseUrl = resolveFeHttpBaseUrl(config);
		return feBaseUrl + "/api/" + safeDb + "/" + safeTable + "/_stream_load";
	}

	/**
	 * 将数据分片格式化为 NDJSON（read_json_by_line）字节数组.
	 */
	public static byte[] formatJsonLines(List<String> columns, List<Map<String, Object>> rows,
			Map<String, Object> commonTags, ZoneId zoneId) {
		ZoneId effectiveZone = zoneId != null ? zoneId : ZoneId.systemDefault();
		StringBuilder sb = new StringBuilder(Math.max(256, rows.size() * 128));
		for (Map<String, Object> row : rows) {
			if (row == null) {
				continue;
			}
			Map<String, Object> record = new LinkedHashMap<>();
			if (commonTags != null && !commonTags.isEmpty()) {
				for (Map.Entry<String, Object> entry : commonTags.entrySet()) {
					if (entry.getKey() != null && entry.getValue() != null) {
						record.put(entry.getKey(), normalizeValue(entry.getValue(), effectiveZone));
					}
				}
			}
			for (String col : columns) {
				if (col == null || !row.containsKey(col)) {
					continue;
				}
				Object val = row.get(col);
				if (val != null) {
					record.put(col, normalizeValue(val, effectiveZone));
				}
			}
			sb.append(JacksonUtils.toJsonStr(record)).append('\n');
		}
		return sb.toString().getBytes(StandardCharsets.UTF_8);
	}

	/**
	 * 执行单批 HTTP Stream Load 导入，返回成功加载的行数.
	 */
	public int loadChunk(StorageConfig config, String tableName, List<String> columns, List<Map<String, Object>> chunk,
			Map<String, Object> commonTags, Map<String, Object> requestProps) throws IOException {
		String targetUrl = resolveStreamLoadUrl(config, tableName);
		ZoneId zoneId = resolveZoneId(config);
		byte[] rawBytes = formatJsonLines(columns, chunk, commonTags, zoneId);
		boolean gzip = resolveGzip(config, requestProps);
		byte[] payload = gzip ? gzipCompress(rawBytes) : rawBytes;
		String label = "laokou_" + tableName + "_" + UUID.randomUUID().toString().replace("-", "");
		String authHeader = buildBasicAuthHeader(config);
		String columnsHeader = String.join(",", columns);
		long timeoutMs = resolveRequestTimeoutMs(config);

		HttpResponse<String> response = sendWithManualRedirect(URI.create(targetUrl), payload, authHeader, label,
				columnsHeader, gzip, timeoutMs);
		int statusCode = response.statusCode();
		String body = response.body();
		if (statusCode < 200 || statusCode >= 300) {
			throw new BizException("B_Storage_BatchInsertFailed",
					"Doris Stream Load HTTP 状态异常（status=" + statusCode + "）：" + body);
		}
		return parseStreamLoadResponse(body, chunk.size());
	}

	private HttpResponse<String> sendWithManualRedirect(URI initialUri, byte[] payload, String authHeader, String label,
			String columnsHeader, boolean gzip, long timeoutMs) throws IOException {
		URI currentUri = initialUri;
		for (int attempt = 0; attempt <= MAX_REDIRECTS; attempt++) {
			HttpRequest.Builder reqBuilder = HttpRequest.newBuilder(currentUri)
				.timeout(Duration.ofMillis(timeoutMs))
				.header("format", "json")
				.header("read_json_by_line", "true")
				.header("label", label)
				.header("columns", columnsHeader)
				.header("Content-Type", "application/json; charset=UTF-8")
				.PUT(HttpRequest.BodyPublishers.ofByteArray(payload));
			if (authHeader != null) {
				reqBuilder.header("Authorization", authHeader);
			}
			if (gzip) {
				reqBuilder.header("compress_type", "gz");
			}
			HttpResponse<String> response;
			try {
				response = httpClient.send(reqBuilder.build(),
						HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
			}
			catch (InterruptedException ex) {
				Thread.currentThread().interrupt();
				throw new BizException("B_Storage_BatchInterrupted", "Doris Stream Load 被中断：" + ex.getMessage(), ex);
			}
			int status = response.statusCode();
			if (status == 307 || status == 302 || status == 301 || status == 308) {
				String location = response.headers().firstValue("Location").orElse(null);
				if (location == null || location.isBlank()) {
					throw new BizException("B_Storage_BatchInsertFailed",
							"Doris FE 返回重定向状态 [" + status + "] 但缺少 Location 响应头");
				}
				currentUri = currentUri.resolve(location.trim());
				continue;
			}
			return response;
		}
		throw new BizException("B_Storage_BatchInsertFailed", "Doris Stream Load 重定向次数超过上限：" + MAX_REDIRECTS);
	}

	private int parseStreamLoadResponse(String body, int fallbackRows) {
		if (body == null || body.isBlank()) {
			return fallbackRows;
		}
		Map<String, Object> result = JacksonUtils.toMap(body, String.class, Object.class);
		Object statusObj = result.get("Status");
		String status = statusObj != null ? String.valueOf(statusObj) : "";
		if ("Success".equalsIgnoreCase(status) || "Publish Timeout".equalsIgnoreCase(status)) {
			Object loaded = result.get("NumberLoadedRows");
			if (loaded instanceof Number num) {
				return num.intValue();
			}
			return fallbackRows;
		}
		Object message = result.get("Message");
		Object errorUrl = result.get("ErrorURL");
		throw new BizException("B_Storage_BatchInsertFailed", "Doris Stream Load 失败：status=[" + status + "], message=["
				+ message + "]" + (errorUrl != null ? ", errorUrl=[" + errorUrl + "]" : ""));
	}

	private static String resolveFeHttpBaseUrl(StorageConfig config) {
		String explicit = DorisDialect.resolveOption(config, "feHttpUrl",
				DorisDialect.resolveOption(config, "httpEndpoint", null));
		if (explicit != null) {
			String trimmed = explicit.trim();
			if (trimmed.endsWith("/")) {
				trimmed = trimmed.substring(0, trimmed.length() - 1);
			}
			if (!trimmed.toLowerCase(Locale.ROOT).startsWith("http://")
					&& !trimmed.toLowerCase(Locale.ROOT).startsWith("https://")) {
				trimmed = "http://" + trimmed;
			}
			return trimmed;
		}
		String raw = config.getEndpoint() != null ? config.getEndpoint().trim() : "";
		if (raw.isEmpty()) {
			throw new BizException("B_Storage_EndpointEmpty", "Doris 连接地址不能为空");
		}
		int queryIdx = raw.indexOf('?');
		if (queryIdx >= 0) {
			raw = raw.substring(0, queryIdx);
		}
		if (raw.toLowerCase(Locale.ROOT).startsWith("jdbc:mysql://")) {
			raw = raw.substring("jdbc:mysql://".length());
		}
		else if (raw.toLowerCase(Locale.ROOT).startsWith("http://")) {
			raw = raw.substring("http://".length());
		}
		else if (raw.toLowerCase(Locale.ROOT).startsWith("https://")) {
			raw = raw.substring("https://".length());
		}
		int slashIdx = raw.indexOf('/');
		if (slashIdx >= 0) {
			raw = raw.substring(0, slashIdx);
		}
		// 多节点取第一个 FE 主机
		String firstNode = raw.split(",")[0].trim();
		String host = firstNode.contains(":") ? firstNode.substring(0, firstNode.indexOf(':')) : firstNode;
		if (host.isBlank()) {
			throw new BizException("B_Storage_InvalidEndpoint", "无法从 Doris 地址解析 FE 主机名：" + config.getEndpoint());
		}
		int httpPort = DorisDialect.DEFAULT_HTTP_PORT;
		String portStr = DorisDialect.resolveOption(config, "httpPort", null);
		if (portStr != null) {
			try {
				httpPort = Integer.parseInt(portStr.trim());
			}
			catch (NumberFormatException ignored) {
				httpPort = DorisDialect.DEFAULT_HTTP_PORT;
			}
		}
		String scheme = "https".equalsIgnoreCase(DorisDialect.resolveOption(config, "httpProtocol", "http")) ? "https"
				: "http";
		return scheme + "://" + host + ":" + httpPort;
	}

	private static String buildBasicAuthHeader(StorageConfig config) {
		String username = (config.getUsername() != null && !config.getUsername().isBlank())
				? config.getUsername().trim() : "root";
		String password = config.getPassword() != null ? config.getPassword() : "";
		String encoded = Base64.getEncoder()
			.encodeToString((username + ":" + password).getBytes(StandardCharsets.UTF_8));
		return "Basic " + encoded;
	}

	private static boolean resolveGzip(StorageConfig config, Map<String, Object> requestProps) {
		if (requestProps != null && requestProps.get("gzip") != null) {
			return Boolean.parseBoolean(String.valueOf(requestProps.get("gzip")).trim());
		}
		String opt = DorisDialect.resolveOption(config, "gzip", "true");
		return Boolean.parseBoolean(opt);
	}

	private static long resolveRequestTimeoutMs(StorageConfig config) {
		String opt = DorisDialect.resolveOption(config, "streamLoadTimeoutMs", "60000");
		try {
			return Math.max(1000L, Long.parseLong(opt.trim()));
		}
		catch (NumberFormatException ex) {
			return 60000L;
		}
	}

	private static ZoneId resolveZoneId(StorageConfig config) {
		String tz = DorisDialect.resolveOption(config, "timezone", "Asia/Shanghai");
		try {
			return ZoneId.of(tz);
		}
		catch (RuntimeException ex) {
			return ZoneId.systemDefault();
		}
	}

	private static byte[] gzipCompress(byte[] data) throws IOException {
		ByteArrayOutputStream baos = new ByteArrayOutputStream(data.length / 2 + 64);
		try (GZIPOutputStream gzos = new GZIPOutputStream(baos)) {
			gzos.write(data);
		}
		return baos.toByteArray();
	}

	private static Object normalizeValue(Object value, ZoneId zoneId) {
		if (value instanceof Instant instant) {
			return DORIS_DATETIME_FORMATTER.format(LocalDateTime.ofInstant(instant, zoneId));
		}
		if (value instanceof OffsetDateTime odt) {
			return DORIS_DATETIME_FORMATTER.format(LocalDateTime.ofInstant(odt.toInstant(), zoneId));
		}
		if (value instanceof ZonedDateTime zdt) {
			return DORIS_DATETIME_FORMATTER.format(LocalDateTime.ofInstant(zdt.toInstant(), zoneId));
		}
		if (value instanceof LocalDateTime ldt) {
			return DORIS_DATETIME_FORMATTER.format(ldt);
		}
		if (value instanceof LocalDate ld) {
			return ld.toString();
		}
		if (value instanceof Date date) {
			return DORIS_DATETIME_FORMATTER.format(LocalDateTime.ofInstant(date.toInstant(), zoneId));
		}
		if (value instanceof byte[] bytes) {
			return Base64.getEncoder().encodeToString(bytes);
		}
		if (value instanceof Map<?, ?> || value instanceof Collection<?>) {
			return JacksonUtils.toJsonStr(value);
		}
		return value;
	}

}
