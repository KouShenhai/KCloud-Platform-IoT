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
import org.apache.iotdb.isession.pool.SessionDataSetWrapper;
import org.apache.iotdb.rpc.IoTDBConnectionException;
import org.apache.iotdb.rpc.StatementExecutionException;
import org.apache.iotdb.session.pool.SessionPool;
import org.apache.tsfile.enums.TSDataType;
import org.apache.tsfile.file.metadata.enums.CompressionType;
import org.apache.tsfile.file.metadata.enums.TSEncoding;
import org.laokou.common.i18n.common.exception.BizException;
import org.laokou.common.storage.StorageClient;
import org.laokou.common.storage.model.AddColumnRequest;
import org.laokou.common.storage.model.BatchInsertRequest;
import org.laokou.common.storage.model.ColumnDefinition;
import org.laokou.common.storage.model.ColumnRole;
import org.laokou.common.storage.model.StorageConfig;
import org.laokou.common.storage.model.StorageType;
import org.laokou.common.storage.model.TableDefinition;
import org.laokou.common.storage.util.BatchExecutionHelper;
import org.laokou.common.storage.util.IdentifierValidator;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * IoTDB 1.x/2.x 树模型（Tree Model）高并发存储客户端：
 * <ul>
 * <li>开启节点路由重定向、RPC 压缩与自动拓扑感知；</li>
 * <li>多设备合批打包至单次 {@code insertTablets(..., sorted)} /
 * {@code insertAlignedTablets(..., sorted)} RPC，并支持虚拟线程并发分片写入。</li>
 * </ul>
 *
 * @author laokou
 */
@Slf4j
public class IoTDBTreeStorageClient implements StorageClient {

	private final StorageConfig config;

	private final AtomicBoolean opened = new AtomicBoolean(false);

	private volatile SessionPool sessionPool;

	public IoTDBTreeStorageClient(StorageConfig config) {
		this.config = config;
	}

	@Override
	public StorageConfig getConfig() {
		return config;
	}

	@Override
	public String getType() {
		return StorageType.IOTDB_TREE;
	}

	@Override
	public synchronized void open() {
		if (isOpen()) {
			return;
		}
		this.sessionPool = buildSessionPool(config.getEffectivePool().getMaximumPoolSize());
		this.opened.set(true);
		log.info("IoTDB（树模型）数据源打开成功：id=[{}], endpoint=[{}], db=[{}]", config.getId(), config.getEndpoint(),
				IoTDBConfigResolver.normalizeTreeDatabase(config.getDbName()));
	}

	@Override
	public synchronized void close() {
		this.opened.set(false);
		SessionPool pool = this.sessionPool;
		this.sessionPool = null;
		if (pool != null) {
			pool.close();
			log.info("IoTDB（树模型）数据源已关闭：id=[{}]", config.getId());
		}
	}

	@Override
	public boolean isOpen() {
		return opened.get() && this.sessionPool != null;
	}

	@Override
	public void testConnection() {
		SessionPool probePool = buildSessionPool(1);
		SessionDataSetWrapper wrapper = null;
		try {
			wrapper = probePool.executeQueryStatement("SHOW DATABASES");
			wrapper.getColumnNames();
			log.info("测试 IoTDB（树模型）数据源连接成功：endpoint=[{}]", config.getEndpoint());
		}
		catch (IoTDBConnectionException | StatementExecutionException ex) {
			log.error("测试 IoTDB（树模型）数据源连接失败：endpoint=[{}], 错误信息：{}", config.getEndpoint(), ex.getMessage(), ex);
			throw new BizException("B_Storage_ConnectionFailed", "连接 IoTDB（树模型）数据源失败：" + ex.getMessage(), ex);
		}
		finally {
			if (wrapper != null) {
				probePool.closeResultSet(wrapper);
			}
			probePool.close();
		}
	}

	@Override
	public void createTable(TableDefinition table) {
		ensureOpen();
		if (table == null) {
			throw new BizException("B_Storage_TableNull", "表定义不能为空");
		}
		String dbPath = IdentifierValidator.requirePath(IoTDBConfigResolver.normalizeTreeDatabase(config.getDbName()),
				"数据库路径");
		String devicePath = IdentifierValidator
			.requirePath(IoTDBConfigResolver.resolveTreeDevicePath(config.getDbName(), table.getName(), null), "设备路径");
		List<ColumnDefinition> measurementCols = extractTreeMeasurements(table.getAllColumns());
		if (measurementCols.isEmpty()) {
			throw new BizException("B_Storage_ColumnsEmpty", "IoTDB 树模型建表至少需要一个非时间测点字段");
		}
		boolean aligned = Boolean.TRUE.equals(table.getEffectiveProperties().get("aligned"));
		try {
			ensureDatabaseExists(dbPath);
			createMeasurements(devicePath, measurementCols, aligned, table.isIfNotExists());
		}
		catch (IoTDBConnectionException | StatementExecutionException ex) {
			throw new BizException("B_Storage_CreateTableFailed", "执行 IoTDB（树模型）创建测点失败：" + ex.getMessage(), ex);
		}
	}

