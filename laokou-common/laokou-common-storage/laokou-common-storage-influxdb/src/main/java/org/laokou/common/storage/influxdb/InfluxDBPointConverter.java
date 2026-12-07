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

import com.influxdb.client.domain.WritePrecision;
import com.influxdb.client.write.Point;
import lombok.extern.slf4j.Slf4j;
import org.laokou.common.i18n.common.exception.BizException;
import org.laokou.common.i18n.util.JacksonUtils;
import org.laokou.common.storage.model.BatchInsertRequest;
import org.laokou.common.storage.model.ColumnDefinition;
import org.laokou.common.storage.model.ColumnRole;
import org.laokou.common.storage.model.ColumnType;
import org.laokou.common.storage.util.IdentifierValidator;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * InfluxDB Line Protocol {@link Point} 转换器：将统一 {@link BatchInsertRequest} 的行集合按列角色自动映射为
 * Measurement、Tag、Field 与 Timestamp.
 *
 * @author laokou
 */
@Slf4j
public final class InfluxDBPointConverter {

	private static final long MILLIS_THRESHOLD_FOR_SECONDS = 1_000_000_000_000L;

	private static final long MICROS_THRESHOLD = 1_000_000_000_000_000L;

	private static final long NANOS_THRESHOLD = 1_000_000_000_000_000_000L;

	private InfluxDBPointConverter() {
	}

	/**
	 * 将批量写入请求转换为 InfluxDB {@link Point} 列表（自动过滤无 Field 的无效行）.
	 */
	public static List<Point> toPoints(BatchInsertRequest request, WritePrecision precision,
			Map<String, ColumnDefinition> cachedColumns) {
		if (request == null) {
			throw new BizException("B_Storage_InsertRequestNull", "批量插入请求不能为空");
		}
		List<Map<String, Object>> rows = request.getRows();
		if (rows == null || rows.isEmpty()) {
			return List.of();
		}
		String measurement = IdentifierValidator.requireIdentifier(request.getTableName(), "Measurement/表名");
		WritePrecision effectivePrecision = precision != null ? precision : WritePrecision.MS;
		Map<String, ColumnDefinition> colDefs = mergeColumnDefinitions(cachedColumns, request.getColumnDefinitions());
		List<String> columns = request.resolveColumns();
		String timeCol = resolveTimeColumnName(request.getTimeColumn(), colDefs, rows.get(0));
		Map<String, Object> commonTags = request.getTagValues() != null ? request.getTagValues() : Map.of();

		List<Point> points = new ArrayList<>(rows.size());
		for (Map<String, Object> row : rows) {
			if (row == null || row.isEmpty()) {
				continue;
			}
			Point point = Point.measurement(measurement);
			// 1. 附加公共 Tags
			for (Map.Entry<String, Object> tagEntry : commonTags.entrySet()) {
				addTagIfPresent(point, tagEntry.getKey(), tagEntry.getValue());
			}
			// 2. 设置时间戳
			applyTimestamp(point, row.get(timeCol), effectivePrecision);
			// 3. 按列角色映射 TAG / ATTRIBUTE / FIELD
			for (String colName : columns) {
				if (colName == null || colName.isBlank() || colName.equals(timeCol)) {
					continue;
				}
				Object val = row.get(colName);
				if (val == null) {
					continue;
				}
				ColumnDefinition def = colDefs.get(colName);
				ColumnRole role = def != null ? def.getEffectiveRole() : ColumnRole.FIELD;
				if (role == ColumnRole.TIME) {
					continue;
				}
				if (role == ColumnRole.TAG || role == ColumnRole.ATTRIBUTE) {
					addTagIfPresent(point, colName, val);
				}
				else {
					addField(point, colName, val, def != null ? def.getType() : null);
				}
			}
			if (point.hasFields()) {
				points.add(point);
			}
			else {
				log.debug("InfluxDB 行数据未包含任何非空 Field，已跳过写入：measurement=[{}]", measurement);
			}
		}
		return points;
	}

	private static Map<String, ColumnDefinition> mergeColumnDefinitions(Map<String, ColumnDefinition> cachedColumns,
			List<ColumnDefinition> requestDefs) {
		Map<String, ColumnDefinition> merged = new LinkedHashMap<>();
		if (cachedColumns != null) {
			merged.putAll(cachedColumns);
		}
		if (requestDefs != null) {
			for (ColumnDefinition def : requestDefs) {
				if (def != null && def.getName() != null) {
					merged.put(def.getName(), def);
				}
			}
		}
		return merged;
	}

	private static String resolveTimeColumnName(String configuredTimeCol, Map<String, ColumnDefinition> colDefs,
			Map<String, Object> sampleRow) {
		if (configuredTimeCol != null && !configuredTimeCol.isBlank()) {
			return configuredTimeCol.trim();
		}
		for (ColumnDefinition def : colDefs.values()) {
			if (def.getEffectiveRole() == ColumnRole.TIME && def.getName() != null) {
				return def.getName();
			}
		}
		if (sampleRow != null) {
			if (sampleRow.containsKey("ts")) {
				return "ts";
			}
			if (sampleRow.containsKey("time")) {
				return "time";
			}
		}
		return "ts";
	}

