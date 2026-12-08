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

import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * 字段定义.
 *
 * @author laokou
 */
@Getter
@Builder(toBuilder = true)
@EqualsAndHashCode(callSuper = false)
@NoArgsConstructor(access = AccessLevel.PRIVATE)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public class ColumnDefinition {

	/**
	 * 字段名.
	 */
	private String name;

	/**
	 * 逻辑字段类型.
	 */
	private ColumnType type;

	/**
	 * 列角色（普通列 / TAG / ATTRIBUTE / TIME）.
	 */
	@Builder.Default
	private ColumnRole role = ColumnRole.FIELD;

	/**
	 * 长度或总精度（如 VARCHAR(64)、DECIMAL(18, 4)）.
	 */
	private Integer length;

	/**
	 * 小数位数（如 DECIMAL(18, 4)）.
	 */
	private Integer scale;

	/**
	 * 是否主键（关系型表有效）.
	 */
	private boolean primaryKey;

	/**
	 * 是否允许为空（关系型表有效）.
	 */
	@Builder.Default
	private boolean nullable = true;

	/**
	 * 默认值 SQL 表达式（如 0、'abc'、CURRENT_TIMESTAMP）.
	 */
	private String defaultValue;

	/**
	 * 字段注释.
	 */
	private String comment;

	public ColumnRole getEffectiveRole() {
		return role != null ? role : ColumnRole.FIELD;
	}

}
