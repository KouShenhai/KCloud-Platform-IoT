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

package org.laokou.common.storage.hbase.config;

import org.laokou.common.storage.hbase.HBaseConnectionFactory;
import org.laokou.common.storage.hbase.HBaseStorageProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;

/**
 * HBase 存储模块自动装配配置.
 *
 * @author laokou
 */
@AutoConfiguration
public class HBaseStorageAutoConfiguration {

	@Bean
	@ConditionalOnMissingBean(HBaseConnectionFactory.class)
	public HBaseConnectionFactory hbaseConnectionFactory() {
		return new HBaseConnectionFactory();
	}

	@Bean
	@ConditionalOnMissingBean(HBaseStorageProvider.class)
	public HBaseStorageProvider hbaseStorageProvider(HBaseConnectionFactory connectionFactory) {
		return new HBaseStorageProvider(connectionFactory);
	}

}
