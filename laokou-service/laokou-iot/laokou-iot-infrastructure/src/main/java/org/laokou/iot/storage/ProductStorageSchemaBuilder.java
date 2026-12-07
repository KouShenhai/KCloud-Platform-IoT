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

package org.laokou.iot.storage;

import lombok.extern.slf4j.Slf4j;
import org.laokou.common.i18n.util.JacksonUtils;
import org.laokou.common.mqtt.client.message.UpReportPropertiesDeviceMessage;
import org.laokou.common.storage.model.AddColumnRequest;
import org.laokou.common.storage.model.BatchInsertRequest;
import org.laokou.common.storage.model.ColumnDefinition;
import org.laokou.common.storage.model.ColumnRole;
import org.laokou.common.storage.model.ColumnType;
import org.laokou.common.storage.model.StorageConfig;
import org.laokou.common.storage.model.StorageType;
import org.laokou.common.storage.model.TableDefinition;
import org.laokou.common.storage.model.TableType;
import org.laokou.iot.thing.model.gatewayimpl.database.dataobject.ThingModelDO;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 按产品与物模型动态拆列建表、扩列及构建批量写入请求的统一构造器.
 *
 * @author laokou
 */
@Slf4j
public final class ProductStorageSchemaBuilder {

	public static final String COL_TS = "ts";

	public static final String COL_DEVICE_SN = "device_sn";

	public static final String COL_DEVICE_ID = "device_id";

	public static final String COL_GATEWAY_SN = "gateway_sn";

	public static final String COL_TENANT_ID = "tenant_id";

	public static final String SUB_TABLE_KEY = "_sub_table_key";

	private static final Set<String> RESERVED_SYSTEM_COLUMNS = Set.of(COL_TS, COL_DEVICE_SN, COL_DEVICE_ID,
			COL_GATEWAY_SN, COL_TENANT_ID);

	private static final Pattern VALID_COLUMN_CODE = Pattern.compile("^[a-zA-Z_][a-zA-Z0-9_]{0,127}$");

	private static final Pattern NON_ALPHANUMERIC = Pattern.compile("[^a-zA-Z0-9_]");

	private static final int DEFAULT_TEXT_LENGTH = 64;

	private static final int MAX_VARCHAR_LENGTH = 4000;

	private ProductStorageSchemaBuilder() {
	}

	/**
	 * 产品表 / TDengine 超级表统一命名规范.
	 */
	public static String productTableName(Long productId) {
		return "p_" + productId;
	}

	/**
	 * TDengine 子表前缀命名规范.
	 */
	public static String tdengineSubTablePrefix(Long productId) {
		return "d_" + productId;
	}

	/**
	 * 将物模型集合转换为去重后的逻辑列定义列表.
	 */
	public static List<ColumnDefinition> toThingModelColumns(List<ThingModelDO> models) {
		if (models == null || models.isEmpty()) {
			return List.of();
		}
		List<ColumnDefinition> result = new ArrayList<>(models.size());
		Set<String> seen = new LinkedHashSet<>();
		for (ThingModelDO model : models) {
			if (model == null || !StringUtils.hasText(model.getCode())) {
				continue;
			}
			String code = model.getCode().trim();
			String lower = code.toLowerCase(Locale.ROOT);
			if (RESERVED_SYSTEM_COLUMNS.contains(lower)) {
				log.warn("物模型编码 [{}] 与系统保留列冲突，已跳过建列", code);
				continue;
			}
			if (!VALID_COLUMN_CODE.matcher(code).matches()) {
				log.warn("物模型编码 [{}] 包含非法表字段字符，已跳过建列", code);
				continue;
			}
			if (seen.add(lower)) {
				result.add(toColumnDefinition(model));
			}
		}
		return result;
	}

