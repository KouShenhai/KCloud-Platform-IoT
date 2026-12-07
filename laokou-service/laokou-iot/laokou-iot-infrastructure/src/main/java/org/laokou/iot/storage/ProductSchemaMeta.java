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

package org.laokou.iot.storage;

import org.laokou.common.storage.model.ColumnDefinition;

import java.util.List;
import java.util.Set;

/**
 * 缓存的产品物模型表结构元数据.
 *
 * @author laokou
 */
public record ProductSchemaMeta(Long productId, String productName, Long tenantId, String tableName,
		List<ColumnDefinition> thingModelColumns, Set<String> thingModelColumnNames) {

}
