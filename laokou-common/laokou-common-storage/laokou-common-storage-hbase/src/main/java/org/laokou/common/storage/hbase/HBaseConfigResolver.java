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

package org.laokou.common.storage.hbase;

import org.apache.hadoop.hbase.TableName;
import org.apache.hadoop.hbase.io.compress.Compression;
import org.apache.hadoop.hbase.util.Bytes;
import org.laokou.common.i18n.common.exception.BizException;
import org.laokou.common.storage.model.StorageConfig;
import org.laokou.common.storage.model.TableDefinition;
import org.laokou.common.storage.util.IdentifierValidator;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * HBase 配置解析器：负责解析 ZooKeeper / MasterRegistry 节点地址、Namespace 与表名、列族、预分区盐桶数、压缩算法与写入缓冲参数.
 *
 * @author laokou
 */
public final class HBaseConfigResolver {

	public static final int DEFAULT_ZK_PORT = 2181;

	public static final int DEFAULT_MASTER_PORT = 16000;

	public static final String DEFAULT_ZNODE_PARENT = "/hbase";

	public static final String DEFAULT_COLUMN_FAMILY = "d";

	public static final String DEFAULT_TAG_COLUMN_FAMILY = "t";

	public static final long DEFAULT_WRITE_BUFFER_SIZE_BYTES = 4L * 1024L * 1024L;

	public static final int DEFAULT_RPC_TIMEOUT_MS = 30000;

	public static final int DEFAULT_OPERATION_TIMEOUT_MS = 60000;

	public static final int MAX_SALT_BUCKETS = 256;

	private HBaseConfigResolver() {
	}

	/**
	 * 解析 ZooKeeper Quorum 与客户端端口（支持 {@code zk1:2181,zk2:2181}、{@code zk1,zk2}、
	 * {@code hbase://zk1:2181/hbase} 及查询参数）.
	 */
	public static ZooKeeperEndpoint resolveZooKeeperEndpoint(StorageConfig config) {
		if (config == null || config.getEndpoint() == null || config.getEndpoint().isBlank()) {
			throw new BizException("B_Storage_EndpointEmpty", "HBase 连接地址不能为空");
		}
		String raw = stripSchemeAndQuery(config.getEndpoint());
		String pathZnode = null;
		int slashIdx = raw.indexOf('/');
		if (slashIdx >= 0) {
			pathZnode = raw.substring(slashIdx).trim();
			raw = raw.substring(0, slashIdx);
		}
		List<String> hosts = new ArrayList<>();
		Integer resolvedPort = null;
		boolean mixedPorts = false;
		List<String> hostPorts = new ArrayList<>();
		for (String part : raw.split(",")) {
			String item = part.trim();
			if (item.isEmpty()) {
				continue;
			}
			int colonIdx = item.lastIndexOf(':');
			if (colonIdx > 0 && colonIdx < item.length() - 1) {
				String host = item.substring(0, colonIdx).trim();
				int port = parsePort(item.substring(colonIdx + 1).trim(), DEFAULT_ZK_PORT);
				if (resolvedPort == null) {
					resolvedPort = port;
				}
				else if (resolvedPort != port) {
					mixedPorts = true;
				}
				hosts.add(host);
				hostPorts.add(host + ":" + port);
			}
			else {
				hosts.add(item);
				hostPorts.add(item + ":" + DEFAULT_ZK_PORT);
			}
		}
		if (hosts.isEmpty()) {
			throw new BizException("B_Storage_EndpointEmpty", "未解析出有效的 HBase ZooKeeper 地址");
		}
		int clientPort = resolvedPort != null ? resolvedPort : resolveIntOption(config, "clientPort", DEFAULT_ZK_PORT);
		String quorum = mixedPorts ? String.join(",", hostPorts) : String.join(",", hosts);
		String znode = resolveOption(config, "znode",
				resolveOption(config, "znodeParent",
						(pathZnode != null && !pathZnode.isBlank() && !"/".equals(pathZnode)) ? pathZnode
								: DEFAULT_ZNODE_PARENT));
		return new ZooKeeperEndpoint(quorum, clientPort, znode);
	}

