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

package org.laokou.common.storage.doris;

import com.zaxxer.hikari.HikariConfig;
import org.laokou.common.i18n.common.exception.BizException;
import org.laokou.common.storage.jdbc.AbstractJdbcDialect;
import org.laokou.common.storage.model.AddColumnRequest;
import org.laokou.common.storage.model.ColumnDefinition;
import org.laokou.common.storage.model.ColumnRole;
import org.laokou.common.storage.model.ColumnType;
import org.laokou.common.storage.model.StorageConfig;
import org.laokou.common.storage.model.StorageType;
import org.laokou.common.storage.model.TableDefinition;
import org.laokou.common.storage.util.IdentifierValidator;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Apache Doris 存储方言实现：
 * <ul>
 * <li>通过 MySQL 协议（FE 默认端口 9030）执行 JDBC 连接、DDL 建表与动态扩列；</li>
 * <li>自动遵循 Doris OLAP 模型规范：Key 列（DUPLICATE KEY / UNIQUE KEY）自动前置排序，支持 HASH/RANDOM
 * 分桶、自动分区与副本数配置。</li>
 * </ul>
 *
 * @author laokou
 */
public class DorisDialect extends AbstractJdbcDialect {

	public static final int DEFAULT_QUERY_PORT = 9030;

	public static final int DEFAULT_HTTP_PORT = 8030;

	private static final String DRIVER_CLASS_NAME = "com.mysql.cj.jdbc.Driver";

	@Override
	public String getType() {
		return StorageType.DORIS;
	}

	@Override
	public String getDriverClassName(StorageConfig config) {
		return DRIVER_CLASS_NAME;
	}

	@Override
	public String buildJdbcUrl(StorageConfig config) {
		String endpoint = requireEndpoint(config);
		if (isFullJdbcUrl(endpoint)) {
			return endpoint;
		}
		String hostPort = stripQuery(endpoint);
		if (hostPort.toLowerCase(Locale.ROOT).startsWith("http://")) {
			hostPort = hostPort.substring("http://".length());
		}
		else if (hostPort.toLowerCase(Locale.ROOT).startsWith("https://")) {
			hostPort = hostPort.substring("https://".length());
		}
		int slashIdx = hostPort.indexOf('/');
		if (slashIdx >= 0) {
			hostPort = hostPort.substring(0, slashIdx);
		}
		hostPort = normalizeHostPortList(hostPort, DEFAULT_QUERY_PORT);
		String dbName = requireDbName(config);
		String timezone = resolveOption(config, "timezone", "Asia/Shanghai");
		return "jdbc:mysql://" + hostPort + "/" + dbName
				+ "?useUnicode=true&characterEncoding=utf8&useSSL=false&allowPublicKeyRetrieval=true"
				+ "&rewriteBatchedStatements=true&useServerPrepStmts=false&serverTimezone=" + timezone;
	}

	@Override
	public void configureHikari(HikariConfig hikariConfig, StorageConfig config) {
		hikariConfig.addDataSourceProperty("rewriteBatchedStatements", "true");
		hikariConfig.addDataSourceProperty("useServerPrepStmts", "false");
	}

	@Override
	public String getValidationQuery() {
		return "SELECT 1";
	}

	@Override
	public String quoteIdentifier(String identifier) {
		return "`" + identifier + "`";
	}

	@Override
	public String mapColumnType(ColumnDefinition column) {
		return switch (column.getType()) {
			case BOOLEAN -> "BOOLEAN";
			case TINYINT -> "TINYINT";
			case SMALLINT -> "SMALLINT";
			case INT -> "INT";
			case BIGINT -> "BIGINT";
			case FLOAT -> "FLOAT";
			case DOUBLE -> "DOUBLE";
			case DECIMAL -> "DECIMAL(" + resolveLength(column, DEFAULT_DECIMAL_PRECISION) + ", "
					+ resolveScale(column, DEFAULT_DECIMAL_SCALE) + ")";
			case VARCHAR -> "VARCHAR(" + resolveLength(column, DEFAULT_VARCHAR_LENGTH) + ")";
			case TEXT, BINARY -> "STRING";
			case TIMESTAMP -> "DATETIME(3)";
			case DATE -> "DATE";
			case JSON -> "JSON";
		};
	}

