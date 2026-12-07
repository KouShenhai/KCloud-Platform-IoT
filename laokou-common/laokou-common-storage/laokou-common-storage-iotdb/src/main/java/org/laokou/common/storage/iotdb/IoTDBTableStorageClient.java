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

import lombok.extern.slf4j.Slf4j;
import org.apache.iotdb.isession.ITableSession;
import org.apache.iotdb.isession.SessionDataSet;
import org.apache.iotdb.isession.pool.ITableSessionPool;
import org.apache.iotdb.rpc.IoTDBConnectionException;
import org.apache.iotdb.rpc.StatementExecutionException;
import org.apache.iotdb.session.pool.TableSessionPoolBuilder;
import org.apache.tsfile.write.record.Tablet;
import org.laokou.common.i18n.common.exception.BizException;
import org.laokou.common.storage.StorageClient;
import org.laokou.common.storage.model.AddColumnRequest;
import org.laokou.common.storage.model.BatchInsertRequest;
import org.laokou.common.storage.model.StorageConfig;
import org.laokou.common.storage.model.StorageType;
import org.laokou.common.storage.model.TableDefinition;
import org.laokou.common.storage.util.BatchExecutionHelper;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * IoTDB 2.x 表模型（Table Model）高并发存储客户端：
 * <ul>
 * <li>连接池绑定默认库并开启路由重定向（Redirection）与 RPC 压缩，写入热路径零 DDL/USE 往返开销；</li>
 * <li>基于原生列式 {@link Tablet} 协议批量写入，并支持多 Tablet 并发分片提交。</li>
 * </ul>
 *
 * @author laokou
 */
@Slf4j
public class IoTDBTableStorageClient implements StorageClient {

	private final StorageConfig config;

	private final AtomicBoolean opened = new AtomicBoolean(false);

	private final AtomicBoolean databaseInitialized = new AtomicBoolean(false);

	private volatile ITableSessionPool sessionPool;

	public IoTDBTableStorageClient(StorageConfig config) {
		this.config = config;
	}

	@Override
	public StorageConfig getConfig() {
		return config;
	}

	@Override
	public String getType() {
		return StorageType.IOTDB_TABLE;
	}

	@Override
	public synchronized void open() {
		if (isOpen()) {
			return;
		}
		if (config.getPropertyAsBoolean("autoCreateDatabase", true)) {
			ensureDatabaseCreatedOnce();
		}
		this.sessionPool = buildSessionPool(config.getEffectivePool().getMaximumPoolSize(), config.getDbName());
		this.opened.set(true);
		log.info("IoTDB（表模型）数据源打开成功：id=[{}], endpoint=[{}], db=[{}]", config.getId(), config.getEndpoint(),
				config.getDbName());
	}

	@Override
	public synchronized void close() {
		this.opened.set(false);
		this.databaseInitialized.set(false);
		ITableSessionPool pool = this.sessionPool;
		this.sessionPool = null;
		if (pool != null) {
			pool.close();
			log.info("IoTDB（表模型）数据源已关闭：id=[{}]", config.getId());
		}
	}

	@Override
	public boolean isOpen() {
		return opened.get() && this.sessionPool != null;
	}

	@Override
	public void testConnection() {
		try (ITableSessionPool probePool = buildSessionPool(1, null);
				ITableSession session = probePool.getSession();
				SessionDataSet dataSet = session.executeQueryStatement("SHOW DATABASES")) {
			dataSet.getColumnNames();
			log.info("测试 IoTDB（表模型）数据源连接成功：endpoint=[{}]", config.getEndpoint());
		}
		catch (IoTDBConnectionException | StatementExecutionException ex) {
			log.error("测试 IoTDB（表模型）数据源连接失败：endpoint=[{}], 错误信息：{}", config.getEndpoint(), ex.getMessage(), ex);
			throw new BizException("B_Storage_ConnectionFailed", "连接 IoTDB（表模型）数据源失败：" + ex.getMessage(), ex);
		}
	}

	@Override
	public void createTable(TableDefinition table) {
		ensureOpen();
		String createTableSql = IoTDBTableSqlBuilder.buildCreateTableSql(table);
		try (ITableSession session = sessionPool.getSession()) {
			ensureDatabaseSelectedForDdl(session);
			session.executeNonQueryStatement(createTableSql);
		}
		catch (IoTDBConnectionException | StatementExecutionException ex) {
			throw new BizException("B_Storage_CreateTableFailed", "执行 IoTDB（表模型）建表失败：" + ex.getMessage(), ex);
		}
	}

