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

package org.laokou.common.storage.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 批量插入数据请求.
 *
 * @author laokou
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class BatchInsertRequest {

	/**
	 * 默认分批大小（高并发吞吐优化）.
	 */
	public static final int DEFAULT_BATCH_SIZE = 5000;

	/**
	 * 目标表名（TDengine 子表名或普通表名 / IoTDB 表名或树模型设备路径前缀）.
	 */
	private String tableName;

	/**
	 * 超级表名（TDengine 自动建子表写入 USING superTableName 时使用）.
	 */
	private String superTableName;

	/**
	 * 标签键值（TDengine 自动建子表 TAGS 值，或 IoTDB 表模型统一附加的 TAG 值）.
	 */
	@Builder.Default
	private Map<String, Object> tagValues = new LinkedHashMap<>();

	/**
	 * 显式指定插入列顺序（若为空则自动从 rows 中按顺序推导全部列）.
	 */
	@Builder.Default
	private List<String> columns = new ArrayList<>();

	/**
	 * 可选字段元数据定义（IoTDB Tablet 写入时可精确指定 TSDataType 与 ColumnCategory）.
	 */
	@Builder.Default
	private List<ColumnDefinition> columnDefinitions = new ArrayList<>();

	/**
	 * 时间戳列名（时序库默认自动识别 "ts" 或 "time"）.
	 */
	private String timeColumn;

	/**
	 * 设备标识列名（可选：IoTDB 树模型多设备混批写入时按设备路径拆分）.
	 */
	private String deviceIdColumn;

	/**
	 * 待写入数据行集合（每行映射为 columnName -> value）.
	 */
	@Builder.Default
	private List<Map<String, Object>> rows = new ArrayList<>();

	/**
	 * 单批提交大小（默认 5000）.
	 */
	@Builder.Default
	private int batchSize = DEFAULT_BATCH_SIZE;

	/**
	 * 单次大批量请求的分片并发度（默认 1 表示当前线程顺序执行；大于 1 时通过虚拟线程并发提交分片，提升大批量吞吐）.
	 */
	@Builder.Default
	private int parallelism = 1;

	/**
	 * 可选写入模式覆盖（默认使用各数据源最高性能的原生批量协议，如 copy / bulk_copy / stmt2 / load_data / tablet；传 jdbc
	 * 可回退标准 JDBC 批处理）.
	 */
	private String writeMode;

	/**
	 * 扩展参数（如 IoTDB 树模型 aligned=true、Oracle directPath=true、SQL Server tableLock=false 等）.
	 */
	@Builder.Default
	private Map<String, Object> properties = new LinkedHashMap<>();

	public int getEffectiveBatchSize() {
		return batchSize > 0 ? batchSize : DEFAULT_BATCH_SIZE;
	}

	public int getEffectiveParallelism() {
		return Math.max(1, parallelism);
	}

	public Map<String, Object> getEffectiveProperties() {
		return properties != null ? properties : Collections.emptyMap();
	}

	/**
	 * 解析需要插入的列顺序.
	 */
	public List<String> resolveColumns() {
		if (columns != null && !columns.isEmpty()) {
			return columns;
		}
		Set<String> resolved = new LinkedHashSet<>();
		if (rows != null) {
			for (Map<String, Object> row : rows) {
				if (row != null) {
					resolved.addAll(row.keySet());
				}
			}
		}
		return new ArrayList<>(resolved);
	}

}