	@Override
	public List<String> buildCreateTableSql(TableDefinition table) {
		validateTableDefinition(table);
		List<ColumnDefinition> allColumns = requireNonEmptyColumns(table);
		Map<String, Object> tableProps = table.getEffectiveProperties();

		// Doris 严格要求 Key 列必须位于建表字段列表的最前面且顺序与 KEY(...) 一致
		List<ColumnDefinition> keyColumns = resolveKeyColumns(table, allColumns);
		String keyModel = resolveKeyModel(tableProps, allColumns);
		List<ColumnDefinition> orderedColumns = orderColumnsKeyFirst(allColumns, keyColumns);

		StringBuilder sql = new StringBuilder("CREATE TABLE ");
		if (table.isIfNotExists()) {
			sql.append("IF NOT EXISTS ");
		}
		sql.append(quoteIdentifier(table.getName().trim())).append(" (");
		Set<String> keyNameSet = new LinkedHashSet<>();
		for (ColumnDefinition keyCol : keyColumns) {
			keyNameSet.add(keyCol.getName().trim());
		}
		for (int i = 0; i < orderedColumns.size(); i++) {
			if (i > 0) {
				sql.append(", ");
			}
			ColumnDefinition col = orderedColumns.get(i);
			boolean forceNotNull = keyNameSet.contains(col.getName().trim())
					&& ("UNIQUE".equals(keyModel) || !col.isNullable());
			sql.append(buildColumnClause(col, forceNotNull));
		}
		sql.append(") ENGINE = OLAP");

		if (!keyColumns.isEmpty()) {
			List<String> quotedKeys = new ArrayList<>(keyColumns.size());
			for (ColumnDefinition keyCol : keyColumns) {
				quotedKeys.add(quoteIdentifier(keyCol.getName().trim()));
			}
			sql.append(" ").append(keyModel).append(" KEY(").append(String.join(", ", quotedKeys)).append(")");
		}

		if (table.getComment() != null && !table.getComment().isBlank()) {
			sql.append(" COMMENT '").append(IdentifierValidator.escapeSqlString(table.getComment())).append("'");
		}

		if (Boolean.TRUE.equals(tableProps.get("autoPartition"))) {
			String timeCol = table.resolveTimeColumn();
			if (timeCol != null && !timeCol.isBlank()) {
				String unit = resolveStringProp(tableProps, "partitionUnit", "day");
				sql.append(" AUTO PARTITION BY RANGE (date_trunc(")
					.append(quoteIdentifier(IdentifierValidator.requireIdentifier(timeCol, "时间字段")))
					.append(", '")
					.append(IdentifierValidator.escapeSqlString(unit))
					.append("')) ()");
			}
		}

		sql.append(" ").append(buildDistributionClause(table, keyColumns, tableProps));
		sql.append(" ").append(buildPropertiesClause(tableProps));
		return List.of(sql.toString());
	}

	@Override
	public List<String> buildAddColumnsSql(AddColumnRequest request) {
		validateAddColumnRequest(request);
		String safeTable = quoteIdentifier(request.getTableName().trim());
		List<String> statements = new ArrayList<>(request.getColumns().size());
		for (ColumnDefinition col : request.getColumns()) {
			statements.add("ALTER TABLE " + safeTable + " ADD COLUMN " + buildColumnClause(col, false));
		}
		return statements;
	}

	/**
	 * 解析 endpoint 查询参数（如 ?httpPort=8030&replicationNum=1&writeMode=stream_load）.
	 */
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

	public static boolean isValidKeyColumnType(ColumnType type) {
		if (type == null) {
			return false;
		}
		return switch (type) {
			case BOOLEAN, TINYINT, SMALLINT, INT, BIGINT, DECIMAL, VARCHAR, TIMESTAMP, DATE -> true;
			default -> false;
		};
	}

