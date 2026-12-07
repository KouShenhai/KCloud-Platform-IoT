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

import org.apache.tsfile.enums.ColumnCategory;
import org.apache.tsfile.enums.TSDataType;
import org.apache.tsfile.write.record.Tablet;
import org.apache.tsfile.write.schema.IMeasurementSchema;
import org.apache.tsfile.write.schema.MeasurementSchema;
import org.laokou.common.i18n.common.exception.BizException;
import org.laokou.common.storage.model.BatchInsertRequest;
import org.laokou.common.storage.model.ColumnDefinition;
import org.laokou.common.storage.model.ColumnRole;
import org.laokou.common.storage.util.IdentifierValidator;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * IoTDB 原生列式 Tablet 构建器，支持 2.x 表模型（Table Tablet）与 1.x/2.x 树模型（多设备合批 Device Tablet +
 * 有序性检测）.
 *
 * @author laokou
 */
public final class IoTDBTabletBuilder {

	private IoTDBTabletBuilder() {
	}

	/**
	 * 树模型合批 Tablet 封装：单次 RPC 可携带多台设备的 Tablet，并标记时间戳是否已有序以跳过服务端排序开销.
	 */
	public record TreeTabletBatch(Map<String, Tablet> tablets, int totalRows, boolean sorted) {
	}

	/**
	 * 构建 IoTDB 表模型 Tablet（按 batchSize 切片）.
	 */
	public static List<Tablet> buildTableTablets(BatchInsertRequest request) {
		validateInsertRequest(request);
		String tableName = IdentifierValidator.requireIdentifier(request.getTableName(), "表名");
		List<Map<String, Object>> rows = request.getRows();
		if (rows == null || rows.isEmpty()) {
			return List.of();
		}

		Map<String, ColumnDefinition> defMap = indexColumnDefinitions(request.getColumnDefinitions());
		String timeCol = IoTDBTypeMapper.resolveTimeColumnName(request.getTimeColumn(), rows.get(0));
		Map<String, Object> commonTags = request.getTagValues() != null ? request.getTagValues() : Map.of();

		Set<String> orderedCols = new LinkedHashSet<>();
		for (String tagKey : commonTags.keySet()) {
			if (!tagKey.equalsIgnoreCase(timeCol)) {
				orderedCols.add(tagKey);
			}
		}
		for (String col : request.resolveColumns()) {
			if (!col.equalsIgnoreCase(timeCol)) {
				orderedCols.add(col);
			}
		}
		if (orderedCols.isEmpty()) {
			throw new BizException("B_Storage_InsertColumnsEmpty", "IoTDB 表模型批量写入至少需要一个非时间列");
		}

		List<String> columnNames = new ArrayList<>(orderedCols);
		List<TSDataType> dataTypes = new ArrayList<>(columnNames.size());
		List<ColumnCategory> categories = new ArrayList<>(columnNames.size());
		for (String colName : columnNames) {
			IdentifierValidator.requireIdentifier(colName, "字段名");
			ColumnDefinition def = defMap.get(colName);
			if (def != null) {
				ColumnRole role = def.getEffectiveRole();
				categories.add(IoTDBTypeMapper.toColumnCategory(role));
				dataTypes.add(IoTDBTypeMapper.toTsDataType(def.getType(), role));
			}
			else if (commonTags.containsKey(colName)) {
				categories.add(ColumnCategory.TAG);
				dataTypes.add(TSDataType.STRING);
			}
			else {
				categories.add(ColumnCategory.FIELD);
				dataTypes.add(IoTDBTypeMapper.inferTsDataType(findFirstNonNullValue(rows, colName)));
			}
		}

		int batchSize = request.getEffectiveBatchSize();
		List<Tablet> tablets = new ArrayList<>();
		long baseMillis = System.currentTimeMillis();
		for (int start = 0; start < rows.size(); start += batchSize) {
			int end = Math.min(start + batchSize, rows.size());
			List<Map<String, Object>> chunk = rows.subList(start, end);
			Tablet tablet = new Tablet(tableName, columnNames, dataTypes, categories, chunk.size());
			tablet.initBitMaps();
			for (int i = 0; i < chunk.size(); i++) {
				Map<String, Object> row = chunk.get(i);
				long ts = IoTDBTypeMapper.toEpochMillis(row != null ? row.get(timeCol) : null, baseMillis + start + i);
				tablet.addTimestamp(i, ts);
				for (int c = 0; c < columnNames.size(); c++) {
					String colName = columnNames.get(c);
					Object val = (row != null && row.containsKey(colName)) ? row.get(colName) : commonTags.get(colName);
					writeCell(tablet, i, colName, dataTypes.get(c), val);
				}
			}
			tablets.add(tablet);
		}
		return tablets;
	}

