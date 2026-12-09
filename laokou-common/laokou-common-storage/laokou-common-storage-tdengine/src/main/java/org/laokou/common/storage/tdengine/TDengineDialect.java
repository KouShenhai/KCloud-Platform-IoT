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
import org.laokou.common.storage.core.model.StorageConfig;
import org.laokou.common.storage.core.model.StorageType;
import org.laokou.common.storage.jdbc.AbstractJdbcDialect;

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

}
