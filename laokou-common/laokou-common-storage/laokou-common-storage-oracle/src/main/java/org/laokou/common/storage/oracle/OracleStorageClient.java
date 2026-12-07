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

import lombok.extern.slf4j.Slf4j;
import oracle.jdbc.OraclePreparedStatement;
import org.laokou.common.i18n.common.exception.BizException;
import org.laokou.common.storage.jdbc.JdbcStorageClient;
import org.laokou.common.storage.model.BatchInsertRequest;
import org.laokou.common.storage.model.StorageConfig;
import org.laokou.common.storage.util.BatchExecutionHelper;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementCallback;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import java.sql.SQLException;
import java.util.List;
import java.util.Map;

/**
 * Oracle 高并发存储客户端：
 * <ul>
 * <li>基于原生 {@link OraclePreparedStatement} 单事务数组绑定批量提交（支持可选 {@code APPEND_VALUES}
 * 直接路径写入）；</li>
 * <li>兼容处理全版本 Oracle 的表已存在（ORA-00955）与列已存在（ORA-01430）幂等逻辑。</li>
 * </ul>
 *
 * @author laokou
 */
@Slf4j
public class OracleStorageClient extends JdbcStorageClient {

	private static final int ORA_OBJECT_ALREADY_EXISTS = 955;

	private static final int ORA_COLUMN_ALREADY_EXISTS = 1430;

	public OracleStorageClient(StorageConfig config, OracleDialect dialect) {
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
		List<String> columns = request.resolveColumns();
		String sql = getDialect().buildBatchInsertSql(request.getTableName(), columns, request);
		List<List<Map<String, Object>>> chunks = BatchExecutionHelper.partition(rows, request.getEffectiveBatchSize());
		return BatchExecutionHelper.executeChunks(chunks, request.getEffectiveParallelism(),
				chunk -> executeOracleArrayBatchChunk(sql, columns, chunk));
	}

	@Override
	protected void executeCreateTableDdl(String sql, boolean ifNotExists) {
		try {
			getJdbcTemplate().execute(sql);
		}
		catch (DataAccessException ex) {
			if (ifNotExists && hasOracleErrorCode(ex, ORA_OBJECT_ALREADY_EXISTS)) {
				log.debug("Oracle 表已存在，忽略重复创建：sql=[{}]", sql);
				return;
			}
			throw new BizException("B_Storage_CreateTableFailed", "执行 Oracle 建表语句失败：" + ex.getMessage(), ex);
		}
	}

	@Override
	protected void executeAddColumnDdl(String sql, boolean ifNotExists) {
		try {
			getJdbcTemplate().execute(sql);
		}
		catch (DataAccessException ex) {
			if (ifNotExists && hasOracleErrorCode(ex, ORA_COLUMN_ALREADY_EXISTS)) {
				log.debug("Oracle 字段已存在，忽略重复添加：sql=[{}]", sql);
				return;
			}
			throw new BizException("B_Storage_AddColumnFailed", "执行 Oracle 增加字段语句失败：" + ex.getMessage(), ex);
		}
	}

	private int executeOracleArrayBatchChunk(String sql, List<String> columns, List<Map<String, Object>> chunk) {
		try {
			Integer affected = executeInSingleTransaction(connection -> {
				SingleConnectionDataSource singleDs = new SingleConnectionDataSource(connection, true);
				JdbcTemplate txTemplate = new JdbcTemplate(singleDs, false);
				return txTemplate.execute(sql, (PreparedStatementCallback<Integer>) ps -> {
					OraclePreparedStatement oraclePs = ps.unwrap(OraclePreparedStatement.class);
					for (Map<String, Object> row : chunk) {
						for (int colIndex = 0; colIndex < columns.size(); colIndex++) {
							Object rawVal = row != null ? row.get(columns.get(colIndex)) : null;
							oraclePs.setObject(colIndex + 1, convertJdbcValue(rawVal));
						}
						oraclePs.addBatch();
					}
					int[] counts = oraclePs.executeBatch();
					return sumBatchCounts(counts);
				});
			});
			return affected != null ? affected : 0;
		}
		catch (DataAccessException ex) {
			throw new BizException("B_Storage_BatchInsertFailed", "执行 Oracle 原生数组绑定批量插入失败：" + ex.getMessage(), ex);
		}
	}

	private boolean hasOracleErrorCode(Throwable ex, int expectedCode) {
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
