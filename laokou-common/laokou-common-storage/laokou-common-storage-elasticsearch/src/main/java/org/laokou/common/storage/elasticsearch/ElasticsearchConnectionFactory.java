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
import co.elastic.clients.json.JsonpMapper;
import co.elastic.clients.json.jackson.JacksonJsonpMapper;
import co.elastic.clients.transport.rest5_client.Rest5ClientOptions;
import co.elastic.clients.transport.rest5_client.Rest5ClientTransport;
import co.elastic.clients.transport.rest5_client.low_level.RequestOptions;
import co.elastic.clients.transport.rest5_client.low_level.Rest5Client;
import co.elastic.clients.transport.rest5_client.low_level.Rest5ClientBuilder;
import lombok.extern.slf4j.Slf4j;
import org.apache.hc.client5.http.impl.routing.DefaultProxyRoutePlanner;
import org.apache.hc.client5.http.routing.HttpRoutePlanner;
import org.apache.hc.client5.http.ssl.DefaultClientTlsStrategy;
import org.apache.hc.client5.http.ssl.NoopHostnameVerifier;
import org.apache.hc.core5.http.Header;
import org.apache.hc.core5.http.HttpHost;
import org.apache.hc.core5.reactor.IOReactorConfig;
import org.apache.hc.core5.reactor.ssl.SSLBufferMode;
import org.apache.hc.core5.util.Timeout;
import org.laokou.common.core.util.ArrayUtils;
import org.laokou.common.elasticsearch.config.Rest5ClientBuilderCustomizer;
import org.laokou.common.elasticsearch.config.SpringElasticsearchProperties;
import org.laokou.common.i18n.common.exception.BizException;
import org.laokou.common.i18n.util.SslUtils;
import org.laokou.common.i18n.util.StringExtUtils;
import org.laokou.common.storage.model.StorageConfig;
import org.laokou.common.storage.model.StorageType;
import org.springframework.boot.ssl.SslBundle;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.boot.ssl.SslOptions;

import javax.net.ssl.SSLContext;
import java.io.IOException;
import java.net.URISyntaxException;
import java.security.KeyManagementException;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 自定义 Elasticsearch 连接工厂：支持按 {@link StorageConfig}、{@link SpringElasticsearchProperties}
 * 或 独立参数动态构建隔离的 {@link ElasticsearchConnection}，并兼容 {@link Rest5ClientBuilderCustomizer}
 * 扩展.
 *
 * @author laokou
 */
@Slf4j
public class ElasticsearchConnectionFactory {

	private final SslBundles sslBundles;

	private final JsonpMapper jsonpMapper;

	private final List<Rest5ClientBuilderCustomizer> defaultCustomizers;

	public ElasticsearchConnectionFactory() {
		this(null, null, Collections.emptyList());
	}

	public ElasticsearchConnectionFactory(SslBundles sslBundles, JsonpMapper jsonpMapper,
			Collection<Rest5ClientBuilderCustomizer> defaultCustomizers) {
		this.sslBundles = sslBundles;
		this.jsonpMapper = jsonpMapper != null ? jsonpMapper : new JacksonJsonpMapper();
		this.defaultCustomizers = defaultCustomizers != null ? List.copyOf(defaultCustomizers)
				: Collections.emptyList();
	}

	/**
	 * 基于统一存储配置创建自定义 ES 连接.
	 */
	public ElasticsearchConnection createConnection(StorageConfig config) {
		return createConnection(config, Collections.emptyList());
	}

	/**
	 * 基于简单地址和账号密码快速创建自定义 ES 连接.
	 */
	public ElasticsearchConnection createConnection(String endpoint, String username, String password) {
		StorageConfig config = StorageConfig.builder()
			.type(StorageType.ELASTICSEARCH)
			.endpoint(endpoint)
			.username(username)
			.password(password)
			.build();
		return createConnection(config);
	}

	/**
	 * 兼容 {@link SpringElasticsearchProperties} 创建自定义 ES 连接.
	 */
	public ElasticsearchConnection createConnection(SpringElasticsearchProperties properties) {
		return createConnection(properties, Collections.emptyList());
	}