	/**
	 * 解析 HBase Master RPC 注册中心地址（当 {@code registry=master} 时使用，默认端口 16000）.
	 */
	public static String resolveMasterAddresses(StorageConfig config) {
		String explicit = resolveOption(config, "masters", resolveOption(config, "hbase.masters", null));
		String raw = explicit != null ? explicit : stripSchemeAndQuery(config.getEndpoint());
		int slashIdx = raw.indexOf('/');
		if (slashIdx >= 0) {
			raw = raw.substring(0, slashIdx);
		}
		List<String> masters = new ArrayList<>();
		for (String part : raw.split(",")) {
			String item = part.trim();
			if (item.isEmpty()) {
				continue;
			}
			if (!item.contains(":")) {
				item = item + ":" + DEFAULT_MASTER_PORT;
			}
			masters.add(item);
		}
		if (masters.isEmpty()) {
			throw new BizException("B_Storage_EndpointEmpty", "未解析出有效的 HBase Master 地址");
		}
		return String.join(",", masters);
	}

	public static boolean isMasterRegistry(StorageConfig config) {
		String registry = resolveOption(config, "registry", "zookeeper");
		return "master".equalsIgnoreCase(registry) || "rpc".equalsIgnoreCase(registry);
	}

	/**
	 * 解析 HBase {@link TableName}（支持 {@code namespace:table} 显式语法，否则以
	 * {@code config.dbName} 作为 Namespace）.
	 */
	public static TableName resolveTableName(StorageConfig config, String rawTableName) {
		if (rawTableName == null || rawTableName.isBlank()) {
			throw new BizException("B_Storage_InvalidIdentifier", "HBase 表名不能为空");
		}
		String trimmed = rawTableName.trim();
		int colonIdx = trimmed.indexOf(':');
		if (colonIdx > 0 && colonIdx < trimmed.length() - 1) {
			String ns = IdentifierValidator.requireIdentifier(trimmed.substring(0, colonIdx), "HBase 命名空间");
			String qualifier = IdentifierValidator.requireIdentifier(trimmed.substring(colonIdx + 1), "HBase 表名");
			return TableName.valueOf(ns, qualifier);
		}
		String qualifier = IdentifierValidator.requireIdentifier(trimmed, "HBase 表名");
		String namespace = resolveNamespace(config);
		if (namespace != null && !namespace.isBlank() && !"default".equalsIgnoreCase(namespace)) {
			return TableName.valueOf(namespace, qualifier);
		}
		return TableName.valueOf(qualifier);
	}

	public static String resolveNamespace(StorageConfig config) {
		String ns = resolveOption(config, "namespace", null);
		if (ns != null && !ns.isBlank()) {
			return IdentifierValidator.requireIdentifier(ns, "HBase 命名空间");
		}
		if (config != null && config.getDbName() != null && !config.getDbName().isBlank()) {
			return IdentifierValidator.requireIdentifier(config.getDbName(), "HBase 命名空间");
		}
		return null;
	}

	public static String resolveDefaultColumnFamily(StorageConfig config, Map<String, Object> extraProps) {
		if (extraProps != null && extraProps.get("columnFamily") != null) {
			String cf = String.valueOf(extraProps.get("columnFamily")).trim();
			if (!cf.isEmpty()) {
				return IdentifierValidator.requireIdentifier(cf, "HBase 列族名");
			}
		}
		return IdentifierValidator.requireIdentifier(resolveOption(config, "columnFamily",
				resolveOption(config, "defaultColumnFamily", DEFAULT_COLUMN_FAMILY)), "HBase 列族名");
	}

	public static String resolveTagColumnFamily(StorageConfig config, Map<String, Object> extraProps) {
		if (extraProps != null && extraProps.get("tagColumnFamily") != null) {
			String cf = String.valueOf(extraProps.get("tagColumnFamily")).trim();
			if (!cf.isEmpty()) {
				return IdentifierValidator.requireIdentifier(cf, "HBase 标签列族名");
			}
		}
		return IdentifierValidator
			.requireIdentifier(resolveOption(config, "tagColumnFamily", DEFAULT_TAG_COLUMN_FAMILY), "HBase 标签列族名");
	}

	public static boolean isSeparateTagFamily(StorageConfig config, Map<String, Object> extraProps) {
		if (extraProps != null && extraProps.get("separateTagFamily") != null) {
			return Boolean.parseBoolean(String.valueOf(extraProps.get("separateTagFamily")).trim());
		}
		return resolveBooleanOption(config, "separateTagFamily", false);
	}

