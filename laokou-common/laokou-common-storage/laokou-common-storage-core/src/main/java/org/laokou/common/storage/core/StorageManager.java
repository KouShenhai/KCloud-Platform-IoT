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

package org.laokou.common.storage.core;

import org.laokou.common.storage.core.model.StorageConfig;

/**
 * 多数据源统一管理器接口.
 *
 * @author laokou
 */
public interface StorageManager extends AutoCloseable {

	/**
	 * 测试数据源连接（不注册进管理器）.
	 */
	void testConnection(StorageConfig config);

	/**
	 * 若未注册则注册并打开，已存在则直接返回.
	 */
	StorageClient register(StorageConfig config);

	/**
	 * 注销并关闭指定数据源.
	 */
	void remove(String sourceId);

	/**
	 * 关闭并清理全部已注册数据源.
	 */
	@Override
	void close();

}