	/**
	 * 构建 IoTDB 树模型多设备合批 Tablet（将多个设备的 Tablet 打包进同一次 insertTablets RPC，大幅降低网络往返）.
	 */
	public static List<TreeTabletBatch> buildTreeTabletBatches(String dbName, BatchInsertRequest request) {
		validateInsertRequest(request);
		List<Map<String, Object>> rows = request.getRows();
		if (rows == null || rows.isEmpty()) {
			return List.of();
		}

		Map<String, ColumnDefinition> defMap = indexColumnDefinitions(request.getColumnDefinitions());
		String timeCol = IoTDBTypeMapper.resolveTimeColumnName(request.getTimeColumn(), rows.get(0));
		String deviceIdCol = request.getDeviceIdColumn();

		Map<String, List<Map<String, Object>>> groupedRows = new LinkedHashMap<>();
		for (Map<String, Object> row : rows) {
			String deviceId = (deviceIdCol != null && !deviceIdCol.isBlank() && row != null
					&& row.get(deviceIdCol) != null) ? String.valueOf(row.get(deviceIdCol)) : null;
			String devicePath = IdentifierValidator.requirePath(
					IoTDBConfigResolver.resolveTreeDevicePath(dbName, request.getTableName(), deviceId), "设备路径");
			groupedRows.computeIfAbsent(devicePath, k -> new ArrayList<>()).add(row);
		}

		List<String> measurementCols = new ArrayList<>();
		for (String col : request.resolveColumns()) {
			if (col.equalsIgnoreCase(timeCol)) {
				continue;
			}
			if (deviceIdCol != null && !deviceIdCol.isBlank() && col.equalsIgnoreCase(deviceIdCol)) {
				continue;
			}
			IdentifierValidator.requireIdentifier(col, "测点名");
			measurementCols.add(col);
		}
		if (measurementCols.isEmpty()) {
			throw new BizException("B_Storage_InsertColumnsEmpty", "IoTDB 树模型批量写入至少需要一个测点列");
		}

		List<IMeasurementSchema> schemas = new ArrayList<>(measurementCols.size());
		List<TSDataType> dataTypes = new ArrayList<>(measurementCols.size());
		for (String col : measurementCols) {
			ColumnDefinition def = defMap.get(col);
			TSDataType tsType = def != null ? IoTDBTypeMapper.toTsDataType(def.getType(), ColumnRole.FIELD)
					: IoTDBTypeMapper.inferTsDataType(findFirstNonNullValue(rows, col));
			dataTypes.add(tsType);
			schemas.add(new MeasurementSchema(col, tsType, IoTDBTypeMapper.defaultEncoding(tsType),
					IoTDBTypeMapper.defaultCompression()));
		}

		int batchSize = request.getEffectiveBatchSize();
		List<TreeTabletBatch> batches = new ArrayList<>();
		Map<String, Tablet> currentBatchMap = new LinkedHashMap<>();
		int currentBatchRows = 0;
		boolean currentBatchSorted = true;
		long baseMillis = System.currentTimeMillis();

		for (Map.Entry<String, List<Map<String, Object>>> entry : groupedRows.entrySet()) {
			String devicePath = entry.getKey();
			List<Map<String, Object>> deviceRows = entry.getValue();
			for (int start = 0; start < deviceRows.size(); start += batchSize) {
				int end = Math.min(start + batchSize, deviceRows.size());
				List<Map<String, Object>> chunk = deviceRows.subList(start, end);
				if (!currentBatchMap.isEmpty()
						&& (currentBatchRows + chunk.size() > batchSize || currentBatchMap.containsKey(devicePath))) {
					batches.add(new TreeTabletBatch(currentBatchMap, currentBatchRows, currentBatchSorted));
					currentBatchMap = new LinkedHashMap<>();
					currentBatchRows = 0;
					currentBatchSorted = true;
				}
				Tablet tablet = new Tablet(devicePath, schemas, chunk.size());
				tablet.initBitMaps();
				long prevTs = Long.MIN_VALUE;
				boolean deviceSorted = true;
				for (int i = 0; i < chunk.size(); i++) {
					Map<String, Object> row = chunk.get(i);
					long ts = IoTDBTypeMapper.toEpochMillis(row != null ? row.get(timeCol) : null,
							baseMillis + start + i);
					if (i > 0 && ts < prevTs) {
						deviceSorted = false;
					}
					prevTs = ts;
					tablet.addTimestamp(i, ts);
					for (int c = 0; c < measurementCols.size(); c++) {
						String col = measurementCols.get(c);
						Object val = row != null ? row.get(col) : null;
						writeCell(tablet, i, col, dataTypes.get(c), val);
					}
				}
				currentBatchMap.put(devicePath, tablet);
				currentBatchRows += chunk.size();
				currentBatchSorted = currentBatchSorted && deviceSorted;
			}
		}
		if (!currentBatchMap.isEmpty()) {
			batches.add(new TreeTabletBatch(currentBatchMap, currentBatchRows, currentBatchSorted));
		}
		return batches;
	}