	/**
	 * 解析建表所需的全部列族名称集合（去重且保序）.
	 */
	public static List<String> resolveColumnFamilies(TableDefinition table, StorageConfig config) {
		Map<String, Object> tableProps = table != null ? table.getEffectiveProperties() : Map.of();
		Set<String> families = new LinkedHashSet<>();
		Object explicitCfs = tableProps.get("columnFamilies");
		if (explicitCfs instanceof Collection<?> coll) {
			for (Object item : coll) {
				if (item != null && !String.valueOf(item).isBlank()) {
					families.add(IdentifierValidator.requireIdentifier(String.valueOf(item), "HBase 列族名"));
				}
			}
		}
		else if (explicitCfs != null && !String.valueOf(explicitCfs).isBlank()) {
			for (String cf : String.valueOf(explicitCfs).split(",")) {
				if (!cf.isBlank()) {
					families.add(IdentifierValidator.requireIdentifier(cf, "HBase 列族名"));
				}
			}
		}
		if (families.isEmpty()) {
			families.add(resolveDefaultColumnFamily(config, tableProps));
		}
		if (isSeparateTagFamily(config, tableProps)) {
			families.add(resolveTagColumnFamily(config, tableProps));
		}
		// 识别字段名中的 cf:qualifier 前缀
		if (table != null) {
			for (org.laokou.common.storage.model.ColumnDefinition col : table.getAllColumns()) {
				if (col != null && col.getName() != null) {
					int colonIdx = col.getName().indexOf(':');
					if (colonIdx > 0) {
						families.add(IdentifierValidator.requireIdentifier(col.getName().substring(0, colonIdx),
								"HBase 列族名"));
					}
				}
			}
		}
		return new ArrayList<>(families);
	}

	/**
	 * 解析预分区盐桶数（0 表示不加盐预分区；大于 1 时自动生成预分区 splitKeys 并在 RowKey 前拼接两位十六进制盐值消除写热点）.
	 */
	public static int resolveSaltBuckets(StorageConfig config, Map<String, Object> extraProps) {
		int raw = 0;
		if (extraProps != null && extraProps.get("saltBuckets") != null) {
			Object val = extraProps.get("saltBuckets");
			raw = val instanceof Number n ? n.intValue() : parseIntOrDefault(String.valueOf(val), 0);
		}
		else {
			raw = resolveIntOption(config, "saltBuckets", 0);
		}
		if (raw <= 1) {
			return 0;
		}
		return Math.min(raw, MAX_SALT_BUCKETS);
	}

	/**
	 * 生成与两位十六进制盐值前缀 {@code 00_ .. (saltBuckets-1)_} 对应的预分区 Split Keys.
	 */
	public static byte[][] buildSaltSplitKeys(int saltBuckets) {
		if (saltBuckets <= 1) {
			return null;
		}
		int count = Math.min(saltBuckets, MAX_SALT_BUCKETS);
		byte[][] splitKeys = new byte[count - 1][];
		for (int i = 1; i < count; i++) {
			splitKeys[i - 1] = Bytes.toBytes(String.format(Locale.ROOT, "%02x_", i));
		}
		return splitKeys;
	}

	public static Compression.Algorithm resolveCompression(StorageConfig config, Map<String, Object> extraProps) {
		Object val = extraProps != null ? extraProps.get("compression") : null;
		String raw = val != null ? String.valueOf(val).trim() : resolveOption(config, "compression", "NONE");
		if (raw == null || raw.isBlank()) {
			return Compression.Algorithm.NONE;
		}
		return switch (raw.trim().toUpperCase(Locale.ROOT)) {
			case "SNAPPY" -> Compression.Algorithm.SNAPPY;
			case "GZ", "GZIP" -> Compression.Algorithm.GZ;
			case "LZ4" -> Compression.Algorithm.LZ4;
			case "ZSTD" -> Compression.Algorithm.ZSTD;
			default -> Compression.Algorithm.NONE;
		};
	}

	public static int resolveMaxVersions(StorageConfig config, Map<String, Object> extraProps) {
		if (extraProps != null && extraProps.get("maxVersions") != null) {
			Object val = extraProps.get("maxVersions");
			return Math.max(1, val instanceof Number n ? n.intValue() : parseIntOrDefault(String.valueOf(val), 1));
		}
		return Math.max(1, resolveIntOption(config, "maxVersions", 1));
	}

	public static int resolveTtlSeconds(StorageConfig config, Map<String, Object> extraProps) {
		if (extraProps != null && extraProps.get("ttl") != null) {
			Object val = extraProps.get("ttl");
			return Math.max(0, val instanceof Number n ? n.intValue() : parseIntOrDefault(String.valueOf(val), 0));
		}
		return Math.max(0, resolveIntOption(config, "ttl", resolveIntOption(config, "timeToLiveSeconds", 0)));
	}

	public static long resolveWriteBufferSizeBytes(StorageConfig config, Map<String, Object> extraProps) {
		if (extraProps != null && extraProps.get("writeBufferSizeBytes") != null) {
			Object val = extraProps.get("writeBufferSizeBytes");
			long parsed = val instanceof Number n ? n.longValue()
					: parseLongOrDefault(String.valueOf(val), DEFAULT_WRITE_BUFFER_SIZE_BYTES);
			return Math.max(64L * 1024L, parsed);
		}
		return Math.max(64L * 1024L,
				resolveLongOption(config, "writeBufferSizeBytes", DEFAULT_WRITE_BUFFER_SIZE_BYTES));
	}

