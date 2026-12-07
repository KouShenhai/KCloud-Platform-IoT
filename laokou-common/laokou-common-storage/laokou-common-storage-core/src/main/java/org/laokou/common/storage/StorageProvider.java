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

package org.laokou.common.storage;

import org.laokou.common.storage.model.StorageConfig;
import org.laokou.common.storage.model.StorageType;

import java.util.Set;

/**
 * 可插拔数据源提供者接口，各数据源模块通过 Spring Boot AutoConfiguration 自动注册实现类.
 *
 * @author laokou
 */
public interface StorageProvider {

	/**
	 * 支持的数据源类型集合（小写标准值）.
	 */
	Set<String> supportedTypes();

	/**
	 * 是否支持指定数据源类型（忽略大小写）.
	 */
	default boolean supports(String type) {
		String normalized = StorageType.normalize(type);
		return !normalized.isEmpty() && supportedTypes().contains(normalized);
	}

	/**
	 * 根据配置创建对应数据源客户端（未打开状态）.
	 */
	StorageClient createClient(StorageConfig config);

	/**
	 * 无状态测试数据源连接（不进入多数据源管理器，探测后立即关闭临时连接）.
	 */
	default void testConnection(StorageConfig config) {
		try (StorageClient client = createClient(config)) {
			client.testConnection();
		}
	}

}
