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

package org.laokou.common.storage.elasticsearch;

import co.elastic.clients.elasticsearch.ElasticsearchAsyncClient;
import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch._types.ElasticsearchException;
import co.elastic.clients.elasticsearch._types.Refresh;
import co.elastic.clients.elasticsearch.core.BulkRequest;
import co.elastic.clients.elasticsearch.core.BulkResponse;
import co.elastic.clients.elasticsearch.core.bulk.BulkOperation;
import co.elastic.clients.elasticsearch.core.bulk.BulkResponseItem;
import co.elastic.clients.elasticsearch.indices.CreateIndexRequest;
import co.elastic.clients.elasticsearch.indices.PutMappingRequest;
import lombok.extern.slf4j.Slf4j;
import org.laokou.common.elasticsearch.template.ElasticsearchDocumentTemplate;
import org.laokou.common.elasticsearch.template.ElasticsearchIndexTemplate;
import org.laokou.common.elasticsearch.template.ElasticsearchSearchTemplate;
import org.laokou.common.i18n.common.exception.BizException;
import org.laokou.common.storage.StorageClient;
import org.laokou.common.storage.model.AddColumnRequest;
import org.laokou.common.storage.model.BatchInsertRequest;
import org.laokou.common.storage.model.ColumnDefinition;
import org.laokou.common.storage.model.StorageConfig;
import org.laokou.common.storage.model.StorageType;
import org.laokou.common.storage.model.TableDefinition;
import org.laokou.common.storage.util.BatchExecutionHelper;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Elasticsearch 统一存储客户端：
 * <ul>
 * <li>支持按任意自定义 {@link StorageConfig} 独立建连与生命周期管理（多集群/多认证隔离）；</li>
 * <li>实现统一 {@link StorageClient} 的连通性测试、建索引（建表）、动态扩列（PUT Mapping）与高并发分片 Bulk 写入；</li>
 * <li>完整兼容 {@code laokou-common-elasticsearch}，可直接暴露当前自定义连接对应的
 * {@link ElasticsearchClient}、 {@link ElasticsearchAsyncClient} 及三类 Template（支持
 * {@code @Index}/{@code @Field} 注解与高亮搜索）。</li>
 * </ul>
 *
 * @author laokou
 */
@Slf4j
public class ElasticsearchStorageClient implements StorageClient {

	private final StorageConfig config;

	private final ElasticsearchConnectionFactory connectionFactory;

	private final AtomicBoolean opened = new AtomicBoolean(false);

	private volatile ElasticsearchConnection connection;

	public ElasticsearchStorageClient(StorageConfig config) {
		this(config, new ElasticsearchConnectionFactory());
	}

	public ElasticsearchStorageClient(StorageConfig config, ElasticsearchConnectionFactory connectionFactory) {
		this.config = config;
		this.connectionFactory = connectionFactory != null ? connectionFactory : new ElasticsearchConnectionFactory();
	}

	@Override
	public StorageConfig getConfig() {
		return config;
	}

	@Override
	public String getType() {
		return StorageType.ELASTICSEARCH;
	}

	@Override
	public synchronized void open() {
		if (isOpen()) {
			return;
		}
		this.connection = connectionFactory.createConnection(config);
		this.opened.set(true);
		log.info("Elasticsearch 数据源打开成功：id=[{}], endpoint=[{}], dbName=[{}]", config.getId(), config.getEndpoint(),
				config.getDbName());
	}

	@Override
	public synchronized void close() {
		this.opened.set(false);
		ElasticsearchConnection conn = this.connection;
		this.connection = null;
		if (conn != null) {
			conn.close();
			log.info("Elasticsearch 数据源已关闭：id=[{}]", config.getId());
		}
	}

	@Override
	public boolean isOpen() {
		ElasticsearchConnection conn = this.connection;
		return opened.get() && conn != null && !conn.isClosed();
	}

	@Override
	public void testConnection() {
		try (ElasticsearchConnection probeConn = connectionFactory.createConnection(config)) {
			boolean ok = probeConn.client().ping().value();
			if (!ok) {
				throw new BizException("B_Storage_ConnectionFailed",
						"连接 Elasticsearch 数据源失败：ping 返回 false，endpoint=" + config.getEndpoint());
			}
			log.info("测试 Elasticsearch 数据源连接成功：endpoint=[{}]", config.getEndpoint());
		}
		catch (BizException ex) {
			throw ex;
		}
		catch (IOException | RuntimeException ex) {
			log.error("测试 Elasticsearch 数据源连接失败：endpoint=[{}], 错误信息：{}", config.getEndpoint(), ex.getMessage(), ex);
			throw new BizException("B_Storage_ConnectionFailed", "连接 Elasticsearch 数据源失败：" + ex.getMessage(), ex);
		}
	}

