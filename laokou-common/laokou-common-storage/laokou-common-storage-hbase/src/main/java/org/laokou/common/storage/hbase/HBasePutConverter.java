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

package org.laokou.common.storage.hbase;

import org.apache.hadoop.hbase.client.Durability;
import org.apache.hadoop.hbase.client.Put;
import org.apache.hadoop.hbase.util.Bytes;
import org.laokou.common.i18n.common.exception.BizException;
import org.laokou.common.i18n.util.JacksonUtils;
import org.laokou.common.storage.model.BatchInsertRequest;
import org.laokou.common.storage.model.ColumnDefinition;
import org.laokou.common.storage.model.ColumnRole;
import org.laokou.common.storage.model.StorageConfig;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * HBase {@link Put} 转换器：
 * <ul>
 * <li>自动生成防热点 RowKey（支持显式 rowKeyColumn / 主键拼接 / IoT {@code [salt_]device_reverseTs}
 * 时序键）；</li>
 * <li>支持单列族（默认 {@code d}）、标签分离列族（{@code separateTagFamily=true}）及 {@code cf:qualifier}
 * 显式路由；</li>
 * <li>支持 UTF-8 字符串编码（默认，HBase Shell 可读）与原生大端二进制 {@code Bytes.toBytes} 编码切换。</li>
 * </ul>
 *
 * @author laokou
 */
public final class HBasePutConverter {

	private HBasePutConverter() {
	}

	/**
	 * 将批量写入请求转换为 HBase {@link Put} 集合.
	 */
	public static List<Put> toPuts(BatchInsertRequest request, StorageConfig config,
			Map<String, ColumnDefinition> cachedColumns) {
		if (request == null) {
			throw new BizException("B_Storage_InsertRequestNull", "批量插入请求不能为空");
		}
		List<Map<String, Object>> rows = request.getRows();
		if (rows == null || rows.isEmpty()) {
			return List.of();
		}
		Map<String, Object> requestProps = request.getEffectiveProperties();
		Map<String, ColumnDefinition> colDefs = mergeColumnDefinitions(cachedColumns, request.getColumnDefinitions());
		List<String> columns = request.resolveColumns();
		Map<String, Object> commonTags = request.getTagValues() != null ? request.getTagValues() : Map.of();

		String defaultCf = HBaseConfigResolver.resolveDefaultColumnFamily(config, requestProps);
		byte[] defaultCfBytes = Bytes.toBytes(defaultCf);
		boolean separateTagCf = HBaseConfigResolver.isSeparateTagFamily(config, requestProps);
		byte[] tagCfBytes = separateTagCf
				? Bytes.toBytes(HBaseConfigResolver.resolveTagColumnFamily(config, requestProps)) : defaultCfBytes;
		int saltBuckets = HBaseConfigResolver.resolveSaltBuckets(config, requestProps);
		boolean reverseTs = HBaseConfigResolver.resolveReverseTimestamp(config, requestProps);
		boolean skipWal = HBaseConfigResolver.resolveSkipWal(config, requestProps);
		boolean binaryEncoding = "bytes".equals(HBaseConfigResolver.resolveValueEncoding(config, requestProps))
				|| "binary".equals(HBaseConfigResolver.resolveValueEncoding(config, requestProps));
		boolean useRowTimestamp = resolveUseRowTimestamp(config, requestProps);
		String explicitRowKeyCol = resolveRowKeyColumn(config, requestProps);
		String timeCol = resolveTimeColumnName(request.getTimeColumn(), colDefs, rows.get(0));
		List<String> pkCols = resolvePrimaryKeyColumns(colDefs);
		String entityCol = resolveEntityColumn(request.getDeviceIdColumn(), colDefs);

		List<Put> puts = new ArrayList<>(rows.size());
		for (int i = 0; i < rows.size(); i++) {
			Map<String, Object> row = rows.get(i);
			if (row == null || row.isEmpty()) {
				continue;
			}
			long rowEpochMillis = extractEpochMillis(row.get(timeCol));
			String rowKey = buildRowKey(row, commonTags, explicitRowKeyCol, pkCols, entityCol, rowEpochMillis,
					reverseTs, saltBuckets, i);
			Put put = new Put(Bytes.toBytes(rowKey));
			if (skipWal) {
				put.setDurability(Durability.SKIP_WAL);
			}
			// 写入公共 Tags
			for (Map.Entry<String, Object> tagEntry : commonTags.entrySet()) {
				String key = tagEntry.getKey();
				Object val = tagEntry.getValue();
				if (key != null && !key.isBlank() && val != null && !row.containsKey(key)) {
					addCell(put, tagCfBytes, key, val, binaryEncoding, useRowTimestamp, rowEpochMillis);
				}
			}
			// 写入行字段
			for (String colName : columns) {
				if (colName == null || colName.isBlank()) {
					continue;
				}
				Object val = row.get(colName);
				if (val == null) {
					continue;
				}
				ColumnDefinition def = colDefs.get(colName);
				byte[] targetCf;
				String qualifier;
				int colonIdx = colName.indexOf(':');
				if (colonIdx > 0 && colonIdx < colName.length() - 1) {
					targetCf = Bytes.toBytes(colName.substring(0, colonIdx).trim());
					qualifier = colName.substring(colonIdx + 1).trim();
				}
				else {
					boolean isTag = def != null && (def.getEffectiveRole() == ColumnRole.TAG
							|| def.getEffectiveRole() == ColumnRole.ATTRIBUTE);
					targetCf = (separateTagCf && isTag) ? tagCfBytes : defaultCfBytes;
					qualifier = colName;
				}
				addCell(put, targetCf, qualifier, val, binaryEncoding, useRowTimestamp, rowEpochMillis);
			}
			if (!put.isEmpty()) {
				puts.add(put);
			}
		}
		return puts;
	}