	private static void writeCell(Tablet tablet, int rowIndex, String columnName, TSDataType dataType, Object value) {
		if (value == null) {
			tablet.addValue(columnName, rowIndex, null);
			return;
		}
		switch (dataType) {
			case BOOLEAN -> {
				boolean boolVal = value instanceof Boolean b ? b : Boolean.parseBoolean(String.valueOf(value));
				tablet.addValue(rowIndex, columnName, boolVal);
			}
			case INT32 -> {
				int intVal = value instanceof Number n ? n.intValue() : Integer.parseInt(String.valueOf(value).trim());
				tablet.addValue(rowIndex, columnName, intVal);
			}
			case INT64 -> {
				long longVal = value instanceof Number n ? n.longValue() : Long.parseLong(String.valueOf(value).trim());
				tablet.addValue(rowIndex, columnName, longVal);
			}
			case TIMESTAMP -> tablet.addValue(rowIndex, columnName, IoTDBTypeMapper.toEpochMillis(value, 0L));
			case FLOAT -> {
				float floatVal = value instanceof Number n ? n.floatValue()
						: Float.parseFloat(String.valueOf(value).trim());
				tablet.addValue(rowIndex, columnName, floatVal);
			}
			case DOUBLE -> {
				double doubleVal = value instanceof Number n ? n.doubleValue()
						: Double.parseDouble(String.valueOf(value).trim());
				tablet.addValue(rowIndex, columnName, doubleVal);
			}
			case DATE -> tablet.addValue(rowIndex, columnName, IoTDBTypeMapper.toLocalDate(value));
			case BLOB -> tablet.addValue(rowIndex, columnName, IoTDBTypeMapper.toBytes(value));
			default -> tablet.addValue(rowIndex, columnName, String.valueOf(value));
		}
	}

	private static void validateInsertRequest(BatchInsertRequest request) {
		if (request == null) {
			throw new BizException("B_Storage_InsertRequestNull", "批量插入请求不能为空");
		}
	}

	private static Map<String, ColumnDefinition> indexColumnDefinitions(List<ColumnDefinition> defs) {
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

	private static Object findFirstNonNullValue(List<Map<String, Object>> rows, String columnName) {
		for (Map<String, Object> row : rows) {
			if (row != null) {
				Object val = row.get(columnName);
				if (val != null) {
					return val;
				}
			}
		}
		return null;
	}

}
