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

package org.laokou.common.storage.elasticsearch.config;

import co.elastic.clients.json.JsonpMapper;
import org.laokou.common.elasticsearch.config.Rest5ClientBuilderCustomizer;
import org.laokou.common.storage.elasticsearch.ElasticsearchConnectionFactory;
import org.laokou.common.storage.elasticsearch.ElasticsearchStorageProvider;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.context.annotation.Bean;

import java.util.List;

/**
 * Elasticsearch 存储模块自动装配配置：注册自定义连接工厂 {@link ElasticsearchConnectionFactory} 与多数据源提供者
 * {@link ElasticsearchStorageProvider}，并与 {@code laokou-common-elasticsearch} 自动装配和平共存.
 *
 * @author laokou
 */
@AutoConfiguration
public class ElasticsearchStorageAutoConfiguration {

	private static final String DEFAULT_SPRING_CUSTOMIZER_CLASS = "org.laokou.common.elasticsearch.config.ElasticsearchRest5ClientConfig$DefaultRest5ClientBuilderCustomizer";

	@Bean
	@ConditionalOnMissingBean(ElasticsearchConnectionFactory.class)
	public ElasticsearchConnectionFactory elasticsearchConnectionFactory(ObjectProvider<SslBundles> sslBundlesProvider,
			ObjectProvider<JsonpMapper> jsonpMapperProvider,
			ObjectProvider<Rest5ClientBuilderCustomizer> customizerProvider) {
		// 过滤 laokou-common-elasticsearch 全局默认定制器，防止全局 spring.data.elasticsearch.*
		// 覆盖自定义连接参数
		List<Rest5ClientBuilderCustomizer> customizers = customizerProvider.orderedStream()
			.filter(c -> !DEFAULT_SPRING_CUSTOMIZER_CLASS.equals(c.getClass().getName()))
			.toList();
		return new ElasticsearchConnectionFactory(sslBundlesProvider.getIfAvailable(),
				jsonpMapperProvider.getIfAvailable(), customizers);
	}

	@Bean
	@ConditionalOnMissingBean(ElasticsearchStorageProvider.class)
	public ElasticsearchStorageProvider elasticsearchStorageProvider(ElasticsearchConnectionFactory connectionFactory) {
		return new ElasticsearchStorageProvider(connectionFactory);
	}

}
