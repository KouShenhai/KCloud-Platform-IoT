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

import lombok.Getter;

/**
 * @author laokou
 */
@Getter
public enum ColumnRole {

	FIELD("field", "普通字段 / 时序指标列"),

	TAG("tag", "标签列（TDengine TAG / IoTDB 表模型 TAG / 关系型普通列）"),

	TIMESTAMP("timestamp", "时间戳主键列（TDengine 首列 TIMESTAMP / TimescaleDB 超表时间列 / IoTDB TIME 列）");

	private final String code;

	private final String desc;

	ColumnRole(String code, String desc) {
		this.code = code;
		this.desc = desc;
	}

}