	/**
	 * 将单个物模型映射为跨数据源统一的逻辑字段定义（自动识别 step 小数精度与 text/enum 长度）.
	 */
	public static ColumnDefinition toColumnDefinition(ThingModelDO model) {
		String code = model.getCode().trim();
		String dataType = model.getDataType() != null ? model.getDataType().trim().toLowerCase(Locale.ROOT) : "text";
		Map<String, Object> specMap = parseSpecMap(model.getSpec());

		ColumnDefinition.ColumnDefinitionBuilder builder = ColumnDefinition.builder()
			.name(code)
			.role(ColumnRole.FIELD)
			.nullable(true)
			.comment(model.getName());

		switch (dataType) {
			case "int" -> {
				int scale = extractStepScale(specMap);
				if (scale > 0) {
					builder.type(ColumnType.DECIMAL).length(18).scale(scale);
				}
				else {
					builder.type(ColumnType.INT);
				}
			}
			case "long" -> {
				int scale = extractStepScale(specMap);
				if (scale > 0) {
					builder.type(ColumnType.DECIMAL).length(24).scale(scale);
				}
				else {
					builder.type(ColumnType.BIGINT);
				}
			}
			case "float" -> builder.type(ColumnType.FLOAT);
			case "double" -> builder.type(ColumnType.DOUBLE);
			case "boolean", "bool" -> builder.type(ColumnType.BOOLEAN);
			case "timestamp", "datetime" -> builder.type(ColumnType.TIMESTAMP);
			case "date" -> builder.type(ColumnType.DATE);
			case "json" -> builder.type(ColumnType.JSON);
			default -> {
				// text / enum 等文本类型
				int length = extractTextLength(specMap);
				if (length > MAX_VARCHAR_LENGTH) {
					builder.type(ColumnType.TEXT).length(length);
				}
				else {
					builder.type(ColumnType.VARCHAR).length(length);
				}
			}
		}
		return builder.build();
	}

	/**
	 * 构建按产品拆列的表定义（TDengine 自动使用超级表，TimescaleDB 自动使用超表，其余使用关系型/表模型表）.
	 */
	public static TableDefinition buildTableDefinition(ProductSchemaMeta schema, StorageConfig sourceConfig) {
		String normalizedType = StorageType.normalize(sourceConfig.getType());
		TableType tableType = resolveTableType(normalizedType);

		List<ColumnDefinition> columns = new ArrayList<>(schema.thingModelColumns().size() + 1);
		columns.add(timeColumnDefinition());
		columns.addAll(schema.thingModelColumns());

		return TableDefinition.builder()
			.name(schema.tableName())
			.tableType(tableType)
			.timeColumn(COL_TS)
			.ifNotExists(true)
			.comment(schema.productName())
			.columns(columns)
			.tags(systemTagDefinitions())
			.build();
	}

	/**
	 * 构建产品新增物模型字段的动态加列请求（TDengine 自动指定 SUPER_TABLE 以生成 ALTER STABLE）.
	 */
	public static AddColumnRequest buildAddColumnRequest(ProductSchemaMeta schema, StorageConfig sourceConfig,
			List<ColumnDefinition> newColumns) {
		String normalizedType = StorageType.normalize(sourceConfig.getType());
		TableType tableType = StorageType.TDENGINE.equals(normalizedType) ? TableType.SUPER_TABLE : TableType.NORMAL;
		return AddColumnRequest.builder()
			.tableName(schema.tableName())
			.tableType(tableType)
			.ifNotExists(true)
			.columns(newColumns)
			.build();
	}