	@Override
	public void addColumns(AddColumnRequest request) {
		ensureOpen();
		List<String> statements = IoTDBTableSqlBuilder.buildAddColumnsSql(request);
		try (ITableSession session = sessionPool.getSession()) {
			ensureDatabaseSelectedForDdl(session);
			for (String sql : statements) {
				session.executeNonQueryStatement(sql);
			}
		}
		catch (IoTDBConnectionException | StatementExecutionException ex) {
			throw new BizException("B_Storage_AddColumnFailed", "执行 IoTDB（表模型）增加字段失败：" + ex.getMessage(), ex);
		}
	}

	@Override
	public int batchInsert(BatchInsertRequest request) {
		ensureOpen();
		List<Tablet> tablets = IoTDBTabletBuilder.buildTableTablets(request);
		if (tablets.isEmpty()) {
			return 0;
		}
		return BatchExecutionHelper.executeChunks(tablets, request.getEffectiveParallelism(), this::insertSingleTablet);
	}

	private int insertSingleTablet(Tablet tablet) {
		try (ITableSession session = sessionPool.getSession()) {
			int count = tablet.getRowSize();
			session.insert(tablet);
			tablet.reset();
			return count;
		}
		catch (IoTDBConnectionException | StatementExecutionException ex) {
			throw new BizException("B_Storage_BatchInsertFailed", "执行 IoTDB（表模型）批量插入失败：" + ex.getMessage(), ex);
		}
	}

	private void ensureDatabaseCreatedOnce() {
		String dbName = config.getDbName();
		if (dbName == null || dbName.isBlank() || databaseInitialized.get()) {
			return;
		}
		try (ITableSessionPool bootstrapPool = buildSessionPool(1, null);
				ITableSession session = bootstrapPool.getSession()) {
			session.executeNonQueryStatement(IoTDBTableSqlBuilder.buildCreateDatabaseSql(dbName));
			databaseInitialized.set(true);
		}
		catch (IoTDBConnectionException | StatementExecutionException ex) {
			log.warn("初始化 IoTDB（表模型）数据库 [{}] 失败（将在建表时重试）：{}", dbName, ex.getMessage());
		}
	}

	private void ensureDatabaseSelectedForDdl(ITableSession session)
			throws IoTDBConnectionException, StatementExecutionException {
		String dbName = config.getDbName();
		if (dbName != null && !dbName.isBlank()) {
			if (databaseInitialized.compareAndSet(false, true)) {
				session.executeNonQueryStatement(IoTDBTableSqlBuilder.buildCreateDatabaseSql(dbName));
			}
			session.executeNonQueryStatement(IoTDBTableSqlBuilder.buildUseDatabaseSql(dbName));
		}
	}

	private ITableSessionPool buildSessionPool(int maxSize, String dbName) {
		List<String> nodeUrls = IoTDBConfigResolver.resolveNodeUrls(config);
		StorageConfig.PoolConfig poolCfg = config.getEffectivePool();
		boolean rpcCompression = config.getPropertyAsBoolean("rpcCompression", true);
		boolean redirection = config.getPropertyAsBoolean("redirection", true);
		int maxRetry = config.getPropertyAsInt("maxRetryCount", 3);
		TableSessionPoolBuilder builder = new TableSessionPoolBuilder().nodeUrls(nodeUrls)
			.maxSize(Math.max(1, maxSize))
			.connectionTimeoutInMs((int) Math.min(Integer.MAX_VALUE, poolCfg.getConnectionTimeoutMs()))
			.waitToGetSessionTimeoutInMs(poolCfg.getConnectionTimeoutMs())
			.enableIoTDBRpcCompression(rpcCompression)
			.enableRedirection(redirection)
			.enableAutoFetch(true)
			.maxRetryCount(maxRetry);
		if (config.getUsername() != null && !config.getUsername().isBlank()) {
			builder.user(config.getUsername());
		}
		if (config.getPassword() != null) {
			builder.password(config.getPassword());
		}
		if (dbName != null && !dbName.isBlank()) {
			builder.database(dbName.trim());
		}
		return builder.build();
	}

	private void ensureOpen() {
		if (!isOpen()) {
			throw new BizException("B_Storage_ClientNotOpen", "IoTDB（表模型）数据源 [" + config.getId() + "] 尚未打开或已关闭");
		}
	}

}
