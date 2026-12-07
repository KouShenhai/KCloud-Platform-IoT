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
import org.laokou.common.storage.model.AddColumnRequest;
import org.laokou.common.storage.model.ColumnDefinition;
import org.laokou.common.storage.model.ColumnRole;
import org.laokou.common.storage.model.ColumnType;
import org.laokou.common.storage.model.TableDefinition;
import org.laokou.common.storage.util.IdentifierValidator;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * IoTDB 2.x 表模型（Table Model）DDL SQL 构建器.
 *
 * @author laokou
 */
public final class IoTDBTableSqlBuilder {

	private static final String DEFAULT_TIME_COLUMN = "time";

	private IoTDBTableSqlBuilder() {
	}

	public static String quoteIdentifier(String identifier) {
		return "\"" + identifier + "\"";
	}

	public static String buildCreateDatabaseSql(String dbName) {
		String safeDb = IdentifierValidator.requireIdentifier(dbName, "数据库名");
		return "CREATE DATABASE IF NOT EXISTS " + quoteIdentifier(safeDb);
	}

	public static String buildUseDatabaseSql(String dbName) {
		String safeDb = IdentifierValidator.requireIdentifier(dbName, "数据库名");
		return "USE " + quoteIdentifier(safeDb);
	}

	public static String mapTableSqlType(ColumnType type, ColumnRole role) {
		if (role == ColumnRole.TIME) {
			return "TIMESTAMP";
		}
		// IoTDB 2.x 表模型要求 TAG 与 ATTRIBUTE 列必须为 STRING 类型
		if (role == ColumnRole.TAG || role == ColumnRole.ATTRIBUTE) {
			return "STRING";
		}
		if (type == null) {
			throw new BizException("B_Storage_ColumnTypeNull", "字段类型不能为空");
		}
		return switch (type) {
			case BOOLEAN -> "BOOLEAN";
			case TINYINT, SMALLINT, INT -> "INT32";
			case BIGINT -> "INT64";
			case FLOAT -> "FLOAT";
			case DOUBLE, DECIMAL -> "DOUBLE";
			case VARCHAR, JSON -> "STRING";
			case TEXT -> "TEXT";
			case TIMESTAMP -> "TIMESTAMP";
			case DATE -> "DATE";
			case BINARY -> "BLOB";
		};
	}

	public static String buildCreateTableSql(TableDefinition table) {
		if (table == null) {
			throw new BizException("B_Storage_TableNull", "表定义不能为空");
		}
		String safeTable = quoteIdentifier(IdentifierValidator.requireIdentifier(table.getName(), "表名"));
		List<ColumnDefinition> tags = table.getEffectiveTags();
		List<ColumnDefinition> metrics = table.getMetricColumns();
		if (tags.isEmpty() && metrics.isEmpty()) {
			throw new BizException("B_Storage_ColumnsEmpty", "建表字段列表不能为空");
		}

		String explicitTimeCol = table.resolveTimeColumn();
		String timeColName = (explicitTimeCol != null && !explicitTimeCol.isBlank())
				? IdentifierValidator.requireIdentifier(explicitTimeCol, "时间列名") : DEFAULT_TIME_COLUMN;

		List<String> colDefs = new ArrayList<>();
		Set<String> seen = new LinkedHashSet<>();

		// 1. 时间列（IoTDB 表模型必有且仅有一个 TIME 列）
		colDefs.add(quoteIdentifier(timeColName) + " TIMESTAMP TIME");
		seen.add(timeColName.toLowerCase(Locale.ROOT));

		// 2. TAG 列
		for (ColumnDefinition tag : tags) {
			String name = IdentifierValidator.requireIdentifier(tag.getName(), "TAG名");
			if (seen.add(name.toLowerCase(Locale.ROOT))) {
				colDefs.add(buildColumnClause(name, tag.getType(), ColumnRole.TAG, tag.getComment()));
			}
		}

		// 3. ATTRIBUTE 与 FIELD 列
		for (ColumnDefinition col : metrics) {
			String name = IdentifierValidator.requireIdentifier(col.getName(), "字段名");
			ColumnRole role = col.getEffectiveRole();
			if (role == ColumnRole.TIME || !seen.add(name.toLowerCase(Locale.ROOT))) {
				continue;
			}
			ColumnRole effectiveRole = role == ColumnRole.ATTRIBUTE ? ColumnRole.ATTRIBUTE : ColumnRole.FIELD;
			colDefs.add(buildColumnClause(name, col.getType(), effectiveRole, col.getComment()));
		}

		StringBuilder sql = new StringBuilder("CREATE TABLE ");
		if (table.isIfNotExists()) {
			sql.append("IF NOT EXISTS ");
		}
		sql.append(safeTable).append(" (").append(String.join(", ", colDefs)).append(")");
		if (table.getComment() != null && !table.getComment().isBlank()) {
			sql.append(" COMMENT '").append(IdentifierValidator.escapeSqlString(table.getComment())).append("'");
		}
		Object ttlObj = table.getEffectiveProperties().get("ttl");
		if (ttlObj != null && !String.valueOf(ttlObj).isBlank()) {
			String ttlStr = String.valueOf(ttlObj).trim();
			if (!ttlStr.matches("^(INF|\\d+)$")) {
				throw new BizException("B_Storage_InvalidTtl", "非法的 IoTDB TTL 配置：" + ttlStr);
			}
			sql.append(" WITH (TTL=").append(ttlStr).append(")");
		}
		return sql.toString();
	}

	public static List<String> buildAddColumnsSql(AddColumnRequest request) {
		if (request == null) {
			throw new BizException("B_Storage_AddColumnRequestNull", "增加字段请求不能为空");
		}
		String safeTable = quoteIdentifier(IdentifierValidator.requireIdentifier(request.getTableName(), "表名"));
		if (request.getColumns() == null || request.getColumns().isEmpty()) {
			throw new BizException("B_Storage_ColumnsEmpty", "待增加的字段列表不能为空");
		}
		List<String> statements = new ArrayList<>();
		for (ColumnDefinition col : request.getColumns()) {
			if (col == null) {
				throw new BizException("B_Storage_ColumnNull", "字段定义不能为空");
			}
			String name = IdentifierValidator.requireIdentifier(col.getName(), "字段名");
			ColumnRole role = col.getEffectiveRole();
			if (role == ColumnRole.TIME) {
				throw new BizException("B_Storage_InvalidColumnRole", "IoTDB 表模型不支持动态新增 TIME 列");
			}
			StringBuilder sql = new StringBuilder("ALTER TABLE ").append(safeTable).append(" ADD COLUMN ");
			if (request.isIfNotExists()) {
				sql.append("IF NOT EXISTS ");
			}
			sql.append(buildColumnClause(name, col.getType(), role, col.getComment()));
			statements.add(sql.toString());
		}
		return statements;
	}

	private static String buildColumnClause(String name, ColumnType type, ColumnRole role, String comment) {
		String sqlType = mapTableSqlType(type, role);
		String category = switch (role) {
			case TAG -> "TAG";
			case ATTRIBUTE -> "ATTRIBUTE";
			default -> "FIELD";
		};
		StringBuilder sb = new StringBuilder(quoteIdentifier(name)).append(" ")
			.append(sqlType)
			.append(" ")
			.append(category);
		if (comment != null && !comment.isBlank()) {
			sb.append(" COMMENT '").append(IdentifierValidator.escapeSqlString(comment)).append("'");
		}
		return sb.toString();
	}

}
