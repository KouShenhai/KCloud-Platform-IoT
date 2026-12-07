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

import lombok.extern.slf4j.Slf4j;
import org.laokou.common.i18n.common.exception.BizException;
import org.laokou.common.storage.jdbc.JdbcStorageClient;
import org.laokou.common.storage.model.BatchInsertRequest;
import org.laokou.common.storage.model.StorageConfig;
import org.laokou.common.storage.util.BatchExecutionHelper;
import org.springframework.dao.DataAccessException;

import java.io.IOException;
import java.sql.SQLException;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Apache Doris 高并发统一存储客户端：
 * <ul>
 * <li>基于 MySQL 协议（FE 9030）执行连通性探测、OLAP 建表与幂等扩列；</li>
 * <li>默认优先采用原生 HTTP Stream Load（FE 8030 → BE 307 重定向 + JSON Lines + GZIP
 * 压缩），支持千万级吞吐导入；</li>
 * <li>显式指定 {@code writeMode=jdbc} 或在开启 {@code autoFallback=true} 且 Stream Load
 * 端口不可达时平滑降级至 JDBC 批处理。</li>
 * </ul>
 *
 * @author laokou
 */
@Slf4j
public class DorisStorageClient extends JdbcStorageClient {

	private static final int DUPLICATE_COLUMN_ERROR_CODE = 1060;

	private final DorisStreamLoadClient streamLoadClient;

	public DorisStorageClient(StorageConfig config, DorisDialect dialect) {
		this(config, dialect, new DorisStreamLoadClient(config.getEffectivePool().getConnectionTimeoutMs()));
	}

	public DorisStorageClient(StorageConfig config, DorisDialect dialect, DorisStreamLoadClient streamLoadClient) {
		super(config, dialect);
		this.streamLoadClient = streamLoadClient != null ? streamLoadClient
				: new DorisStreamLoadClient(config.getEffectivePool().getConnectionTimeoutMs());
	}

	@Override
	public int batchInsert(BatchInsertRequest request) {
		ensureOpen();
		if (request == null) {
			throw new BizException("B_Storage_InsertRequestNull", "批量插入请求不能为空");
		}
		List<Map<String, Object>> rows = request.getRows();
		if (rows == null || rows.isEmpty()) {
			return 0;
		}
		String mode = resolveWriteMode(request);
		if ("jdbc".equals(mode) || "batch".equals(mode) || "sql".equals(mode)) {
			return super.batchInsert(request);
		}
		List<String> columns = request.resolveColumns();
		if (columns.isEmpty()) {
			throw new BizException("B_Storage_InsertColumnsEmpty", "批量插入列不能为空");
		}
		boolean autoFallback = Boolean.parseBoolean(DorisDialect.resolveOption(getConfig(), "autoFallback", "false"));
		List<List<Map<String, Object>>> chunks = BatchExecutionHelper.partition(rows, request.getEffectiveBatchSize());
		try {
			return BatchExecutionHelper.executeChunks(chunks, request.getEffectiveParallelism(),
					chunk -> executeStreamLoadChunk(request, columns, chunk));
		}
		catch (StreamLoadConnectionException ex) {
			if (autoFallback) {
				log.warn("Doris Stream Load HTTP 通道不可达，已降级为 JDBC 批量写入：id=[{}], reason={}", getConfig().getId(),
						ex.getMessage());
				return super.batchInsert(request);
			}
			throw new BizException("B_Storage_BatchInsertFailed", "执行 Doris Stream Load 连接失败：" + ex.getMessage(), ex);
		}
	}

	/**
	 * 直接调用 Doris 原生 HTTP Stream Load 接口写入指定数据分片.
	 */
	public int streamLoad(String tableName, List<String> columns, List<Map<String, Object>> rows) {
		ensureOpen();
		if (rows == null || rows.isEmpty()) {
			return 0;
		}
		try {
			return streamLoadClient.loadChunk(getConfig(), tableName, columns, rows, Map.of(), Map.of());
		}
		catch (IOException ex) {
			throw new BizException("B_Storage_BatchInsertFailed", "执行 Doris Stream Load 失败：" + ex.getMessage(), ex);
		}
	}

	@Override
	protected void executeAddColumnDdl(String sql, boolean ifNotExists) {
		try {
			getJdbcTemplate().execute(sql);
		}
		catch (DataAccessException ex) {
			if (ifNotExists && isDuplicateColumnError(ex)) {
				log.debug("Doris 字段已存在，忽略重复添加：sql=[{}]", sql);
				return;
			}
			throw new BizException("B_Storage_AddColumnFailed", "执行 Doris 增加字段语句失败：" + ex.getMessage(), ex);
		}
	}

	private int executeStreamLoadChunk(BatchInsertRequest request, List<String> columns,
			List<Map<String, Object>> chunk) {
		try {
			return streamLoadClient.loadChunk(getConfig(), request.getTableName(), columns, chunk,
					request.getTagValues(), request.getEffectiveProperties());
		}
		catch (IOException ex) {
			throw new StreamLoadConnectionException(ex);
		}
	}

	private String resolveWriteMode(BatchInsertRequest request) {
		String mode = request.getWriteMode();
		if (mode == null || mode.isBlank()) {
			mode = DorisDialect.resolveOption(getConfig(), "writeMode", "stream_load");
		}
		return mode.trim().toLowerCase(Locale.ROOT);
	}

	private boolean isDuplicateColumnError(Throwable ex) {
		Throwable current = ex;
		while (current != null) {
			if (current instanceof SQLException sqlEx && sqlEx.getErrorCode() == DUPLICATE_COLUMN_ERROR_CODE) {
				return true;
			}
			String msg = current.getMessage();
			if (msg != null) {
				String lower = msg.toLowerCase(Locale.ROOT);
				if (lower.contains("already exists") || lower.contains("duplicate column")) {
					return true;
				}
			}
			current = current.getCause();
		}
		return false;
	}

	private static final class StreamLoadConnectionException extends RuntimeException {

		private static final long serialVersionUID = 1L;

		StreamLoadConnectionException(IOException cause) {
			super(cause.getMessage(), cause);
		}

	}

}
