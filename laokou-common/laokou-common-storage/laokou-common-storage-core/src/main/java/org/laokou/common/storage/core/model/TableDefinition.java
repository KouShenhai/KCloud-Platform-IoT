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

package org.laokou.common.storage.core.model;

import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 表结构定义.
 *
 * @author laokou
 */
@Getter
@Builder(toBuilder = true)
@EqualsAndHashCode(callSuper = false)
@NoArgsConstructor(access = AccessLevel.PRIVATE)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public class TableDefinition {

	/**
	 * 表名（或 TDengine 超级表名 / 子表名 / IoTDB 树模型设备路径前缀）.
	 */
	private String name;

	/**
	 * 表类型.
	 */
	@Builder.Default
	private TableType tableType = TableType.SUPER_TABLE;

	/**
	 * 表注释.
	 */
	private String comment;

	/**
	 * 超级表名（TDengine 创建子表 SUB_TABLE 时使用）.
	 */
	private String superTableName;

	/**
	 * 时间戳列名.
	 */
	private String tsColumn;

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

}
