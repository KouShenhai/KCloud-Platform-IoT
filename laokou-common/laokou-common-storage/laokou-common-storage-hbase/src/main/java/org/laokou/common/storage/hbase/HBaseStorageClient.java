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

package org.laokou.common.storage.hbase;

import lombok.extern.slf4j.Slf4j;
import org.apache.hadoop.hbase.ClusterMetrics;
import org.apache.hadoop.hbase.NamespaceDescriptor;
import org.apache.hadoop.hbase.NamespaceExistException;
import org.apache.hadoop.hbase.NamespaceNotFoundException;
import org.apache.hadoop.hbase.TableExistsException;
import org.apache.hadoop.hbase.TableName;
import org.apache.hadoop.hbase.client.Admin;
import org.apache.hadoop.hbase.client.BufferedMutator;
import org.apache.hadoop.hbase.client.BufferedMutatorParams;
import org.apache.hadoop.hbase.client.ColumnFamilyDescriptor;
import org.apache.hadoop.hbase.client.ColumnFamilyDescriptorBuilder;
import org.apache.hadoop.hbase.client.Connection;
import org.apache.hadoop.hbase.client.Put;
import org.apache.hadoop.hbase.client.Table;
import org.apache.hadoop.hbase.client.TableDescriptor;
import org.apache.hadoop.hbase.client.TableDescriptorBuilder;
import org.apache.hadoop.hbase.io.compress.Compression;
import org.apache.hadoop.hbase.util.Bytes;
import org.laokou.common.i18n.common.exception.BizException;
import org.laokou.common.storage.StorageClient;
import org.laokou.common.storage.model.AddColumnRequest;
import org.laokou.common.storage.model.BatchInsertRequest;
import org.laokou.common.storage.model.ColumnDefinition;
import org.laokou.common.storage.model.StorageConfig;
import org.laokou.common.storage.model.StorageType;
import org.laokou.common.storage.model.TableDefinition;
import org.laokou.common.storage.util.BatchExecutionHelper;
import org.laokou.common.storage.util.IdentifierValidator;

