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
import java.util.List;
import java.util.Map;

/**
 * 动态增加字段请求.
 *
 * @author laokou
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class AddColumnRequest {

	/**
	 * 目标表名 / 超级表名 / 树模型设备路径前缀.
	 */
	private String tableName;

	/**
	 * 表类型（TDengine 为 SUPER_TABLE 时执行 ALTER STABLE，否则执行 ALTER TABLE）.
	 */
	@Builder.Default
	private TableType tableType = TableType.NORMAL;

	/**
	 * 字段不存在时才添加（部分数据库支持原生 IF NOT EXISTS，其余在驱动层安全处理）.
	 */
	@Builder.Default
	private boolean ifNotExists = true;

	/**
	 * 待添加的字段列表.
	 */
	@Builder.Default
	private List<ColumnDefinition> columns = new ArrayList<>();

	/**
	 * 扩展参数.
	 */
	@Builder.Default
	private Map<String, Object> properties = new LinkedHashMap<>();

	public TableType getEffectiveTableType() {
		return tableType != null ? tableType : TableType.NORMAL;
	}

	public Map<String, Object> getEffectiveProperties() {
		return properties != null ? properties : Collections.emptyMap();
	}

}
