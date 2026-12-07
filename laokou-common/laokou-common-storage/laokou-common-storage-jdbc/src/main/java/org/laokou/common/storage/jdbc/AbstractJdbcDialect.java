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

package org.laokou.common.storage.jdbc;

import org.laokou.common.i18n.common.exception.BizException;
import org.laokou.common.storage.model.AddColumnRequest;
import org.laokou.common.storage.model.BatchInsertRequest;
import org.laokou.common.storage.model.ColumnDefinition;
import org.laokou.common.storage.model.StorageConfig;
import org.laokou.common.storage.model.TableDefinition;
import org.laokou.common.storage.util.IdentifierValidator;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * JDBC 方言抽象基类，提供通用的标识符校验、URL 辅助与标准批量 INSERT 语句拼接.
 *
 * @author laokou
 */
public abstract class AbstractJdbcDialect implements JdbcDialect {

	protected static final int DEFAULT_VARCHAR_LENGTH = 255;

	protected static final int DEFAULT_DECIMAL_PRECISION = 18;

	protected static final int DEFAULT_DECIMAL_SCALE = 4;

	@Override
	public String buildBatchInsertSql(String tableName, List<String> columns, BatchInsertRequest request) {
		String safeTable = quoteIdentifier(IdentifierValidator.requireIdentifier(tableName, "表名"));
		if (columns == null || columns.isEmpty()) {
			throw new BizException("B_Storage_InsertColumnsEmpty", "批量插入列不能为空");
		}
		StringBuilder colBuilder = new StringBuilder();
		StringBuilder placeholderBuilder = new StringBuilder();
		for (int i = 0; i < columns.size(); i++) {
			if (i > 0) {
				colBuilder.append(", ");
				placeholderBuilder.append(", ");
			}
			String safeCol = quoteIdentifier(IdentifierValidator.requireIdentifier(columns.get(i), "字段名"));
			colBuilder.append(safeCol);
			placeholderBuilder.append("?");
		}
		return "INSERT INTO " + safeTable + " (" + colBuilder + ") VALUES (" + placeholderBuilder + ")";
	}

	protected boolean isFullJdbcUrl(String endpoint) {
		return endpoint != null && endpoint.trim().toLowerCase(Locale.ROOT).startsWith("jdbc:");
	}

	protected String requireEndpoint(StorageConfig config) {
		if (config == null || config.getEndpoint() == null || config.getEndpoint().isBlank()) {
			throw new BizException("B_Storage_EndpointEmpty", "数据源连接地址不能为空");
		}
		return config.getEndpoint().trim();
	}

	protected String requireDbName(StorageConfig config) {
		if (config == null || config.getDbName() == null || config.getDbName().isBlank()) {
			throw new BizException("B_Storage_DbNameEmpty", "数据源数据库名称不能为空");
		}
		return config.getDbName().trim();
	}

	protected void validateTableDefinition(TableDefinition table) {
		if (table == null) {
			throw new BizException("B_Storage_TableNull", "表定义不能为空");
		}
		IdentifierValidator.requireIdentifier(table.getName(), "表名");
	}

	protected List<ColumnDefinition> requireNonEmptyColumns(TableDefinition table) {
		List<ColumnDefinition> allColumns = table.getAllColumns();
		if (allColumns.isEmpty()) {
			throw new BizException("B_Storage_ColumnsEmpty", "建表字段列表不能为空");
		}
		for (ColumnDefinition col : allColumns) {
			validateColumnDefinition(col);
		}
		return allColumns;
	}

	protected void validateAddColumnRequest(AddColumnRequest request) {
		if (request == null) {
			throw new BizException("B_Storage_AddColumnRequestNull", "增加字段请求不能为空");
		}
		IdentifierValidator.requireIdentifier(request.getTableName(), "表名");
		if (request.getColumns() == null || request.getColumns().isEmpty()) {
			throw new BizException("B_Storage_ColumnsEmpty", "待增加的字段列表不能为空");
		}
		for (ColumnDefinition col : request.getColumns()) {
			validateColumnDefinition(col);
		}
	}

	protected void validateColumnDefinition(ColumnDefinition col) {
		if (col == null) {
			throw new BizException("B_Storage_ColumnNull", "字段定义不能为空");
		}
		IdentifierValidator.requireIdentifier(col.getName(), "字段名");
		if (col.getType() == null) {
			throw new BizException("B_Storage_ColumnTypeNull", "字段 [" + col.getName() + "] 类型不能为空");
		}
	}

	protected List<String> collectPrimaryKeyColumns(List<ColumnDefinition> columns) {
		List<String> primaryKeys = new ArrayList<>();
		for (ColumnDefinition col : columns) {
			if (col.isPrimaryKey()) {
				primaryKeys.add(quoteIdentifier(col.getName().trim()));
			}
		}
		return primaryKeys;
	}

	protected int resolveLength(ColumnDefinition col, int defaultLength) {
		return (col.getLength() != null && col.getLength() > 0) ? col.getLength() : defaultLength;
	}

	protected int resolveScale(ColumnDefinition col, int defaultScale) {
		return (col.getScale() != null && col.getScale() >= 0) ? col.getScale() : defaultScale;
	}

	protected String formatDefaultClause(ColumnDefinition col) {
		if (col.getDefaultValue() == null || col.getDefaultValue().isBlank()) {
			return "";
		}
		return " DEFAULT " + IdentifierValidator.requireDefaultExpression(col.getDefaultValue());
	}

}