	private String buildColumnClause(ColumnDefinition col, boolean forceNotNull) {
		StringBuilder sb = new StringBuilder();
		sb.append(quoteIdentifier(col.getName().trim())).append(" ").append(mapColumnType(col));
		if (forceNotNull || !col.isNullable() || col.isPrimaryKey()) {
			sb.append(" NOT NULL");
		}
		else {
			sb.append(" NULL");
		}
		sb.append(formatDefaultClause(col));
		if (col.getComment() != null && !col.getComment().isBlank()) {
			sb.append(" COMMENT '").append(IdentifierValidator.escapeSqlString(col.getComment())).append("'");
		}
		return sb.toString();
	}

	private String resolveKeyModel(Map<String, Object> tableProps, List<ColumnDefinition> allColumns) {
		String explicit = resolveStringProp(tableProps, "keyModel", null);
		if (explicit != null) {
			String upper = explicit.toUpperCase(Locale.ROOT);
			if ("DUPLICATE".equals(upper) || "UNIQUE".equals(upper) || "AGGREGATE".equals(upper)) {
				return upper;
			}
			throw new BizException("B_Storage_InvalidDorisKeyModel",
					"不支持的 Doris 数据模型 [" + explicit + "]，仅支持 DUPLICATE / UNIQUE / AGGREGATE");
		}
		for (ColumnDefinition col : allColumns) {
			if (col.isPrimaryKey()) {
				return "UNIQUE";
			}
		}
		return "DUPLICATE";
	}

	private List<ColumnDefinition> resolveKeyColumns(TableDefinition table, List<ColumnDefinition> allColumns) {
		List<ColumnDefinition> keys = new ArrayList<>();
		Set<String> seen = new LinkedHashSet<>();
		// 1. 显式主键优先
		for (ColumnDefinition col : allColumns) {
			if (col.isPrimaryKey() && isValidKeyColumnType(col.getType()) && seen.add(col.getName().trim())) {
				keys.add(col);
			}
		}
		if (!keys.isEmpty()) {
			return keys;
		}
		// 2. 时序/IoT 场景：时间列 + TAG 列
		String timeCol = table.resolveTimeColumn();
		if (timeCol != null && !timeCol.isBlank()) {
			for (ColumnDefinition col : allColumns) {
				if (timeCol.trim().equals(col.getName().trim()) && isValidKeyColumnType(col.getType())
						&& seen.add(col.getName().trim())) {
					keys.add(col);
				}
			}
		}
		for (ColumnDefinition tag : table.getEffectiveTags()) {
			if (isValidKeyColumnType(tag.getType()) && seen.add(tag.getName().trim())) {
				keys.add(tag);
			}
		}
		if (!keys.isEmpty()) {
			return keys;
		}
		// 3. 回退选取首个合法标量列
		for (ColumnDefinition col : allColumns) {
			if (isValidKeyColumnType(col.getType())) {
				keys.add(col);
				break;
			}
		}
		return keys;
	}

	private List<ColumnDefinition> orderColumnsKeyFirst(List<ColumnDefinition> allColumns,
			List<ColumnDefinition> keyColumns) {
		List<ColumnDefinition> ordered = new ArrayList<>(allColumns.size());
		Set<String> added = new LinkedHashSet<>();
		for (ColumnDefinition keyCol : keyColumns) {
			if (added.add(keyCol.getName().trim())) {
				ordered.add(keyCol);
			}
		}
		for (ColumnDefinition col : allColumns) {
			if (added.add(col.getName().trim())) {
				ordered.add(col);
			}
		}
		return ordered;
	}

