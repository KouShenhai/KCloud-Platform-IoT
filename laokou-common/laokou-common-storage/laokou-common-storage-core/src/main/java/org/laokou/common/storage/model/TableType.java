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

/**
 * 表类型枚举.
 *
 * @author laokou
 */
public enum TableType {

	/**
	 * 关系型普通表 / TDengine 普通表 / IoTDB 表模型表.
	 */
	NORMAL,

	/**
	 * TDengine 超级表（STABLE）.
	 */
	SUPER_TABLE,

	/**
	 * TDengine 子表（USING 超级表 TAGS）.
	 */
	SUB_TABLE,

	/**
	 * TimescaleDB 超表（Hypertable）.
	 */
	HYPERTABLE

}