	@Override
	public void addColumns(AddColumnRequest request) {
		ensureOpen();
		if (request == null) {
			throw new BizException("B_Storage_AddColumnRequestNull", "增加字段请求不能为空");
		}
		String devicePath = IdentifierValidator.requirePath(
				IoTDBConfigResolver.resolveTreeDevicePath(config.getDbName(), request.getTableName(), null), "设备路径");
		List<ColumnDefinition> measurementCols = extractTreeMeasurements(request.getColumns());
		if (measurementCols.isEmpty()) {
			throw new BizException("B_Storage_ColumnsEmpty", "待增加的测点字段列表不能为空");
		}
		boolean aligned = Boolean.TRUE.equals(request.getEffectiveProperties().get("aligned"));
		try {
			createMeasurements(devicePath, measurementCols, aligned, request.isIfNotExists());
		}
		catch (IoTDBConnectionException | StatementExecutionException ex) {
			throw new BizException("B_Storage_AddColumnFailed", "执行 IoTDB（树模型）新增测点失败：" + ex.getMessage(), ex);
		}
	}

	@Override
	public int batchInsert(BatchInsertRequest request) {
		ensureOpen();
		List<IoTDBTabletBuilder.TreeTabletBatch> batches = IoTDBTabletBuilder.buildTreeTabletBatches(config.getDbName(),
				request);
		if (batches.isEmpty()) {
			return 0;
		}
		boolean aligned = Boolean.TRUE.equals(request.getEffectiveProperties().get("aligned"));
		return BatchExecutionHelper.executeChunks(batches, request.getEffectiveParallelism(),
				batch -> insertTreeBatch(batch, aligned));
	}

	private int insertTreeBatch(IoTDBTabletBuilder.TreeTabletBatch batch, boolean aligned) {
		try {
			if (aligned) {
				sessionPool.insertAlignedTablets(batch.tablets(), batch.sorted());
			}
			else {
				sessionPool.insertTablets(batch.tablets(), batch.sorted());
			}
			return batch.totalRows();
		}
		catch (IoTDBConnectionException | StatementExecutionException ex) {
			throw new BizException("B_Storage_BatchInsertFailed", "执行 IoTDB（树模型）批量插入失败：" + ex.getMessage(), ex);
		}
	}

	private void ensureDatabaseExists(String dbPath) throws IoTDBConnectionException, StatementExecutionException {
		try {
			sessionPool.createDatabase(dbPath);
		}
		catch (StatementExecutionException ex) {
			if (!isAlreadyExistsException(ex)) {
				throw ex;
			}
		}
	}

	private void createMeasurements(String devicePath, List<ColumnDefinition> columns, boolean aligned,
			boolean ifNotExists) throws IoTDBConnectionException, StatementExecutionException {
		if (aligned) {
			List<String> measurements = new ArrayList<>();
			List<TSDataType> dataTypes = new ArrayList<>();
			List<TSEncoding> encodings = new ArrayList<>();
			List<CompressionType> compressors = new ArrayList<>();
			for (ColumnDefinition col : columns) {
				String name = IdentifierValidator.requireIdentifier(col.getName(), "测点名");
				String fullPath = devicePath + "." + name;
				if (ifNotExists && sessionPool.checkTimeseriesExists(fullPath)) {
					continue;
				}
				TSDataType tsType = IoTDBTypeMapper.toTsDataType(col.getType(), ColumnRole.FIELD);
				measurements.add(name);
				dataTypes.add(tsType);
				encodings.add(IoTDBTypeMapper.defaultEncoding(tsType));
				compressors.add(IoTDBTypeMapper.defaultCompression());
			}
			if (!measurements.isEmpty()) {
				sessionPool.createAlignedTimeseries(devicePath, measurements, dataTypes, encodings, compressors, null);
			}
			return;
		}
		for (ColumnDefinition col : columns) {
			String name = IdentifierValidator.requireIdentifier(col.getName(), "测点名");
			String fullPath = devicePath + "." + name;
			if (ifNotExists && sessionPool.checkTimeseriesExists(fullPath)) {
				continue;
			}
			TSDataType tsType = IoTDBTypeMapper.toTsDataType(col.getType(), ColumnRole.FIELD);
			sessionPool.createTimeseries(fullPath, tsType, IoTDBTypeMapper.defaultEncoding(tsType),
					IoTDBTypeMapper.defaultCompression());
		}
	}

	private List<ColumnDefinition> extractTreeMeasurements(List<ColumnDefinition> columns) {
		List<ColumnDefinition> result = new ArrayList<>();
		if (columns != null) {
			for (ColumnDefinition col : columns) {
				if (col != null && col.getEffectiveRole() != ColumnRole.TIME) {
					result.add(col);
				}
			}
		}
		return result;
	}

	private SessionPool buildSessionPool(int maxSize) {
		List<String> nodeUrls = IoTDBConfigResolver.resolveNodeUrls(config);
		StorageConfig.PoolConfig poolCfg = config.getEffectivePool();
		boolean rpcCompression = config.getPropertyAsBoolean("rpcCompression", true);
		boolean redirection = config.getPropertyAsBoolean("redirection", true);
		int maxRetry = config.getPropertyAsInt("maxRetryCount", 3);
		SessionPool.Builder builder = new SessionPool.Builder().nodeUrls(nodeUrls)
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
		return builder.build();
	}

	private boolean isAlreadyExistsException(StatementExecutionException ex) {
		String msg = ex.getMessage();
		return msg != null && msg.toLowerCase(Locale.ROOT).contains("already exist");
	}

	private void ensureOpen() {
		if (!isOpen()) {
			throw new BizException("B_Storage_ClientNotOpen", "IoTDB（树模型）数据源 [" + config.getId() + "] 尚未打开或已关闭");
		}
	}

}
