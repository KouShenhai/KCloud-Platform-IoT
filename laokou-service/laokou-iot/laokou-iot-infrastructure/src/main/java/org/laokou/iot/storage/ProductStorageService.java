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

package org.laokou.iot.storage;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.laokou.common.mqtt.client.message.UpReportPropertiesDeviceMessage;
import org.laokou.common.storage.StorageClient;
import org.laokou.common.storage.StorageManager;
import org.laokou.common.storage.model.AddColumnRequest;
import org.laokou.common.storage.model.BatchInsertRequest;
import org.laokou.common.storage.model.ColumnDefinition;
import org.laokou.common.storage.model.StorageConfig;
import org.laokou.common.storage.model.TableDefinition;
import org.laokou.common.storage.util.BatchExecutionHelper;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 产品物模型动态建表/扩列与 MQTT 高并发遥测数据分表落库核心服务.
 *
 * @author laokou
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ProductStorageService {

	private final StorageManager storageManager;

	private final ProductStorageMetadataCache metadataCache;

	/**
	 * 已同步的 (sourceId:productId) -> 物模型字段集合，确保写入热路径零锁、零 DDL 开销.
	 */
	private final Map<String, Set<String>> syncedColumns = new ConcurrentHashMap<>();

	private final Map<String, ReentrantLock> schemaLocks = new ConcurrentHashMap<>();

	/**
	 * 产品创建或物模型变更后，同步建表与动态新增字段到该租户的全部外部数据源.
	 */
	public void syncProductSchema(Long productId) {
		if (productId == null) {
			return;
		}
		metadataCache.evictProduct(productId);
		Optional<ProductSchemaMeta> schemaOpt = metadataCache.getProductSchema(productId);
		if (schemaOpt.isEmpty()) {
			return;
		}
		ProductSchemaMeta schema = schemaOpt.get();
		if (schema.thingModelColumns().isEmpty()) {
			log.debug("产品 [{}] 未绑定物模型，暂不建表", productId);
			return;
		}
		List<StorageConfig> sources = metadataCache.getTenantSources(schema.tenantId());
		for (StorageConfig source : sources) {
			if (!storageManager.supportsType(source.getType())) {
				log.warn("数据源 [id={}, type={}] 对应模块未加载，跳过产品 [{}] 表结构同步", source.getId(), source.getType(), productId);
				continue;
			}
			try {
				ensureSchemaSynced(source, schema);
			}
			catch (RuntimeException ex) {
				log.error("同步产品 [{}] 表结构到数据源 [id={}, type={}] 失败：{}", productId, source.getId(), source.getType(),
						ex.getMessage(), ex);
			}
		}
	}

	/**
	 * 批量保存 MQTT 上报设备属性： 1) 缓存 + 单次 IN 查库消除 N+1； 2) 按产品分组并自动确保产品表/超级表与最新物模型列已同步； 3)
	 * 调用各数据源原生高性能批量写入协议（COPY / Stmt2 / Tablet / BulkCopy / LOAD DATA / Oracle 数组绑定）.
	 */
	public void saveDevicePropertiesBatch(List<UpReportPropertiesDeviceMessage> messages) {
		if (messages == null || messages.isEmpty()) {
			return;
		}
		Set<String> uniqueSns = new LinkedHashSet<>(messages.size());
		for (UpReportPropertiesDeviceMessage msg : messages) {
			if (msg != null && StringUtils.hasText(msg.getDeviceSn())) {
				uniqueSns.add(msg.getDeviceSn().trim());
			}
		}
		if (uniqueSns.isEmpty()) {
			return;
		}

		Map<String, DeviceMeta> deviceMetaMap = metadataCache.batchGetDevicesBySn(uniqueSns);
		if (deviceMetaMap.isEmpty()) {
			log.debug("本批 MQTT 上报设备均未在平台注册，跳过历史入库：sns={}", uniqueSns.size());
			return;
		}

		// 按产品 ID 分组
		Map<Long, List<UpReportPropertiesDeviceMessage>> groupedByProduct = new LinkedHashMap<>();
		for (UpReportPropertiesDeviceMessage msg : messages) {
			if (msg == null || !StringUtils.hasText(msg.getDeviceSn())) {
				continue;
			}
			DeviceMeta meta = deviceMetaMap.get(msg.getDeviceSn().trim());
			if (meta == null || meta.productId() == null) {
				continue;
			}
			groupedByProduct.computeIfAbsent(meta.productId(), k -> new ArrayList<>()).add(msg);
		}

		List<WriteTarget> writeTargets = new ArrayList<>();
		for (Map.Entry<Long, List<UpReportPropertiesDeviceMessage>> entry : groupedByProduct.entrySet()) {
			Long productId = entry.getKey();
			Optional<ProductSchemaMeta> schemaOpt = metadataCache.getProductSchema(productId);
			if (schemaOpt.isEmpty() || schemaOpt.get().thingModelColumns().isEmpty()) {
				log.debug("产品 [{}] 未配置物模型列，跳过本批 [{}] 条历史属性入库", productId, entry.getValue().size());
				continue;
			}
			ProductSchemaMeta schema = schemaOpt.get();
			List<StorageConfig> sources = metadataCache.getTenantSources(schema.tenantId());
			if (sources.isEmpty()) {
				log.debug("租户 [{}] 未配置外部数据源，跳过产品 [{}] 历史属性入库", schema.tenantId(), productId);
				continue;
			}
			for (StorageConfig source : sources) {
				if (!storageManager.supportsType(source.getType())) {
					log.warn("数据源 [id={}, type={}] 对应模块未加载，跳过写入", source.getId(), source.getType());
					continue;
				}
				writeTargets.add(new WriteTarget(source, schema, entry.getValue()));
			}
		}

		if (writeTargets.isEmpty()) {
			return;
		}

		int targetParallelism = Math.min(8, writeTargets.size());
		BatchExecutionHelper.executeChunks(writeTargets, targetParallelism, target -> {
			writeToSingleTarget(target.source(), target.schema(), target.messages(), deviceMetaMap);
			return target.messages().size();
		});
	}

	/**
	 * 数据源变更或删除时清理对应同步状态与缓存.
	 */
	public void onSourceChanged(String sourceId) {
		metadataCache.evictAllSources();
		if (sourceId != null && !sourceId.isBlank()) {
			String prefix = sourceId.trim() + ":";
			syncedColumns.keySet().removeIf(k -> k.startsWith(prefix));
		}
	}

	public void onProductRemoved(Long[] productIds) {
		metadataCache.evictProducts(productIds);
		if (productIds != null) {
			for (Long productId : productIds) {
				if (productId != null) {
					String suffix = ":" + productId;
					syncedColumns.keySet().removeIf(k -> k.endsWith(suffix));
				}
			}
		}
	}

	public void onThingModelChanged() {
		metadataCache.evictAllProducts();
	}

	private void writeToSingleTarget(StorageConfig source, ProductSchemaMeta schema,
			List<UpReportPropertiesDeviceMessage> messages, Map<String, DeviceMeta> deviceMetaMap) {
		try {
			ensureSchemaSynced(source, schema);
			BatchInsertRequest request = ProductStorageSchemaBuilder.buildBatchInsertRequest(schema, source, messages,
					deviceMetaMap);
			if (request.getRows().isEmpty()) {
				return;
			}
			int inserted = storageManager.batchInsert(source.getId(), request);
			log.debug("批量写入产品 [{}] 数据到数据源 [id={}, type={}] 完成：rows={}", schema.productId(), source.getId(),
					source.getType(), inserted);
		}
		catch (RuntimeException ex) {
			log.error("批量写入产品 [{}] 数据到数据源 [id={}, type={}] 失败：{}", schema.productId(), source.getId(), source.getType(),
					ex.getMessage(), ex);
		}
	}

	/**
	 * 确保指定数据源已存在产品表/超级表且包含当前全部物模型字段（热路径 O(1) 无锁命中，新增字段自动差量 ALTER）.
	 */
	void ensureSchemaSynced(StorageConfig source, ProductSchemaMeta schema) {
		String cacheKey = source.getId() + ":" + schema.productId();
		Set<String> alreadySynced = syncedColumns.get(cacheKey);
		if (alreadySynced != null && alreadySynced.containsAll(schema.thingModelColumnNames())) {
			return;
		}
		ReentrantLock lock = schemaLocks.computeIfAbsent(cacheKey, k -> new ReentrantLock());
		lock.lock();
		try {
			alreadySynced = syncedColumns.get(cacheKey);
			if (alreadySynced != null && alreadySynced.containsAll(schema.thingModelColumnNames())) {
				return;
			}
			StorageClient client = storageManager.getOrRegister(source);
			if (alreadySynced == null) {
				// 首次同步：幂等建表 + 幂等补齐字段（防止表在进程重启前已存在但后续新增了物模型列）
				TableDefinition tableDef = ProductStorageSchemaBuilder.buildTableDefinition(schema, source);
				client.createTable(tableDef);
				AddColumnRequest addAllReq = ProductStorageSchemaBuilder.buildAddColumnRequest(schema, source,
						schema.thingModelColumns());
				client.addColumns(addAllReq);
				syncedColumns.put(cacheKey, Set.copyOf(schema.thingModelColumnNames()));
				log.info("初始化同步产品 [{}] 表 [{}] 至数据源 [id={}, type={}] 成功，物模型字段数：{}", schema.productId(),
						schema.tableName(), source.getId(), source.getType(), schema.thingModelColumns().size());
			}
			else {
				// 增量同步：仅对差量新增的物模型字段执行 ALTER ADD COLUMN
				List<ColumnDefinition> diffCols = new ArrayList<>();
				for (ColumnDefinition col : schema.thingModelColumns()) {
					if (!alreadySynced.contains(col.getName())) {
						diffCols.add(col);
					}
				}
				if (!diffCols.isEmpty()) {
					AddColumnRequest addDiffReq = ProductStorageSchemaBuilder.buildAddColumnRequest(schema, source,
							diffCols);
					client.addColumns(addDiffReq);
					Set<String> merged = new LinkedHashSet<>(alreadySynced);
					for (ColumnDefinition col : diffCols) {
						merged.add(col.getName());
					}
					syncedColumns.put(cacheKey, Set.copyOf(merged));
					log.info("增量同步产品 [{}] 表 [{}] 新增 [{}] 个字段至数据源 [id={}, type={}] 成功", schema.productId(),
							schema.tableName(), diffCols.size(), source.getId(), source.getType());
				}
			}
		}
		finally {
			lock.unlock();
		}
	}

	private record WriteTarget(StorageConfig source, ProductSchemaMeta schema,
			List<UpReportPropertiesDeviceMessage> messages) {
	}

}
