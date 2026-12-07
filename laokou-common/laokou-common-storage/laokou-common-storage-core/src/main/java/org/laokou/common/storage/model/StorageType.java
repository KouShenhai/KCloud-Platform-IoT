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

package org.laokou.common.storage.model;

import java.util.Locale;

/**
 * 标准数据源类型常量.
 *
 * @author laokou
 */
public final class StorageType {

	public static final String TIMESCALEDB = "timescaledb";

	public static final String MYSQL = "mysql";

	public static final String ORACLE = "oracle";

	public static final String SQLSERVER = "sqlserver";

	public static final String TDENGINE = "tdengine";

	public static final String IOTDB = "iotdb";

	public static final String IOTDB_TABLE = "iotdb-table";

	public static final String IOTDB_TREE = "iotdb-tree";

	public static final String ELASTICSEARCH = "elasticsearch";

	public static final String INFLUXDB = "influxdb";

	public static final String MONGODB = "mongodb";

	public static final String CLICKHOUSE = "clickhouse";

	public static final String DORIS = "doris";

	public static final String HBASE = "hbase";

	private StorageType() {
	}

	public static String normalize(String type) {
		return type == null ? "" : type.trim().toLowerCase(Locale.ROOT);
	}

}
