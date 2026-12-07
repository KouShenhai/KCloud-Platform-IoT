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
 * 统一逻辑字段类型枚举，由各数据源方言映射为对应物理类型.
 *
 * @author laokou
 */
public enum ColumnType {

	BOOLEAN,

	TINYINT,

	SMALLINT,

	INT,

	BIGINT,

	FLOAT,

	DOUBLE,

	DECIMAL,

	VARCHAR,

	TEXT,

	TIMESTAMP,

	DATE,

	BINARY,

	JSON

}
