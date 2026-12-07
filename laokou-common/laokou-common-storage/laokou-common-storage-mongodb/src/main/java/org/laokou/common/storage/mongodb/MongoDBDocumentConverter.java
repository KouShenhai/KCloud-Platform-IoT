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

import org.bson.Document;
import org.bson.types.Binary;
import org.bson.types.Decimal128;
import org.laokou.common.storage.model.BatchInsertRequest;
import org.laokou.common.storage.model.ColumnDefinition;
import org.laokou.common.storage.model.ColumnType;

import java.math.BigDecimal;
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
 * MongoDB BSON {@link Document} 转换器：将统一行数据转换为原生 BSON 文档（自动适配
 * {@link Date}、{@link Decimal128}、 {@link Binary} 与嵌套 JSON 文档）.
 *
 * @author laokou
 */
public final class MongoDBDocumentConverter {

	private MongoDBDocumentConverter() {
	}

	/**
	 * 将批量写入请求转换为 MongoDB {@link Document} 列表.
	 */
	public static List<Document> toDocuments(BatchInsertRequest request, boolean timeSeries, String timeField,
			String metaField) {
		List<Map<String, Object>> rows = request.getRows();
		if (rows == null || rows.isEmpty()) {
			return List.of();
		}
		List<String> columns = request.resolveColumns();
		Map<String, ColumnDefinition> colDefMap = buildColumnDefMap(request.getColumnDefinitions());
		Map<String, Object> commonTags = request.getTagValues();
		Object idColObj = request.getEffectiveProperties().get("idColumn");
		String idColumn = idColObj != null && !String.valueOf(idColObj).isBlank() ? String.valueOf(idColObj).trim()
				: null;

		List<Document> docs = new ArrayList<>(rows.size());
		for (Map<String, Object> row : rows) {
			if (row == null) {
				continue;
			}
			Document doc = new Document();
			if (commonTags != null && !commonTags.isEmpty()) {
				for (Map.Entry<String, Object> entry : commonTags.entrySet()) {
					if (entry.getKey() != null && !entry.getKey().isBlank()) {
						doc.put(entry.getKey(), toBsonValue(entry.getValue(), colDefMap.get(entry.getKey())));
					}
				}
			}
			if (columns != null && !columns.isEmpty()) {
				for (String col : columns) {
					if (col == null || col.isBlank() || !row.containsKey(col)) {
						continue;
					}
					doc.put(col, toBsonValue(row.get(col), colDefMap.get(col)));
				}
			}
			else {
				for (Map.Entry<String, Object> entry : row.entrySet()) {
					if (entry.getKey() != null && !entry.getKey().isBlank()) {
						doc.put(entry.getKey(), toBsonValue(entry.getValue(), colDefMap.get(entry.getKey())));
					}
				}
			}
			if (idColumn != null && row.get(idColumn) != null && !doc.containsKey("_id")) {
				doc.put("_id", toBsonValue(row.get(idColumn), colDefMap.get(idColumn)));
			}
			if (timeSeries && timeField != null && !timeField.isBlank()) {
				Object tsVal = doc.get(timeField);
				if (!(tsVal instanceof Date)) {
					doc.put(timeField, toDate(tsVal));
				}
				if (metaField != null && !metaField.isBlank() && !doc.containsKey(metaField)) {
					Document meta = new Document();
					for (ColumnDefinition def : colDefMap.values()) {
						if (def.getEffectiveRole() == org.laokou.common.storage.model.ColumnRole.TAG
								&& doc.containsKey(def.getName())) {
							meta.put(def.getName(), doc.get(def.getName()));
						}
					}
					if (!meta.isEmpty()) {
						doc.put(metaField, meta);
					}
				}
			}
			docs.add(doc);
		}
		return docs;
	}

	public static Object toBsonValue(Object value, ColumnDefinition colDef) {
		if (value == null) {
			return null;
		}
		if (value instanceof Instant instant) {
			return Date.from(instant);
		}
		if (value instanceof OffsetDateTime odt) {
			return Date.from(odt.toInstant());
		}
		if (value instanceof ZonedDateTime zdt) {
			return Date.from(zdt.toInstant());
		}
		if (value instanceof LocalDateTime ldt) {
			return Date.from(ldt.atZone(ZoneId.systemDefault()).toInstant());
		}
		if (value instanceof LocalDate ld) {
			return Date.from(ld.atStartOfDay(ZoneId.systemDefault()).toInstant());
		}
		if (value instanceof BigDecimal bd) {
			return new Decimal128(bd);
		}
		if (value instanceof byte[] bytes) {
			return new Binary(bytes);
		}
		if (colDef != null && colDef.getType() == ColumnType.JSON && value instanceof String jsonStr) {
			String trimmed = jsonStr.trim();
			if (trimmed.startsWith("{") && trimmed.endsWith("}")) {
				try {
					return Document.parse(trimmed);
				}
				catch (RuntimeException ignored) {
					return jsonStr;
				}
			}
		}
		return value;
	}

	private static Date toDate(Object value) {
		if (value instanceof Date date) {
			return date;
		}
		if (value instanceof Number num) {
			return new Date(num.longValue());
		}
		if (value instanceof Instant instant) {
			return Date.from(instant);
		}
		if (value != null) {
			try {
				return Date.from(Instant.parse(String.valueOf(value).trim()));
			}
			catch (RuntimeException ignored) {
				// fallback to current time
			}
		}
		return new Date();
	}

	private static Map<String, ColumnDefinition> buildColumnDefMap(List<ColumnDefinition> defs) {
		if (defs == null || defs.isEmpty()) {
			return Map.of();
		}
		Map<String, ColumnDefinition> map = new LinkedHashMap<>(defs.size());
		for (ColumnDefinition def : defs) {
			if (def != null && def.getName() != null) {
				map.put(def.getName(), def);
			}
		}
		return map;
	}

}
