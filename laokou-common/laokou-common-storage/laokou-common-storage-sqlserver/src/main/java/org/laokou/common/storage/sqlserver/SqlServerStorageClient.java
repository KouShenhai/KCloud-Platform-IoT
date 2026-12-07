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

package org.laokou.common.storage.sqlserver;

import com.microsoft.sqlserver.jdbc.SQLServerBulkCopy;
import com.microsoft.sqlserver.jdbc.SQLServerBulkCopyOptions;
import com.microsoft.sqlserver.jdbc.SQLServerConnection;
import org.laokou.common.i18n.common.exception.BizException;
import org.laokou.common.storage.jdbc.JdbcStorageClient;
import org.laokou.common.storage.model.BatchInsertRequest;
import org.laokou.common.storage.model.StorageConfig;
import org.laokou.common.storage.util.BatchExecutionHelper;
import org.laokou.common.storage.util.IdentifierValidator;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.ConnectionCallback;

import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * SQL Server 高并发存储客户端：默认基于原生 {@link SQLServerBulkCopy}（TDS Bulk Load 协议）流式批量写入， 默认关闭
 * TABLOCK 以支持多线程高并发并行灌入.
 *
 * @author laokou
 */
public class SqlServerStorageClient extends JdbcStorageClient {

	public SqlServerStorageClient(StorageConfig config, SqlServerDialect dialect) {
		super(config, dialect);
	}

	@Override
	public int batchInsert(BatchInsertRequest request) {
		ensureOpen();
		if (request == null) {
			throw new BizException("B_Storage_InsertRequestNull", "批量插入请求不能为空");
		}
		if (isJdbcWriteMode(request)) {
			return super.batchInsert(request);
		}
		List<Map<String, Object>> rows = request.getRows();
		if (rows == null || rows.isEmpty()) {
			return 0;
		}
		String safeTable = getDialect()
			.quoteIdentifier(IdentifierValidator.requireIdentifier(request.getTableName(), "表名"));
		List<String> columns = request.resolveColumns();
		if (columns.isEmpty()) {
			throw new BizException("B_Storage_InsertColumnsEmpty", "批量插入列不能为空");
		}
		for (String col : columns) {
			IdentifierValidator.requireIdentifier(col, "字段名");
		}

		boolean tableLock = resolveTableLock(request);
		int timeoutSeconds = getConfig().getPropertyAsInt("bulkCopyTimeoutSeconds", 60);
		List<List<Map<String, Object>>> chunks = BatchExecutionHelper.partition(rows, request.getEffectiveBatchSize());
		return BatchExecutionHelper.executeChunks(chunks, request.getEffectiveParallelism(),
				chunk -> executeBulkCopyChunk(safeTable, columns, chunk, request, tableLock, timeoutSeconds));
	}

	private int executeBulkCopyChunk(String safeTable, List<String> columns, List<Map<String, Object>> chunk,
			BatchInsertRequest request, boolean tableLock, int timeoutSeconds) {
		try {
			Integer written = getJdbcTemplate().execute((ConnectionCallback<Integer>) connection -> {
				SQLServerConnection rawConn = connection.unwrap(SQLServerConnection.class);
				try (SQLServerBulkCopy bulkCopy = new SQLServerBulkCopy(rawConn)) {
					SQLServerBulkCopyOptions options = new SQLServerBulkCopyOptions();
					options.setBatchSize(chunk.size());
					options.setKeepNulls(true);
					options.setTableLock(tableLock);
					options.setBulkCopyTimeout(timeoutSeconds);
					bulkCopy.setBulkCopyOptions(options);
					bulkCopy.setDestinationTableName(safeTable);
					for (String col : columns) {
						bulkCopy.addColumnMapping(col, col);
					}
					SqlServerBulkDataAdapter adapter = new SqlServerBulkDataAdapter(columns, chunk,
							request.getColumnDefinitions());
					bulkCopy.writeToServer(adapter);
					return chunk.size();
				}
			});
			return written != null ? written : 0;
		}
		catch (DataAccessException ex) {
			throw new BizException("B_Storage_BatchInsertFailed",
					"执行 SQL Server 原生 SQLServerBulkCopy 批量写入失败：" + ex.getMessage(), ex);
		}
	}

	private boolean resolveTableLock(BatchInsertRequest request) {
		Object reqVal = request.getEffectiveProperties().get("tableLock");
		if (reqVal != null) {
			return Boolean.parseBoolean(String.valueOf(reqVal));
		}
		return getConfig().getPropertyAsBoolean("tableLock", false);
	}

	private boolean isJdbcWriteMode(BatchInsertRequest request) {
		String mode = request.getWriteMode();
		if (mode == null || mode.isBlank()) {
			mode = getConfig().getPropertyAsString("writeMode", "bulk_copy");
		}
		return "jdbc".equalsIgnoreCase(mode.trim().toLowerCase(Locale.ROOT));
	}

}
