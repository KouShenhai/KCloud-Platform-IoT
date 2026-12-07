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

package org.laokou.common.storage.iotdb;

import org.laokou.common.i18n.common.exception.BizException;
import org.laokou.common.storage.model.StorageConfig;
import org.laokou.common.storage.model.StorageType;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * IoTDB 配置解析器：负责解析模型模式（TABLE / TREE）、集群节点列表与数据库路径规范化.
 *
 * @author laokou
 */
public final class IoTDBConfigResolver {

	public static final String MODEL_PROPERTY = "model";

	public static final String IOTDB_MODEL_PROPERTY = "iotdb.model";

	private static final int DEFAULT_PORT = 6667;

	private IoTDBConfigResolver() {
	}

	/**
	 * 解析 IoTDB 数据模型（优先级：type 指定 > properties 指定 > endpoint 查询参数 > 默认 TABLE）.
	 */
	public static IoTDBModel resolveModel(StorageConfig config) {
		if (config == null) {
			return IoTDBModel.TABLE;
		}
		String normalizedType = StorageType.normalize(config.getType());
		if (StorageType.IOTDB_TREE.equals(normalizedType)) {
			return IoTDBModel.TREE;
		}
		if (StorageType.IOTDB_TABLE.equals(normalizedType)) {
			return IoTDBModel.TABLE;
		}
		String propModel = config.getPropertyAsString(MODEL_PROPERTY,
				config.getPropertyAsString(IOTDB_MODEL_PROPERTY, null));
		if (propModel != null) {
			return parseModel(propModel);
		}
		String endpoint = config.getEndpoint();
		if (endpoint != null && endpoint.contains("?")) {
			String query = endpoint.substring(endpoint.indexOf('?') + 1);
			for (String param : query.split("&")) {
				int eqIdx = param.indexOf('=');
				if (eqIdx > 0) {
					String key = param.substring(0, eqIdx).trim().toLowerCase(Locale.ROOT);
					String val = param.substring(eqIdx + 1).trim();
					if (MODEL_PROPERTY.equals(key) || IOTDB_MODEL_PROPERTY.equals(key)) {
						return parseModel(val);
					}
				}
			}
		}
		return IoTDBModel.TABLE;
	}

	/**
	 * 解析节点地址列表，支持单节点（127.0.0.1:6667 或 127.0.0.1）与多节点（host1:6667,host2:6667）.
	 */
	public static List<String> resolveNodeUrls(StorageConfig config) {
		if (config == null || config.getEndpoint() == null || config.getEndpoint().isBlank()) {
			throw new BizException("B_Storage_EndpointEmpty", "IoTDB 连接地址不能为空");
		}
		String raw = config.getEndpoint().trim();
		int queryIdx = raw.indexOf('?');
		if (queryIdx >= 0) {
			raw = raw.substring(0, queryIdx);
		}
		if (raw.startsWith("iotdb://")) {
			raw = raw.substring("iotdb://".length());
		}
		int slashIdx = raw.indexOf('/');
		if (slashIdx >= 0) {
			raw = raw.substring(0, slashIdx);
		}
		List<String> nodeUrls = new ArrayList<>();
		for (String part : raw.split(",")) {
			String node = part.trim();
			if (node.isEmpty()) {
				continue;
			}
			if (!node.contains(":")) {
				node = node + ":" + DEFAULT_PORT;
			}
			nodeUrls.add(node);
		}
		if (nodeUrls.isEmpty()) {
			throw new BizException("B_Storage_EndpointEmpty", "未解析出有效的 IoTDB 节点地址");
		}
		return nodeUrls;
	}

	/**
	 * 规范化树模型数据库路径，确保以 root. 开头.
	 */
	public static String normalizeTreeDatabase(String dbName) {
		if (dbName == null || dbName.isBlank()) {
			return "root.default";
		}
		String trimmed = dbName.trim();
		if ("root".equals(trimmed) || trimmed.startsWith("root.")) {
			return trimmed;
		}
		return "root." + trimmed;
	}

	/**
	 * 拼接树模型设备路径（若 tableName 已包含 root. 则直接作为设备路径前缀）.
	 */
	public static String resolveTreeDevicePath(String dbName, String tableName, String deviceId) {
		String base;
		if (tableName != null && tableName.trim().startsWith("root.")) {
			base = tableName.trim();
		}
		else {
			String db = normalizeTreeDatabase(dbName);
			base = (tableName != null && !tableName.isBlank()) ? db + "." + tableName.trim() : db;
		}
		if (deviceId != null && !deviceId.isBlank()) {
			return base + "." + deviceId.trim();
		}
		return base;
	}

	private static IoTDBModel parseModel(String value) {
		String lower = value.trim().toLowerCase(Locale.ROOT);
		if ("tree".equals(lower)) {
			return IoTDBModel.TREE;
		}
		if ("table".equals(lower)) {
			return IoTDBModel.TABLE;
		}
		throw new BizException("B_Storage_InvalidIoTDBModel", "不支持的 IoTDB 数据模型 [" + value + "]，仅支持 table 或 tree");
	}

}