	/**
	 * 将同产品的一批 MQTT 上报消息构建为适配目标数据源原生高性能协议的 {@link BatchInsertRequest}.
	 */
	public static BatchInsertRequest buildBatchInsertRequest(ProductSchemaMeta schema, StorageConfig sourceConfig,
			List<UpReportPropertiesDeviceMessage> messages, Map<String, DeviceMeta> deviceMetaMap) {
		String normalizedType = StorageType.normalize(sourceConfig.getType());
		boolean isTDengine = StorageType.TDENGINE.equals(normalizedType);
		boolean isIoTDBTree = isIoTDBTreeMode(sourceConfig);

		List<ColumnDefinition> thingCols = schema.thingModelColumns();
		List<Map<String, Object>> rows = new ArrayList<>(messages.size());
		for (UpReportPropertiesDeviceMessage msg : messages) {
			DeviceMeta meta = deviceMetaMap.get(msg.getDeviceSn());
			if (meta == null) {
				continue;
			}
			Map<String, Object> row = new LinkedHashMap<>(thingCols.size() + 6);
			Instant reportTime = msg.getTimestamp() != null ? Instant.ofEpochMilli(msg.getTimestamp()) : Instant.now();
			row.put(COL_TS, reportTime);
			row.put(COL_DEVICE_SN, meta.deviceSn());
			row.put(COL_DEVICE_ID, meta.deviceId());
			row.put(COL_GATEWAY_SN, StringUtils.hasText(msg.getGatewaySn()) ? msg.getGatewaySn() : "");
			row.put(COL_TENANT_ID, meta.tenantId() != null ? meta.tenantId() : 1L);
			if (isTDengine || isIoTDBTree) {
				row.put(SUB_TABLE_KEY, buildSafeDeviceKey(meta));
			}

			Map<String, Object> props = msg.getProperties();
			for (ColumnDefinition col : thingCols) {
				Object raw = props != null ? props.get(col.getName()) : null;
				row.put(col.getName(), coerceValue(raw, col.getType(), col.getName()));
			}
			rows.add(row);
		}

		int parallelism = resolveParallelism(rows.size());
		if (isTDengine) {
			List<String> metricCols = new ArrayList<>(thingCols.size() + 1);
			List<ColumnDefinition> metricDefs = new ArrayList<>(thingCols.size() + 1);
			metricCols.add(COL_TS);
			metricDefs.add(timeColumnDefinition());
			for (ColumnDefinition col : thingCols) {
				metricCols.add(col.getName());
				metricDefs.add(col);
			}
			Map<String, Object> tagTemplate = new LinkedHashMap<>();
			tagTemplate.put(COL_DEVICE_SN, "");
			tagTemplate.put(COL_DEVICE_ID, 0L);
			tagTemplate.put(COL_GATEWAY_SN, "");
			tagTemplate.put(COL_TENANT_ID, 1L);

			return BatchInsertRequest.builder()
				.tableName(tdengineSubTablePrefix(schema.productId()))
				.superTableName(schema.tableName())
				.deviceIdColumn(SUB_TABLE_KEY)
				.timeColumn(COL_TS)
				.tagValues(tagTemplate)
				.columns(metricCols)
				.columnDefinitions(metricDefs)
				.rows(rows)
				.parallelism(parallelism)
				.build();
		}

		if (isIoTDBTree) {
			List<String> treeCols = new ArrayList<>(thingCols.size() + 1);
			List<ColumnDefinition> treeDefs = new ArrayList<>(thingCols.size() + 1);
			treeCols.add(COL_TS);
			treeDefs.add(timeColumnDefinition());
			for (ColumnDefinition col : thingCols) {
				treeCols.add(col.getName());
				treeDefs.add(col);
			}
			return BatchInsertRequest.builder()
				.tableName(schema.tableName())
				.deviceIdColumn(SUB_TABLE_KEY)
				.timeColumn(COL_TS)
				.columns(treeCols)
				.columnDefinitions(treeDefs)
				.rows(rows)
				.parallelism(parallelism)
				.build();
		}

		// TimescaleDB / MySQL / Oracle / SQL Server / IoTDB Table Model / Elasticsearch /
		// InfluxDB / MongoDB / ClickHouse / Doris / HBase
		List<ColumnDefinition> allDefs = new ArrayList<>(thingCols.size() + 5);
		allDefs.add(timeColumnDefinition());
		allDefs.addAll(systemTagDefinitions());
		allDefs.addAll(thingCols);
		List<String> allCols = new ArrayList<>(allDefs.size());
		for (ColumnDefinition def : allDefs) {
			allCols.add(def.getName());
		}

		return BatchInsertRequest.builder()
			.tableName(schema.tableName())
			.timeColumn(COL_TS)
			.columns(allCols)
			.columnDefinitions(allDefs)
			.rows(rows)
			.parallelism(parallelism)
			.build();
	}

	public static Object coerceValue(Object raw, ColumnType type, String colName) {
		if (raw == null || type == null) {
			return null;
		}
		try {
			return switch (type) {
				case BOOLEAN -> coerceBoolean(raw);
				case TINYINT -> raw instanceof Number n ? n.byteValue() : Byte.parseByte(String.valueOf(raw).trim());
				case SMALLINT ->
					raw instanceof Number n ? n.shortValue() : Short.parseShort(String.valueOf(raw).trim());
				case INT -> raw instanceof Number n ? n.intValue() : Integer.parseInt(String.valueOf(raw).trim());
				case BIGINT -> raw instanceof Number n ? n.longValue() : Long.parseLong(String.valueOf(raw).trim());
				case FLOAT -> raw instanceof Number n ? n.floatValue() : Float.parseFloat(String.valueOf(raw).trim());
				case DOUBLE ->
					raw instanceof Number n ? n.doubleValue() : Double.parseDouble(String.valueOf(raw).trim());
				case DECIMAL -> raw instanceof BigDecimal bd ? bd : new BigDecimal(String.valueOf(raw).trim());
				case VARCHAR, TEXT -> String.valueOf(raw);
				case JSON -> JacksonUtils.toJsonStr(raw);
				default -> raw;
			};
		}
		catch (RuntimeException ex) {
			log.debug("物模型字段 [{}] 值 [{}] 转换为类型 [{}] 失败，已降级为空值：{}", colName, raw, type, ex.getMessage());
			return null;
		}
	}

