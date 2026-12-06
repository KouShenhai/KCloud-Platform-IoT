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

package org.laokou.iot.common.config;

import org.apache.pulsar.client.admin.PulsarAdmin;
import org.apache.pulsar.client.api.BatchReceivePolicy;
import org.apache.pulsar.client.api.PulsarClientException;
import org.apache.pulsar.client.api.SubscriptionType;
import org.apache.pulsar.spring.annotation.PulsarListenerConsumerBuilderCustomizer;
import org.apache.pulsar.spring.core.PulsarAdministration;
import org.jspecify.annotations.NonNull;
import org.laokou.common.core.config.SystemSettingsProperties;
import org.laokou.common.fory.constant.ForyConstants;
import org.laokou.common.mqtt.client.GatewayCommandFutureManager;
import org.laokou.common.mqtt.client.MqttClientManager;
import org.laokou.common.mqtt.client.MqttEventLoop;
import org.laokou.common.mqtt.client.MqttForyFactory;
import org.laokou.common.mqtt.client.SpringMqttClientProperties;
import org.laokou.iot.device.gatewayimpl.mcp.DeviceMcpMapper;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.concurrent.TimeUnit;

/**
 * @author laokou
 */
@Configuration(proxyBeanMethods = false)
public class IotConfig {

	static {
		MqttForyFactory.INSTANCE.register(org.laokou.common.mqtt.client.message.UpReportPropertiesGatewayMessage.class,
				ForyConstants.C_244);
		MqttForyFactory.INSTANCE.register(org.laokou.common.mqtt.client.message.UpReportPropertiesDeviceMessage.class,
				ForyConstants.C_245);
		MqttForyFactory.INSTANCE.register(org.laokou.common.mqtt.client.message.DownCommandGatewayMessage.class,
				ForyConstants.C_246);
		MqttForyFactory.INSTANCE.register(org.laokou.common.mqtt.client.message.UpCommandReplyGatewayMessage.class,
				ForyConstants.C_247);
	}

	@Bean
	@ConditionalOnProperty(havingValue = "true", matchIfMissing = true, prefix = "spring.ai.mcp.client",
			name = "enabled")
	DeviceMcpMapper deviceMcpMapper(ToolCallbackProvider syncMcpToolCallbackProvider) {
		return new DeviceMcpMapper(syncMcpToolCallbackProvider);
	}

	@Bean(destroyMethod = "close")
	GatewayCommandFutureManager gatewayCommandFutureManager() {
		return new GatewayCommandFutureManager();
	}

	@Bean
	@ConditionalOnProperty(havingValue = "false", matchIfMissing = true, prefix = "spring.ai.mcp.client",
			name = "enabled")
	DeviceMcpMapper deviceMcpMapper0() {
		return new DeviceMcpMapper(null);
	}

	@Bean(destroyMethod = "close")
	MqttClientManager mqttClientManager() {
		return new MqttClientManager();
	}

	@Bean(destroyMethod = "close")
	MqttEventLoop mqttEventLoop(SpringMqttClientProperties springMqttClientProperties) {
		return new MqttEventLoop(springMqttClientProperties);
	}

	/**
	 * 注册原生 PulsarAdmin.
	 * <p>
	 * destroyMethod = "close"： Spring 容器关闭时自动释放 HTTP 连接、线程等资源。
	 */
	@Bean(destroyMethod = "close")
	PulsarAdmin pulsarAdmin(PulsarAdministration pulsarAdministration) throws PulsarClientException {
		return pulsarAdministration.createAdminClient();
	}

	@Bean(initMethod = "createTopic")
	PulsarTopicFactory pulsarTopicFactory(PulsarAdmin pulsarAdmin, SystemSettingsProperties systemSettingsProperties) {
		return new DefaultPulsarTopicFactory(pulsarAdmin, systemSettingsProperties);
	}

	@Bean
	PulsarListenerConsumerBuilderCustomizer<@NonNull String> mqttMessageConsumerCustomizer() {
		return consumer -> consumer
			// 1. 预取队列设为单批大小的 2~3 倍即可（10000~15000），兼顾吞吐与内存安全
			.receiverQueueSize(15000)
			// 2. 批量接收策略
			.batchReceivePolicy(BatchReceivePolicy.builder()
				.maxNumMessages(5000)
				// 按单条平均 2KB~4KB 估算，限制单批最大 10MB 防止异常大报文打爆内存
				.maxNumBytes(10 * 1024 * 1024)
				// 缩短至 500ms~1s：高峰期按 5000 条满批走，低峰期最多等 1 秒，大幅降低延迟
				.timeout(1, TimeUnit.SECONDS)
				.build())
			// 3. Shared 模式适合无状态并发扩展（注：不保证同一设备的消息严格顺序）
			.subscriptionType(SubscriptionType.Shared)
			// 4. ACK 超时建议放宽到 60s，并开启批量确认以减少网络开销
			.ackTimeout(60, TimeUnit.SECONDS)
			// 5. 开启批量 ACK（默认 100ms 聚合一次 ACK，高吞吐场景必开）
			.acknowledgmentGroupTime(100, TimeUnit.MILLISECONDS);
	}

}
