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

package org.laokou.common.storage.tdengine;

import com.taosdata.jdbc.TaosPrepareStatement;
import org.laokou.common.storage.model.ColumnDefinition;
import org.laokou.common.storage.model.ColumnRole;
import org.laokou.common.storage.model.ColumnType;

import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * TDengine 原生 Stmt2 列式二进制参数绑定器（支持 0-based TAG 绑定、列式 List 绑定与多子表合批写入）.
 *
 * @author laokou
 */
public final class TDengineColumnarBinder {

	private TDengineColumnarBinder() {
	}

	/**
	 * 将单个子表（或普通表）的多行数据按列式二进制方式绑定到 {@link TaosPrepareStatement} 并加入批次.
	 */
	public static void bindTableChunk(TaosPrepareStatement taosStmt, String subTableName, boolean bindDynamicTableName,
			List<String> tagKeys, Map<String, Object> tagValues, List<String> columns,
			List<ColumnDefinition> columnDefinitions, String timeColumn, List<Map<String, Object>> rows)
			throws SQLException {
		if (bindDynamicTableName && subTableName != null && !subTableName.isBlank()) {
			taosStmt.setTableName(subTableName);
		}
		if (tagKeys != null && !tagKeys.isEmpty()) {
			for (int i = 0; i < tagKeys.size(); i++) {
				Object tagVal = tagValues != null ? tagValues.get(tagKeys.get(i)) : null;
				bindTagValue(taosStmt, i, tagVal);
			}
		}

		Map<String, ColumnDefinition> defMap = indexDefinitions(columnDefinitions);
		for (int colIdx = 0; colIdx < columns.size(); colIdx++) {
			String colName = columns.get(colIdx);
			ColumnDefinition def = defMap.get(colName);
			boolean isTimeCol = (colIdx == 0 && (timeColumn == null || timeColumn.isBlank()))
					|| (timeColumn != null && timeColumn.equalsIgnoreCase(colName)) || (def != null
							&& (def.getEffectiveRole() == ColumnRole.TIME || def.getType() == ColumnType.TIMESTAMP));
			ColumnType resolvedType = resolveColumnType(def, isTimeCol, rows, colName);
			bindColumnValues(taosStmt, colIdx, resolvedType, rows, colName);
		}
		taosStmt.columnDataAddBatch();
	}

	private static void bindTagValue(TaosPrepareStatement taosStmt, int tagIdx, Object value) throws SQLException {
		if (value == null) {
			taosStmt.setTagNull(tagIdx, Types.NVARCHAR);
			return;
		}
		if (value instanceof Boolean boolVal) {
			taosStmt.setTagBoolean(tagIdx, boolVal);
		}
		else if (value instanceof Byte byteVal) {
			taosStmt.setTagByte(tagIdx, byteVal);
		}
		else if (value instanceof Short shortVal) {
			taosStmt.setTagShort(tagIdx, shortVal);
		}
		else if (value instanceof Integer intVal) {
			taosStmt.setTagInt(tagIdx, intVal);
		}
		else if (value instanceof Long longVal) {
			taosStmt.setTagLong(tagIdx, longVal);
		}
		else if (value instanceof Float floatVal) {
			taosStmt.setTagFloat(tagIdx, floatVal);
		}
		else if (value instanceof Double doubleVal) {
			taosStmt.setTagDouble(tagIdx, doubleVal);
		}
		else if (value instanceof Number numVal) {
			taosStmt.setTagDouble(tagIdx, numVal.doubleValue());
		}
		else if (value instanceof Instant || value instanceof Timestamp || value instanceof Date
				|| value instanceof LocalDateTime || value instanceof OffsetDateTime
				|| value instanceof ZonedDateTime) {
			taosStmt.setTagTimestamp(tagIdx, toEpochMillis(value));
		}
		else if (value instanceof byte[] bytes) {
			taosStmt.setTagVarbinary(tagIdx, bytes);
		}
		else {
			taosStmt.setTagNString(tagIdx, String.valueOf(value));
		}
	}