	/**
	 * 兼容 {@link SpringElasticsearchProperties} 与自定义 {@link Rest5ClientBuilderCustomizer}
	 * 创建自定义 ES 连接.
	 */
	public ElasticsearchConnection createConnection(SpringElasticsearchProperties properties,
			Collection<Rest5ClientBuilderCustomizer> customizers) {
		return createConnection(ElasticsearchConfigResolver.toStorageConfig(null, properties), customizers);
	}

	/**
	 * 基于 {@link StorageConfig} 与连接级 {@link Rest5ClientBuilderCustomizer} 构建完全隔离的 ES 连接.
	 */
	public ElasticsearchConnection createConnection(StorageConfig config,
			Collection<Rest5ClientBuilderCustomizer> customizers) {
		if (config == null) {
			throw new BizException("B_Storage_ConfigNull", "Elasticsearch 数据源配置不能为空");
		}
		HttpHost[] hosts = ElasticsearchConfigResolver.resolveHttpHosts(config);
		List<Rest5ClientBuilderCustomizer> effectiveCustomizers = mergeCustomizers(customizers);
		Rest5ClientBuilder builder = buildRest5ClientBuilder(config, hosts, effectiveCustomizers);
		Rest5Client restClient = null;
		try {
			restClient = builder.build();
			Rest5ClientOptions options = buildClientOptions(config);
			Rest5ClientTransport transport = new Rest5ClientTransport(restClient, jsonpMapper, options);
			ElasticsearchClient syncClient = new ElasticsearchClient(transport);
			ElasticsearchAsyncClient asyncClient = new ElasticsearchAsyncClient(transport);
			return new ElasticsearchConnection(restClient, transport, syncClient, asyncClient);
		}
		catch (RuntimeException ex) {
			closeQuietly(restClient);
			if (ex instanceof BizException bizEx) {
				throw bizEx;
			}
			throw new BizException("B_Storage_ConnectionBuildFailed", "构建自定义 Elasticsearch 连接失败：" + ex.getMessage(),
					ex);
		}
	}

	Rest5ClientBuilder buildRest5ClientBuilder(StorageConfig config, HttpHost[] hosts,
			List<Rest5ClientBuilderCustomizer> customizers) {
		Rest5ClientBuilder builder = Rest5Client.builder(hosts);
		String pathPrefix = ElasticsearchConfigResolver.resolvePathPrefix(config);
		if (StringExtUtils.isNotEmpty(pathPrefix)) {
			builder.setPathPrefix(pathPrefix);
		}
		Header[] headers = ElasticsearchConfigResolver.resolveDefaultHeaders(config);
		if (ArrayUtils.isNotEmpty(headers)) {
			builder.setDefaultHeaders(headers);
		}
		String proxy = ElasticsearchConfigResolver.resolveProxy(config);
		boolean keepAlive = ElasticsearchConfigResolver.resolveSocketKeepAlive(config);
		long connectTimeoutMs = ElasticsearchConfigResolver.resolveConnectionTimeoutMs(config);
		long socketTimeoutMs = ElasticsearchConfigResolver.resolveSocketTimeoutMs(config);
		int maxConnTotal = ElasticsearchConfigResolver.resolveMaxConnTotal(config);
		int maxConnPerRoute = ElasticsearchConfigResolver.resolveMaxConnPerRoute(config);
		String sslBundleName = ElasticsearchConfigResolver.resolveSslBundle(config);

		builder.setHttpClientConfigCallback(httpClientBuilder -> {
			httpClientBuilder.disableAuthCaching();
			if (StringExtUtils.isNotEmpty(proxy)) {
				try {
					HttpRoutePlanner proxyRoutePlanner = new DefaultProxyRoutePlanner(HttpHost.create(proxy));
					httpClientBuilder.setRoutePlanner(proxyRoutePlanner);
				}
				catch (URISyntaxException ex) {
					throw new BizException("B_Storage_InvalidProxy", "非法的 Elasticsearch 代理地址：" + proxy, ex);
				}
			}
			httpClientBuilder.setIOReactorConfig(IOReactorConfig.custom().setSoKeepAlive(keepAlive).build());
			for (Rest5ClientBuilderCustomizer customizer : customizers) {
				customizer.customize(httpClientBuilder);
			}
		});

		builder.setConnectionManagerCallback(connectionManagerBuilder -> {
			connectionManagerBuilder.setMaxConnTotal(maxConnTotal);
			connectionManagerBuilder.setMaxConnPerRoute(maxConnPerRoute);
			connectionManagerBuilder.setTlsStrategy(resolveTlsStrategy(sslBundleName));
			for (Rest5ClientBuilderCustomizer customizer : customizers) {
				customizer.customize(connectionManagerBuilder);
			}
		});

		builder.setConnectionConfigCallback(connectionConfigBuilder -> {
			connectionConfigBuilder.setConnectTimeout(Timeout.of(connectTimeoutMs, TimeUnit.MILLISECONDS));
			connectionConfigBuilder.setSocketTimeout(Timeout.of(socketTimeoutMs, TimeUnit.MILLISECONDS));
			for (Rest5ClientBuilderCustomizer customizer : customizers) {
				customizer.customize(connectionConfigBuilder);
			}
		});

		builder.setRequestConfigCallback(requestConfigBuilder -> {
			for (Rest5ClientBuilderCustomizer customizer : customizers) {
				customizer.customize(requestConfigBuilder);
			}
		});

		for (Rest5ClientBuilderCustomizer customizer : customizers) {
			customizer.customize(builder);
		}
		return builder;
	}

