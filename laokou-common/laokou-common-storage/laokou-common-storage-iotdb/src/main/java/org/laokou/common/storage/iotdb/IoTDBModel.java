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

/**
 * IoTDB 数据模型枚举，同时兼容 2.x 表模型（TABLE）与 1.x/2.x 树模型（TREE）.
 *
 * @author laokou
 */
public enum IoTDBModel {

	/**
	 * IoTDB 2.x 表模型（Table Model），支持 CREATE TABLE / ALTER TABLE / TAG·ATTRIBUTE·FIELD.
	 */
	TABLE,

	/**
	 * IoTDB 1.x/2.x 树模型（Tree Model），基于 root.db.device.measurement 测点路径与 SessionPool.
	 */
	TREE

}
