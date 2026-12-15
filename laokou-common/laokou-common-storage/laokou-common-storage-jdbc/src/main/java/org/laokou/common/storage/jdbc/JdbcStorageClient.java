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
import com.zaxxer.hikari.HikariDataSource;
import lombok.extern.slf4j.Slf4j;
import org.laokou.common.i18n.common.exception.BizException;
import org.laokou.common.storage.core.StorageClient;
import org.laokou.common.storage.core.model.StorageConfig;
import org.laokou.common.storage.core.model.TableDefinition;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 基于 HikariCP + Spring JdbcTemplate 的通用 JDBC 存储客户端实现.
 *
 * @author laokou
 */
@Slf4j
public class JdbcStorageClient implements StorageClient {

	private final StorageConfig config;

	private final JdbcDialect dialect;

	private final AtomicBoolean opened;

	private volatile JdbcTemplate jdbcTemplate;

	private volatile HikariDataSource hikariDataSource;

	public JdbcStorageClient(StorageConfig config, JdbcDialect dialect) {
		this.config = config;
		this.dialect = dialect;
		this.opened = new AtomicBoolean(false);
	}

	@Override
	public synchronized void open() {
		if (isOpen()) {
			return;
		}
		HikariDataSource dataSource = createHikariDataSource();
		try {
			this.jdbcTemplate = new JdbcTemplate(dataSource, false);
			this.hikariDataSource = dataSource;
			this.opened.set(true);
			log.info("JDBC 存储数据源打开成功，type=[{}], id=[{}], url=[{}]", dialect.getType(), config.getId(),
					dataSource.getJdbcUrl());
		}
		catch (Throwable ex) {
			if (!dataSource.isClosed()) {
				dataSource.close();
			}
			log.error("JDBC 存储数据源已关闭，错误信息：{}", ex.getMessage(), ex);
		}
	}

	@Override
	public synchronized void close() {
		this.opened.set(false);
		this.jdbcTemplate = null;
		HikariDataSource dataSource = this.hikariDataSource;
		this.hikariDataSource = null;
		if (dataSource != null && !dataSource.isClosed()) {
			dataSource.close();
			log.info("JDBC 存储数据源已关闭，type=[{}], id=[{}]", dialect.getType(), config.getId());
		}
	}

	@Override
	public void testConnection() {

	}

	@Override
	public void createTable(TableDefinition table) {
		for (String sql : dialect.buildCreateTableSql(table)) {
			executeCreateTableDdl(sql);
		}
	}

	private boolean isOpen() {
		return opened.get() && this.hikariDataSource != null && !this.hikariDataSource.isClosed()
				&& this.jdbcTemplate != null;
	}

	@SuppressWarnings("SqlSourceToSinkFlow")
	protected void executeCreateTableDdl(String sql) {
		try {
			this.jdbcTemplate.execute(sql);
		}
		catch (DataAccessException ex) {
			throw new BizException("B_Storage_CreateTableFailed",
					String.format("执行 %s 建表语句失败：%s", dialect.getType().getCode(), ex.getMessage()), ex);
		}
	}

	@SuppressWarnings("SqlSourceToSinkFlow")
	protected void executeAddColumnDdl(String sql) {
		try {
			this.jdbcTemplate.execute(sql);
		}
		catch (DataAccessException ex) {
			throw new BizException("B_Storage_AddColumnFailed",
					String.format("执行 %s 增加字段语句失败：%s", dialect.getType().getCode(), ex.getMessage()), ex);
		}
	}

	private HikariDataSource createHikariDataSource() {
		StorageConfig.PoolConfig pool = config.getPool();
		HikariConfig hikariConfig = new HikariConfig();
		hikariConfig.setDriverClassName(dialect.getDriverClassName(config));
		hikariConfig.setJdbcUrl(dialect.buildJdbcUrl(config));
		if (config.getUsername() != null) {
			hikariConfig.setUsername(config.getUsername());
		}
		if (config.getPassword() != null) {
			hikariConfig.setPassword(config.getPassword());
		}
		hikariConfig.setPoolName("iot_storage_" + dialect.getType().getCode() + "_" + config.getId());
		hikariConfig.setAutoCommit(true);
		hikariConfig.setConnectionTestQuery(dialect.getValidationQuery());
		hikariConfig.setMinimumIdle(pool.getMinimumIdle());
		hikariConfig.setMaximumPoolSize(pool.getMaximumPoolSize());
		hikariConfig.setConnectionTimeout(pool.getConnectionTimeoutMs());
		hikariConfig.setIdleTimeout(pool.getIdleTimeoutMs());
		hikariConfig.setMaxLifetime(pool.getMaxLifetimeMs());
		hikariConfig.setKeepaliveTime(pool.getKeepaliveTimeMs());
		return new HikariDataSource(hikariConfig);
	}

}
