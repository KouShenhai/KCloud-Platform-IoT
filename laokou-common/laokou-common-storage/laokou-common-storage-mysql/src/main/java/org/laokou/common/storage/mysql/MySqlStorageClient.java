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

package org.laokou.common.storage.mysql;

import com.mysql.cj.jdbc.JdbcStatement;
import lombok.extern.slf4j.Slf4j;
import org.laokou.common.i18n.common.exception.BizException;
import org.laokou.common.storage.jdbc.JdbcStorageClient;
import org.laokou.common.storage.model.BatchInsertRequest;
import org.laokou.common.storage.model.StorageConfig;
import org.laokou.common.storage.util.BatchExecutionHelper;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementCallback;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import java.io.IOException;
import java.io.InputStream;
import java.sql.SQLException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * MySQL 高并发存储客户端：
 * <ul>
 * <li>默认优先采用原生流式 {@code LOAD DATA LOCAL INFILE}（内存流直传，零临时文件）；</li>
 * <li>若服务端禁用 {@code local_infile}（如部分云 RDS），自动熔断降级至 {@code rewriteBatchedStatements=true}
 * 单事务多值协议批处理，零重试损耗；</li>
 * <li>兼容处理增加字段重复列错误码（1060）以保证幂等。</li>
 * </ul>
 *
 * @author laokou
 */
@Slf4j
public class MySqlStorageClient extends JdbcStorageClient {

	private static final int MYSQL_DUPLICATE_COLUMN_CODE = 1060;

	private static final int MYSQL_LOCAL_INFILE_DISABLED_CODE = 3948;

	private static final int MYSQL_COMMAND_NOT_ALLOWED_CODE = 1148;

	private final AtomicBoolean localInfileDisabled = new AtomicBoolean(false);

	public MySqlStorageClient(StorageConfig config, MySqlDialect dialect) {
		super(config, dialect);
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
		if ("jdbc".equals(mode) || "rewrite".equals(mode) || "batch".equals(mode) || localInfileDisabled.get()) {
			return super.batchInsert(request);
		}
		List<String> columns = request.resolveColumns();
		String loadDataSql = MySqlLocalInfileFormatter.buildLoadDataSql(request.getTableName(), columns);
		boolean autoFallback = getConfig().getPropertyAsBoolean("autoFallback", true);
		List<List<Map<String, Object>>> chunks = BatchExecutionHelper.partition(rows, request.getEffectiveBatchSize());
		try {
			return BatchExecutionHelper.executeChunks(chunks, request.getEffectiveParallelism(),
					chunk -> executeLocalInfileChunk(loadDataSql, columns, chunk));
		}
		catch (BizException ex) {
			if (autoFallback && isLocalInfileDisabledError(ex)) {
				if (localInfileDisabled.compareAndSet(false, true)) {
					log.warn("MySQL 服务端未开启 local_infile，已自动切换至 rewriteBatchedStatements 高性能批处理模式：id=[{}]",
							getConfig().getId());
				}
				return super.batchInsert(request);
			}
			throw ex;
		}
	}

	/**
	 * 原生 MySQL LOAD DATA LOCAL INFILE 零拷贝流式写入接口.
	 */
	public int loadDataLocalInfile(String tableName, List<String> columns, InputStream inputStream) {
		ensureOpen();
		if (inputStream == null) {
			throw new BizException("B_Storage_LoadDataStreamNull", "LOAD DATA 输入流不能为空");
		}
		String loadDataSql = MySqlLocalInfileFormatter.buildLoadDataSql(tableName, columns);
		return executeLoadDataStream(loadDataSql, inputStream);
	}

	@Override
	protected void executeAddColumnDdl(String sql, boolean ifNotExists) {
		try {
			getJdbcTemplate().execute(sql);
		}
		catch (DataAccessException ex) {
			if (ifNotExists && hasMySqlErrorCode(ex, MYSQL_DUPLICATE_COLUMN_CODE)) {
				log.debug("MySQL 字段已存在，忽略重复添加：sql=[{}]", sql);
				return;
			}
			throw new BizException("B_Storage_AddColumnFailed", "执行 MySQL 增加字段语句失败：" + ex.getMessage(), ex);
		}
	}

	private int executeLocalInfileChunk(String loadDataSql, List<String> columns, List<Map<String, Object>> chunk) {
		try (InputStream stream = MySqlLocalInfileFormatter.createLocalInfileStream(columns, chunk)) {
			int affected = executeLoadDataStream(loadDataSql, stream);
			return affected > 0 ? affected : chunk.size();
		}
		catch (IOException ex) {
			throw new BizException("B_Storage_BatchInsertFailed", "关闭 MySQL LOAD DATA 流失败：" + ex.getMessage(), ex);
		}
	}

	private int executeLoadDataStream(String loadDataSql, InputStream inputStream) {
		try {
			Integer affected = executeInSingleTransaction(connection -> {
				SingleConnectionDataSource singleDs = new SingleConnectionDataSource(connection, true);
				JdbcTemplate txTemplate = new JdbcTemplate(singleDs, false);
				return txTemplate.execute(loadDataSql, (PreparedStatementCallback<Integer>) ps -> {
					JdbcStatement jdbcStmt = ps.unwrap(JdbcStatement.class);
					jdbcStmt.setLocalInfileInputStream(inputStream);
					return ps.executeUpdate();
				});
			});
			return affected != null ? affected : 0;
		}
		catch (DataAccessException ex) {
			throw new BizException("B_Storage_BatchInsertFailed",
					"执行 MySQL 原生 LOAD DATA LOCAL INFILE 失败：" + ex.getMessage(), ex);
		}
	}

	private String resolveWriteMode(BatchInsertRequest request) {
		String mode = request.getWriteMode();
		if (mode == null || mode.isBlank()) {
			mode = getConfig().getPropertyAsString("writeMode", "load_data");
		}
		return mode.trim().toLowerCase(Locale.ROOT);
	}

	private boolean isLocalInfileDisabledError(Throwable ex) {
		if (hasMySqlErrorCode(ex, MYSQL_LOCAL_INFILE_DISABLED_CODE)
				|| hasMySqlErrorCode(ex, MYSQL_COMMAND_NOT_ALLOWED_CODE)) {
			return true;
		}
		Throwable current = ex;
		while (current != null) {
			String msg = current.getMessage();
			if (msg != null && msg.toLowerCase(Locale.ROOT).contains("local data")) {
				return true;
			}
			current = current.getCause();
		}
		return false;
	}

	private boolean hasMySqlErrorCode(Throwable ex, int expectedCode) {
		Throwable current = ex;
		while (current != null) {
			if (current instanceof SQLException sqlEx && sqlEx.getErrorCode() == expectedCode) {
				return true;
			}
			current = current.getCause();
		}
		return false;
	}

}
