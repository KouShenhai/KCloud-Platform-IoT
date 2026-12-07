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

import com.baomidou.dynamic.datasource.toolkit.DynamicDataSourceContextHolder;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import lombok.RequiredArgsConstructor;
import org.laokou.common.storage.model.ColumnDefinition;
import org.laokou.common.storage.model.StorageConfig;
import org.laokou.common.tenant.constant.DSConstants;
import org.laokou.iot.device.gatewayimpl.database.DeviceMapper;
import org.laokou.iot.device.gatewayimpl.database.dataobject.DeviceDO;
import org.laokou.iot.product.gatewayimpl.database.ProductMapper;
import org.laokou.iot.product.gatewayimpl.database.ProductModelMapper;
import org.laokou.iot.product.gatewayimpl.database.dataobject.ProductDO;
import org.laokou.iot.product.gatewayimpl.database.dataobject.ProductModelDO;
import org.laokou.iot.source.convertor.SourceConvertor;
import org.laokou.iot.source.gatewayimpl.database.SourceMapper;
import org.laokou.iot.source.gatewayimpl.database.dataobject.SourceDO;
import org.laokou.iot.thing.model.gatewayimpl.database.ThingModelMapper;
import org.laokou.iot.thing.model.gatewayimpl.database.dataobject.ThingModelDO;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

/**
 * 基于 Caffeine 的高并发 IoT 存储元数据本地缓存（设备、产品物模型结构、租户数据源配置）， 消除 MQTT 批量遥测写入链路中的 N+1 元数据库查询瓶颈.
 *
 * @author laokou
 */
@Component
@RequiredArgsConstructor
public class ProductStorageMetadataCache {

	private final DeviceMapper deviceMapper;

	private final ProductMapper productMapper;

	private final ProductModelMapper productModelMapper;

	private final ThingModelMapper thingModelMapper;

	private final SourceMapper sourceMapper;

	private final Cache<String, Optional<DeviceMeta>> deviceBySnCache = Caffeine.newBuilder()
		.maximumSize(100_000)
		.expireAfterWrite(Duration.ofMinutes(5))
		.build();

	private final Cache<Long, Optional<ProductSchemaMeta>> productSchemaCache = Caffeine.newBuilder()
		.maximumSize(10_000)
		.expireAfterWrite(Duration.ofMinutes(5))
		.build();

	private final Cache<Long, List<StorageConfig>> tenantSourcesCache = Caffeine.newBuilder()
		.maximumSize(2_000)
		.expireAfterWrite(Duration.ofMinutes(5))
		.build();

	/**
	 * 批量按设备 SN 获取元数据：优先命中本地缓存，未命中的 SN 仅发起一次 IN 批量查库回填.
	 */
	public Map<String, DeviceMeta> batchGetDevicesBySn(Collection<String> deviceSns) {
		if (deviceSns == null || deviceSns.isEmpty()) {
			return Map.of();
		}
		Map<String, DeviceMeta> result = new LinkedHashMap<>(deviceSns.size());
		Set<String> missing = new LinkedHashSet<>();
		for (String sn : deviceSns) {
			if (sn == null || sn.isBlank()) {
				continue;
			}
			Optional<DeviceMeta> cached = deviceBySnCache.getIfPresent(sn);
			if ( cached != null && cached.isPresent()) {
				cached.ifPresent(meta -> result.put(sn, meta));
			}
			else {
				missing.add(sn);
			}
		}
		if (!missing.isEmpty()) {
			List<DeviceDO> queried = executeOnIotDs(
					() -> deviceMapper.selectList(Wrappers.lambdaQuery(DeviceDO.class).in(DeviceDO::getSn, missing)));
			Map<String, DeviceDO> foundMap = new LinkedHashMap<>();
			if (queried != null) {
				for (DeviceDO d : queried) {
					if (d != null && d.getSn() != null) {
						foundMap.putIfAbsent(d.getSn(), d);
					}
				}
			}
			for (String sn : missing) {
				DeviceDO deviceDO = foundMap.get(sn);
				if (deviceDO != null && deviceDO.getProductId() != null) {
					DeviceMeta meta = new DeviceMeta(deviceDO.getId(), deviceDO.getSn(), deviceDO.getName(),
							deviceDO.getProductId(), deviceDO.getGatewayId(), deviceDO.getTenantId(),
							deviceDO.getDeptId());
					deviceBySnCache.put(sn, Optional.of(meta));
					result.put(sn, meta);
				}
				else {
					deviceBySnCache.put(sn, Optional.empty());
				}
			}
		}
		return result;
	}