	@Override
	public void createTable(TableDefinition table) {
		ensureOpen();
		if (table == null) {
			throw new BizException("B_Storage_TableNull", "表/索引定义不能为空");
		}
		String indexName = ElasticsearchConfigResolver.resolveIndexName(config, table.getName());
		ElasticsearchClient esClient = connection.client();
		try {
			if (table.isIfNotExists() && esClient.indices().exists(e -> e.index(indexName)).value()) {
				log.debug("Elasticsearch 索引已存在，跳过创建：index=[{}]", indexName);
				return;
			}
			CreateIndexRequest request = ElasticsearchMappingBuilder.buildCreateIndexRequest(indexName, table, config);
			esClient.indices().create(request);
			log.info("创建 Elasticsearch 索引成功：id=[{}], index=[{}]", config.getId(), indexName);
		}
		catch (ElasticsearchException ex) {
			if (table.isIfNotExists() && isIndexAlreadyExists(ex)) {
				log.debug("Elasticsearch 索引并发创建已存在，忽略重复创建：index=[{}]", indexName);
				return;
			}
			throw new BizException("B_Storage_CreateTableFailed", "创建 Elasticsearch 索引失败：" + ex.getMessage(), ex);
		}
		catch (IOException ex) {
			throw new BizException("B_Storage_CreateTableFailed", "创建 Elasticsearch 索引失败：" + ex.getMessage(), ex);
		}
	}

