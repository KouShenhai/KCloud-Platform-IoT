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

import com.influxdb.client.InfluxDBClient;
import com.influxdb.client.InfluxDBClientFactory;
import com.influxdb.client.InfluxDBClientOptions;
import com.influxdb.client.domain.WritePrecision;
import okhttp3.ConnectionPool;
import okhttp3.OkHttpClient;
import org.laokou.common.i18n.common.exception.BizException;
import org.laokou.common.i18n.util.SslUtils;
import org.laokou.common.storage.influxdb.config.SpringInfluxDBProperties;
import org.laokou.common.storage.model.StorageConfig;

import javax.net.ssl.SSLContext;
import java.security.KeyManagementException;
import java.security.NoSuchAlgorithmException;
import java.util.concurrent.TimeUnit;

/**
 * 自定义 InfluxDB 连接工厂：支持基于 {@link StorageConfig}、{@link SpringInfluxDBProperties}
 * 或显式参数构建隔离的 {@link InfluxDBClient}（兼容 Token / Username+Password / InfluxDB 1.x
 * 模式与高并发连接池配置）.
 *
 * @author laokou
 */
public class InfluxDBConnectionFactory {

	/**
	 * 基于统一存储配置创建自定义 {@link InfluxDBClient}.
	 */
	public InfluxDBClient createClient(StorageConfig config) {
		if (config == null) {
			throw new BizException("B_Storage_ConfigNull", "InfluxDB 数据源配置不能为空");
		}
		String url = InfluxDBConfigResolver.resolveUrl(config);
		String org = InfluxDBConfigResolver.resolveOrg(config);
		String bucket = InfluxDBConfigResolver.resolveBucket(config);

		if (InfluxDBConfigResolver.isV1Mode(config)) {
			String database = bucket != null ? bucket : config.getDbName();
			if (database == null || database.isBlank()) {
				throw new BizException("B_Storage_BucketEmpty", "InfluxDB v1 模式必须指定数据库名（dbName/bucket）");
			}
			char[] passwordChars = config.getPassword() != null ? config.getPassword().toCharArray() : new char[0];
			InfluxDBClient v1Client = InfluxDBClientFactory.createV1(url, config.getUsername(), passwordChars, database,
					InfluxDBConfigResolver.resolveRetentionPolicy(config));
			if (InfluxDBConfigResolver.resolveGzip(config)) {
				v1Client.enableGzip();
			}
			return v1Client;
		}

		InfluxDBClientOptions.Builder optionsBuilder = InfluxDBClientOptions.builder()
			.url(url)
			.okHttpClient(buildOkHttpClientBuilder(config))
			.precision(InfluxDBConfigResolver.resolvePrecision(config, null));

		if (org != null && !org.isBlank()) {
			optionsBuilder.org(org);
		}
		if (bucket != null && !bucket.isBlank()) {
			optionsBuilder.bucket(bucket);
		}

		InfluxDBClientOptions.AuthScheme authScheme = InfluxDBConfigResolver.resolveAuthScheme(config);
		if (authScheme == InfluxDBClientOptions.AuthScheme.TOKEN) {
			String token = InfluxDBConfigResolver.resolveToken(config);
			if (token == null || token.isBlank()) {
				throw new BizException("B_Storage_TokenEmpty", "InfluxDB Token 认证模式下 token 不能为空");
			}
			optionsBuilder.authenticateToken(token.toCharArray());
		}
		else if (authScheme == InfluxDBClientOptions.AuthScheme.SESSION) {
			if (config.getUsername() == null || config.getUsername().isBlank() || config.getPassword() == null) {
				throw new BizException("B_Storage_CredentialsEmpty", "InfluxDB 用户名密码认证模式下用户名与密码不能为空");
			}
			optionsBuilder.authenticate(config.getUsername().trim(), config.getPassword().toCharArray());
		}

		InfluxDBClient client = InfluxDBClientFactory.create(optionsBuilder.build());
		if (InfluxDBConfigResolver.resolveGzip(config)) {
			client.enableGzip();
		}
		return client;
	}

	/**
	 * 基于 {@link SpringInfluxDBProperties} 创建 {@link InfluxDBClient}（兼容原
	 * {@code laokou-common-influxdb}）.
	 */
	public InfluxDBClient createClient(SpringInfluxDBProperties properties) {
		return createClient(InfluxDBConfigResolver.toStorageConfig(null, properties));
	}

	/**
	 * 使用 Token 快捷创建自定义 {@link InfluxDBClient}.
	 */
	public InfluxDBClient createClient(String url, String token, String org, String bucket) {
		InfluxDBClientOptions.Builder builder = InfluxDBClientOptions.builder()
			.url(url)
			.precision(WritePrecision.MS)
			.authenticateToken(token != null ? token.toCharArray() : new char[0]);
		if (org != null && !org.isBlank()) {
			builder.org(org);
		}
		if (bucket != null && !bucket.isBlank()) {
			builder.bucket(bucket);
		}
		return InfluxDBClientFactory.create(builder.build());
	}

	/**
	 * 使用用户名密码快捷创建自定义 {@link InfluxDBClient}.
	 */
	public InfluxDBClient createClient(String url, String username, String password, String org, String bucket) {
		InfluxDBClientOptions.Builder builder = InfluxDBClientOptions.builder()
			.url(url)
			.precision(WritePrecision.MS)
			.authenticate(username, password != null ? password.toCharArray() : new char[0]);
		if (org != null && !org.isBlank()) {
			builder.org(org);
		}
		if (bucket != null && !bucket.isBlank()) {
			builder.bucket(bucket);
		}
		return InfluxDBClientFactory.create(builder.build());
	}

	private OkHttpClient.Builder buildOkHttpClientBuilder(StorageConfig config) {
		StorageConfig.PoolConfig poolCfg = config.getEffectivePool();
		int maxIdle = Math.max(4, poolCfg.getMaximumPoolSize());
		long keepAliveMs = Math.max(30000L, poolCfg.getIdleTimeoutMs());
		OkHttpClient.Builder httpBuilder = new OkHttpClient.Builder()
			.connectTimeout(InfluxDBConfigResolver.resolveConnectTimeoutMs(config), TimeUnit.MILLISECONDS)
			.readTimeout(InfluxDBConfigResolver.resolveReadTimeoutMs(config), TimeUnit.MILLISECONDS)
			.writeTimeout(InfluxDBConfigResolver.resolveWriteTimeoutMs(config), TimeUnit.MILLISECONDS)
			.connectionPool(new ConnectionPool(maxIdle, keepAliveMs, TimeUnit.MILLISECONDS));
		if (InfluxDBConfigResolver.resolveTrustAllSsl(config)) {
			try {
				SSLContext sslContext = SslUtils.sslContext();
				httpBuilder.sslSocketFactory(sslContext.getSocketFactory(),
						SslUtils.DisableValidationTrustManager.INSTANCE);
				httpBuilder.hostnameVerifier((hostname, session) -> true);
			}
			catch (NoSuchAlgorithmException | KeyManagementException ex) {
				throw new BizException("B_Storage_SslInitFailed", "初始化 InfluxDB SSL 上下文失败：" + ex.getMessage(), ex);
			}
		}
		return httpBuilder;
	}

}
