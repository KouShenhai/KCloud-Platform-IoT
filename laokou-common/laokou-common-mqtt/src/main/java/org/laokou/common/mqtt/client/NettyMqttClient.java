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

package org.laokou.common.mqtt.client;

import io.netty.bootstrap.Bootstrap;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.channel.epoll.Epoll;
import io.netty.channel.epoll.EpollSocketChannel;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioSocketChannel;
import io.netty.channel.uring.IoUring;
import io.netty.channel.uring.IoUringSocketChannel;
import io.netty.handler.codec.mqtt.MqttConnectMessage;
import io.netty.handler.codec.mqtt.MqttConnectPayload;
import io.netty.handler.codec.mqtt.MqttConnectVariableHeader;
import io.netty.handler.codec.mqtt.MqttDecoder;
import io.netty.handler.codec.mqtt.MqttEncoder;
import io.netty.handler.codec.mqtt.MqttFixedHeader;
import io.netty.handler.codec.mqtt.MqttMessage;
import io.netty.handler.codec.mqtt.MqttMessageIdVariableHeader;
import io.netty.handler.codec.mqtt.MqttMessageType;
import io.netty.handler.codec.mqtt.MqttProperties;
import io.netty.handler.codec.mqtt.MqttPublishMessage;
import io.netty.handler.codec.mqtt.MqttPublishVariableHeader;
import io.netty.handler.codec.mqtt.MqttQoS;
import io.netty.handler.codec.mqtt.MqttVersion;
import io.netty.handler.timeout.IdleStateHandler;
import io.netty.util.HashedWheelTimer;
import io.netty.util.ReferenceCountUtil;
import io.netty.util.Timeout;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.eclipse.paho.mqttv5.client.MqttConnectionOptions;
import org.eclipse.paho.mqttv5.common.MqttException;
import org.laokou.common.core.util.UUIDGenerator;
import org.laokou.common.core.util.VirtualThreadFactory;
import org.laokou.common.i18n.common.exception.BizException;
import org.laokou.common.i18n.util.SystemUtils;
import org.laokou.common.mqtt.client.listener.MessageListener;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * @author loakou
 */
@Slf4j
@Data
public final class NettyMqttClient implements MqttClient {

	private volatile Channel ch;

	private volatile Timeout reconnectTask;

	private final InflightStore inflightStore;

	private final AtomicReference<ClientState> state;

	private final AtomicInteger reconnectAttempts;

	private final MqttClientProperties properties;

	private final MqttEventLoop mqttEventLoop;

	private final HashedWheelTimer timer;

	private final PacketIdGenerator packetIdGenerator;

	private final List<MessageListener> listeners;

	private final AtomicLong receivedDeviceMsgCount;

	public NettyMqttClient(MqttClientProperties properties, MqttEventLoop mqttEventLoop,
			List<MessageListener> listeners) {
		this.state = new AtomicReference<>(ClientState.DISCONNECTED);
		this.reconnectAttempts = new AtomicInteger(0);
		this.inflightStore = new InMemoryInflightStore();
		this.timer = new HashedWheelTimer(VirtualThreadFactory.INSTANCE, 100, TimeUnit.MILLISECONDS);
		this.packetIdGenerator = new PacketIdGenerator();
		this.properties = properties;
		this.mqttEventLoop = mqttEventLoop;
		this.listeners = listeners;
		this.receivedDeviceMsgCount = new AtomicLong(0);
	}

	@Override
	public void test() throws MqttException {
		doTest();
	}

	@Override
	public void connect() {
		// 自旋
		while (true) {
			ClientState s = state.get();
			if (s == ClientState.CONNECTED || s == ClientState.CONNECTING) {
				return;
			}
			if (state.compareAndSet(s, ClientState.CONNECTING)) {
				try {
					doConnect();
				}
				catch (Throwable ex) {
					state.compareAndSet(ClientState.CONNECTING, ClientState.DISCONNECTED);
					throw ex;
				}
				return;
			}
		}
	}

	@Override
	public void disconnect() {
		this.state.set(ClientState.CLOSED);
		cancelReconnectTask();
		pauseInflight();
		closeChannel();
		this.timer.stop();
		log.info("【Netty-MQTT-Client】 => 断开连接 MQTT Broker");
	}

	@Override
	public void publish(String topic, byte[] payload, MqttQoS qos) {
		if (state.get() != ClientState.CONNECTED || this.ch == null || !this.ch.isActive()) {
			throw new BizException("B_MQTT_ClientNotConnected", "客户端未连接MQTT Broker");
		}
		if (qos == MqttQoS.AT_MOST_ONCE) {
			if (this.state.get() != ClientState.CONNECTED) {
				return;
			}
			writePublish(topic, payload, qos, 0, false, _ -> handleDisconnect());
		}
		else {
			int packetId = packetIdGenerator.nextId();
			OutboundMessage msg = new OutboundMessage(packetId, topic, payload, qos, false);
			// 写入缓存
			boolean ok = inflightStore.putIfAbsent(msg);
			if (!ok) {
				throw new BizException("B_MQTT_MessageInflightState", "MQTT消息正处于传输中状态");
			}
			writePublish(topic, msg.getPayload(), qos, packetId, false, _ -> handleDisconnect());
			scheduleAckTimeout(msg);
		}
	}