	@Override
	public void addColumns(AddColumnRequest request) {
		ensureOpen();
		if (request == null) {
			throw new BizException("B_Storage_AddColumnRequestNull", "增加字段请求不能为空");
		}
		String indexName = ElasticsearchConfigResolver.resolveIndexName(config, request.getTableName());
		PutMappingRequest putMappingRequest = ElasticsearchMappingBuilder.buildPutMappingRequest(indexName, request,
				config);
		try {
			connection.client().indices().putMapping(putMappingRequest);
			log.debug("Elasticsearch 索引动态增加字段映射成功：id=[{}], index=[{}], fields=[{}]", config.getId(), indexName,
					request.getColumns().size());
		}
		catch (IOException | ElasticsearchException ex) {
			throw new BizException("B_Storage_AddColumnFailed", "执行 Elasticsearch 增加字段映射失败：" + ex.getMessage(), ex);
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
		String indexName = ElasticsearchConfigResolver.resolveIndexName(config, request.getTableName());
		List<String> columns = request.resolveColumns();
		Map<String, ColumnDefinition> colDefMap = buildColumnDefinitionMap(request.getColumnDefinitions());
		Map<String, Object> requestProps = request.getEffectiveProperties();
		Refresh refresh = ElasticsearchConfigResolver.resolveRefresh(config, requestProps);
		String idColumn = resolveIdColumn(requestProps);
		String jsonMapping = resolveJsonMapping(requestProps);
		Map<String, Object> commonTags = request.getTagValues();

		List<List<Map<String, Object>>> chunks = BatchExecutionHelper.partition(rows, request.getEffectiveBatchSize());
		return BatchExecutionHelper.executeChunks(chunks, request.getEffectiveParallelism(),
				chunk -> executeBulkChunk(indexName, columns, commonTags, colDefMap, idColumn, jsonMapping, refresh,
						chunk));
	}

	/**
	 * 获取当前自定义连接句柄.
	 */
	public ElasticsearchConnection getConnection() {
		ensureOpen();
		return connection;
	}

	/**
	 * 获取当前自定义连接对应的官方同步 {@link ElasticsearchClient}.
	 */
	public ElasticsearchClient getElasticsearchClient() {
		return getConnection().client();
	}

	/**
	 * 获取当前自定义连接对应的官方异步 {@link ElasticsearchAsyncClient}.
	 */
	public ElasticsearchAsyncClient getElasticsearchAsyncClient() {
		return getConnection().asyncClient();
	}

	/**
	 * 获取当前自定义连接对应的 {@link ElasticsearchDocumentTemplate}（兼容
	 * {@code laokou-common-elasticsearch}）.
	 */
	public ElasticsearchDocumentTemplate getDocumentTemplate() {
		return getConnection().documentTemplate();
	}

	/**
	 * 获取当前自定义连接对应的 {@link ElasticsearchIndexTemplate}（兼容
	 * {@code laokou-common-elasticsearch}）.
	 */
	public ElasticsearchIndexTemplate getIndexTemplate() {
		return getConnection().indexTemplate();
	}

	/**
	 * 获取当前自定义连接对应的 {@link ElasticsearchSearchTemplate}（兼容
	 * {@code laokou-common-elasticsearch}）.
	 */
	public ElasticsearchSearchTemplate getSearchTemplate() {
		return getConnection().searchTemplate();
	}

	/**
	 * 解析表名对应的实际 Elasticsearch 索引名.
	 */
	public String resolveIndexName(String tableName) {
		return ElasticsearchConfigResolver.resolveIndexName(config, tableName);
	}

	private int executeBulkChunk(String indexName, List<String> columns, Map<String, Object> commonTags,
			Map<String, ColumnDefinition> colDefMap, String idColumn, String jsonMapping, Refresh refresh,
			List<Map<String, Object>> chunk) {
		List<BulkOperation> operations = new ArrayList<>(chunk.size());
		for (Map<String, Object> row : chunk) {
			Map<String, Object> doc = ElasticsearchMappingBuilder.normalizeDocument(row, columns, commonTags, colDefMap,
					jsonMapping);
			String docId = extractDocumentId(row, idColumn);
			if (docId != null) {
				operations.add(BulkOperation.of(op -> op.index(idx -> idx.index(indexName).id(docId).document(doc))));
			}
			else {
				operations.add(BulkOperation.of(op -> op.index(idx -> idx.index(indexName).document(doc))));
			}
		}
		BulkRequest bulkRequest = new BulkRequest.Builder().index(indexName)
			.refresh(refresh)
			.operations(operations)
			.build();
		try {
			BulkResponse response = connection.client().bulk(bulkRequest);
			if (response.errors()) {
				String firstError = extractFirstBulkError(response);
				throw new BizException("B_Storage_BatchInsertFailed",
						"执行 Elasticsearch 批量写入存在失败项（index=" + indexName + "）：" + firstError);
			}
			return chunk.size();
		}
		catch (BizException ex) {
			throw ex;
		}
		catch (IOException | ElasticsearchException ex) {
			throw new BizException("B_Storage_BatchInsertFailed", "执行 Elasticsearch 批量写入失败：" + ex.getMessage(), ex);
		}
	}

	private String extractFirstBulkError(BulkResponse response) {
		if (response.items() != null) {
			for (BulkResponseItem item : response.items()) {
				if (item != null && item.error() != null) {
					String type = item.error().type();
					String reason = item.error().reason();
					return (type != null ? "[" + type + "] " : "") + (reason != null ? reason : "unknown error");
				}
			}
		}
		return "bulk response contains errors";
	}

	private Map<String, ColumnDefinition> buildColumnDefinitionMap(List<ColumnDefinition> defs) {
		if (defs == null || defs.isEmpty()) {
			return Map.of();
		}
		Map<String, ColumnDefinition> map = new LinkedHashMap<>(defs.size());
		for (ColumnDefinition def : defs) {
			if (def != null && def.getName() != null) {
				map.put(def.getName(), def);
			}
		}
		return map;
	}

	private String resolveIdColumn(Map<String, Object> requestProps) {
		Object val = requestProps != null ? requestProps.get("idColumn") : null;
		if (val != null) {
			String str = String.valueOf(val).trim();
			if (!str.isEmpty()) {
				return str;
			}
		}
		return ElasticsearchConfigResolver.resolveOption(config, "idColumn", null);
	}

	private String resolveJsonMapping(Map<String, Object> requestProps) {
		Object val = requestProps != null ? requestProps.get("jsonMapping") : null;
		if (val != null) {
			String str = String.valueOf(val).trim();
			if (!str.isEmpty()) {
				return str;
			}
		}
		return ElasticsearchConfigResolver.resolveOption(config, "jsonMapping", "text");
	}

	private String extractDocumentId(Map<String, Object> row, String idColumn) {
		if (row == null) {
			return null;
		}
		Object raw = (idColumn != null && !idColumn.isBlank()) ? row.get(idColumn) : row.get("_id");
		if (raw == null) {
			return null;
		}
		String str = String.valueOf(raw).trim();
		return str.isEmpty() ? null : str;
	}

	private boolean isIndexAlreadyExists(ElasticsearchException ex) {
		String errorType = ex.error() != null ? ex.error().type() : null;
		if ("resource_already_exists_exception".equalsIgnoreCase(errorType)) {
			return true;
		}
		String msg = ex.getMessage();
		return msg != null && msg.toLowerCase(Locale.ROOT).contains("resource_already_exists_exception");
	}

	private void ensureOpen() {
		if (!isOpen()) {
			throw new BizException("B_Storage_ClientNotOpen", "Elasticsearch 数据源 [" + config.getId() + "] 尚未打开或已关闭");
		}
	}

}