	private static void addTagIfPresent(Point point, String key, Object value) {
		if (key == null || key.isBlank() || value == null) {
			return;
		}
		String str = String.valueOf(value).trim();
		if (!str.isEmpty()) {
			point.addTag(key.trim(), str);
		}
	}

	private static void applyTimestamp(Point point, Object rawTime, WritePrecision precision) {
		if (rawTime == null) {
			point.time(Instant.now(), precision);
			return;
		}
		if (rawTime instanceof Instant instant) {
			point.time(instant, precision);
			return;
		}
		if (rawTime instanceof Number numVal) {
			long raw = numVal.longValue();
			switch (precision) {
				case MS -> point.time(raw, WritePrecision.MS);
				case S -> {
					if (Math.abs(raw) >= MILLIS_THRESHOLD_FOR_SECONDS) {
						point.time(Instant.ofEpochMilli(raw), WritePrecision.S);
					}
					else {
						point.time(raw, WritePrecision.S);
					}
				}
				case US -> {
					if (Math.abs(raw) < MICROS_THRESHOLD) {
						point.time(Instant.ofEpochMilli(raw), WritePrecision.US);
					}
					else {
						point.time(raw, WritePrecision.US);
					}
				}
				case NS -> {
					if (Math.abs(raw) < NANOS_THRESHOLD) {
						point.time(Instant.ofEpochMilli(raw), WritePrecision.NS);
					}
					else {
						point.time(raw, WritePrecision.NS);
					}
				}
			}
			return;
		}
		point.time(toInstant(rawTime), precision);
	}

	private static Instant toInstant(Object rawTime) {
		if (rawTime instanceof Date date) {
			return date.toInstant();
		}
		if (rawTime instanceof OffsetDateTime odt) {
			return odt.toInstant();
		}
		if (rawTime instanceof ZonedDateTime zdt) {
			return zdt.toInstant();
		}
		if (rawTime instanceof LocalDateTime ldt) {
			return ldt.atZone(ZoneId.systemDefault()).toInstant();
		}
		if (rawTime instanceof LocalDate ld) {
			return ld.atStartOfDay(ZoneId.systemDefault()).toInstant();
		}
		String str = String.valueOf(rawTime).trim();
		if (str.isEmpty()) {
			return Instant.now();
		}
		try {
			return Instant.ofEpochMilli(Long.parseLong(str));
		}
		catch (NumberFormatException ignored) {
			// Fall through to ISO-8601 parse
		}
		try {
			return Instant.parse(str);
		}
		catch (DateTimeParseException ex) {
			return Instant.now();
		}
	}

	private static void addField(Point point, String name, Object value, ColumnType columnType) {
		if (columnType != null) {
			switch (columnType) {
				case BOOLEAN -> {
					point.addField(name, toBoolean(value));
					return;
				}
				case TINYINT, SMALLINT, INT, BIGINT -> {
					point.addField(name, toLong(value));
					return;
				}
				case FLOAT, DOUBLE, DECIMAL -> {
					point.addField(name, toDouble(value));
					return;
				}
				case TIMESTAMP -> {
					point.addField(name, toEpochMillis(value));
					return;
				}
				case BINARY -> {
					String encoded = value instanceof byte[] bytes ? Base64.getEncoder().encodeToString(bytes)
							: String.valueOf(value);
					point.addField(name, encoded);
					return;
				}
				case VARCHAR, TEXT, DATE, JSON -> {
					if (value instanceof Map<?, ?> || value instanceof Collection<?>) {
						point.addField(name, JacksonUtils.toJsonStr(value));
					}
					else {
						point.addField(name, String.valueOf(value));
					}
					return;
				}
			}
		}
		// 无显式列类型时按运行时类型推断
		if (value instanceof Boolean boolVal) {
			point.addField(name, boolVal.booleanValue());
		}
		else if (value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long) {
			point.addField(name, ((Number) value).longValue());
		}
		else if (value instanceof Float || value instanceof Double || value instanceof BigDecimal) {
			point.addField(name, ((Number) value).doubleValue());
		}
		else if (value instanceof byte[] bytes) {
			point.addField(name, Base64.getEncoder().encodeToString(bytes));
		}
		else if (value instanceof Map<?, ?> || value instanceof Collection<?>) {
			point.addField(name, JacksonUtils.toJsonStr(value));
		}
		else {
			point.addField(name, String.valueOf(value));
		}
	}

	private static boolean toBoolean(Object value) {
		if (value instanceof Boolean b) {
			return b;
		}
		if (value instanceof Number n) {
			return n.intValue() != 0;
		}
		return Boolean.parseBoolean(String.valueOf(value).trim());
	}

	private static long toLong(Object value) {
		if (value instanceof Number n) {
			return n.longValue();
		}
		return Long.parseLong(String.valueOf(value).trim());
	}

	private static double toDouble(Object value) {
		if (value instanceof Number n) {
			return n.doubleValue();
		}
		return Double.parseDouble(String.valueOf(value).trim());
	}

	private static long toEpochMillis(Object value) {
		if (value instanceof Number n) {
			return n.longValue();
		}
		return toInstant(value).toEpochMilli();
	}

}
