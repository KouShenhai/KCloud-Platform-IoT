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
 * 表结构定义，统一支持关系型表、TimescaleDB 超表、TDengine 超级表/子表与 IoTDB 表模型/树模型.
 *
 * @author laokou
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class TableDefinition {

	/**
	 * 表名（或 TDengine 超级表名 / 子表名 / IoTDB 树模型设备路径前缀）.
	 */
	private String name;

	/**
	 * 表类型（默认 NORMAL）.
	 */
	@Builder.Default
	private TableType tableType = TableType.NORMAL;

	/**
	 * 表注释.
	 */
	private String comment;

	/**
	 * 不存在时才创建（默认 true）.
	 */
	@Builder.Default
	private boolean ifNotExists = true;

	/**
	 * 超级表名（TDengine 创建子表 SUB_TABLE 时使用）.
	 */
	private String superTableName;

	/**
	 * 时间列名（用于 TimescaleDB create_hypertable、TDengine 首列或 IoTDB TIME 列）.
	 */
	private String timeColumn;

	/**
	 * 字段列表.
	 */
	@Builder.Default
	private List<ColumnDefinition> columns = new ArrayList<>();

	/**
	 * 标签列列表（用于 TDengine 超级表 TAGS 或 IoTDB 表模型 TAG；若将 TAG 列直接放在 columns 中也会自动合并识别）.
	 */
	@Builder.Default
	private List<ColumnDefinition> tags = new ArrayList<>();

	/**
	 * 标签值映射（用于 TDengine 创建子表 SUB_TABLE 时的 TAGS 值）.
	 */
	@Builder.Default
	private Map<String, Object> tagValues = new LinkedHashMap<>();

	/**
	 * 扩展表属性（如 engine、charset、chunkTimeInterval、ttl、aligned 等）.
	 */
	@Builder.Default
	private Map<String, Object> properties = new LinkedHashMap<>();

	public TableType getEffectiveTableType() {
		return tableType != null ? tableType : TableType.NORMAL;
	}

	public Map<String, Object> getEffectiveProperties() {
		return properties != null ? properties : Collections.emptyMap();
	}

	/**
	 * 返回所有非 TAG 列（按定义顺序）.
	 */
	public List<ColumnDefinition> getMetricColumns() {
		List<ColumnDefinition> result = new ArrayList<>();
		if (columns != null) {
			for (ColumnDefinition col : columns) {
				if (col != null && col.getEffectiveRole() != ColumnRole.TAG) {
					result.add(col);
				}
			}
		}
		return result;
	}

	/**
	 * 返回合并去重后的全部 TAG 列（同时兼容 tags 字段及 columns 中 role=TAG 的列）.
	 */
	public List<ColumnDefinition> getEffectiveTags() {
		List<ColumnDefinition> result = new ArrayList<>();
		Set<String> seen = new LinkedHashSet<>();
		if (tags != null) {
			for (ColumnDefinition tag : tags) {
				if (tag != null && tag.getName() != null && seen.add(tag.getName())) {
					result.add(tag);
				}
			}
		}
		if (columns != null) {
			for (ColumnDefinition col : columns) {
				if (col != null && col.getEffectiveRole() == ColumnRole.TAG && col.getName() != null
						&& seen.add(col.getName())) {
					result.add(col);
				}
			}
		}
		return result;
	}

	/**
	 * 返回全部列（columns + tags 去重合并，适合关系型建表）.
	 */
	public List<ColumnDefinition> getAllColumns() {
		List<ColumnDefinition> result = new ArrayList<>();
		Set<String> seen = new LinkedHashSet<>();
		if (columns != null) {
			for (ColumnDefinition col : columns) {
				if (col != null && col.getName() != null && seen.add(col.getName())) {
					result.add(col);
				}
			}
		}
		if (tags != null) {
			for (ColumnDefinition tag : tags) {
				if (tag != null && tag.getName() != null && seen.add(tag.getName())) {
					result.add(tag);
				}
			}
		}
		return result;
	}

	/**
	 * 解析时间列名（优先取 timeColumn，其次找 role=TIME 的列）.
	 */
	public String resolveTimeColumn() {
		if (timeColumn != null && !timeColumn.isBlank()) {
			return timeColumn.trim();
		}
		if (columns != null) {
			for (ColumnDefinition col : columns) {
				if (col != null && col.getEffectiveRole() == ColumnRole.TIME && col.getName() != null) {
					return col.getName();
				}
			}
		}
		return null;
	}

}