	private static void bindColumnValues(TaosPrepareStatement taosStmt, int colIdx, ColumnType type,
			List<Map<String, Object>> rows, String colName) throws SQLException {
		int size = rows.size();
		switch (type) {
			case TIMESTAMP, DATE -> {
				List<Long> list = new ArrayList<>(size);
				for (Map<String, Object> row : rows) {
					Object val = row != null ? row.get(colName) : null;
					list.add(val != null ? toEpochMillis(val) : null);
				}
				taosStmt.setTimestamp(colIdx, list);
			}
			case BOOLEAN -> {
				List<Boolean> list = new ArrayList<>(size);
				for (Map<String, Object> row : rows) {
					Object val = row != null ? row.get(colName) : null;
					list.add(val == null ? null
							: (val instanceof Boolean b ? b : Boolean.parseBoolean(String.valueOf(val))));
				}
				taosStmt.setBoolean(colIdx, list);
			}
			case TINYINT -> {
				List<Byte> list = new ArrayList<>(size);
				for (Map<String, Object> row : rows) {
					Object val = row != null ? row.get(colName) : null;
					list.add(val == null ? null
							: (val instanceof Number n ? n.byteValue() : Byte.parseByte(String.valueOf(val).trim())));
				}
				taosStmt.setByte(colIdx, list);
			}
			case SMALLINT -> {
				List<Short> list = new ArrayList<>(size);
				for (Map<String, Object> row : rows) {
					Object val = row != null ? row.get(colName) : null;
					list.add(val == null ? null : (val instanceof Number n ? n.shortValue()
							: Short.parseShort(String.valueOf(val).trim())));
				}
				taosStmt.setShort(colIdx, list);
			}
			case INT -> {
				List<Integer> list = new ArrayList<>(size);
				for (Map<String, Object> row : rows) {
					Object val = row != null ? row.get(colName) : null;
					list.add(val == null ? null
							: (val instanceof Number n ? n.intValue() : Integer.parseInt(String.valueOf(val).trim())));
				}
				taosStmt.setInt(colIdx, list);
			}
			case BIGINT -> {
				List<Long> list = new ArrayList<>(size);
				for (Map<String, Object> row : rows) {
					Object val = row != null ? row.get(colName) : null;
					list.add(val == null ? null
							: (val instanceof Number n ? n.longValue() : Long.parseLong(String.valueOf(val).trim())));
				}
				taosStmt.setLong(colIdx, list);
			}
			case FLOAT -> {
				List<Float> list = new ArrayList<>(size);
				for (Map<String, Object> row : rows) {
					Object val = row != null ? row.get(colName) : null;
					list.add(val == null ? null : (val instanceof Number n ? n.floatValue()
							: Float.parseFloat(String.valueOf(val).trim())));
				}
				taosStmt.setFloat(colIdx, list);
			}
			case DOUBLE, DECIMAL -> {
				List<Double> list = new ArrayList<>(size);
				for (Map<String, Object> row : rows) {
					Object val = row != null ? row.get(colName) : null;
					list.add(val == null ? null : (val instanceof Number n ? n.doubleValue()
							: Double.parseDouble(String.valueOf(val).trim())));
				}
				taosStmt.setDouble(colIdx, list);
			}
			case BINARY -> {
				List<byte[]> list = new ArrayList<>(size);
				int maxLen = 1;
				for (Map<String, Object> row : rows) {
					Object val = row != null ? row.get(colName) : null;
					if (val == null) {
						list.add(null);
					}
					else {
						byte[] bytes = val instanceof byte[] b ? b
								: String.valueOf(val).getBytes(StandardCharsets.UTF_8);
						maxLen = Math.max(maxLen, bytes.length);
						list.add(bytes);
					}
				}
				taosStmt.setVarbinary(colIdx, list, maxLen);
			}
			default -> {
				List<String> list = new ArrayList<>(size);
				int maxLen = 1;
				for (Map<String, Object> row : rows) {
					Object val = row != null ? row.get(colName) : null;
					if (val == null) {
						list.add(null);
					}
					else {
						String str = String.valueOf(val);
						maxLen = Math.max(maxLen, str.length());
						list.add(str);
					}
				}
				taosStmt.setNString(colIdx, list, maxLen);
			}
		}
	}

	private static ColumnType resolveColumnType(ColumnDefinition def, boolean isTimeCol, List<Map<String, Object>> rows,
			String colName) {
		if (isTimeCol) {
			return ColumnType.TIMESTAMP;
		}
		if (def != null && def.getType() != null) {
			return def.getType();
		}
		for (Map<String, Object> row : rows) {
			if (row == null) {
				continue;
			}
			Object sample = row.get(colName);
			if (sample == null) {
				continue;
			}
			if (sample instanceof Boolean) {
				return ColumnType.BOOLEAN;
			}
			if (sample instanceof Byte) {
				return ColumnType.TINYINT;
			}
			if (sample instanceof Short) {
				return ColumnType.SMALLINT;
			}
			if (sample instanceof Integer) {
				return ColumnType.INT;
			}
			if (sample instanceof Long) {
				return ColumnType.BIGINT;
			}
			if (sample instanceof Float) {
				return ColumnType.FLOAT;
			}
			if (sample instanceof Number) {
				return ColumnType.DOUBLE;
			}
			if (sample instanceof Instant || sample instanceof Timestamp || sample instanceof Date
					|| sample instanceof LocalDateTime || sample instanceof OffsetDateTime
					|| sample instanceof ZonedDateTime || sample instanceof LocalDate) {
				return ColumnType.TIMESTAMP;
			}
			if (sample instanceof byte[]) {
				return ColumnType.BINARY;
			}
			return ColumnType.VARCHAR;
		}
		return ColumnType.VARCHAR;
	}

	private static Map<String, ColumnDefinition> indexDefinitions(List<ColumnDefinition> defs) {
		Map<String, ColumnDefinition> map = new LinkedHashMap<>();
		if (defs != null) {
			for (ColumnDefinition def : defs) {
				if (def != null && def.getName() != null) {
					map.put(def.getName().trim(), def);
				}
			}
		}
		return map;
	}

	private static long toEpochMillis(Object value) {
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
		return Long.parseLong(String.valueOf(value).trim());
	}

}
