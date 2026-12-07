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

import org.laokou.common.i18n.util.JacksonUtils;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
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
import java.util.Map;

/**
 * ClickHouse 原生 {@code JSONEachRow} 内存流格式化器（零临时文件，高吞吐直接喂给 Client v2 压缩传输通道）.
 *
 * @author laokou
 */
public final class ClickHouseJsonEachRowFormatter {

	private static final DateTimeFormatter DATETIME_MILLIS_FORMATTER = DateTimeFormatter
		.ofPattern("yyyy-MM-dd HH:mm:ss.SSS");

	private ClickHouseJsonEachRowFormatter() {
	}

	/**
	 * 将数据分片格式化为 NDJSON（JSONEachRow）UTF-8 字节数组.
	 */
	public static byte[] formatToBytes(List<String> columns, List<Map<String, Object>> rows,
			Map<String, Object> commonTags) {
		StringBuilder sb = new StringBuilder(Math.max(256, rows.size() * 128));
		for (Map<String, Object> row : rows) {
			if (row == null) {
				continue;
			}
			Map<String, Object> record = new LinkedHashMap<>();
			if (commonTags != null && !commonTags.isEmpty()) {
				for (Map.Entry<String, Object> entry : commonTags.entrySet()) {
					if (entry.getKey() != null && entry.getValue() != null) {
						record.put(entry.getKey(), normalizeValue(entry.getValue()));
					}
				}
			}
			for (String col : columns) {
				if (col == null || !row.containsKey(col)) {
					continue;
				}
				Object val = row.get(col);
				if (val != null) {
					record.put(col, normalizeValue(val));
				}
			}
			sb.append(JacksonUtils.toJsonStr(record)).append('\n');
		}
		return sb.toString().getBytes(StandardCharsets.UTF_8);
	}

	/**
	 * 将数据分片包装为零拷贝内存 {@link InputStream}.
	 */
	public static InputStream formatToStream(List<String> columns, List<Map<String, Object>> rows,
			Map<String, Object> commonTags) {
		return new ByteArrayInputStream(formatToBytes(columns, rows, commonTags));
	}

	private static Object normalizeValue(Object value) {
		if (value instanceof Instant instant) {
			return instant.toString();
		}
		if (value instanceof OffsetDateTime odt) {
			return odt.toInstant().toString();
		}
		if (value instanceof ZonedDateTime zdt) {
			return zdt.toInstant().toString();
		}
		if (value instanceof LocalDateTime ldt) {
			return DATETIME_MILLIS_FORMATTER.format(ldt);
		}
		if (value instanceof LocalDate ld) {
			return ld.toString();
		}
		if (value instanceof Date date) {
			return date.toInstant().atZone(ZoneId.systemDefault()).toInstant().toString();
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