	private String buildDistributionClause(TableDefinition table, List<ColumnDefinition> keyColumns,
			Map<String, Object> tableProps) {
		String bucketsSpec = resolveBucketsSpec(tableProps);
		Object hashKeysObj = tableProps.get("hashKeys");
		if (hashKeysObj != null && !String.valueOf(hashKeysObj).isBlank()) {
			List<String> quoted = new ArrayList<>();
			for (String col : String.valueOf(hashKeysObj).split(",")) {
				String trimmed = col.trim();
				if (!trimmed.isEmpty()) {
					quoted.add(quoteIdentifier(IdentifierValidator.requireIdentifier(trimmed, "分桶键")));
				}
			}
			if (!quoted.isEmpty()) {
				return "DISTRIBUTED BY HASH(" + String.join(", ", quoted) + ") BUCKETS " + bucketsSpec;
			}
		}
		List<ColumnDefinition> tags = table.getEffectiveTags();
		for (ColumnDefinition tag : tags) {
			if (isValidKeyColumnType(tag.getType())) {
				return "DISTRIBUTED BY HASH(" + quoteIdentifier(tag.getName().trim()) + ") BUCKETS " + bucketsSpec;
			}
		}
		for (ColumnDefinition keyCol : keyColumns) {
			if (keyCol.getEffectiveRole() != ColumnRole.TIME && isValidKeyColumnType(keyCol.getType())) {
				return "DISTRIBUTED BY HASH(" + quoteIdentifier(keyCol.getName().trim()) + ") BUCKETS " + bucketsSpec;
			}
		}
		if (!keyColumns.isEmpty()) {
			return "DISTRIBUTED BY HASH(" + quoteIdentifier(keyColumns.get(0).getName().trim()) + ") BUCKETS "
					+ bucketsSpec;
		}
		return "DISTRIBUTED BY RANDOM BUCKETS " + bucketsSpec;
	}

	private String resolveBucketsSpec(Map<String, Object> tableProps) {
		Object bucketsObj = tableProps.get("buckets");
		if (bucketsObj != null) {
			String raw = String.valueOf(bucketsObj).trim();
			if ("auto".equalsIgnoreCase(raw)) {
				return "AUTO";
			}
			try {
				int val = Integer.parseInt(raw);
				if (val > 0) {
					return String.valueOf(val);
				}
			}
			catch (NumberFormatException ignored) {
				// fallback to AUTO
			}
		}
		return "AUTO";
	}

	private String buildPropertiesClause(Map<String, Object> tableProps) {
		String replicationAllocation = resolveStringProp(tableProps, "replicationAllocation", null);
		if (replicationAllocation != null) {
			return "PROPERTIES (\"replication_allocation\" = \""
					+ IdentifierValidator.escapeSqlString(replicationAllocation) + "\")";
		}
		int replicationNum = 1;
		Object repObj = tableProps.get("replicationNum");
		if (repObj != null) {
			try {
				replicationNum = Math.max(1, Integer.parseInt(String.valueOf(repObj).trim()));
			}
			catch (NumberFormatException ignored) {
				replicationNum = 1;
			}
		}
		return "PROPERTIES (\"replication_num\" = \"" + replicationNum + "\")";
	}

	private static String stripQuery(String endpoint) {
		int queryIdx = endpoint.indexOf('?');
		return queryIdx >= 0 ? endpoint.substring(0, queryIdx).trim() : endpoint.trim();
	}

	private static String normalizeHostPortList(String rawHosts, int defaultPort) {
		List<String> normalized = new ArrayList<>();
		for (String part : rawHosts.split(",")) {
			String item = part.trim();
			if (item.isEmpty()) {
				continue;
			}
			if (!item.contains(":")) {
				item = item + ":" + defaultPort;
			}
			normalized.add(item);
		}
		if (normalized.isEmpty()) {
			throw new BizException("B_Storage_EndpointEmpty", "未解析出有效的 Doris FE 地址");
		}
		return String.join(",", normalized);
	}

	private static String resolveStringProp(Map<String, Object> props, String key, String defaultValue) {
		if (props == null) {
			return defaultValue;
		}
		Object val = props.get(key);
		if (val == null) {
			return defaultValue;
		}
		String str = String.valueOf(val).trim();
		return str.isEmpty() ? defaultValue : str;
	}

}
