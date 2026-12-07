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

import org.laokou.common.storage.model.AddColumnRequest;
import org.laokou.common.storage.model.BatchInsertRequest;
import org.laokou.common.storage.model.ColumnDefinition;
import org.laokou.common.storage.model.StorageConfig;
import org.laokou.common.storage.model.TableDefinition;

import java.util.List;
import java.util.Optional;
import java.util.Set;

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
	 * 注册并打开数据源（若已存在同 ID 数据源则先替换并安全关闭旧实例）.
	 */
	StorageClient register(StorageConfig config);

	/**
	 * 若未注册则注册并打开，已存在则直接返回.
	 */
	StorageClient getOrRegister(StorageConfig config);

	/**
	 * 刷新/热更新数据源配置（先成功建立新连接再替换关闭旧连接）.
	 */
	StorageClient refresh(StorageConfig config);

	/**
	 * 按数据源唯一标识获取客户端（不存在则抛出 BizException）.
	 */
	StorageClient get(String sourceId);

	/**
	 * 按数据源唯一标识查找客户端.
	 */
	Optional<StorageClient> find(String sourceId);

	/**
	 * 判断指定数据源是否已注册.
	 */
	boolean contains(String sourceId);

	/**
	 * 注销并关闭指定数据源.
	 */
	void remove(String sourceId);

	/**
	 * 获取全部已注册数据源标识.
	 */
	Set<String> getRegisteredSourceIds();

	/**
	 * 获取当前运行时已加载并支持的全部数据源类型.
	 */
	Set<String> getSupportedTypes();

	/**
	 * 判断是否已加载支持指定类型的存储模块.
	 */
	boolean supportsType(String type);

	/**
	 * 便捷方法：向指定数据源创建表.
	 */
	default void createTable(String sourceId, TableDefinition table) {
		get(sourceId).createTable(table);
	}

	/**
	 * 便捷方法：向指定数据源表增加单个字段.
	 */
	default void addColumn(String sourceId, String tableName, ColumnDefinition column) {
		get(sourceId).addColumn(tableName, column);
	}

	/**
	 * 便捷方法：向指定数据源表批量增加字段.
	 */
	default void addColumns(String sourceId, String tableName, List<ColumnDefinition> columns) {
		get(sourceId).addColumns(tableName, columns);
	}

	/**
	 * 便捷方法：向指定数据源表批量增加字段（完整请求）.
	 */
	default void addColumns(String sourceId, AddColumnRequest request) {
		get(sourceId).addColumns(request);
	}

	/**
	 * 便捷方法：向指定数据源批量插入数据.
	 */
	default int batchInsert(String sourceId, BatchInsertRequest request) {
		return get(sourceId).batchInsert(request);
	}

	/**
	 * 关闭并清理全部已注册数据源.
	 */
	@Override
	void close();

}