import java.io.IOException;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * HBase 统一高并发存储客户端：
 * <ul>
 * <li>支持自定义 ZooKeeper / MasterRegistry 连接隔离与多数据源生命周期管理；</li>
 * <li>{@link #createTable} 自动确保 Namespace 存在、按配置构建列族（压缩/TTL/多版本）并支持按盐桶预分区；</li>
 * <li>{@link #addColumns} 动态识别新列族并自动 {@code addColumnFamily}，同列族新增列限定符（Qualifier）天然幂等免
 * DDL；</li>
 * <li>{@link #batchInsert} 基于原生 {@link BufferedMutator} 大缓冲批量提交与虚拟线程分片并发写入。</li>
 * </ul>
 *
 * @author laokou
 */
@Slf4j
public class HBaseStorageClient implements StorageClient {

	private final StorageConfig config;

	private final HBaseConnectionFactory connectionFactory;

	private final AtomicBoolean opened = new AtomicBoolean(false);

	private final Map<String, Map<String, ColumnDefinition>> tableSchemas = new ConcurrentHashMap<>();

	private volatile Connection connection;

	public HBaseStorageClient(StorageConfig config) {
		this(config, new HBaseConnectionFactory());
	}

	public HBaseStorageClient(StorageConfig config, HBaseConnectionFactory connectionFactory) {
		this.config = config;
		this.connectionFactory = connectionFactory != null ? connectionFactory : new HBaseConnectionFactory();
	}

	@Override
	public StorageConfig getConfig() {
		return config;
	}

	@Override
	public String getType() {
		return StorageType.HBASE;
	}

	@Override
	public synchronized void open() {
		if (isOpen()) {
			return;
		}
		try {
			this.connection = connectionFactory.createConnection(config);
			this.opened.set(true);
			log.info("HBase 数据源打开成功：id=[{}], endpoint=[{}], namespace=[{}]", config.getId(), config.getEndpoint(),
					HBaseConfigResolver.resolveNamespace(config));
		}
		catch (IOException ex) {
			throw new BizException("B_Storage_OpenFailed", "打开 HBase 数据源失败：" + ex.getMessage(), ex);
		}
	}

	@Override
	public synchronized void close() {
		this.opened.set(false);
		this.tableSchemas.clear();
		Connection conn = this.connection;
		this.connection = null;
		if (conn != null) {
			try {
				if (!conn.isClosed()) {
					conn.close();
				}
				log.info("HBase 数据源已关闭：id=[{}]", config.getId());
			}
			catch (IOException ex) {
				log.warn("关闭 HBase 数据源 [{}] 时发生异常：{}", config.getId(), ex.getMessage(), ex);
			}
		}
	}

	@Override
	public boolean isOpen() {
		Connection conn = this.connection;
		return opened.get() && conn != null && !conn.isClosed();
	}

	@Override
	public void testConnection() {
		try (Connection probeConn = connectionFactory.createConnection(config, true, null);
				Admin admin = probeConn.getAdmin()) {
			ClusterMetrics metrics = admin.getClusterMetrics(EnumSet.of(ClusterMetrics.Option.HBASE_VERSION));
			log.info("测试 HBase 数据源连接成功：endpoint=[{}], version=[{}]", config.getEndpoint(),
					metrics != null ? metrics.getHBaseVersion() : "unknown");
		}
		catch (IOException | RuntimeException ex) {
			log.error("测试 HBase 数据源连接失败：endpoint=[{}], 错误信息：{}", config.getEndpoint(), ex.getMessage(), ex);
			throw new BizException("B_Storage_ConnectionFailed", "连接 HBase 数据源失败：" + ex.getMessage(), ex);
		}
	}

	@Override
	public void createTable(TableDefinition table) {
		ensureOpen();
		if (table == null) {
			throw new BizException("B_Storage_TableNull", "表定义不能为空");
		}
		TableName tableName = HBaseConfigResolver.resolveTableName(config, table.getName());
		Map<String, Object> tableProps = table.getEffectiveProperties();
		List<String> columnFamilies = HBaseConfigResolver.resolveColumnFamilies(table, config);
		int saltBuckets = HBaseConfigResolver.resolveSaltBuckets(config, tableProps);
		byte[][] splitKeys = HBaseConfigResolver.buildSaltSplitKeys(saltBuckets);

		try (Admin admin = connection.getAdmin()) {
			if (HBaseConfigResolver.resolveBooleanOption(config, "autoCreateNamespace", true)) {
				ensureNamespaceExists(admin, tableName.getNamespaceAsString());
			}
			if (table.isIfNotExists() && admin.tableExists(tableName)) {
				registerSchemaMetadata(tableName, table.getAllColumns());
				log.debug("HBase 表已存在，跳过创建：table=[{}]", tableName.getNameAsString());
				return;
			}
			TableDescriptorBuilder tableBuilder = TableDescriptorBuilder.newBuilder(tableName);
			for (String cf : columnFamilies) {
				tableBuilder.setColumnFamily(buildColumnFamilyDescriptor(cf, tableProps));
			}
			TableDescriptor descriptor = tableBuilder.build();
			if (splitKeys != null && splitKeys.length > 0) {
				admin.createTable(descriptor, splitKeys);
			}
			else {
				admin.createTable(descriptor);
			}
			registerSchemaMetadata(tableName, table.getAllColumns());
			log.info("创建 HBase 表成功：id=[{}], table=[{}], families={}, preSplitRegions={}", config.getId(),
					tableName.getNameAsString(), columnFamilies, splitKeys != null ? splitKeys.length + 1 : 1);
		}
		catch (TableExistsException ex) {
			if (table.isIfNotExists()) {
				registerSchemaMetadata(tableName, table.getAllColumns());
				log.debug("HBase 表并发创建已存在，忽略重复创建：table=[{}]", tableName.getNameAsString());
				return;
			}
			throw new BizException("B_Storage_CreateTableFailed", "创建 HBase 表失败：" + ex.getMessage(), ex);
		}
		catch (IOException ex) {
			throw new BizException("B_Storage_CreateTableFailed", "创建 HBase 表失败：" + ex.getMessage(), ex);
		}
	}

	@Override
	public void addColumns(AddColumnRequest request) {
		ensureOpen();
		if (request == null) {
			throw new BizException("B_Storage_AddColumnRequestNull", "增加字段请求不能为空");
		}
		TableName tableName = HBaseConfigResolver.resolveTableName(config, request.getTableName());
		List<ColumnDefinition> columns = request.getColumns();
		if (columns == null || columns.isEmpty()) {
			throw new BizException("B_Storage_ColumnsEmpty", "待增加的字段列表不能为空");
		}
		Map<String, Object> props = request.getEffectiveProperties();
		Set<String> requiredFamilies = extractRequestedColumnFamilies(columns, props);
		try (Admin admin = connection.getAdmin()) {
			TableDescriptor descriptor = admin.getDescriptor(tableName);
			for (String cf : requiredFamilies) {
				if (!descriptor.hasColumnFamily(Bytes.toBytes(cf))) {
					admin.addColumnFamily(tableName, buildColumnFamilyDescriptor(cf, props));
					log.info("HBase 表动态新增列族成功：id=[{}], table=[{}], cf=[{}]", config.getId(),
							tableName.getNameAsString(), cf);
				}
			}
		}
		catch (IOException ex) {
			throw new BizException("B_Storage_AddColumnFailed", "执行 HBase 增加列族/字段失败：" + ex.getMessage(), ex);
		}
		registerSchemaMetadata(tableName, columns);
		log.debug("HBase 表扩列元数据已同步（列限定符写入时自动生效）：id=[{}], table=[{}], columns=[{}]", config.getId(),
				tableName.getNameAsString(), columns.size());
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
		TableName tableName = HBaseConfigResolver.resolveTableName(config, request.getTableName());
		Map<String, ColumnDefinition> cachedColumns = tableSchemas.get(tableName.getNameAsString());
		List<Put> puts = HBasePutConverter.toPuts(request, config, cachedColumns);
		if (puts.isEmpty()) {
			return 0;
		}
		long writeBufferSize = HBaseConfigResolver.resolveWriteBufferSizeBytes(config,
				request.getEffectiveProperties());
		List<List<Put>> chunks = BatchExecutionHelper.partition(puts, request.getEffectiveBatchSize());
		return BatchExecutionHelper.executeChunks(chunks, request.getEffectiveParallelism(),
				chunk -> writePutChunk(tableName, chunk, writeBufferSize));
	}

	/**
	 * 获取底层原生 HBase {@link Connection}（便于执行自定义 Scan / Get / Delete / Coprocessor 操作）.
	 */
	public Connection getConnection() {
		ensureOpen();
		return connection;
	}

	/**
	 * 获取指定表的原生 HBase {@link Table} 句柄（调用方需负责 close）.
	 */
	public Table getTable(String rawTableName) throws IOException {
		ensureOpen();
		return connection.getTable(HBaseConfigResolver.resolveTableName(config, rawTableName));
	}

	/**
	 * 解析表名对应的 HBase {@link TableName}.
	 */
	public TableName resolveTableName(String rawTableName) {
		return HBaseConfigResolver.resolveTableName(config, rawTableName);
	}

	private int writePutChunk(TableName tableName, List<Put> chunk, long writeBufferSize) {
		BufferedMutatorParams params = new BufferedMutatorParams(tableName).writeBufferSize(writeBufferSize);
		try (BufferedMutator mutator = connection.getBufferedMutator(params)) {
			mutator.mutate(chunk);
			mutator.flush();
			return chunk.size();
		}
		catch (IOException ex) {
			throw new BizException("B_Storage_BatchInsertFailed", "执行 HBase BufferedMutator 批量写入失败：" + ex.getMessage(),
					ex);
		}
	}

	private void ensureNamespaceExists(Admin admin, String namespace) throws IOException {
		if (namespace == null || namespace.isBlank() || "default".equalsIgnoreCase(namespace)
				|| "hbase".equalsIgnoreCase(namespace)) {
			return;
		}
		try {
			admin.getNamespaceDescriptor(namespace);
		}
		catch (NamespaceNotFoundException notFound) {
			try {
				admin.createNamespace(NamespaceDescriptor.create(namespace).build());
				log.info("自动创建 HBase Namespace 成功：id=[{}], namespace=[{}]", config.getId(), namespace);
			}
			catch (NamespaceExistException ignored) {
				// 并发创建已存在，忽略
			}
		}
	}

	private ColumnFamilyDescriptor buildColumnFamilyDescriptor(String cfName, Map<String, Object> extraProps) {
		ColumnFamilyDescriptorBuilder builder = ColumnFamilyDescriptorBuilder.newBuilder(Bytes.toBytes(cfName))
			.setMaxVersions(HBaseConfigResolver.resolveMaxVersions(config, extraProps));
		Compression.Algorithm compression = HBaseConfigResolver.resolveCompression(config, extraProps);
		if (compression != Compression.Algorithm.NONE) {
			builder.setCompressionType(compression);
		}
		int ttlSeconds = HBaseConfigResolver.resolveTtlSeconds(config, extraProps);
		if (ttlSeconds > 0) {
			builder.setTimeToLive(ttlSeconds);
		}
		return builder.build();
	}

	private Set<String> extractRequestedColumnFamilies(List<ColumnDefinition> columns, Map<String, Object> props) {
		Set<String> families = new LinkedHashSet<>();
		if (props.get("columnFamily") != null && !String.valueOf(props.get("columnFamily")).isBlank()) {
			families.add(IdentifierValidator.requireIdentifier(String.valueOf(props.get("columnFamily")), "HBase 列族名"));
		}
		if (HBaseConfigResolver.isSeparateTagFamily(config, props)) {
			families.add(HBaseConfigResolver.resolveTagColumnFamily(config, props));
		}
		for (ColumnDefinition col : columns) {
			if (col == null || col.getName() == null) {
				continue;
			}
			int colonIdx = col.getName().indexOf(':');
			if (colonIdx > 0) {
				families.add(IdentifierValidator.requireIdentifier(col.getName().substring(0, colonIdx), "HBase 列族名"));
			}
		}
		return families;
	}

	private void registerSchemaMetadata(TableName tableName, List<ColumnDefinition> columns) {
		if (columns == null || columns.isEmpty()) {
			return;
		}
		tableSchemas.compute(tableName.getNameAsString(), (k, existing) -> {
			Map<String, ColumnDefinition> merged = existing != null ? new LinkedHashMap<>(existing)
					: new LinkedHashMap<>();
			for (ColumnDefinition col : columns) {
				if (col != null && col.getName() != null) {
					merged.put(col.getName(), col);
				}
			}
			return Map.copyOf(merged);
		});
	}

	private void ensureOpen() {
		if (!isOpen()) {
			throw new BizException("B_Storage_ClientNotOpen", "HBase 数据源 [" + config.getId() + "] 尚未打开或已关闭");
		}
	}

}
