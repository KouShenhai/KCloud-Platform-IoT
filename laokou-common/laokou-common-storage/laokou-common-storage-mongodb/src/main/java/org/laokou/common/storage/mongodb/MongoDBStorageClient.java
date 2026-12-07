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

package org.laokou.common.storage.mongodb;

import com.mongodb.MongoCommandException;
import com.mongodb.MongoException;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoDatabase;
import com.mongodb.client.model.CreateCollectionOptions;
import com.mongodb.client.model.IndexOptions;
import com.mongodb.client.model.Indexes;
import com.mongodb.client.model.InsertManyOptions;
import com.mongodb.client.model.TimeSeriesOptions;
import lombok.extern.slf4j.Slf4j;
import org.bson.Document;
import org.bson.conversions.Bson;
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

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * MongoDB 统一存储客户端：
 * <ul>
 * <li>支持自定义单节点 / 副本集 / SRV 连接池与多数据源生命周期隔离；</li>
 * <li>{@link #createTable} 支持创建普通集合与 MongoDB 5.0+ 时序集合（Time Series
 * Collection），并按需自动建立主键/时序查询索引；</li>
 * <li>{@link #batchInsert} 基于原生 {@code insertMany(ordered=false)} 与虚拟线程分片并发批量写入。</li>
 * </ul>
 *
 * @author laokou
 */
@Slf4j
public class MongoDBStorageClient implements StorageClient {

	private static final int NAMESPACE_EXISTS_CODE = 48;

	private final StorageConfig config;

	private final MongoDBConnectionFactory connectionFactory;

	private final AtomicBoolean opened = new AtomicBoolean(false);

	private final Map<String, TimeSeriesMeta> timeSeriesMetaMap = new ConcurrentHashMap<>();

	private volatile MongoClient mongoClient;

	private volatile MongoDatabase database;

	public MongoDBStorageClient(StorageConfig config) {
		this(config, new MongoDBConnectionFactory());
	}

	public MongoDBStorageClient(StorageConfig config, MongoDBConnectionFactory connectionFactory) {
		this.config = config;
		this.connectionFactory = connectionFactory != null ? connectionFactory : new MongoDBConnectionFactory();
	}

	@Override
	public StorageConfig getConfig() {
		return config;
	}

	@Override
	public String getType() {
		return StorageType.MONGODB;
	}

	@Override
	public synchronized void open() {
		if (isOpen()) {
			return;
		}
		String dbName = MongoDBConfigResolver.resolveDatabaseName(config);
		MongoClient client = connectionFactory.createClient(config);
		this.mongoClient = client;
		this.database = client.getDatabase(dbName);
		this.opened.set(true);
		log.info("MongoDB 数据源打开成功：id=[{}], endpoint=[{}], db=[{}]", config.getId(), config.getEndpoint(), dbName);
	}

	@Override
	public synchronized void close() {
		this.opened.set(false);
		this.database = null;
		this.timeSeriesMetaMap.clear();
		MongoClient client = this.mongoClient;
		this.mongoClient = null;
		if (client != null) {
			client.close();
			log.info("MongoDB 数据源已关闭：id=[{}]", config.getId());
		}
	}

	@Override
	public boolean isOpen() {
		return opened.get() && this.mongoClient != null && this.database != null;
	}

	@Override
	public void testConnection() {
		String dbName = MongoDBConfigResolver.resolveDatabaseName(config);
		try (MongoClient probeClient = connectionFactory.createClient(config)) {
			probeClient.getDatabase(dbName).runCommand(new Document("ping", 1));
			log.info("测试 MongoDB 数据源连接成功：endpoint=[{}], db=[{}]", config.getEndpoint(), dbName);
		}
		catch (RuntimeException ex) {
			log.error("测试 MongoDB 数据源连接失败：endpoint=[{}], 错误信息：{}", config.getEndpoint(), ex.getMessage(), ex);
			throw new BizException("B_Storage_ConnectionFailed", "连接 MongoDB 数据源失败：" + ex.getMessage(), ex);
		}
	}

	@Override
	public void createTable(TableDefinition table) {
		ensureOpen();
		if (table == null) {
			throw new BizException("B_Storage_TableNull", "集合/表定义不能为空");
		}
		String collectionName = IdentifierValidator.requireIdentifier(table.getName(), "集合名/表名");
		boolean timeSeries = MongoDBConfigResolver.isTimeSeriesCollection(table, config);
		String timeField = resolveTimeField(table);
		String metaField = resolveMetaField(table);
		if (timeSeries) {
			timeSeriesMetaMap.put(collectionName, new TimeSeriesMeta(timeField, metaField));
		}

		try {
			if (table.isIfNotExists() && collectionExists(collectionName)) {
				log.debug("MongoDB 集合已存在，跳过创建：collection=[{}]", collectionName);
				return;
			}
			CreateCollectionOptions options = buildCreateCollectionOptions(table, timeSeries, timeField, metaField);
			database.createCollection(collectionName, options);
			if (!timeSeries && MongoDBConfigResolver.resolveBooleanOption(config, "autoCreateIndex", true)) {
				createDefaultIndexes(collectionName, table);
			}
			log.info("创建 MongoDB 集合成功：id=[{}], collection=[{}], timeSeries=[{}]", config.getId(), collectionName,
					timeSeries);
		}
		catch (MongoCommandException ex) {
			if (table.isIfNotExists() && ex.getErrorCode() == NAMESPACE_EXISTS_CODE) {
				log.debug("MongoDB 集合并发创建已存在，忽略重复创建：collection=[{}]", collectionName);
				return;
			}
			throw new BizException("B_Storage_CreateTableFailed", "创建 MongoDB 集合失败：" + ex.getMessage(), ex);
		}
		catch (MongoException ex) {
			throw new BizException("B_Storage_CreateTableFailed", "创建 MongoDB 集合失败：" + ex.getMessage(), ex);
		}
	}

	@Override
	public void addColumns(AddColumnRequest request) {
		ensureOpen();
		if (request == null) {
			throw new BizException("B_Storage_AddColumnRequestNull", "增加字段请求不能为空");
		}
		String collectionName = IdentifierValidator.requireIdentifier(request.getTableName(), "集合名/表名");
		List<ColumnDefinition> columns = request.getColumns();
		if (columns == null || columns.isEmpty()) {
			throw new BizException("B_Storage_ColumnsEmpty", "待增加的字段列表不能为空");
		}
		// MongoDB 为文档无模式存储，写入新字段自动扩展；仅在显式要求建索引时补充索引
		if (Boolean.TRUE.equals(request.getEffectiveProperties().get("createIndex"))) {
			MongoCollection<Document> collection = database.getCollection(collectionName);
			for (ColumnDefinition col : columns) {
				if (col != null && col.getName() != null && !col.getName().isBlank()) {
					String field = IdentifierValidator.requireIdentifier(col.getName(), "字段名");
					collection.createIndex(Indexes.ascending(field));
				}
			}
		}
		log.debug("MongoDB 集合支持动态字段扩展，已完成扩列校验：id=[{}], collection=[{}], columns=[{}]", config.getId(), collectionName,
				columns.size());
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
		String collectionName = IdentifierValidator.requireIdentifier(request.getTableName(), "集合名/表名");
		TimeSeriesMeta tsMeta = timeSeriesMetaMap.get(collectionName);
		boolean timeSeries = tsMeta != null || MongoDBConfigResolver.resolveBooleanOption(config, "timeSeries", false);
		String timeField = tsMeta != null ? tsMeta.timeField()
				: (request.getTimeColumn() != null && !request.getTimeColumn().isBlank() ? request.getTimeColumn()
						: "ts");
		String metaField = tsMeta != null ? tsMeta.metaField()
				: MongoDBConfigResolver.resolveOption(config, "metaField", null);

		List<Document> documents = MongoDBDocumentConverter.toDocuments(request, timeSeries, timeField, metaField);
		if (documents.isEmpty()) {
			return 0;
		}
		boolean ordered = MongoDBConfigResolver.resolveOrdered(config, request.getEffectiveProperties());
		MongoCollection<Document> collection = database.getCollection(collectionName);
		List<List<Document>> chunks = BatchExecutionHelper.partition(documents, request.getEffectiveBatchSize());
		return BatchExecutionHelper.executeChunks(chunks, request.getEffectiveParallelism(),
				chunk -> insertDocumentChunk(collection, chunk, ordered));
	}

	/**
	 * 获取底层原生 {@link MongoClient}.
	 */
	public MongoClient getMongoClient() {
		ensureOpen();
		return mongoClient;
	}

	/**
	 * 获取当前连接的 {@link MongoDatabase}.
	 */
	public MongoDatabase getDatabase() {
		ensureOpen();
		return database;
	}

	/**
	 * 获取指定名称的 {@link MongoCollection}.
	 */
	public MongoCollection<Document> getCollection(String collectionName) {
		ensureOpen();
		return database.getCollection(IdentifierValidator.requireIdentifier(collectionName, "集合名"));
	}

	private int insertDocumentChunk(MongoCollection<Document> collection, List<Document> chunk, boolean ordered) {
		try {
			collection.insertMany(chunk, new InsertManyOptions().ordered(ordered));
			return chunk.size();
		}
		catch (MongoException ex) {
			throw new BizException("B_Storage_BatchInsertFailed", "执行 MongoDB 批量写入失败：" + ex.getMessage(), ex);
		}
	}

	private boolean collectionExists(String collectionName) {
		for (String existing : database.listCollectionNames()) {
			if (collectionName.equals(existing)) {
				return true;
			}
		}
		return false;
	}

	private CreateCollectionOptions buildCreateCollectionOptions(TableDefinition table, boolean timeSeries,
			String timeField, String metaField) {
		CreateCollectionOptions options = new CreateCollectionOptions();
		if (timeSeries) {
			TimeSeriesOptions tsOptions = new TimeSeriesOptions(timeField)
				.granularity(MongoDBConfigResolver.resolveGranularity(table, config));
			if (metaField != null && !metaField.isBlank()) {
				tsOptions.metaField(metaField);
			}
			options.timeSeriesOptions(tsOptions);
			long expireAfterSeconds = MongoDBConfigResolver.resolveExpireAfterSeconds(table, config);
			if (expireAfterSeconds > 0L) {
				options.expireAfter(expireAfterSeconds, TimeUnit.SECONDS);
			}
		}
		return options;
	}

	private void createDefaultIndexes(String collectionName, TableDefinition table) {
		MongoCollection<Document> collection = database.getCollection(collectionName);
		List<String> pkFields = new ArrayList<>();
		for (ColumnDefinition col : table.getAllColumns()) {
			if (col.isPrimaryKey()) {
				pkFields.add(IdentifierValidator.requireIdentifier(col.getName(), "主键字段"));
			}
		}
		if (!pkFields.isEmpty()) {
			collection.createIndex(Indexes.ascending(pkFields), new IndexOptions().unique(true));
		}
		String timeCol = table.resolveTimeColumn();
		List<ColumnDefinition> tags = table.getEffectiveTags();
		if (timeCol != null && !timeCol.isBlank()) {
			String safeTimeCol = IdentifierValidator.requireIdentifier(timeCol, "时间字段");
			List<Bson> indexKeys = new ArrayList<>();
			if (!tags.isEmpty()) {
				indexKeys.add(Indexes.ascending(IdentifierValidator.requireIdentifier(tags.get(0).getName(), "标签字段")));
			}
			indexKeys.add(Indexes.descending(safeTimeCol));
			collection.createIndex(Indexes.compoundIndex(indexKeys));
			long expireAfterSeconds = MongoDBConfigResolver.resolveExpireAfterSeconds(table, config);
			if (expireAfterSeconds > 0L) {
				collection.createIndex(Indexes.ascending(safeTimeCol),
						new IndexOptions().expireAfter(expireAfterSeconds, TimeUnit.SECONDS));
			}
		}
	}

	private String resolveTimeField(TableDefinition table) {
		String resolved = table.resolveTimeColumn();
		if (resolved != null && !resolved.isBlank()) {
			return IdentifierValidator.requireIdentifier(resolved, "时间字段");
		}
		return IdentifierValidator.requireIdentifier(MongoDBConfigResolver.resolveOption(config, "timeField", "ts"),
				"时间字段");
	}

	private String resolveMetaField(TableDefinition table) {
		Object prop = table.getEffectiveProperties().get("metaField");
		if (prop != null && !String.valueOf(prop).isBlank()) {
			return IdentifierValidator.requireIdentifier(String.valueOf(prop), "元数据字段");
		}
		String cfgMeta = MongoDBConfigResolver.resolveOption(config, "metaField", null);
		if (cfgMeta != null) {
			return IdentifierValidator.requireIdentifier(cfgMeta, "元数据字段");
		}
		List<ColumnDefinition> tags = table.getEffectiveTags();
		if (!tags.isEmpty()) {
			return IdentifierValidator.requireIdentifier(tags.get(0).getName(), "标签字段");
		}
		return null;
	}

	private void ensureOpen() {
		if (!isOpen()) {
			throw new BizException("B_Storage_ClientNotOpen", "MongoDB 数据源 [" + config.getId() + "] 尚未打开或已关闭");
		}
	}

	private record TimeSeriesMeta(String timeField, String metaField) {
	}

}
