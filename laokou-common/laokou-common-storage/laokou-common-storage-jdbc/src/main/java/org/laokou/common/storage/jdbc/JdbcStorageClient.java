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
import org.laokou.common.storage.StorageClient;
import org.laokou.common.storage.model.AddColumnRequest;
import org.laokou.common.storage.model.BatchInsertRequest;
import org.laokou.common.storage.model.StorageConfig;
import org.laokou.common.storage.model.TableDefinition;
import org.laokou.common.storage.util.BatchExecutionHelper;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.BatchPreparedStatementSetter;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import java.sql.Connection;
import java.sql.Date;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.Properties;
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

	private final AtomicBoolean opened = new AtomicBoolean(false);

	private volatile HikariDataSource hikariDataSource;

	private volatile JdbcTemplate jdbcTemplate;

	public JdbcStorageClient(StorageConfig config, JdbcDialect dialect) {
		this.config = config;
		this.dialect = dialect;
	}

	@Override
	public StorageConfig getConfig() {
		return config;
	}

	@Override
	public String getType() {
		return dialect.getType();
	}

	@Override
	public synchronized void open() {
		if (isOpen()) {
			return;
		}
		HikariDataSource dataSource = createHikariDataSource();
		this.hikariDataSource = dataSource;
		this.jdbcTemplate = new JdbcTemplate(dataSource, false);
		this.opened.set(true);
		log.info("JDBC 存储数据源打开成功：type=[{}], id=[{}], url=[{}]", dialect.getType(), config.getId(),
				dataSource.getJdbcUrl());
	}

	@Override
	public synchronized void close() {
		this.opened.set(false);
		this.jdbcTemplate = null;
		HikariDataSource dataSource = this.hikariDataSource;
		this.hikariDataSource = null;
		if (dataSource != null && !dataSource.isClosed()) {
			dataSource.close();
			log.info("JDBC 存储数据源已关闭：type=[{}], id=[{}]", dialect.getType(), config.getId());
		}
	}

	@Override
	public boolean isOpen() {
		HikariDataSource ds = this.hikariDataSource;
		return opened.get() && ds != null && !ds.isClosed() && this.jdbcTemplate != null;
	}

	@Override
	public void testConnection() {
		String driverClassName = dialect.getDriverClassName(config);
		String jdbcUrl = dialect.buildJdbcUrl(config);
		int timeoutSeconds = Math.max(1, config.getEffectivePool().getTestTimeoutSeconds());
		loadDriver(driverClassName);
		Properties props = dialect.buildConnectionProperties(config);
		DriverManager.setLoginTimeout(timeoutSeconds);
		try (Connection connection = DriverManager.getConnection(jdbcUrl, props)) {
			SingleConnectionDataSource singleDataSource = new SingleConnectionDataSource(connection, true);
			JdbcTemplate probeTemplate = new JdbcTemplate(singleDataSource, false);
			probeTemplate.setQueryTimeout(timeoutSeconds);
			probeTemplate.execute(dialect.getValidationQuery());
			log.info("测试 [{}] 数据源连接成功：endpoint=[{}]", dialect.getType(), config.getEndpoint());
		}
		catch (SQLException | DataAccessException ex) {
			log.error("测试 [{}] 数据源连接失败：endpoint=[{}], 错误信息：{}", dialect.getType(), config.getEndpoint(),
					ex.getMessage(), ex);
			throw new BizException("B_Storage_ConnectionFailed",
					"连接 " + dialect.getType() + " 数据源失败：" + ex.getMessage(), ex);
		}
	}

	@Override
	public void createTable(TableDefinition table) {
		ensureOpen();
		List<String> statements = dialect.buildCreateTableSql(table);
		for (String sql : statements) {
			executeCreateTableDdl(sql, table.isIfNotExists());
		}
	}

	@Override
	public void addColumns(AddColumnRequest request) {
		ensureOpen();
		List<String> statements = dialect.buildAddColumnsSql(request);
		for (String sql : statements) {
			executeAddColumnDdl(sql, request.isIfNotExists());
		}
	}

	@Override
	public int batchInsert(BatchInsertRequest request) {
		ensureOpen();
		if (request == null) {
			throw new BizException("B_Storage_InsertRequestNull", "批量插入请求不能为空");
		}
		List<Map<String, Object>> rows = request.getRows();
		if (rows == null || rows.isEmpty()) {
			return 0;
		}
		List<String> columns = request.resolveColumns();
		String sql = dialect.buildBatchInsertSql(request.getTableName(), columns, request);
		List<List<Map<String, Object>>> chunks = BatchExecutionHelper.partition(rows, request.getEffectiveBatchSize());
		return BatchExecutionHelper.executeChunks(chunks, request.getEffectiveParallelism(),
				chunk -> executeBatchChunk(sql, columns, chunk));
	}

	protected void executeCreateTableDdl(String sql, boolean ifNotExists) {
		try {
			getJdbcTemplate().execute(sql);
		}
		catch (DataAccessException ex) {
			throw new BizException("B_Storage_CreateTableFailed",
					"执行 " + dialect.getType() + " 建表语句失败：" + ex.getMessage(), ex);
		}
	}

	protected void executeAddColumnDdl(String sql, boolean ifNotExists) {
		try {
			getJdbcTemplate().execute(sql);
		}
		catch (DataAccessException ex) {
			throw new BizException("B_Storage_AddColumnFailed",
					"执行 " + dialect.getType() + " 增加字段语句失败：" + ex.getMessage(), ex);
		}
	}

	protected JdbcTemplate getJdbcTemplate() {
		ensureOpen();
		return this.jdbcTemplate;
	}

	protected HikariDataSource getHikariDataSource() {
		ensureOpen();
		return this.hikariDataSource;
	}

	protected <T> T executeInSingleTransaction(ConnectionCallback<T> action) {
		ensureOpen();
		return getJdbcTemplate().execute((ConnectionCallback<T>) connection -> {
			boolean originalAutoCommit = connection.getAutoCommit();
			if (originalAutoCommit) {
				connection.setAutoCommit(false);
			}
			try {
				T result = action.doInConnection(connection);
				if (originalAutoCommit) {
					connection.commit();
				}
				return result;
			}
			catch (SQLException | RuntimeException ex) {
				if (originalAutoCommit) {
					try {
						connection.rollback();
					}
					catch (SQLException rollbackEx) {
						ex.addSuppressed(rollbackEx);
					}
				}
				throw ex;
			}
			finally {
				if (originalAutoCommit) {
					try {
						connection.setAutoCommit(true);
					}
					catch (SQLException resetEx) {
						log.warn("恢复连接 autoCommit 状态失败：{}", resetEx.getMessage());
					}
				}
			}
		});
	}

	protected JdbcDialect getDialect() {
		return this.dialect;
	}

	protected void ensureOpen() {
		if (!isOpen()) {
			throw new BizException("B_Storage_ClientNotOpen",
					"数据源 [" + config.getId() + "] (" + dialect.getType() + ") 尚未打开或已关闭");
		}
	}

	protected Object convertJdbcValue(Object value) {
		if (value == null) {
			return null;
		}
		if (value instanceof Instant instant) {
			return Timestamp.from(instant);
		}
		if (value instanceof LocalDateTime ldt) {
			return Timestamp.valueOf(ldt);
		}
		if (value instanceof LocalDate ld) {
			return Date.valueOf(ld);
		}
		if (value instanceof OffsetDateTime odt) {
			return Timestamp.from(odt.toInstant());
		}
		if (value instanceof ZonedDateTime zdt) {
			return Timestamp.from(zdt.toInstant());
		}
		if (value instanceof java.util.Date date && !(value instanceof java.sql.Date)
				&& !(value instanceof Timestamp)) {
			return new Timestamp(date.getTime());
		}
		if (value instanceof Enum<?> enumVal) {
			return enumVal.name();
		}
		return value;
	}

	protected int executeBatchChunk(String sql, List<String> columns, List<Map<String, Object>> chunk) {
		try {
			Integer affected = executeInSingleTransaction(connection -> {
				SingleConnectionDataSource singleDs = new SingleConnectionDataSource(connection, true);
				JdbcTemplate txTemplate = new JdbcTemplate(singleDs, false);
				int[] counts = txTemplate.batchUpdate(sql, new BatchPreparedStatementSetter() {
					@Override
					public void setValues(PreparedStatement ps, int rowIndex) throws SQLException {
						Map<String, Object> row = chunk.get(rowIndex);
						for (int colIndex = 0; colIndex < columns.size(); colIndex++) {
							Object rawVal = row != null ? row.get(columns.get(colIndex)) : null;
							ps.setObject(colIndex + 1, convertJdbcValue(rawVal));
						}
					}

					@Override
					public int getBatchSize() {
						return chunk.size();
					}
				});
				return sumBatchCounts(counts);
			});
			return affected != null ? affected : 0;
		}
		catch (DataAccessException ex) {
			throw new BizException("B_Storage_BatchInsertFailed",
					"执行 " + dialect.getType() + " 批量插入失败：" + ex.getMessage(), ex);
		}
	}

	protected int sumBatchCounts(int[] counts) {
		int affected = 0;
		for (int count : counts) {
			if (count > 0) {
				affected += count;
			}
			else if (count == Statement.SUCCESS_NO_INFO) {
				affected += 1;
			}
		}
		return affected;
	}

	private HikariDataSource createHikariDataSource() {
		StorageConfig.PoolConfig pool = config.getEffectivePool();
		HikariConfig hikariConfig = new HikariConfig();
		hikariConfig.setDriverClassName(dialect.getDriverClassName(config));
		hikariConfig.setJdbcUrl(dialect.buildJdbcUrl(config));
		if (config.getUsername() != null) {
			hikariConfig.setUsername(config.getUsername());
		}
		if (config.getPassword() != null) {
			hikariConfig.setPassword(config.getPassword());
		}
		String poolSuffix = (config.getId() != null && !config.getId().isBlank()) ? config.getId()
				: String.valueOf(System.currentTimeMillis());
		hikariConfig.setPoolName("storage_" + dialect.getType() + "_" + poolSuffix);
		hikariConfig.setAutoCommit(true);
		hikariConfig.setConnectionTestQuery(dialect.getValidationQuery());
		hikariConfig.setMinimumIdle(pool.getMinimumIdle());
		hikariConfig.setMaximumPoolSize(pool.getMaximumPoolSize());
		hikariConfig.setConnectionTimeout(pool.getConnectionTimeoutMs());
		hikariConfig.setIdleTimeout(pool.getIdleTimeoutMs());
		hikariConfig.setMaxLifetime(pool.getMaxLifetimeMs());
		hikariConfig.setKeepaliveTime(pool.getKeepaliveTimeMs());
		dialect.configureHikari(hikariConfig, config);
		return new HikariDataSource(hikariConfig);
	}

	private void loadDriver(String driverClassName) {
		try {
			Class.forName(driverClassName);
		}
		catch (ClassNotFoundException ex) {
			throw new BizException("B_Storage_DriverNotFound", "未找到 JDBC 驱动类：" + driverClassName, ex);
		}
	}

}
