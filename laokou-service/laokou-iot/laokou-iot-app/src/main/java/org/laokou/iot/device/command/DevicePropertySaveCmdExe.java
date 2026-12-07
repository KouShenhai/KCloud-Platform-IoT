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

package org.laokou.iot.device.command;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.laokou.common.mqtt.client.message.UpReportPropertiesDeviceMessage;
import org.laokou.iot.storage.ProductStorageService;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 保存设备历史属性命令执行器：按产品与物模型动态拆列建表/扩列，并通过各数据源原生高性能协议批量落库.
 *
 * @author laokou
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DevicePropertySaveCmdExe {

	private final ProductStorageService productStorageService;

	public void executeBatch(List<UpReportPropertiesDeviceMessage> messages) {
		if (messages == null || messages.isEmpty()) {
			return;
		}
		try {
			productStorageService.saveDevicePropertiesBatch(messages);
		}
		catch (Exception ex) {
			log.error("保存设备历史属性失败，错误信息：{}", ex.getMessage(), ex);
		}
	}

}
