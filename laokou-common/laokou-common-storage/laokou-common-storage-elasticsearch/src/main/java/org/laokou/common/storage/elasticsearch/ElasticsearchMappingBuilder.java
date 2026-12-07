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

import co.elastic.clients.elasticsearch._types.mapping.DynamicMapping;
import co.elastic.clients.elasticsearch._types.mapping.Property;
import co.elastic.clients.elasticsearch._types.mapping.TypeMapping;
import co.elastic.clients.elasticsearch.indices.CreateIndexRequest;
import co.elastic.clients.elasticsearch.indices.IndexSettings;
import co.elastic.clients.elasticsearch.indices.PutMappingRequest;
import org.laokou.common.i18n.common.exception.BizException;
import org.laokou.common.i18n.util.JacksonUtils;
import org.laokou.common.storage.model.AddColumnRequest;
import org.laokou.common.storage.model.ColumnDefinition;
import org.laokou.common.storage.model.ColumnRole;
import org.laokou.common.storage.model.ColumnType;
import org.laokou.common.storage.model.StorageConfig;
import org.laokou.common.storage.model.TableDefinition;
import org.laokou.common.storage.util.IdentifierValidator;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Base64;
import java.util.Collection;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Elasticsearch 索引映射与文档转换构建器：将统一 {@link TableDefinition} / {@link AddColumnRequest} /
 * {@link ColumnDefinition} 映射为 ES 原生 Mapping 与 Settings，并将行数据规范化为 ES 可安全序列化的文档结构.
 *
 * @author laokou
 */
public final class ElasticsearchMappingBuilder {

	public static final String DEFAULT_DATE_FORMAT = "strict_date_optional_time||epoch_millis";

	public static final String DEFAULT_LOCAL_DATE_FORMAT = "strict_date_optional_time||strict_date||epoch_millis";

	public static final int DEFAULT_IGNORE_ABOVE = 256;

	public static final String DEFAULT_REFRESH_INTERVAL = "1s";

	private ElasticsearchMappingBuilder() {
	}

	/**
	 * 构建 ES 创建索引请求（含 shards / replicas / refresh_interval / alias / properties 映射）.
	 */
	public static CreateIndexRequest buildCreateIndexRequest(String indexName, TableDefinition table,
			StorageConfig config) {
		if (table == null) {
			throw new BizException("B_Storage_TableNull", "表/索引定义不能为空");
		}
		Map<String, Object> tableProps = table.getEffectiveProperties();
		String jsonMapping = resolveStringProperty(tableProps, "jsonMapping",
				ElasticsearchConfigResolver.resolveOption(config, "jsonMapping", "text"));

		CreateIndexRequest.Builder builder = new CreateIndexRequest.Builder().index(indexName)
			.settings(buildSettings(tableProps, config))
			.mappings(buildTypeMapping(table.getAllColumns(), jsonMapping));

		String alias = resolveStringProperty(tableProps, "alias", null);
		if (alias != null && !alias.isBlank()) {
			builder.aliases(alias.trim().toLowerCase(Locale.ROOT), fn -> fn.isWriteIndex(true));
		}
		return builder.build();
	}

	/**
	 * 构建 ES 动态扩列请求（PUT /{index}/_mapping）.
	 */
	public static PutMappingRequest buildPutMappingRequest(String indexName, AddColumnRequest request,
			StorageConfig config) {
		if (request == null) {
			throw new BizException("B_Storage_AddColumnRequestNull", "增加字段请求不能为空");
		}
		List<ColumnDefinition> columns = request.getColumns();
		if (columns == null || columns.isEmpty()) {
			throw new BizException("B_Storage_ColumnsEmpty", "待增加的字段列表不能为空");
		}
		String jsonMapping = resolveStringProperty(request.getEffectiveProperties(), "jsonMapping",
				ElasticsearchConfigResolver.resolveOption(config, "jsonMapping", "text"));
		Map<String, Property> properties = new LinkedHashMap<>(columns.size());
		for (ColumnDefinition col : columns) {
			if (col == null) {
				continue;
			}
			String fieldName = IdentifierValidator.requireIdentifier(col.getName(), "字段名");
			properties.put(fieldName, toProperty(col, jsonMapping));
		}
		if (properties.isEmpty()) {
			throw new BizException("B_Storage_ColumnsEmpty", "待增加的有效字段列表不能为空");
		}
		return new PutMappingRequest.Builder().index(indexName).properties(properties).build();
	}

