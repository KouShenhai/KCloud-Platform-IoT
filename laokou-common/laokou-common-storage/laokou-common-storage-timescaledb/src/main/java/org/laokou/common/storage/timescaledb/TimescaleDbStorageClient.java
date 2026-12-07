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

package org.laokou.common.storage.timescaledb;

import org.laokou.common.i18n.common.exception.BizException;
import org.laokou.common.storage.jdbc.JdbcStorageClient;
import org.laokou.common.storage.model.BatchInsertRequest;
import org.laokou.common.storage.model.StorageConfig;
import org.laokou.common.storage.util.BatchExecutionHelper;
import org.postgresql.PGConnection;
import org.postgresql.copy.CopyManager;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.ConnectionCallback;

import java.io.IOException;
import java.io.InputStream;
import java.sql.SQLException;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * TimescaleDB 高并发存储客户端：默认采用 PostgreSQL 原生 {@link CopyManager#copyIn} 流式协议写入， 同时支持外部直接传入
 * {@link InputStream} 进行零拷贝 COPY 灌入与高并发分片提交.
 *
 * @author laokou
 */
public class TimescaleDbStorageClient extends JdbcStorageClient {

	public TimescaleDbStorageClient(StorageConfig config, TimescaleDbDialect dialect) {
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
		List<String> columns = request.resolveColumns();
		String copySql = TimescaleDbCopyFormatter.buildCopySql(request.getTableName(), columns);
		List<List<Map<String, Object>>> chunks = BatchExecutionHelper.partition(rows, request.getEffectiveBatchSize());
		return BatchExecutionHelper.executeChunks(chunks, request.getEffectiveParallelism(),
				chunk -> executeCopyChunk(copySql, columns, chunk));
	}

	/**
	 * 原生 PostgreSQL COPY FROM STDIN 流式写入接口（适用于已有 CSV / TEXT 数据流的零拷贝灌入）.
	 */
	public long copyIn(String tableName, List<String> columns, InputStream inputStream) {
		String copySql = TimescaleDbCopyFormatter.buildCopySql(tableName, columns);
		return copyIn(copySql, inputStream, TimescaleDbCopyFormatter.DEFAULT_BUFFER_SIZE);
	}

	/**
	 * 原生 PostgreSQL COPY FROM STDIN 流式写入接口（自定义 COPY 语句与缓冲区大小）.
	 */
	public long copyIn(String copySql, InputStream inputStream, int bufferSize) {
		ensureOpen();
		if (inputStream == null) {
			throw new BizException("B_Storage_CopyStreamNull", "COPY 输入流不能为空");
		}
		int effectiveBuffer = Math.max(4096, bufferSize);
		try {
			Long copied = getJdbcTemplate().execute((ConnectionCallback<Long>) connection -> {
				PGConnection pgConnection = connection.unwrap(PGConnection.class);
				CopyManager copyManager = pgConnection.getCopyAPI();
				try {
					return copyManager.copyIn(copySql, inputStream, effectiveBuffer);
				}
				catch (IOException ex) {
					throw new SQLException("流式读取 TimescaleDB COPY 数据失败：" + ex.getMessage(), ex);
				}
			});
			return copied != null ? copied : 0L;
		}
		catch (DataAccessException ex) {
			throw new BizException("B_Storage_CopyInFailed", "执行 TimescaleDB 原生 COPY 写入失败：" + ex.getMessage(), ex);
		}
	}

	private int executeCopyChunk(String copySql, List<String> columns, List<Map<String, Object>> chunk) {
		try (InputStream stream = TimescaleDbCopyFormatter.createCopyInputStream(columns, chunk)) {
			long copied = copyIn(copySql, stream, TimescaleDbCopyFormatter.DEFAULT_BUFFER_SIZE);
			return (int) Math.min(Integer.MAX_VALUE, copied);
		}
		catch (IOException ex) {
			throw new BizException("B_Storage_CopyInFailed", "关闭 TimescaleDB COPY 流失败：" + ex.getMessage(), ex);
		}
	}

	private boolean isJdbcWriteMode(BatchInsertRequest request) {
		String mode = request.getWriteMode();
		if (mode == null || mode.isBlank()) {
			mode = getConfig().getPropertyAsString("writeMode", "copy");
		}
		return "jdbc".equalsIgnoreCase(mode.trim().toLowerCase(Locale.ROOT));
	}

}
