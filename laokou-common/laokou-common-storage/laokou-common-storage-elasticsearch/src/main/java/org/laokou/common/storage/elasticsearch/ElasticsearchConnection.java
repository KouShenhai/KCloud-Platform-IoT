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
import co.elastic.clients.transport.rest5_client.Rest5ClientTransport;
import co.elastic.clients.transport.rest5_client.low_level.Rest5Client;
import lombok.extern.slf4j.Slf4j;
import org.laokou.common.elasticsearch.template.ElasticsearchDocumentTemplate;
import org.laokou.common.elasticsearch.template.ElasticsearchIndexTemplate;
import org.laokou.common.elasticsearch.template.ElasticsearchSearchTemplate;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 自定义 Elasticsearch 连接句柄：封装独立的底层 {@link Rest5Client} /
 * {@link Rest5ClientTransport}、官方同步与异步 Client 以及完全兼容 {@code laokou-common-elasticsearch}
 * 的三类操作模板，支持安全生命周期管理.
 *
 * @author laokou
 */
@Slf4j
public class ElasticsearchConnection implements AutoCloseable {

	private final Rest5Client restClient;

	private final Rest5ClientTransport transport;

	private final ElasticsearchClient client;

	private final ElasticsearchAsyncClient asyncClient;

	private final ElasticsearchDocumentTemplate documentTemplate;

	private final ElasticsearchIndexTemplate indexTemplate;

	private final ElasticsearchSearchTemplate searchTemplate;

	private final AtomicBoolean closed = new AtomicBoolean(false);

	public ElasticsearchConnection(Rest5Client restClient, Rest5ClientTransport transport, ElasticsearchClient client,
			ElasticsearchAsyncClient asyncClient) {
		this.restClient = restClient;
		this.transport = transport;
		this.client = client;
		this.asyncClient = asyncClient;
		this.documentTemplate = new ElasticsearchDocumentTemplate(client, asyncClient);
		this.indexTemplate = new ElasticsearchIndexTemplate(client, asyncClient);
		this.searchTemplate = new ElasticsearchSearchTemplate(client, asyncClient);
	}

	public Rest5Client restClient() {
		return restClient;
	}

	public Rest5ClientTransport transport() {
		return transport;
	}

	public ElasticsearchClient client() {
		return client;
	}

	public ElasticsearchAsyncClient asyncClient() {
		return asyncClient;
	}

	/**
	 * 获取兼容 {@code laokou-common-elasticsearch} 的文档操作模板.
	 */
	public ElasticsearchDocumentTemplate documentTemplate() {
		return documentTemplate;
	}

	/**
	 * 获取兼容 {@code laokou-common-elasticsearch} 的索引操作模板（支持 {@code @Index}/{@code @Field}
	 * 注解建索引）.
	 */
	public ElasticsearchIndexTemplate indexTemplate() {
		return indexTemplate;
	}

	/**
	 * 获取兼容 {@code laokou-common-elasticsearch} 的搜索操作模板（支持高亮与分页检索）.
	 */
	public ElasticsearchSearchTemplate searchTemplate() {
		return searchTemplate;
	}

	public boolean isClosed() {
		return closed.get();
	}

	@Override
	public void close() {
		if (!closed.compareAndSet(false, true)) {
			return;
		}
		try {
			if (transport != null) {
				transport.close();
			}
			else if (restClient != null) {
				restClient.close();
			}
		}
		catch (IOException ex) {
			log.warn("关闭 Elasticsearch 连接资源时发生异常：{}", ex.getMessage(), ex);
		}
	}

}