	/**
	 * 构建确定性 RowKey（可选十六进制盐值前缀以消除 RegionServer 写热点）.
	 */
	public static String buildRowKey(Map<String, Object> row, Map<String, Object> commonTags, String explicitRowKeyCol,
			List<String> pkCols, String entityCol, long epochMillis, boolean reverseTimestamp, int saltBuckets,
			int rowIndex) {
		String baseKey = null;
		// 1. 显式 RowKey 列
		if (explicitRowKeyCol != null && row.get(explicitRowKeyCol) != null) {
			String val = String.valueOf(row.get(explicitRowKeyCol)).trim();
			if (!val.isEmpty()) {
				baseKey = val;
			}
		}
		else if (row.get("row_key") != null && !String.valueOf(row.get("row_key")).isBlank()) {
			baseKey = String.valueOf(row.get("row_key")).trim();
		}
		else if (row.get("_id") != null && !String.valueOf(row.get("_id")).isBlank()) {
			baseKey = String.valueOf(row.get("_id")).trim();
		}

		// 2. 主键列拼接
		if (baseKey == null && pkCols != null && !pkCols.isEmpty()) {
			StringBuilder pkBuilder = new StringBuilder();
			for (String pk : pkCols) {
				Object val = row.get(pk);
				if (val != null) {
					if (!pkBuilder.isEmpty()) {
						pkBuilder.append('_');
					}
					pkBuilder.append(String.valueOf(val).trim());
				}
			}
			if (!pkBuilder.isEmpty()) {
				baseKey = pkBuilder.toString();
			}
		}

		// 3. IoT 时序复合键：<entityKey>_<paddedTs>[_<seq>]
		if (baseKey == null) {
			String entityVal = null;
			if (entityCol != null) {
				Object rawEntity = row.get(entityCol);
				if (rawEntity == null && commonTags != null) {
					rawEntity = commonTags.get(entityCol);
				}
				if (rawEntity != null && !String.valueOf(rawEntity).isBlank()) {
					entityVal = String.valueOf(rawEntity).trim();
				}
			}
			long tsValue = reverseTimestamp ? (Long.MAX_VALUE - Math.max(0L, epochMillis)) : Math.max(0L, epochMillis);
			String paddedTs = String.format(Locale.ROOT, "%019d", tsValue);
			if (entityVal != null) {
				baseKey = entityVal + "_" + paddedTs;
			}
			else {
				baseKey = paddedTs + "_" + String.format(Locale.ROOT, "%06d", rowIndex) + "_"
						+ UUID.randomUUID().toString().substring(0, 8);
			}
		}

		if (saltBuckets > 1) {
			int bucket = Math.floorMod(baseKey.hashCode(), saltBuckets);
			return String.format(Locale.ROOT, "%02x_%s", bucket, baseKey);
		}
		return baseKey;
	}

