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

package org.laokou.common.storage.tdengine;

import org.laokou.common.storage.core.model.ColumnDefinition;
import org.laokou.common.storage.core.model.ColumnRole;
import org.laokou.common.storage.core.model.ColumnType;
import org.laokou.common.storage.core.model.StorageConfig;
import org.laokou.common.storage.core.model.StorageType;
import org.laokou.common.storage.core.model.TableDefinition;
import org.laokou.common.storage.jdbc.AbstractJdbcDialect;

import java.util.Collections;
import java.util.List;

/**
 * TDengine 存储方言实现，原生支持超级表（STABLE）、子表（USING TAGS）、普通表以及动态增加列与 TAG.
 *
 * @author laokou
 */
public class TDengineDialect extends AbstractJdbcDialect {

	@Override
	public StorageType getType() {
		return StorageType.TDENGINE;
	}

	@Override
	public String getDriverClassName(StorageConfig config) {
		return "com.taosdata.jdbc.ws.WebSocketDriver";
	}

	@Override
	public String buildJdbcUrl(StorageConfig config) {
		return String.format("jdbc:TAOS-WS://%s/%s?varcharAsString=true&batchErrorIgnore=true&timezone=Asia/Shanghai",
				config.getEndpoint(), config.getDbName());
	}

	@Override
	public String getValidationQuery() {
		return "SELECT server_status()";
	}

	@Override
	public String mapColumnType(ColumnDefinition column) {
		return switch (column.getType()) {
			case TIMESTAMP -> "TIMESTAMP";
			case BOOLEAN -> "BOOL";
			case VARCHAR -> String.format("VARCHAR(%d)", column.getLength());
			case NCHAR, TEXT -> String.format("NCHAR(%d)", column.getLength());
			case INT -> "INT";
			case BIGINT -> "BIGINT";
			case FLOAT -> "FLOAT";
			case DOUBLE -> "DOUBLE";
			case DECIMAL -> String.format("DECIMAL(%d,%d)", column.getLength(), column.getScale());
		};
	}

	@Override
	public String quoteIdentifier(String identifier) {
		return String.format("`%s`", identifier);
	}

	@Override
	public List<String> buildCreateTableSql(TableDefinition table) {
		return switch (table.getTableType()) {
			case STABLE -> Collections.singletonList(buildCreateSuperTableSql(table));
		};
	}

	private String buildCreateSuperTableSql(TableDefinition table) {
		StringBuilder sql = new StringBuilder("CREATE STABLE IF NOT EXISTS ");
		sql.append(quoteIdentifier(table.getName().trim())).append(" (");
		List<ColumnDefinition> columns = assembleColumns(table);
		appendColumns(sql, columns);
		sql.append(") TAGS (");
		appendColumns(sql, table.getTags());
		sql.append(")");
		sql.append(" COMMENT '").append(table.getComment()).append("'");
		return sql.toString();
	}

	private List<ColumnDefinition> assembleColumns(TableDefinition table) {
		List<ColumnDefinition> columns = table.getColumns();
		columns.addFirst(
				ColumnDefinition.builder().name("ts").type(ColumnType.TIMESTAMP).role(ColumnRole.TIMESTAMP).build());
		return columns;
	}

	private void appendColumns(StringBuilder sql, List<ColumnDefinition> columns) {
		for (int i = 0; i < columns.size(); i++) {
			if (i > 0) {
				sql.append(", ");
			}
			ColumnDefinition col = columns.get(i);
			sql.append(quoteIdentifier(col.getName().trim())).append(" ").append(mapColumnType(col));
		}
	}

}