	private DefaultClientTlsStrategy resolveTlsStrategy(String sslBundleName) {
		if (StringExtUtils.isNotEmpty(sslBundleName)) {
			if (sslBundles == null) {
				throw new BizException("B_Storage_SslBundleMissing",
						"配置了 sslBundle [" + sslBundleName + "] 但当前上下文未提供 SslBundles");
			}
			SslBundle sslBundle = sslBundles.getBundle(sslBundleName);
			SSLContext sslContext = sslBundle.createSslContext();
			SslOptions sslOptions = sslBundle.getOptions();
			return new DefaultClientTlsStrategy(sslContext, sslOptions.getEnabledProtocols(), sslOptions.getCiphers(),
					SSLBufferMode.STATIC, NoopHostnameVerifier.INSTANCE);
		}
		try {
			return new DefaultClientTlsStrategy(SslUtils.sslContext(), NoopHostnameVerifier.INSTANCE);
		}
		catch (NoSuchAlgorithmException | KeyManagementException ex) {
			throw new BizException("B_Storage_SslInitFailed", "初始化 Elasticsearch 默认 SSL 上下文失败：" + ex.getMessage(), ex);
		}
	}

	private Rest5ClientOptions buildClientOptions(StorageConfig config) {
		String version = ElasticsearchConfigResolver.resolveVersion(config);
		String clientVersion = ElasticsearchConfigResolver.resolveClientVersion(config);
		String headerVal = String.format("elasticsearch %s / elasticsearch client %s / imperative", version,
				clientVersion);
		Rest5ClientOptions.Builder optionsBuilder = new Rest5ClientOptions(RequestOptions.DEFAULT, false).toBuilder();
		optionsBuilder.addHeader("Elasticsearch", headerVal);
		return optionsBuilder.build();
	}

	private List<Rest5ClientBuilderCustomizer> mergeCustomizers(
			Collection<Rest5ClientBuilderCustomizer> extraCustomizers) {
		if (extraCustomizers == null || extraCustomizers.isEmpty()) {
			return defaultCustomizers;
		}
		List<Rest5ClientBuilderCustomizer> merged = new ArrayList<>(
				defaultCustomizers.size() + extraCustomizers.size());
		merged.addAll(defaultCustomizers);
		merged.addAll(extraCustomizers);
		return merged;
	}

	private void closeQuietly(Rest5Client restClient) {
		if (restClient != null) {
			try {
				restClient.close();
			}
			catch (IOException ex) {
				log.warn("释放构建失败的 Rest5Client 异常：{}", ex.getMessage(), ex);
			}
		}
	}

}
