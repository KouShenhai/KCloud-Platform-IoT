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

package org.laokou.common.storage.oracle;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.laokou.common.storage.model.AddColumnRequest;
import org.laokou.common.storage.model.BatchInsertRequest;
import org.laokou.common.storage.model.ColumnDefinition;
import org.laokou.common.storage.model.ColumnType;
import org.laokou.common.storage.model.StorageConfig;
import org.laokou.common.storage.model.StorageType;
import org.laokou.common.storage.model.TableDefinition;

import java.util.List;
import java.util.Map;

/**
 * Oracle 方言 SQL 构建测试.
 *
 * @author laokou
 */
class OracleDialectTest {

	private final OracleDialect dialect = new OracleDialect();

	@Test
	void testServiceAndSidUrlAndDdl() {
		StorageConfig serviceCfg = StorageConfig.builder()
			.type(StorageType.ORACLE)
			.endpoint("127.0.0.1:1521")
			.dbName("ORCLPDB1")
			.build();
		Assertions.assertEquals("jdbc:oracle:thin:@//127.0.0.1:1521/ORCLPDB1", dialect.buildJdbcUrl(serviceCfg));

		StorageConfig sidCfg = serviceCfg.toBuilder().properties(Map.of("connectMode", "sid")).build();
		Assertions.assertEquals("jdbc:oracle:thin:@127.0.0.1:1521:ORCLPDB1", dialect.buildJdbcUrl(sidCfg));
		Assertions.assertEquals("SELECT 1 FROM DUAL", dialect.getValidationQuery());

		TableDefinition table = TableDefinition.builder()
			.name("IOT_DEVICE")
			.comment("设备表")
			.columns(List.of(
					ColumnDefinition.builder()
						.name("ID")
						.type(ColumnType.BIGINT)
						.primaryKey(true)
						.nullable(false)
						.build(),
					ColumnDefinition.builder()
						.name("STATUS")
						.type(ColumnType.BOOLEAN)
						.nullable(false)
						.defaultValue("0")
						.build(),
					ColumnDefinition.builder().name("NAME").type(ColumnType.VARCHAR).length(64).build()))
			.build();

		List<String> createSqls = dialect.buildCreateTableSql(table);
		Assertions.assertEquals(2, createSqls.size());
		Assertions.assertEquals(
				"CREATE TABLE \"IOT_DEVICE\" (\"ID\" NUMBER(19) NOT NULL, \"STATUS\" NUMBER(1) DEFAULT 0 NOT NULL, \"NAME\" VARCHAR2(64 CHAR), PRIMARY KEY (\"ID\"))",
				createSqls.get(0));
		Assertions.assertEquals("COMMENT ON TABLE \"IOT_DEVICE\" IS '设备表'", createSqls.get(1));

		List<String> addSqls = dialect.buildAddColumnsSql(AddColumnRequest.builder()
			.tableName("IOT_DEVICE")
			.columns(List.of(ColumnDefinition.builder().name("REMARK").type(ColumnType.TEXT).comment("备注").build()))
			.build());
		Assertions.assertEquals(2, addSqls.size());
		Assertions.assertEquals("ALTER TABLE \"IOT_DEVICE\" ADD (\"REMARK\" CLOB)", addSqls.get(0));
		Assertions.assertEquals("COMMENT ON COLUMN \"IOT_DEVICE\".\"REMARK\" IS '备注'", addSqls.get(1));

		BatchInsertRequest directReq = BatchInsertRequest.builder()
			.tableName("IOT_DEVICE")
			.properties(Map.of("directPath", true))
			.build();
		Assertions.assertEquals("INSERT /*+ APPEND_VALUES */ INTO \"IOT_DEVICE\" (\"ID\", \"NAME\") VALUES (?, ?)",
				dialect.buildBatchInsertSql("IOT_DEVICE", List.of("ID", "NAME"), directReq));
	}

}