	/**
	 * 将字段值编码为字节数组（支持 UTF-8 字符串编码与 HBase 原生二进制大端编码）.
	 */
	public static byte[] encodeValue(Object value, boolean binaryEncoding) {
		if (value instanceof byte[] rawBytes) {
			return rawBytes;
		}
		if (binaryEncoding) {
			if (value instanceof Boolean b) {
				return Bytes.toBytes(b);
			}
			if (value instanceof Byte b) {
				return new byte[] { b };
			}
			if (value instanceof Short s) {
				return Bytes.toBytes(s);
			}
			if (value instanceof Integer i) {
				return Bytes.toBytes(i);
			}
			if (value instanceof Long l) {
				return Bytes.toBytes(l);
			}
			if (value instanceof Float f) {
				return Bytes.toBytes(f);
			}
			if (value instanceof Double d) {
				return Bytes.toBytes(d);
			}
			if (value instanceof BigDecimal bd) {
				return Bytes.toBytes(bd);
			}
			if (value instanceof Instant instant) {
				return Bytes.toBytes(instant.toEpochMilli());
			}
			if (value instanceof Date date) {
				return Bytes.toBytes(date.getTime());
			}
		}
		if (value instanceof Instant instant) {
			return instant.toString().getBytes(StandardCharsets.UTF_8);
		}
		if (value instanceof OffsetDateTime odt) {
			return odt.toInstant().toString().getBytes(StandardCharsets.UTF_8);
		}
		if (value instanceof ZonedDateTime zdt) {
			return zdt.toInstant().toString().getBytes(StandardCharsets.UTF_8);
		}
		if (value instanceof LocalDateTime ldt) {
			return ldt.atZone(ZoneId.systemDefault()).toInstant().toString().getBytes(StandardCharsets.UTF_8);
		}
		if (value instanceof LocalDate ld) {
			return ld.toString().getBytes(StandardCharsets.UTF_8);
		}
		if (value instanceof Date date) {
			return date.toInstant().toString().getBytes(StandardCharsets.UTF_8);
		}
		if (value instanceof Map<?, ?> || value instanceof Collection<?>) {
			return JacksonUtils.toJsonStr(value).getBytes(StandardCharsets.UTF_8);
		}
		return String.valueOf(value).getBytes(StandardCharsets.UTF_8);
	}

	private static void addCell(Put put, byte[] cfBytes, String qualifier, Object value, boolean binaryEncoding,
			boolean useRowTimestamp, long rowEpochMillis) {
		byte[] qualBytes = Bytes.toBytes(qualifier);
		byte[] valBytes = encodeValue(value, binaryEncoding);
		if (useRowTimestamp && rowEpochMillis > 0L) {
			put.addColumn(cfBytes, qualBytes, rowEpochMillis, valBytes);
		}
		else {
			put.addColumn(cfBytes, qualBytes, valBytes);
		}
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

	private static List<String> resolvePrimaryKeyColumns(Map<String, ColumnDefinition> colDefs) {
		List<String> pks = new ArrayList<>();
		for (ColumnDefinition def : colDefs.values()) {
			if (def.isPrimaryKey() && def.getName() != null) {
				pks.add(def.getName());
			}
		}
		return pks;
	}

	private static String resolveEntityColumn(String configuredDeviceCol, Map<String, ColumnDefinition> colDefs) {
		if (configuredDeviceCol != null && !configuredDeviceCol.isBlank()) {
			return configuredDeviceCol.trim();
		}
		for (ColumnDefinition def : colDefs.values()) {
			if (def.getEffectiveRole() == ColumnRole.TAG && def.getName() != null) {
				return def.getName();
			}
		}
		return null;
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

	private static String resolveRowKeyColumn(StorageConfig config, Map<String, Object> requestProps) {
		Object reqVal = requestProps != null ? requestProps.get("rowKeyColumn") : null;
		if (reqVal != null && !String.valueOf(reqVal).isBlank()) {
			return String.valueOf(reqVal).trim();
		}
		return HBaseConfigResolver.resolveOption(config, "rowKeyColumn", null);
	}

	private static boolean resolveUseRowTimestamp(StorageConfig config, Map<String, Object> requestProps) {
		Object reqVal = requestProps != null ? requestProps.get("useRowTimestamp") : null;
		if (reqVal != null) {
			return Boolean.parseBoolean(String.valueOf(reqVal).trim());
		}
		return HBaseConfigResolver.resolveBooleanOption(config, "useRowTimestamp", false);
	}

	private static long extractEpochMillis(Object rawTime) {
		if (rawTime == null) {
			return System.currentTimeMillis();
		}
		if (rawTime instanceof Number n) {
			return n.longValue();
		}
		if (rawTime instanceof Instant instant) {
			return instant.toEpochMilli();
		}
		if (rawTime instanceof Date date) {
			return date.getTime();
		}
		if (rawTime instanceof OffsetDateTime odt) {
			return odt.toInstant().toEpochMilli();
		}
		if (rawTime instanceof ZonedDateTime zdt) {
			return zdt.toInstant().toEpochMilli();
		}
		if (rawTime instanceof LocalDateTime ldt) {
			return ldt.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
		}
		if (rawTime instanceof LocalDate ld) {
			return ld.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli();
		}
		String str = String.valueOf(rawTime).trim();
		try {
			return Long.parseLong(str);
		}
		catch (NumberFormatException ignored) {
			try {
				return Instant.parse(str).toEpochMilli();
			}
			catch (RuntimeException ex) {
				return System.currentTimeMillis();
			}
		}
	}

}
