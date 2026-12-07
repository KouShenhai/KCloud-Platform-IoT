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

package org.laokou.common.storage.influxdb;

import com.influxdb.client.BucketsApi;
import com.influxdb.client.InfluxDBClient;
import com.influxdb.client.OrganizationsApi;
import com.influxdb.client.WriteApiBlocking;
import com.influxdb.client.domain.Bucket;
import com.influxdb.client.domain.BucketRetentionRules;
import com.influxdb.client.domain.Organization;
import com.influxdb.client.domain.WritePrecision;
import com.influxdb.client.write.Point;
import lombok.extern.slf4j.Slf4j;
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

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * InfluxDB 统一存储客户端（兼容 InfluxDB 2.x 与 1.x 模式）：
 * <ul>
 * <li>支持自定义多数据源隔离建连（Token / Username+Password / v1）、Gzip 压缩传输与高并发分片写入；</li>
 * <li>{@link #createTable} 自动确保目标 Bucket 存在（InfluxDB Measurement 按写入自动生成），并缓存列角色元数据（TIME
 * / TAG / FIELD）；</li>
 * <li>{@link #batchInsert} 基于原生 Line Protocol {@link Point} 与 {@link WriteApiBlocking}
 * 批量提交。</li>
 * </ul>
 *
 * @author laokou
 */
@Slf4j
public class InfluxDBStorageClient implements StorageClient {

	private final StorageConfig config;

	private final InfluxDBConnectionFactory connectionFactory;

	private final AtomicBoolean opened = new AtomicBoolean(false);

	private final AtomicBoolean bucketInitialized = new AtomicBoolean(false);

	private final Map<String, Map<String, ColumnDefinition>> measurementSchemas = new ConcurrentHashMap<>();

	private volatile InfluxDBClient influxDBClient;

	public InfluxDBStorageClient(StorageConfig config) {
		this(config, new InfluxDBConnectionFactory());
	}

	public InfluxDBStorageClient(StorageConfig config, InfluxDBConnectionFactory connectionFactory) {
		this.config = config;
		this.connectionFactory = connectionFactory != null ? connectionFactory : new InfluxDBConnectionFactory();
	}

	@Override
	public StorageConfig getConfig() {
		return config;
	}

	@Override
	public String getType() {
		return StorageType.INFLUXDB;
	}

	@Override
	public synchronized void open() {
		if (isOpen()) {
			return;
		}
		this.influxDBClient = connectionFactory.createClient(config);
		this.opened.set(true);
		log.info("InfluxDB 数据源打开成功：id=[{}], endpoint=[{}], org=[{}], bucket=[{}]", config.getId(), config.getEndpoint(),
				getOrg(), getBucket());
	}

	@Override
	public synchronized void close() {
		this.opened.set(false);
		this.bucketInitialized.set(false);
		this.measurementSchemas.clear();
		InfluxDBClient client = this.influxDBClient;
		this.influxDBClient = null;
		if (client != null) {
			try {
				client.close();
				log.info("InfluxDB 数据源已关闭：id=[{}]", config.getId());
			}
			catch (RuntimeException ex) {
				log.warn("关闭 InfluxDB 数据源 [{}] 时发生异常：{}", config.getId(), ex.getMessage(), ex);
			}
		}
	}

	@Override
	public boolean isOpen() {
		return opened.get() && this.influxDBClient != null;
	}

	@Override
	public void testConnection() {
		try (InfluxDBClient probeClient = connectionFactory.createClient(config)) {
			Boolean ok = probeClient.ping();
			if (!Boolean.TRUE.equals(ok)) {
				throw new BizException("B_Storage_ConnectionFailed",
						"连接 InfluxDB 数据源失败：ping 返回 false，endpoint=" + config.getEndpoint());
			}
			log.info("测试 InfluxDB 数据源连接成功：endpoint=[{}]", config.getEndpoint());
		}
		catch (BizException ex) {
			throw ex;
		}
		catch (RuntimeException ex) {
			log.error("测试 InfluxDB 数据源连接失败：endpoint=[{}], 错误信息：{}", config.getEndpoint(), ex.getMessage(), ex);
			throw new BizException("B_Storage_ConnectionFailed", "连接 InfluxDB 数据源失败：" + ex.getMessage(), ex);
		}
	}

	@Override
	public void createTable(TableDefinition table) {
		ensureOpen();
		if (table == null) {
			throw new BizException("B_Storage_TableNull", "表/Measurement 定义不能为空");
		}
		String measurement = IdentifierValidator.requireIdentifier(table.getName(), "Measurement/表名");
		if (InfluxDBConfigResolver.resolveBooleanOption(config, "autoCreateBucket", true)
				&& !InfluxDBConfigResolver.isV1Mode(config)) {
			ensureBucketExistsOnce(table.getEffectiveProperties());
		}
		registerSchemaMetadata(measurement, table.getAllColumns());
		log.debug("InfluxDB Measurement 元数据注册完成（Measurement 将在写入时自动创建）：id=[{}], measurement=[{}]", config.getId(),
				measurement);
	}

	@Override
	public void addColumns(AddColumnRequest request) {
		ensureOpen();
		if (request == null) {
			throw new BizException("B_Storage_AddColumnRequestNull", "增加字段请求不能为空");
		}
		String measurement = IdentifierValidator.requireIdentifier(request.getTableName(), "Measurement/表名");
		List<ColumnDefinition> columns = request.getColumns();
		if (columns == null || columns.isEmpty()) {
			throw new BizException("B_Storage_ColumnsEmpty", "待增加的字段列表不能为空");
		}
		registerSchemaMetadata(measurement, columns);
		log.debug("InfluxDB Measurement 动态扩列元数据已更新（InfluxDB 支持写入时自动扩展 Tag/Field）：id=[{}], measurement=[{}], count=[{}]",
				config.getId(), measurement, columns.size());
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
		String measurement = IdentifierValidator.requireIdentifier(request.getTableName(), "Measurement/表名");
		WritePrecision precision = InfluxDBConfigResolver.resolvePrecision(config, request.getEffectiveProperties());
		Map<String, ColumnDefinition> cachedColumns = measurementSchemas.get(measurement);
		List<Point> points = InfluxDBPointConverter.toPoints(request, precision, cachedColumns);
		if (points.isEmpty()) {
			return 0;
		}
		String bucket = resolveWriteBucket(request.getEffectiveProperties());
		String org = resolveWriteOrg(request.getEffectiveProperties());
		List<List<Point>> chunks = BatchExecutionHelper.partition(points, request.getEffectiveBatchSize());
		return BatchExecutionHelper.executeChunks(chunks, request.getEffectiveParallelism(),
				chunk -> writePointChunk(chunk, bucket, org));
	}

	/**
	 * 获取底层原生 {@link InfluxDBClient}（便于直接执行 Flux QueryApi / DeleteApi 等高级操作）.
	 */
	public InfluxDBClient getInfluxDBClient() {
		ensureOpen();
		return influxDBClient;
	}

	public String getOrg() {
		return InfluxDBConfigResolver.resolveOrg(config);
	}

	public String getBucket() {
		return InfluxDBConfigResolver.resolveBucket(config);
	}

	private int writePointChunk(List<Point> chunk, String bucket, String org) {
		try {
			WriteApiBlocking writeApi = influxDBClient.getWriteApiBlocking();
			if (bucket != null && !bucket.isBlank() && org != null && !org.isBlank()) {
				writeApi.writePoints(bucket, org, chunk);
			}
			else {
				writeApi.writePoints(chunk);
			}
			return chunk.size();
		}
		catch (RuntimeException ex) {
			throw new BizException("B_Storage_BatchInsertFailed", "执行 InfluxDB 批量写入失败：" + ex.getMessage(), ex);
		}
	}

	private void ensureBucketExistsOnce(Map<String, Object> tableProps) {
		String bucketName = getBucket();
		if (bucketName == null || bucketName.isBlank() || bucketInitialized.get()) {
			return;
		}
		try {
			BucketsApi bucketsApi = influxDBClient.getBucketsApi();
			Bucket existing = bucketsApi.findBucketByName(bucketName);
			if (existing != null) {
				bucketInitialized.set(true);
				return;
			}
			String orgName = getOrg();
			if (orgName == null || orgName.isBlank()) {
				log.debug("未配置 InfluxDB org，跳过自动创建 Bucket [{}]", bucketName);
				bucketInitialized.set(true);
				return;
			}
			OrganizationsApi orgsApi = influxDBClient.getOrganizationsApi();
			List<Organization> organizations = orgsApi.findOrganizations();
			Organization targetOrg = null;
			if (organizations != null) {
				for (Organization org : organizations) {
					if (org != null && (orgName.equals(org.getName()) || orgName.equals(org.getId()))) {
						targetOrg = org;
						break;
					}
				}
			}
			if (targetOrg == null) {
				log.warn("未找到 InfluxDB Organization [{}]，跳过自动创建 Bucket [{}]", orgName, bucketName);
				return;
			}
			int retentionSeconds = InfluxDBConfigResolver.resolveRetentionSeconds(config, tableProps);
			if (retentionSeconds > 0) {
				BucketRetentionRules retention = new BucketRetentionRules();
				retention.setEverySeconds(retentionSeconds);
				bucketsApi.createBucket(bucketName, retention, targetOrg);
			}
			else {
				bucketsApi.createBucket(bucketName, targetOrg);
			}
			bucketInitialized.set(true);
			log.info("自动创建 InfluxDB Bucket 成功：id=[{}], org=[{}], bucket=[{}]", config.getId(), orgName, bucketName);
		}
		catch (RuntimeException ex) {
			// 若当前 Token 仅具备写入权限而不具备 Bucket 管理权限，记录告警并放行，避免阻塞数据写入
			log.warn("自动检查/创建 InfluxDB Bucket [{}] 失败（若已手动创建请忽略）：{}", bucketName, ex.getMessage());
		}
	}

	private void registerSchemaMetadata(String measurement, List<ColumnDefinition> columns) {
		if (columns == null || columns.isEmpty()) {
			return;
		}
		measurementSchemas.compute(measurement, (k, existing) -> {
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

	private String resolveWriteBucket(Map<String, Object> requestProps) {
		Object val = requestProps != null ? requestProps.get("bucket") : null;
		if (val != null && !String.valueOf(val).isBlank()) {
			return String.valueOf(val).trim();
		}
		return getBucket();
	}

	private String resolveWriteOrg(Map<String, Object> requestProps) {
		Object val = requestProps != null ? requestProps.get("org") : null;
		if (val != null && !String.valueOf(val).isBlank()) {
			return String.valueOf(val).trim();
		}
		return getOrg();
	}

	private void ensureOpen() {
		if (!isOpen()) {
			throw new BizException("B_Storage_ClientNotOpen", "InfluxDB 数据源 [" + config.getId() + "] 尚未打开或已关闭");
		}
	}

}
