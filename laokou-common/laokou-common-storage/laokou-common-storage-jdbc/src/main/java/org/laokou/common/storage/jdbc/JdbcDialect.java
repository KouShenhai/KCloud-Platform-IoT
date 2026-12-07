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

package org.laokou.common.storage.jdbc;

import com.zaxxer.hikari.HikariConfig;
import org.laokou.common.storage.model.AddColumnRequest;
import org.laokou.common.storage.model.BatchInsertRequest;
import org.laokou.common.storage.model.ColumnDefinition;
import org.laokou.common.storage.model.StorageConfig;
import org.laokou.common.storage.model.TableDefinition;

import java.util.List;
import java.util.Properties;

/**
 * JDBC 存储方言接口，屏蔽不同数据库在 URL、标识符引用、字段类型、DDL 和批量插入上的差异.
 *
 * @author laokou
 */
public interface JdbcDialect {

	/**
	 * 数据源类型标识.
	 */
	String getType();

	/**
	 * JDBC 驱动类名.
	 */
	String getDriverClassName(StorageConfig config);

	/**
	 * 构造 JDBC 连接 URL.
	 */
	String buildJdbcUrl(StorageConfig config);

	/**
	 * 连接测试探活 SQL.
	 */
	String getValidationQuery();

	/**
	 * 引用并转义表名或字段名标识符.
	 */
	String quoteIdentifier(String identifier);

	/**
	 * 将统一逻辑字段定义映射为物理 SQL 类型定义.
	 */
	String mapColumnType(ColumnDefinition column);

	/**
	 * 构建建表 DDL 语句集合（部分数据库包含注释语句或超表转换语句）.
	 */
	List<String> buildCreateTableSql(TableDefinition table);

	/**
	 * 构建增加字段 DDL 语句集合.
	 */
	List<String> buildAddColumnsSql(AddColumnRequest request);

	/**
	 * 构建批量插入参数化 SQL.
	 */
	String buildBatchInsertSql(String tableName, List<String> columns, BatchInsertRequest request);

	/**
	 * 定制 HikariCP 连接池参数.
	 */
	default void configureHikari(HikariConfig hikariConfig, StorageConfig config) {
		// 子类按需覆盖
	}

	/**
	 * 构建直连测试连接时的 JDBC Properties.
	 */
	default Properties buildConnectionProperties(StorageConfig config) {
		Properties props = new Properties();
		if (config.getUsername() != null) {
			props.setProperty("user", config.getUsername());
		}
		if (config.getPassword() != null) {
			props.setProperty("password", config.getPassword());
		}
		return props;
	}

}