	/**
	 * 将统一字段定义转换为 Elasticsearch {@link Property}.
	 */
	public static Property toProperty(ColumnDefinition column, String jsonMapping) {
		ColumnRole role = column.getEffectiveRole();
		if (role == ColumnRole.TIME) {
			return Property.of(p -> p.date(d -> d.format(DEFAULT_DATE_FORMAT)));
		}
		ColumnType type = column.getType();
		if (role == ColumnRole.TAG || role == ColumnRole.ATTRIBUTE) {
			if (type == ColumnType.BIGINT) {
				return Property.of(p -> p.long_(l -> l));
			}
			if (type == ColumnType.INT) {
				return Property.of(p -> p.integer(i -> i));
			}
			if (type == ColumnType.SMALLINT) {
				return Property.of(p -> p.short_(s -> s));
			}
			if (type == ColumnType.TINYINT) {
				return Property.of(p -> p.byte_(b -> b));
			}
			if (type == ColumnType.BOOLEAN) {
				return Property.of(p -> p.boolean_(b -> b));
			}
			int ignoreAbove = resolveIgnoreAbove(column);
			return Property.of(p -> p.keyword(k -> k.ignoreAbove(ignoreAbove)));
		}
		if (type == null) {
			return Property.of(p -> p.keyword(k -> k.ignoreAbove(DEFAULT_IGNORE_ABOVE)));
		}
		return switch (type) {
			case BOOLEAN -> Property.of(p -> p.boolean_(b -> b));
			case TINYINT -> Property.of(p -> p.byte_(b -> b));
			case SMALLINT -> Property.of(p -> p.short_(s -> s));
			case INT -> Property.of(p -> p.integer(i -> i));
			case BIGINT -> Property.of(p -> p.long_(l -> l));
			case FLOAT -> Property.of(p -> p.float_(f -> f));
			case DOUBLE -> Property.of(p -> p.double_(d -> d));
			case DECIMAL -> buildDecimalProperty(column);
			case VARCHAR -> {
				int ignoreAbove = resolveIgnoreAbove(column);
				yield Property.of(p -> p.keyword(k -> k.ignoreAbove(ignoreAbove)));
			}
			case TEXT -> Property
				.of(p -> p.text(t -> t.fields("keyword", f -> f.keyword(k -> k.ignoreAbove(DEFAULT_IGNORE_ABOVE)))));
			case TIMESTAMP -> Property.of(p -> p.date(d -> d.format(DEFAULT_DATE_FORMAT)));
			case DATE -> Property.of(p -> p.date(d -> d.format(DEFAULT_LOCAL_DATE_FORMAT)));
			case BINARY -> Property.of(p -> p.binary(b -> b));
			case JSON -> buildJsonProperty(jsonMapping);
		};
	}

	/**
	 * 将单行数据转换为 ES 可安全序列化的文档 Map（自动转换 java.time.* / Date / byte[] 等类型，过滤 _id 元字段）.
	 */
	public static Map<String, Object> normalizeDocument(Map<String, Object> row, List<String> columns,
			Map<String, Object> commonTags, Map<String, ColumnDefinition> colDefMap, String jsonMapping) {
		Map<String, Object> doc = new LinkedHashMap<>();
		if (commonTags != null && !commonTags.isEmpty()) {
			for (Map.Entry<String, Object> entry : commonTags.entrySet()) {
				String key = entry.getKey();
				if (key != null && !key.isBlank() && !"_id".equals(key)) {
					doc.put(key, normalizeValue(entry.getValue(), colDefMap.get(key), jsonMapping));
				}
			}
		}
		if (row == null) {
			return doc;
		}
		if (columns != null && !columns.isEmpty()) {
			for (String col : columns) {
				if (col == null || col.isBlank() || "_id".equals(col)) {
					continue;
				}
				if (row.containsKey(col)) {
					doc.put(col, normalizeValue(row.get(col), colDefMap.get(col), jsonMapping));
				}
			}
		}
		else {
			for (Map.Entry<String, Object> entry : row.entrySet()) {
				String key = entry.getKey();
				if (key == null || key.isBlank() || "_id".equals(key)) {
					continue;
				}
				doc.put(key, normalizeValue(entry.getValue(), colDefMap.get(key), jsonMapping));
			}
		}
		return doc;
	}