	void scheduleAckTimeout(OutboundMessage msg) {
		if (this.state.get() != ClientState.CONNECTED) {
			return;
		}
		msg.setTimeoutTask(
				timer.newTimeout(_ -> onAckTimeout(msg), properties.getAckTimeoutMs(), TimeUnit.MILLISECONDS));
	}

	void handleDisconnect() {
		if (state.get() == ClientState.CLOSED) {
			return;
		}
		ClientState prev = state.getAndSet(ClientState.RECONNECTING);
		if (prev == ClientState.RECONNECTING) {
			return;
		}
		if (prev == ClientState.DISCONNECTED) {
			// 已放弃重连（次数耗尽）后的迟到的 channelInactive，不再重新进入重连
			state.set(ClientState.DISCONNECTED);
			return;
		}
		pauseInflight();
		scheduleReconnect();
	}

	void cancelReconnectTask() {
		if (this.reconnectTask != null) {
			this.reconnectTask.cancel();
			this.reconnectTask = null;
		}
	}

	/**
	 * 断线时暂停所有在途消息：只取消超时定时器，消息保留在 in-flight 表中，等待重连后续传。 不清表 —— QoS1/2 的投递保证要求客户端重发未确认消息，即使
	 * cleanSession=true。
	 */
	void pauseInflight() {
		for (int i = 1; i <= 0xFFFF; i++) {
			cancelAckTimeout(inflightStore.get(i));
		}
	}

	/**
	 * 重连成功（收到 CONNACK）后恢复续传： - 状态 WAIT_PUBACK / WAIT_PUBREC → 重发 PUBLISH (DUP=1) - 状态
	 * WAIT_PUBCOMP → 重发 PUBREL (DUP=1)
	 */
	void retransmitInflight() {
		if (state.get() != ClientState.CONNECTED || this.ch == null || !this.ch.isActive()) {
			return;
		}
		for (int i = 1; i <= 0xFFFF; i++) {
			OutboundMessage msg = inflightStore.get(i);
			if (msg != null) {
				retransmit(msg);
				scheduleAckTimeout(msg);
			}
		}
	}

	void cancelAckTimeout(OutboundMessage msg) {
		if (msg != null && msg.getTimeoutTask() instanceof Timeout timeout) {
			timeout.cancel();
		}
	}

	void writeAndFlush(Channel channel, MqttMessage message, Consumer<Throwable> onFailure) {
		if (channel == null || !channel.isActive()) {
			ReferenceCountUtil.release(message);
			return;
		}
		channel.writeAndFlush(message).addListener(f -> {
			if (!f.isSuccess()) {
				log.error("【Netty-MQTT-Client】 => 写入到 MQTT Broker 消息失败，错误信息：{}", f.cause().getMessage(), f.cause());
				onFailure.accept(f.cause());
			}
		});
	}

	private void doTest() throws MqttException {
		MqttConnectionOptions options = new MqttConnectionOptions();
		options.setCleanStart(true);
		options.setConnectionTimeout(10);
		options.setUserName(properties.getUsername());
		options.setPassword(properties.getPassword().getBytes(StandardCharsets.UTF_8));
		org.eclipse.paho.mqttv5.client.MqttClient client = new org.eclipse.paho.mqttv5.client.MqttClient(
				String.format("tcp://%s:%d", properties.getHost(), properties.getPort()), UUIDGenerator.generateUUID());
		client.connect(options);
		client.disconnect();
	}

	private void doConnect() {
		cancelReconnectTask();
		Bootstrap bootstrap = new Bootstrap().group(mqttEventLoop.getWorkerGroup())
			.channel(getChannel())
			.option(ChannelOption.CONNECT_TIMEOUT_MILLIS, properties.getConnectTimeoutMs())
			.option(ChannelOption.TCP_NODELAY, true)
			.option(ChannelOption.SO_KEEPALIVE, true)
			.handler(new ChannelInitializer<SocketChannel>() {
				@Override
				protected void initChannel(SocketChannel ch) {
					ch.pipeline()
						.addLast("mqttEncoder", MqttEncoder.INSTANCE)
						.addLast("mqttDecoder", new MqttDecoder(properties.getMaxBytesInMessage()))
						// 读空闲 keepAlive * 1.5 还没收到任何报文 → 判定死亡
						.addLast("idleStateHandler",
								new IdleStateHandler((long) (1.5 * properties.getKeepAliveTimeSeconds()), 0, 0,
										TimeUnit.SECONDS))
						.addLast("nettyMqttHandler", new MqttClientHandler(NettyMqttClient.this));
				}
			});
		log.info("【Netty-MQTT-Client】 => 开始连接 MQTT Broker");
		bootstrap.connect(properties.getHost(), properties.getPort()).addListener(f -> {
			if (!f.isSuccess()) {
				log.error("【Netty-MQTT-Client】 => 连接 MQTT Broker 失败，错误信息：{}", f.cause().getMessage(), f.cause());
				handleDisconnect();
				return;
			}
			if (f instanceof ChannelFuture future) {
				Channel channel = future.channel();
				channel.writeAndFlush(buildConnectMessage()).addListener(fu -> {
					if (!fu.isSuccess()) {
						log.error("【Netty-MQTT-Client】 => 发送到 MQTT Broker 连接消息失败，错误信息：{}", fu.cause().getMessage(),
								fu.cause());
						channel.close();
						handleDisconnect();
					}
				});
			}
		});
	}

