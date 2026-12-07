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

package org.laokou.common.storage;

import lombok.extern.slf4j.Slf4j;
import org.laokou.common.i18n.common.exception.BizException;
import org.laokou.common.storage.model.StorageConfig;
import org.laokou.common.storage.model.StorageType;
import org.springframework.beans.factory.DisposableBean;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 默认多数据源管理器实现，基于已装配的 {@link StorageProvider} 动态路由并管理数据源生命周期.
 *
 * @author laokou
 */
@Slf4j
public class DefaultStorageManager implements StorageManager, DisposableBean {

	private final Map<String, StorageProvider> providers = new ConcurrentHashMap<>();

	private final Map<String, StorageClient> clients = new ConcurrentHashMap<>();

	private final Map<String, ReentrantLock> sourceLocks = new ConcurrentHashMap<>();

	public DefaultStorageManager(Collection<StorageProvider> storageProviders) {
		if (storageProviders != null) {
			for (StorageProvider provider : storageProviders) {
				registerProvider(provider);
			}
		}
	}

	/**
	 * 注册一个数据源提供者.
	 */
	public final void registerProvider(StorageProvider provider) {
		if (provider == null || provider.supportedTypes() == null) {
			return;
		}
		for (String rawType : provider.supportedTypes()) {
			String normalized = StorageType.normalize(rawType);
			if (!normalized.isEmpty()) {
				StorageProvider previous = providers.put(normalized, provider);
				if (previous != null) {
					log.warn("数据源类型 [{}] 的提供者已由 [{}] 替换为 [{}]", normalized, previous.getClass().getName(),
							provider.getClass().getName());
				}
				else {
					log.info("已加载存储数据源提供者：type=[{}], provider=[{}]", normalized, provider.getClass().getName());
				}
			}
		}
	}

	@Override
	public void testConnection(StorageConfig config) {
		validateConfig(config, false);
		StorageProvider provider = resolveProvider(config.getType());
		provider.testConnection(config);
	}

	@Override
	public StorageClient register(StorageConfig config) {
		validateConfig(config, true);
		String sourceId = config.getId().trim();
		StorageProvider provider = resolveProvider(config.getType());
		ReentrantLock lock = lockFor(sourceId);
		lock.lock();
		StorageClient oldClient = null;
		try {
			StorageClient newClient = createAndOpenClient(provider, config);
			oldClient = clients.put(sourceId, newClient);
			log.info("注册存储数据源成功：id=[{}], type=[{}], endpoint=[{}]", sourceId, newClient.getType(),
					config.getEndpoint());
			return newClient;
		}
		finally {
			lock.unlock();
			if (oldClient != null) {
				closeQuietly(sourceId, oldClient);
			}
		}
	}

	@Override
	public StorageClient getOrRegister(StorageConfig config) {
		validateConfig(config, true);
		String sourceId = config.getId().trim();
		StorageClient existing = clients.get(sourceId);
		if (existing != null && existing.isOpen()) {
			return existing;
		}
		ReentrantLock lock = lockFor(sourceId);
		lock.lock();
		StorageClient previous = null;
		try {
			existing = clients.get(sourceId);
			if (existing != null && existing.isOpen()) {
				return existing;
			}
			StorageProvider provider = resolveProvider(config.getType());
			StorageClient newClient = createAndOpenClient(provider, config);
			previous = clients.put(sourceId, newClient);
			return newClient;
		}
		finally {
			lock.unlock();
			if (previous != null) {
				closeQuietly(sourceId, previous);
			}
		}
	}

	@Override
	public StorageClient refresh(StorageConfig config) {
		return register(config);
	}

	@Override
	public StorageClient get(String sourceId) {
		if (sourceId == null || sourceId.isBlank()) {
			throw new BizException("B_Storage_SourceIdEmpty", "数据源标识不能为空");
		}
		StorageClient client = clients.get(sourceId.trim());
		if (client == null) {
			throw new BizException("B_Storage_SourceNotFound", "数据源未注册：" + sourceId);
		}
		return client;
	}

	@Override
	public Optional<StorageClient> find(String sourceId) {
		if (sourceId == null || sourceId.isBlank()) {
			return Optional.empty();
		}
		return Optional.ofNullable(clients.get(sourceId.trim()));
	}

	@Override
	public boolean contains(String sourceId) {
		return sourceId != null && !sourceId.isBlank() && clients.containsKey(sourceId.trim());
	}

	@Override
	public void remove(String sourceId) {
		if (sourceId == null || sourceId.isBlank()) {
			return;
		}
		String key = sourceId.trim();
		ReentrantLock lock = lockFor(key);
		lock.lock();
		StorageClient removed = null;
		try {
			removed = clients.remove(key);
		}
		finally {
			lock.unlock();
			if (removed != null) {
				closeQuietly(key, removed);
				log.info("注销并关闭存储数据源成功：id=[{}], type=[{}]", key, removed.getType());
			}
		}
	}

	@Override
	public Set<String> getRegisteredSourceIds() {
		return Collections.unmodifiableSet(new LinkedHashSet<>(clients.keySet()));
	}

	@Override
	public Set<String> getSupportedTypes() {
		return Collections.unmodifiableSet(new LinkedHashSet<>(providers.keySet()));
	}

	@Override
	public boolean supportsType(String type) {
		String normalized = StorageType.normalize(type);
		return !normalized.isEmpty() && providers.containsKey(normalized);
	}

	@Override
	public void close() {
		for (String sourceId : new ArrayList<>(clients.keySet())) {
			remove(sourceId);
		}
		sourceLocks.clear();
	}

	private ReentrantLock lockFor(String sourceId) {
		return sourceLocks.computeIfAbsent(sourceId, k -> new ReentrantLock());
	}

	@Override
	public void destroy() {
		close();
	}

	private StorageClient createAndOpenClient(StorageProvider provider, StorageConfig config) {
		StorageClient client = provider.createClient(config);
		try {
			client.open();
			return client;
		}
		catch (RuntimeException ex) {
			closeQuietly(config.getId(), client);
			throw ex;
		}
	}

	private StorageProvider resolveProvider(String type) {
		String normalized = StorageType.normalize(type);
		if (normalized.isEmpty()) {
			throw new BizException("B_Storage_TypeEmpty", "数据源类型不能为空");
		}
		StorageProvider provider = providers.get(normalized);
		if (provider == null) {
			throw new BizException("B_Storage_UnsupportedType",
					"不支持的数据源类型 [" + type + "]，请确认已引入对应数据源模块（当前已加载：" + providers.keySet() + "）");
		}
		return provider;
	}

	private void validateConfig(StorageConfig config, boolean requireId) {
		if (config == null) {
			throw new BizException("B_Storage_ConfigNull", "数据源配置不能为空");
		}
		if (requireId && (config.getId() == null || config.getId().isBlank())) {
			throw new BizException("B_Storage_SourceIdEmpty", "注册数据源时标识 ID 不能为空");
		}
		if (config.getType() == null || config.getType().isBlank()) {
			throw new BizException("B_Storage_TypeEmpty", "数据源类型不能为空");
		}
		if (config.getEndpoint() == null || config.getEndpoint().isBlank()) {
			throw new BizException("B_Storage_EndpointEmpty", "数据源连接地址不能为空");
		}
	}

	private void closeQuietly(String sourceId, StorageClient client) {
		try {
			client.close();
		}
		catch (RuntimeException ex) {
			log.warn("关闭存储数据源 [{}] 时发生异常：{}", sourceId, ex.getMessage(), ex);
		}
	}

}
