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

package org.laokou.iot.storage;

/**
 * 缓存的设备路由元数据（用于 MQTT 批量遥测消息的无锁快速路由，避免 N+1 查库）.
 *
 * @author laokou
 */
public record DeviceMeta(Long deviceId, String deviceSn, String deviceName, Long productId, Long gatewayId,
		Long tenantId, Long deptId) {

}
