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

package org.laokou.common.storage.clickhouse;

import com.clickhouse.client.api.Client;
import com.clickhouse.client.api.command.CommandResponse;
import com.clickhouse.client.api.insert.InsertResponse;
import com.clickhouse.client.api.insert.InsertSettings;
import com.clickhouse.data.ClickHouseFormat;
import lombok.extern.slf4j.Slf4j;
import org.laokou.common.i18n.common.exception.BizException;
import org.laokou.common.storage.StorageClient;
import org.laokou.common.storage.model.AddColumnRequest;
import org.laokou.common.storage.model.BatchInsertRequest;
import org.laokou.common.storage.model.StorageConfig;
import org.laokou.common.storage.model.StorageType;
import org.laokou.common.storage.model.TableDefinition;
import org.laokou.common.storage.util.BatchExecutionHelper;
import org.laokou.common.storage.util.IdentifierValidator;

import java.io.InputStream;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * ClickHouse 高并发统一存储客户端：
 * <ul>
 * <li>基于官方 Java Client v2（HTTP 连接池 + LZ4/HTTP 压缩传输），零 JDBC 额外解析开销；</li>
 * <li>{@link #createTable} 自动确保数据库存在并创建优化的 MergeTree 族表，{@link #addColumns} 执行幂等
 * {@code ADD COLUMN IF NOT EXISTS}；</li>
 * <li>{@link #batchInsert} 采用原生内存流 {@code JSONEachRow} 协议 + 虚拟线程并发分片写入，支持服务端
 * {@code async_insert} 模式。</li>
 * </ul>
 *
 * @author laokou
 */
@Slf4j
public class ClickHouseStorageClient implements StorageClient {

	private final StorageConfig config;

	private final ClickHouseConnectionFactory connectionFactory;

	private final AtomicBoolean opened = new AtomicBoolean(false);

	private final AtomicBoolean databaseInitialized = new AtomicBoolean(false);

	private volatile Client client;

	public ClickHouseStorageClient(StorageConfig config) {
		this(config, new ClickHouseConnectionFactory());
	}

	public ClickHouseStorageClient(StorageConfig config, ClickHouseConnectionFactory connectionFactory) {
		this.config = config;
		this.connectionFactory = connectionFactory != null ? connectionFactory : new ClickHouseConnectionFactory();
	}

	@Override
	public StorageConfig getConfig() {
		return config;
	}

	@Override
	public String getType() {
		return StorageType.CLICKHOUSE;
	}

	@Override
	public synchronized void open() {
		if (isOpen()) {
			return;
		}
		if (ClickHouseConfigResolver.resolveBooleanOption(config, "autoCreateDatabase", true)) {
			ensureDatabaseCreatedOnce();
		}
		this.client = connectionFactory.createClient(config);
		this.opened.set(true);
		log.info("ClickHouse 数据源打开成功：id=[{}], endpoint=[{}], db=[{}]", config.getId(), config.getEndpoint(),
				ClickHouseConfigResolver.resolveDatabase(config));
	}

	@Override
	public synchronized void close() {
		this.opened.set(false);
		this.databaseInitialized.set(false);
		Client current = this.client;
		this.client = null;
		if (current != null) {
			current.close();
			log.info("ClickHouse 数据源已关闭：id=[{}]", config.getId());
		}
	}

	@Override
	public boolean isOpen() {
		return opened.get() && this.client != null;
	}

	@Override
	public void testConnection() {
		long timeoutMs = Math.max(1000L, config.getEffectivePool().getTestTimeoutSeconds() * 1000L);
		try (Client probeClient = connectionFactory.createClient(config, ClickHouseConfigResolver.DEFAULT_DATABASE,
				null)) {
			boolean ok = probeClient.ping(timeoutMs);
			if (!ok) {
				throw new BizException("B_Storage_ConnectionFailed",
						"连接 ClickHouse 数据源失败：ping 返回 false，endpoint=" + config.getEndpoint());
			}
			log.info("测试 ClickHouse 数据源连接成功：endpoint=[{}]", config.getEndpoint());
		}
		catch (BizException ex) {
			throw ex;
		}
		catch (RuntimeException ex) {
			log.error("测试 ClickHouse 数据源连接失败：endpoint=[{}], 错误信息：{}", config.getEndpoint(), ex.getMessage(), ex);
			throw new BizException("B_Storage_ConnectionFailed", "连接 ClickHouse 数据源失败：" + ex.getMessage(), ex);
		}
	}

	@Override
	public void createTable(TableDefinition table) {
		ensureOpen();
		String sql = ClickHouseDialect.buildCreateTableSql(table, config);
		executeCommand(sql, "B_Storage_CreateTableFailed", "执行 ClickHouse 建表失败");
		log.info("创建 ClickHouse 表成功：id=[{}], table=[{}]", config.getId(), table.getName());
	}

	@Override
	public void addColumns(AddColumnRequest request) {
		ensureOpen();
		List<String> statements = ClickHouseDialect.buildAddColumnsSql(request, config);
		for (String sql : statements) {
			executeCommand(sql, "B_Storage_AddColumnFailed", "执行 ClickHouse 增加字段失败");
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
		String tableName = IdentifierValidator.requireIdentifier(request.getTableName(), "表名");
		List<String> columns = request.resolveColumns();
		if (columns.isEmpty()) {
			throw new BizException("B_Storage_InsertColumnsEmpty", "批量插入列不能为空");
		}
		Map<String, Object> commonTags = request.getTagValues();
		InsertSettings insertSettings = buildInsertSettings(request.getEffectiveProperties());
		List<List<Map<String, Object>>> chunks = BatchExecutionHelper.partition(rows, request.getEffectiveBatchSize());
		return BatchExecutionHelper.executeChunks(chunks, request.getEffectiveParallelism(),
				chunk -> insertJsonChunk(tableName, columns, commonTags, chunk, insertSettings));
	}

	/**
	 * 获取底层原生 ClickHouse Client v2 实例.
	 */
	public Client getClickHouseClient() {
		ensureOpen();
		return client;
	}

	private int insertJsonChunk(String tableName, List<String> columns, Map<String, Object> commonTags,
			List<Map<String, Object>> chunk, InsertSettings settings) {
		long timeoutMs = ClickHouseConfigResolver.resolveSocketTimeoutMs(config);
		try (InputStream stream = ClickHouseJsonEachRowFormatter.formatToStream(columns, chunk, commonTags);
				InsertResponse response = client.insert(tableName, stream, ClickHouseFormat.JSONEachRow, settings)
					.get(timeoutMs, TimeUnit.MILLISECONDS)) {
			long written = response != null ? response.getWrittenRows() : 0L;
			return written > 0L ? (int) Math.min(Integer.MAX_VALUE, written) : chunk.size();
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new BizException("B_Storage_BatchInsertFailed", "执行 ClickHouse 批量写入被中断：" + ex.getMessage(), ex);
		}
		catch (ExecutionException ex) {
			Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
			throw new BizException("B_Storage_BatchInsertFailed", "执行 ClickHouse 批量写入失败：" + cause.getMessage(), cause);
		}
		catch (TimeoutException ex) {
			throw new BizException("B_Storage_BatchInsertFailed", "执行 ClickHouse 批量写入超时：" + ex.getMessage(), ex);
		}
		catch (Exception ex) {
			throw new BizException("B_Storage_BatchInsertFailed", "执行 ClickHouse 批量写入失败：" + ex.getMessage(), ex);
		}
	}

	private InsertSettings buildInsertSettings(Map<String, Object> requestProps) {
		InsertSettings settings = new InsertSettings().setDatabase(ClickHouseConfigResolver.resolveDatabase(config))
			.compressClientRequest(ClickHouseConfigResolver.resolveCompress(config))
			.serverSetting("date_time_input_format", "best_effort")
			.serverSetting("input_format_skip_unknown_fields", "1");
		if (ClickHouseConfigResolver.resolveAsyncInsert(config, requestProps)) {
			settings.serverSetting("async_insert", "1");
			settings.serverSetting("wait_for_async_insert",
					ClickHouseConfigResolver.resolveWaitForAsyncInsert(config, requestProps) ? "1" : "0");
		}
		return settings;
	}

	private void ensureDatabaseCreatedOnce() {
		String dbName = ClickHouseConfigResolver.resolveDatabase(config);
		if (ClickHouseConfigResolver.DEFAULT_DATABASE.equalsIgnoreCase(dbName) || databaseInitialized.get()) {
			return;
		}
		String sql = ClickHouseDialect.buildCreateDatabaseSql(dbName, ClickHouseConfigResolver.resolveCluster(config));
		long timeoutMs = ClickHouseConfigResolver.resolveSocketTimeoutMs(config);
		try (Client bootstrapClient = connectionFactory.createClient(config, ClickHouseConfigResolver.DEFAULT_DATABASE,
				null); CommandResponse ignored = bootstrapClient.execute(sql).get(timeoutMs, TimeUnit.MILLISECONDS)) {
			databaseInitialized.set(true);
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			log.warn("初始化 ClickHouse 数据库 [{}] 被中断：{}", dbName, ex.getMessage());
		}
		catch (Exception ex) {
			log.warn("自动创建 ClickHouse 数据库 [{}] 失败（若已手动创建请忽略）：{}", dbName, ex.getMessage());
		}
	}

	private void executeCommand(String sql, String errorCode, String errorPrefix) {
		long timeoutMs = ClickHouseConfigResolver.resolveSocketTimeoutMs(config);
		try (CommandResponse ignored = client.execute(sql).get(timeoutMs, TimeUnit.MILLISECONDS)) {
			// Command executed successfully
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new BizException(errorCode, errorPrefix + "（执行被中断）：" + ex.getMessage(), ex);
		}
		catch (ExecutionException ex) {
			Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
			throw new BizException(errorCode, errorPrefix + "：" + cause.getMessage(), cause);
		}
		catch (TimeoutException ex) {
			throw new BizException(errorCode, errorPrefix + "（超时）：" + ex.getMessage(), ex);
		}
		catch (Exception ex) {
			throw new BizException(errorCode, errorPrefix + "：" + ex.getMessage(), ex);
		}
	}

	private void ensureOpen() {
		if (!isOpen()) {
			throw new BizException("B_Storage_ClientNotOpen", "ClickHouse 数据源 [" + config.getId() + "] 尚未打开或已关闭");
		}
	}

}