	private static Boolean coerceBoolean(Object raw) {
		if (raw instanceof Boolean b) {
			return b;
		}
		if (raw instanceof Number n) {
			return n.intValue() != 0;
		}
		String str = String.valueOf(raw).trim().toLowerCase(Locale.ROOT);
		if ("1".equals(str) || "true".equals(str) || "yes".equals(str)) {
			return Boolean.TRUE;
		}
		if ("0".equals(str) || "false".equals(str) || "no".equals(str)) {
			return Boolean.FALSE;
		}
		return null;
	}

	private static TableType resolveTableType(String normalizedType) {
		if (StorageType.TDENGINE.equals(normalizedType)) {
			return TableType.SUPER_TABLE;
		}
		if (StorageType.TIMESCALEDB.equals(normalizedType)) {
			return TableType.HYPERTABLE;
		}
		return TableType.NORMAL;
	}

	private static boolean isIoTDBTreeMode(StorageConfig config) {
		String normalized = StorageType.normalize(config.getType());
		if (StorageType.IOTDB_TREE.equals(normalized)) {
			return true;
		}
		if (!StorageType.IOTDB.equals(normalized)) {
			return false;
		}
		String modelProp = config.getPropertyAsString("model", config.getPropertyAsString("iotdb.model", null));
		if ("tree".equalsIgnoreCase(modelProp)) {
			return true;
		}
		String endpoint = config.getEndpoint();
		return endpoint != null && endpoint.toLowerCase(Locale.ROOT).contains("model=tree");
	}

	private static ColumnDefinition timeColumnDefinition() {
		return ColumnDefinition.builder()
			.name(COL_TS)
			.type(ColumnType.TIMESTAMP)
			.role(ColumnRole.TIME)
			.nullable(false)
			.comment("上报时间")
			.build();
	}

	private static List<ColumnDefinition> systemTagDefinitions() {
		return List.of(
				ColumnDefinition.builder()
					.name(COL_DEVICE_SN)
					.type(ColumnType.VARCHAR)
					.length(64)
					.role(ColumnRole.TAG)
					.nullable(false)
					.comment("设备序列号")
					.build(),
				ColumnDefinition.builder()
					.name(COL_DEVICE_ID)
					.type(ColumnType.BIGINT)
					.role(ColumnRole.TAG)
					.nullable(false)
					.comment("设备ID")
					.build(),
				ColumnDefinition.builder()
					.name(COL_GATEWAY_SN)
					.type(ColumnType.VARCHAR)
					.length(64)
					.role(ColumnRole.TAG)
					.comment("网关序列号")
					.build(),
				ColumnDefinition.builder()
					.name(COL_TENANT_ID)
					.type(ColumnType.BIGINT)
					.role(ColumnRole.TAG)
					.nullable(false)
					.comment("租户ID")
					.build());
	}

	private static String buildSafeDeviceKey(DeviceMeta meta) {
		if (meta.deviceId() != null) {
			return String.valueOf(meta.deviceId());
		}
		String sanitized = NON_ALPHANUMERIC.matcher(meta.deviceSn()).replaceAll("_");
		return sanitized.isEmpty() ? "unknown" : sanitized;
	}

	private static int resolveParallelism(int rowCount) {
		if (rowCount >= 10000) {
			return 4;
		}
		if (rowCount >= 2000) {
			return 2;
		}
		return 1;
	}

	private static Map<String, Object> parseSpecMap(String spec) {
		if (!StringUtils.hasText(spec)) {
			return Map.of();
		}
		try {
			return JacksonUtils.toMap(spec, String.class, Object.class);
		}
		catch (RuntimeException ex) {
			log.debug("解析物模型规格 JSON 失败，将使用默认类型规格：{}", ex.getMessage());
			return Map.of();
		}
	}

	private static int extractStepScale(Map<String, Object> specMap) {
		Object stepObj = specMap.get("step");
		if (stepObj == null) {
			return 0;
		}
		String step = String.valueOf(stepObj).trim();
		int dotIdx = step.indexOf('.');
		if (dotIdx < 0 || dotIdx == step.length() - 1) {
			return 0;
		}
		String fraction = step.substring(dotIdx + 1);
		if (!fraction.matches("\\d+")) {
			return 0;
		}
		return Math.min(6, fraction.length());
	}

	private static int extractTextLength(Map<String, Object> specMap) {
		Object lenObj = specMap.get("length");
		if (lenObj == null) {
			return DEFAULT_TEXT_LENGTH;
		}
		try {
			int parsed = Integer.parseInt(String.valueOf(lenObj).trim());
			return Math.clamp(parsed, 1, 10000);
		}
		catch (NumberFormatException ex) {
			return DEFAULT_TEXT_LENGTH;
		}
	}

}