	/**
	 * 按产品 ID 获取已缓存的产品物模型表结构元数据.
	 */
	public Optional<ProductSchemaMeta> getProductSchema(Long productId) {
		if (productId == null) {
			return Optional.empty();
		}
		Optional<ProductSchemaMeta> cached = productSchemaCache.get(productId, this::loadProductSchema);
		return cached != null && cached.isPresent() ? cached : Optional.empty();
	}

	/**
	 * 获取指定租户下配置的全部有效外部数据源配置.
	 */
	public List<StorageConfig> getTenantSources(Long tenantId) {
		Long effectiveTenantId = tenantId != null ? tenantId : 1L;
		List<StorageConfig> cached = tenantSourcesCache.get(effectiveTenantId, this::loadTenantSources);
		return cached != null ? cached : List.of();
	}

	public void evictDevice(String deviceSn) {
		if (deviceSn != null && !deviceSn.isBlank()) {
			deviceBySnCache.invalidate(deviceSn.trim());
		}
	}

	public void evictAllDevices() {
		deviceBySnCache.invalidateAll();
	}

	public void evictProduct(Long productId) {
		if (productId != null) {
			productSchemaCache.invalidate(productId);
		}
	}

	public void evictProducts(Long[] productIds) {
		if (productIds != null) {
			for (Long id : productIds) {
				evictProduct(id);
			}
		}
	}

	public void evictAllProducts() {
		productSchemaCache.invalidateAll();
	}

	public void evictAllSources() {
		tenantSourcesCache.invalidateAll();
	}

	private Optional<ProductSchemaMeta> loadProductSchema(Long productId) {
		return executeOnIotDs(() -> {
			ProductDO productDO = productMapper.selectById(productId);
			if (productDO == null) {
				return Optional.empty();
			}
			List<ProductModelDO> relations = productModelMapper
				.selectList(Wrappers.lambdaQuery(ProductModelDO.class).eq(ProductModelDO::getProductId, productId));
			List<Long> modelIds = new ArrayList<>();
			if (relations != null) {
				for (ProductModelDO rel : relations) {
					if (rel != null && rel.getModelId() != null) {
						modelIds.add(rel.getModelId());
					}
				}
			}
			List<ThingModelDO> models = modelIds.isEmpty() ? List.of()
					: thingModelMapper.selectList(Wrappers.lambdaQuery(ThingModelDO.class)
						.in(ThingModelDO::getId, modelIds)
						.orderByAsc(ThingModelDO::getSort, ThingModelDO::getId));
			List<ColumnDefinition> columns = ProductStorageSchemaBuilder.toThingModelColumns(models);
			Set<String> columnNames = new LinkedHashSet<>(columns.size());
			for (ColumnDefinition col : columns) {
				columnNames.add(col.getName());
			}
			ProductSchemaMeta meta = new ProductSchemaMeta(productDO.getId(), productDO.getName(),
					productDO.getTenantId(), ProductStorageSchemaBuilder.productTableName(productDO.getId()),
					Collections.unmodifiableList(columns), Collections.unmodifiableSet(columnNames));
			return Optional.of(meta);
		});
	}

	private List<StorageConfig> loadTenantSources(Long tenantId) {
		return executeOnIotDs(() -> {
			List<SourceDO> sources = sourceMapper
				.selectList(Wrappers.lambdaQuery(SourceDO.class).eq(SourceDO::getTenantId, tenantId));
			if (sources == null || sources.isEmpty()) {
				return List.of();
			}
			List<StorageConfig> configs = new ArrayList<>(sources.size());
			for (SourceDO sourceDO : sources) {
				if (sourceDO != null) {
					configs.add(SourceConvertor.toStorageConfig(sourceDO));
				}
			}
			return Collections.unmodifiableList(configs);
		});
	}

	private <T> T executeOnIotDs(Supplier<T> supplier) {
		try {
			DynamicDataSourceContextHolder.push(DSConstants.IOT);
			return supplier.get();
		}
		finally {
			DynamicDataSourceContextHolder.poll();
		}
	}

}