	private void onAckTimeout(OutboundMessage msg) {
		if (this.state.get() != ClientState.CONNECTED || this.ch == null || !this.ch.isActive()) {
			return;
		}
		// 已被 ACK 处理掉
		if (inflightStore.get(msg.getPacketId()) != msg) {
			return;
		}
		retransmit(msg);
		scheduleAckTimeout(msg);
	}

	/**
	 * QoS 1/2 消息等待确认超时后，按当前 QoS 阶段重发报文.
	 */
	private void retransmit(OutboundMessage msg) {
		if (this.state.get() != ClientState.CONNECTED || this.ch == null || !this.ch.isActive()) {
			return;
		}
		if (msg.getState() == State.WAIT_PUBCOMP) {
			writePubRel(msg.getPacketId());
			return;
		}
		writePublish(msg.getTopic(), msg.getPayload(), msg.getQos(), msg.getPacketId(), true, _ -> handleDisconnect());
	}

	private void writePubRel(int packetId) {
		if (this.state.get() != ClientState.CONNECTED || this.ch == null || !this.ch.isActive()) {
			return;
		}
		MqttMessage pubRel = new MqttMessage(
				new MqttFixedHeader(MqttMessageType.PUBREL, true, MqttQoS.AT_LEAST_ONCE, false, 0),
				MqttMessageIdVariableHeader.from(packetId));
		writeAndFlush(this.ch, pubRel, _ -> handleDisconnect());
	}

	private void scheduleReconnect() {
		long delayMs = reconnectAttempts.get() >= 20 ? 100000L : 5000L * reconnectAttempts.incrementAndGet();
		this.reconnectTask = timer.newTimeout(_ -> {
			if (state.get() == ClientState.RECONNECTING
					&& state.compareAndSet(ClientState.RECONNECTING, ClientState.CONNECTING)) {
				log.info("【Netty-MQTT-Client】 => MQTT正在重连，请稍候~");
				doConnect();
			}
		}, delayMs, TimeUnit.MILLISECONDS);
	}

	private MqttConnectMessage buildConnectMessage() {
		MqttFixedHeader fixedHeader = new MqttFixedHeader(MqttMessageType.CONNECT, false, MqttQoS.AT_MOST_ONCE, false,
				0);
		MqttConnectVariableHeader variableHeader = new MqttConnectVariableHeader(MqttVersion.MQTT_5.protocolName(),
				MqttVersion.MQTT_5.protocolLevel(), true, true, false, 0, false, properties.isCleanSession(),
				properties.getKeepAliveTimeSeconds(), MqttProperties.NO_PROPERTIES);
		MqttConnectPayload payload = new MqttConnectPayload(properties.getClientId(), null, null,
				properties.getUsername(), properties.getPassword().getBytes(StandardCharsets.UTF_8));
		return new MqttConnectMessage(fixedHeader, variableHeader, payload);
	}

	private void writePublish(String topic, byte[] payload, MqttQoS qos, int packetId, boolean dup,
			Consumer<Throwable> onFailure) {
		if (this.state.get() != ClientState.CONNECTED || this.ch == null || !this.ch.isActive()) {
			return;
		}
		MqttPublishMessage msg = new MqttPublishMessage(
				new MqttFixedHeader(MqttMessageType.PUBLISH, dup, qos, false, 0),
				new MqttPublishVariableHeader(topic, packetId), Unpooled.wrappedBuffer(payload));
		writeAndFlush(this.ch, msg, onFailure);
	}

	private Class<? extends SocketChannel> getChannel() {
		if (SystemUtils.isLinux() && IoUring.isAvailable()) {
			log.info("Use IoUringSocketChannel");
			return IoUringSocketChannel.class;
		}
		if (SystemUtils.isLinux() && Epoll.isAvailable()) {
			log.info("Use EpollSocketChannel");
			return EpollSocketChannel.class;
		}
		log.info("Use NioSocketChannel");
		return NioSocketChannel.class;
	}

	private void closeChannel() {
		if (this.ch != null) {
			this.ch.close();
			this.ch = null;
		}
	}

}