	public static boolean resolveSkipWal(StorageConfig config, Map<String, Object> extraProps) {
		if (extraProps != null && extraProps.get("skipWal") != null) {
			return Boolean.parseBoolean(String.valueOf(extraProps.get("skipWal")).trim());
		}
		return resolveBooleanOption(config, "skipWal", false);
	}

	public static boolean resolveReverseTimestamp(StorageConfig config, Map<String, Object> extraProps) {
		if (extraProps != null && extraProps.get("reverseTimestamp") != null) {
			return Boolean.parseBoolean(String.valueOf(extraProps.get("reverseTimestamp")).trim());
		}
		return resolveBooleanOption(config, "reverseTimestamp", true);
	}

	public static String resolveValueEncoding(StorageConfig config, Map<String, Object> extraProps) {
		if (extraProps != null && extraProps.get("valueEncoding") != null) {
			String enc = String.valueOf(extraProps.get("valueEncoding")).trim();
			if (!enc.isEmpty()) {
				return enc.toLowerCase(Locale.ROOT);
			}
		}
		return resolveOption(config, "valueEncoding", "string").toLowerCase(Locale.ROOT);
	}

	public static Map<String, String> resolveQueryParams(String endpoint) {
		if (endpoint == null || !endpoint.contains("?")) {
			return Map.of();
		}
		Map<String, String> params = new LinkedHashMap<>();
		String query = endpoint.substring(endpoint.indexOf('?') + 1);
		for (String pair : query.split("&")) {
			if (pair.isBlank()) {
				continue;
			}
			int eqIdx = pair.indexOf('=');
			if (eqIdx > 0) {
				String key = URLDecoder.decode(pair.substring(0, eqIdx).trim(), StandardCharsets.UTF_8);
				String val = URLDecoder.decode(pair.substring(eqIdx + 1).trim(), StandardCharsets.UTF_8);
				if (!key.isEmpty() && !val.isEmpty()) {
					params.put(key, val);
				}
			}
		}
		return params;
	}

	public static String resolveOption(StorageConfig config, String key, String defaultValue) {
		if (config == null) {
			return defaultValue;
		}
		String propVal = config.getPropertyAsString(key, null);
		if (propVal != null) {
			return propVal;
		}
		String queryVal = resolveQueryParams(config.getEndpoint()).get(key);
		if (queryVal != null && !queryVal.isBlank()) {
			return queryVal.trim();
		}
		return defaultValue;
	}

	public static boolean resolveBooleanOption(StorageConfig config, String key, boolean defaultValue) {
		String val = resolveOption(config, key, null);
		return val != null ? Boolean.parseBoolean(val) : defaultValue;
	}

	public static int resolveIntOption(StorageConfig config, String key, int defaultValue) {
		String val = resolveOption(config, key, null);
		return val != null ? parseIntOrDefault(val, defaultValue) : defaultValue;
	}

	public static long resolveLongOption(StorageConfig config, String key, long defaultValue) {
		String val = resolveOption(config, key, null);
		return val != null ? parseLongOrDefault(val, defaultValue) : defaultValue;
	}

	private static String stripSchemeAndQuery(String endpoint) {
		String raw = endpoint.trim();
		int queryIdx = raw.indexOf('?');
		if (queryIdx >= 0) {
			raw = raw.substring(0, queryIdx);
		}
		String lower = raw.toLowerCase(Locale.ROOT);
		if (lower.startsWith("hbase://")) {
			raw = raw.substring("hbase://".length());
		}
		else if (lower.startsWith("zk://")) {
			raw = raw.substring("zk://".length());
		}
		return raw.trim();
	}

	private static int parsePort(String raw, int defaultPort) {
		int port = parseIntOrDefault(raw, defaultPort);
		return (port > 0 && port <= 65535) ? port : defaultPort;
	}

	private static int parseIntOrDefault(String raw, int defaultValue) {
		try {
			return Integer.parseInt(raw.trim());
		}
		catch (NumberFormatException ex) {
			return defaultValue;
		}
	}

	private static long parseLongOrDefault(String raw, long defaultValue) {
		try {
			return Long.parseLong(raw.trim());
		}
		catch (NumberFormatException ex) {
			return defaultValue;
		}
	}

	public record ZooKeeperEndpoint(String quorum, int clientPort, String znodeParent) {
	}

}
