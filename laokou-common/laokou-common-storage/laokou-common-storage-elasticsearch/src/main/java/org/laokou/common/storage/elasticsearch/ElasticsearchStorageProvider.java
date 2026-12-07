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

import org.laokou.common.storage.StorageClient;
import org.laokou.common.storage.StorageProvider;
import org.laokou.common.storage.model.StorageConfig;
import org.laokou.common.storage.model.StorageType;

import java.util.Set;

/**
 * Elasticsearch 存储提供者，支持按自定义连接动态创建并管理多套 Elasticsearch 客户端.
 *
 * @author laokou
 */
public class ElasticsearchStorageProvider implements StorageProvider {

	private final ElasticsearchConnectionFactory connectionFactory;

	public ElasticsearchStorageProvider() {
		this(new ElasticsearchConnectionFactory());
	}

	public ElasticsearchStorageProvider(ElasticsearchConnectionFactory connectionFactory) {
		this.connectionFactory = connectionFactory != null ? connectionFactory : new ElasticsearchConnectionFactory();
	}

	@Override
	public Set<String> supportedTypes() {
		return Set.of(StorageType.ELASTICSEARCH);
	}

	@Override
	public StorageClient createClient(StorageConfig config) {
		return new ElasticsearchStorageClient(config, connectionFactory);
	}

}
