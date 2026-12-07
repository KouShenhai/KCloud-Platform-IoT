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

/**
 * 统一存储数据源客户端抽象.
 *
 * @author laokou
 */
public interface StorageClient extends AutoCloseable {

	/**
	 * 获取数据源配置.
	 */
	StorageConfig getConfig();

	/**
	 * 获取数据源类型标识.
	 */
	String getType();

	/**
	 * 打开并初始化底层连接池或会话池.
	 */
	void open();

	/**
	 * 关闭并释放底层连接资源.
	 */
	@Override
	void close();

	/**
	 * 判断数据源客户端是否处于已打开状态.
	 */
	boolean isOpen();

	/**
	 * 测试数据源连通性（失败抛出 BizException）.
	 */
	void testConnection();

	/**
	 * 创建表（支持关系型表、TimescaleDB 超表、TDengine 超级表/子表/普通表、IoTDB 表模型/树模型）.
	 */
	void createTable(TableDefinition table);

	/**
	 * 增加单个字段.
	 */
	default void addColumn(String tableName, ColumnDefinition column) {
		addColumns(tableName, List.of(column));
	}

	/**
	 * 批量增加字段（简化入口，默认 NORMAL 表类型）.
	 */
	default void addColumns(String tableName, List<ColumnDefinition> columns) {
		addColumns(AddColumnRequest.builder().tableName(tableName).columns(columns).build());
	}

	/**
	 * 批量增加字段（完整请求，支持指定 TDengine SUPER_TABLE / TAG / IoTDB 字段角色等）.
	 */
	void addColumns(AddColumnRequest request);

	/**
	 * 批量插入数据，返回成功写入的行数.
	 */
	int batchInsert(BatchInsertRequest request);

}
