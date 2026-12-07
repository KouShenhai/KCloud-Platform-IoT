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

package org.laokou.common.storage.iotdb;

import org.laokou.common.storage.model.ColumnRole;
import org.laokou.common.storage.model.ColumnType;
import org.apache.tsfile.enums.ColumnCategory;
import org.apache.tsfile.enums.TSDataType;
import org.apache.tsfile.file.metadata.enums.CompressionType;
import org.apache.tsfile.file.metadata.enums.TSEncoding;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Date;
import java.util.Map;

/**
 * IoTDB 数据类型、编码方式、压缩算法与值转换映射器.
 *
 * @author laokou
 */
public final class IoTDBTypeMapper {

	private IoTDBTypeMapper() {
	}

	public static TSDataType toTsDataType(ColumnType columnType, ColumnRole role) {
		if (role == ColumnRole.TAG || role == ColumnRole.ATTRIBUTE) {
			return TSDataType.STRING;
		}
		if (role == ColumnRole.TIME) {
			return TSDataType.TIMESTAMP;
		}
		if (columnType == null) {
			return TSDataType.STRING;
		}
		return switch (columnType) {
			case BOOLEAN -> TSDataType.BOOLEAN;
			case TINYINT, SMALLINT, INT -> TSDataType.INT32;
			case BIGINT -> TSDataType.INT64;
			case FLOAT -> TSDataType.FLOAT;
			case DOUBLE, DECIMAL -> TSDataType.DOUBLE;
			case VARCHAR, JSON -> TSDataType.STRING;
			case TEXT -> TSDataType.TEXT;
			case TIMESTAMP -> TSDataType.TIMESTAMP;
			case DATE -> TSDataType.DATE;
			case BINARY -> TSDataType.BLOB;
		};
	}

	public static ColumnCategory toColumnCategory(ColumnRole role) {
		if (role == null) {
			return ColumnCategory.FIELD;
		}
		return switch (role) {
			case TAG -> ColumnCategory.TAG;
			case ATTRIBUTE -> ColumnCategory.ATTRIBUTE;
			case TIME -> ColumnCategory.TIME;
			default -> ColumnCategory.FIELD;
		};
	}

	public static TSEncoding defaultEncoding(TSDataType dataType) {
		if (dataType == null) {
			return TSEncoding.PLAIN;
		}
		return switch (dataType) {
			case BOOLEAN -> TSEncoding.RLE;
			case INT32, INT64, TIMESTAMP, DATE -> TSEncoding.TS_2DIFF;
			case FLOAT, DOUBLE -> TSEncoding.GORILLA;
			default -> TSEncoding.PLAIN;
		};
	}

	public static CompressionType defaultCompression() {
		return CompressionType.SNAPPY;
	}

	public static TSDataType inferTsDataType(Object sampleValue) {
		if (sampleValue == null) {
			return TSDataType.STRING;
		}
		if (sampleValue instanceof Boolean) {
			return TSDataType.BOOLEAN;
		}
		if (sampleValue instanceof Byte || sampleValue instanceof Short || sampleValue instanceof Integer) {
			return TSDataType.INT32;
		}
		if (sampleValue instanceof Long) {
			return TSDataType.INT64;
		}
		if (sampleValue instanceof Float) {
			return TSDataType.FLOAT;
		}
		if (sampleValue instanceof Double || sampleValue instanceof BigDecimal) {
			return TSDataType.DOUBLE;
		}
		if (sampleValue instanceof Instant || sampleValue instanceof Timestamp || sampleValue instanceof LocalDateTime
				|| sampleValue instanceof OffsetDateTime || sampleValue instanceof ZonedDateTime
				|| sampleValue instanceof Date) {
			return TSDataType.TIMESTAMP;
		}
		if (sampleValue instanceof LocalDate) {
			return TSDataType.DATE;
		}
		if (sampleValue instanceof byte[]) {
			return TSDataType.BLOB;
		}
		return TSDataType.STRING;
	}

	public static long toEpochMillis(Object value, long fallbackMillis) {
		if (value == null) {
			return fallbackMillis;
		}
		if (value instanceof Number numVal) {
			return numVal.longValue();
		}
		if (value instanceof Instant instant) {
			return instant.toEpochMilli();
		}
		if (value instanceof Timestamp ts) {
			return ts.getTime();
		}
		if (value instanceof Date date) {
			return date.getTime();
		}
		if (value instanceof LocalDateTime ldt) {
			return ldt.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
		}
		if (value instanceof OffsetDateTime odt) {
			return odt.toInstant().toEpochMilli();
		}
		if (value instanceof ZonedDateTime zdt) {
			return zdt.toInstant().toEpochMilli();
		}
		if (value instanceof LocalDate ld) {
			return ld.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli();
		}
		try {
			return Long.parseLong(String.valueOf(value).trim());
		}
		catch (NumberFormatException ex) {
			return fallbackMillis;
		}
	}

	public static String resolveTimeColumnName(String configuredTimeColumn, Map<String, Object> sampleRow) {
		if (configuredTimeColumn != null && !configuredTimeColumn.isBlank()) {
			return configuredTimeColumn.trim();
		}
		if (sampleRow != null) {
			if (sampleRow.containsKey("time")) {
				return "time";
			}
			if (sampleRow.containsKey("ts")) {
				return "ts";
			}
		}
		return "time";
	}

	public static byte[] toBytes(Object value) {
		if (value instanceof byte[] bytes) {
			return bytes;
		}
		return String.valueOf(value).getBytes(StandardCharsets.UTF_8);
	}

	public static LocalDate toLocalDate(Object value) {
		if (value instanceof LocalDate ld) {
			return ld;
		}
		if (value instanceof LocalDateTime ldt) {
			return ldt.toLocalDate();
		}
		if (value instanceof Instant instant) {
			return instant.atZone(ZoneId.systemDefault()).toLocalDate();
		}
		return LocalDate.parse(String.valueOf(value).trim());
	}

}
