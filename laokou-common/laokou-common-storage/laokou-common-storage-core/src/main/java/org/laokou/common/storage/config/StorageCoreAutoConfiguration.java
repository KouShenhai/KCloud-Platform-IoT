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

package org.laokou.common.storage.config;

import org.laokou.common.storage.DefaultStorageManager;
import org.laokou.common.storage.StorageManager;
import org.laokou.common.storage.StorageProvider;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;

/**
 * 存储核心模块自动装配配置，自动聚合所有已引入数据源模块注册的 {@link StorageProvider}.
 *
 * @author laokou
 */
@AutoConfiguration
public class StorageCoreAutoConfiguration {

	@Bean
	@ConditionalOnMissingBean(StorageManager.class)
	public StorageManager storageManager(ObjectProvider<StorageProvider> storageProviders) {
		return new DefaultStorageManager(storageProviders.orderedStream().toList());
	}

}
