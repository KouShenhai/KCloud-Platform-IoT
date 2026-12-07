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

package org.laokou.common.storage.influxdb.config;

import com.influxdb.client.InfluxDBClient;
import org.laokou.common.storage.influxdb.InfluxDBConnectionFactory;
import org.laokou.common.storage.influxdb.InfluxDBStorageProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

/**
 * InfluxDB 存储模块自动装配配置：注册自定义连接工厂 {@link InfluxDBConnectionFactory}、多数据源提供者
 * {@link InfluxDBStorageProvider}，并在配置 {@code spring.influx-db.url} 时按需装配默认
 * {@link InfluxDBClient}.
 *
 * @author laokou
 */
@AutoConfiguration
@EnableConfigurationProperties(SpringInfluxDBProperties.class)
public class InfluxDBStorageAutoConfiguration {

	@Bean
	@ConditionalOnMissingBean(InfluxDBConnectionFactory.class)
	public InfluxDBConnectionFactory influxDBConnectionFactory() {
		return new InfluxDBConnectionFactory();
	}

	@Bean
	@ConditionalOnMissingBean(InfluxDBStorageProvider.class)
	public InfluxDBStorageProvider influxDBStorageProvider(InfluxDBConnectionFactory connectionFactory) {
		return new InfluxDBStorageProvider(connectionFactory);
	}

	@Bean(destroyMethod = "close")
	@ConditionalOnMissingBean(InfluxDBClient.class)
	@ConditionalOnProperty(prefix = "spring.influx-db", name = "url")
	public InfluxDBClient influxDBClient(SpringInfluxDBProperties springInfluxDBProperties,
			InfluxDBConnectionFactory connectionFactory) {
		return connectionFactory.createClient(springInfluxDBProperties);
	}

}