	/**
	 * 规范化单个字段值以确保兼容 JacksonJsonpMapper 与 ES 字段映射类型.
	 */
	public static Object normalizeValue(Object value, ColumnDefinition colDef, String jsonMapping) {
		if (value == null) {
			return null;
		}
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
			return ldt.atZone(ZoneId.systemDefault()).toInstant().toString();
		}
		if (value instanceof LocalDate ld) {
			return ld.toString();
		}
		if (value instanceof Date date) {
			return date.toInstant().toString();
		}
		if (value instanceof byte[] bytes) {
			return Base64.getEncoder().encodeToString(bytes);
		}
		if (colDef != null && colDef.getType() == ColumnType.JSON && !"object".equalsIgnoreCase(jsonMapping)
				&& !"flattened".equalsIgnoreCase(jsonMapping)
				&& (value instanceof Map<?, ?> || value instanceof Collection<?>)) {
			return JacksonUtils.toJsonStr(value);
		}
		return value;
	}

	private static TypeMapping buildTypeMapping(List<ColumnDefinition> columns, String jsonMapping) {
		TypeMapping.Builder mappingBuilder = new TypeMapping.Builder().dynamic(DynamicMapping.True);
		if (columns != null) {
			for (ColumnDefinition col : columns) {
				if (col == null) {
					continue;
				}
				String fieldName = IdentifierValidator.requireIdentifier(col.getName(), "字段名");
				mappingBuilder.properties(fieldName, toProperty(col, jsonMapping));
			}
		}
		return mappingBuilder.build();
	}

	private static IndexSettings buildSettings(Map<String, Object> tableProps, StorageConfig config) {
		int shards = resolveIntProperty(tableProps, "shards", resolveIntProperty(tableProps, "numberOfShards",
				ElasticsearchConfigResolver.resolveIntOption(config, "shards", 1)));
		int replicas = resolveIntProperty(tableProps, "replicas", resolveIntProperty(tableProps, "numberOfReplicas",
				ElasticsearchConfigResolver.resolveIntOption(config, "replicas", 1)));
		String refreshInterval = resolveStringProperty(tableProps, "refreshInterval",
				ElasticsearchConfigResolver.resolveOption(config, "refreshInterval", DEFAULT_REFRESH_INTERVAL));
		return new IndexSettings.Builder().numberOfShards(String.valueOf(Math.max(1, shards)))
			.numberOfReplicas(String.valueOf(Math.max(0, replicas)))
			.refreshInterval(fn -> fn.time(refreshInterval))
			.build();
	}

	private static Property buildDecimalProperty(ColumnDefinition column) {
		Integer scale = column.getScale();
		if (scale != null && scale > 0) {
			double factor = Math.pow(10.0D, Math.min(scale, 6));
			return Property.of(p -> p.scaledFloat(sf -> sf.scalingFactor(factor)));
		}
		return Property.of(p -> p.double_(d -> d));
	}

	private static Property buildJsonProperty(String jsonMapping) {
		if ("object".equalsIgnoreCase(jsonMapping)) {
			return Property.of(p -> p.object(o -> o.enabled(true)));
		}
		if ("flattened".equalsIgnoreCase(jsonMapping)) {
			return Property.of(p -> p.flattened(f -> f));
		}
		return Property.of(p -> p.text(t -> t));
	}

	private static int resolveIgnoreAbove(ColumnDefinition column) {
		Integer length = column.getLength();
		return (length != null && length > 0) ? length : DEFAULT_IGNORE_ABOVE;
	}

	private static String resolveStringProperty(Map<String, Object> props, String key, String defaultValue) {
		if (props == null) {
			return defaultValue;
		}
		Object value = props.get(key);
		if (value == null) {
			return defaultValue;
		}
		String str = String.valueOf(value).trim();
		return str.isEmpty() ? defaultValue : str;
	}

	private static int resolveIntProperty(Map<String, Object> props, String key, int defaultValue) {
		if (props == null) {
			return defaultValue;
		}
		Object value = props.get(key);
		if (value == null) {
			return defaultValue;
		}
		if (value instanceof Number num) {
			return num.intValue();
		}
		try {
			return Integer.parseInt(String.valueOf(value).trim());
		}
		catch (NumberFormatException ex) {
			return defaultValue;
		}
	}

}
