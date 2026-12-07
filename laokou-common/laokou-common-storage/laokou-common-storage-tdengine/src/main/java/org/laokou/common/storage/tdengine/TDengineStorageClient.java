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

import com.taosdata.jdbc.TaosPrepareStatement;
import com.taosdata.jdbc.ws.TSWSPreparedStatement;
import lombok.extern.slf4j.Slf4j;
import org.laokou.common.i18n.common.exception.BizException;
import org.laokou.common.storage.jdbc.JdbcStorageClient;
import org.laokou.common.storage.model.BatchInsertRequest;
import org.laokou.common.storage.model.StorageConfig;
import org.laokou.common.storage.util.BatchExecutionHelper;
import org.laokou.common.storage.util.IdentifierValidator;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.PreparedStatementCallback;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * TDengine 高并发存储客户端：
 * <ul>
 * <li>WebSocket / Native 模式默认采用原生 {@link TaosPrepareStatement}（Stmt2 列式二进制参数绑定）， 免 SQL
 * 拼接与解析，支持单子表与多子表合批写入；</li>
 * <li>RESTful 模式或显式指定 {@code writeMode=sql} 时使用多行批量 SQL 写入（支持 USING 超级表自动建子表）。</li>
 * </ul>
 *
 * @author laokou
 */
@Slf4j
public class TDengineStorageClient extends JdbcStorageClient {

	private final TDengineDialect tdengineDialect;

	public TDengineStorageClient(StorageConfig config, TDengineDialect dialect) {
		super(config, dialect);
		this.tdengineDialect = dialect;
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
		if (useSqlBatchMode(request)) {
			return batchInsertBySql(request, rows);
		}
		return batchInsertByStmt2(request, rows);
	}

	@Override
	protected void executeAddColumnDdl(String sql, boolean ifNotExists) {
		try {
			getJdbcTemplate().execute(sql);
		}
		catch (DataAccessException ex) {
			if (ifNotExists && isDuplicateColumnMessage(ex)) {
				log.debug("TDengine 字段或 TAG 已存在，忽略重复添加：sql=[{}]", sql);
				return;
			}
			throw new BizException("B_Storage_AddColumnFailed", "执行 TDengine 增加字段语句失败：" + ex.getMessage(), ex);
		}
	}

	private int batchInsertByStmt2(BatchInsertRequest request, List<Map<String, Object>> rows) {
		String superTableName = request.getSuperTableName();
		boolean hasSuperTable = superTableName != null && !superTableName.isBlank();
		String deviceIdCol = request.getDeviceIdColumn();
		boolean multiSubTable = hasSuperTable && deviceIdCol != null && !deviceIdCol.isBlank();

		List<String> tagKeys = new ArrayList<>();
		Map<String, Object> commonTags = request.getTagValues() != null ? request.getTagValues() : Map.of();
		if (hasSuperTable && !commonTags.isEmpty()) {
			tagKeys.addAll(commonTags.keySet());
		}

		List<String> insertCols = resolveInsertColumns(request, multiSubTable ? deviceIdCol : null, tagKeys);
		String stmt2Sql = tdengineDialect.buildStmt2InsertSql(request.getTableName(), superTableName, tagKeys,
				insertCols);
		List<List<Map<String, Object>>> chunks = BatchExecutionHelper.partition(rows, request.getEffectiveBatchSize());

		return BatchExecutionHelper.executeChunks(chunks, request.getEffectiveParallelism(),
				chunk -> executeStmt2Chunk(stmt2Sql, request, hasSuperTable, multiSubTable, deviceIdCol, tagKeys,
						commonTags, insertCols, chunk));
	}

	private int executeStmt2Chunk(String stmt2Sql, BatchInsertRequest request, boolean hasSuperTable,
			boolean multiSubTable, String deviceIdCol, List<String> tagKeys, Map<String, Object> commonTags,
			List<String> insertCols, List<Map<String, Object>> chunk) {
		try {
			Integer inserted = getJdbcTemplate().execute(stmt2Sql, (PreparedStatementCallback<Integer>) ps -> {
				TaosPrepareStatement taosStmt = ps.unwrap(TaosPrepareStatement.class);
				try {
					if (multiSubTable) {
						Map<String, List<Map<String, Object>>> grouped = groupBySubTable(chunk, request.getTableName(),
								deviceIdCol);
						for (Map.Entry<String, List<Map<String, Object>>> entry : grouped.entrySet()) {
							String subTable = IdentifierValidator.requireIdentifier(entry.getKey(), "子表名");
							List<Map<String, Object>> subRows = entry.getValue();
							Map<String, Object> rowTags = mergeRowTags(commonTags, tagKeys, subRows.get(0));
							TDengineColumnarBinder.bindTableChunk(taosStmt, subTable, true, tagKeys, rowTags,
									insertCols, request.getColumnDefinitions(), request.getTimeColumn(), subRows);
						}
					}
					else {
						String targetTable = hasSuperTable
								? IdentifierValidator.requireIdentifier(request.getTableName(), "子表名")
								: request.getTableName();
						TDengineColumnarBinder.bindTableChunk(taosStmt, targetTable, hasSuperTable, tagKeys, commonTags,
								insertCols, request.getColumnDefinitions(), request.getTimeColumn(), chunk);
					}
					taosStmt.columnDataExecuteBatch();
					return chunk.size();
				}
				finally {
					if (taosStmt instanceof TSWSPreparedStatement wsStmt) {
						wsStmt.columnDataCloseBatch();
					}
				}
			});
			return inserted != null ? inserted : 0;
		}
		catch (DataAccessException ex) {
			throw new BizException("B_Storage_BatchInsertFailed", "执行 TDengine 原生 Stmt2 列式批量插入失败：" + ex.getMessage(),
					ex);
		}
	}

	private int batchInsertBySql(BatchInsertRequest request, List<Map<String, Object>> rows) {
		String superTableName = request.getSuperTableName();
		boolean hasSuperTable = superTableName != null && !superTableName.isBlank();
		String deviceIdCol = request.getDeviceIdColumn();
		boolean multiSubTable = hasSuperTable && deviceIdCol != null && !deviceIdCol.isBlank();
		Map<String, Object> commonTags = request.getTagValues() != null ? request.getTagValues() : Map.of();
		List<String> tagKeys = hasSuperTable ? new ArrayList<>(commonTags.keySet()) : List.of();
		List<String> columns = resolveInsertColumns(request, multiSubTable ? deviceIdCol : null, tagKeys);
		List<List<Map<String, Object>>> chunks = BatchExecutionHelper.partition(rows, request.getEffectiveBatchSize());
		return BatchExecutionHelper.executeChunks(chunks, request.getEffectiveParallelism(), chunk -> {
			if (multiSubTable) {
				int subTotal = 0;
				Map<String, List<Map<String, Object>>> grouped = groupBySubTable(chunk, request.getTableName(),
						deviceIdCol);
				for (Map.Entry<String, List<Map<String, Object>>> entry : grouped.entrySet()) {
					List<Map<String, Object>> subRows = entry.getValue();
					Map<String, Object> rowTags = mergeRowTags(commonTags, tagKeys, subRows.get(0));
					String sql = tdengineDialect.buildMultiRowInsertSql(entry.getKey(), superTableName, rowTags,
							columns, subRows);
					subTotal += executeSqlUpdate(sql, subRows.size());
				}
				return subTotal;
			}
			String sql = tdengineDialect.buildMultiRowInsertSql(request.getTableName(), superTableName, commonTags,
					columns, chunk);
			return executeSqlUpdate(sql, chunk.size());
		});
	}

	private int executeSqlUpdate(String sql, int fallbackRows) {
		try {
			int affected = getJdbcTemplate().update(sql);
			return affected >= 0 ? affected : fallbackRows;
		}
		catch (DataAccessException ex) {
			throw new BizException("B_Storage_BatchInsertFailed", "执行 TDengine 批量插入失败：" + ex.getMessage(), ex);
		}
	}

	private List<String> resolveInsertColumns(BatchInsertRequest request, String excludeDeviceIdCol,
			List<String> tagKeys) {
		List<String> resolved = new ArrayList<>();
		for (String col : request.resolveColumns()) {
			if (excludeDeviceIdCol != null && excludeDeviceIdCol.equalsIgnoreCase(col)) {
				continue;
			}
			if (tagKeys.contains(col)) {
				continue;
			}
			resolved.add(col);
		}
		return resolved;
	}

	private Map<String, List<Map<String, Object>>> groupBySubTable(List<Map<String, Object>> rows, String prefix,
			String deviceIdCol) {
		Map<String, List<Map<String, Object>>> grouped = new LinkedHashMap<>();
		for (Map<String, Object> row : rows) {
			Object devVal = row != null ? row.get(deviceIdCol) : null;
			if (devVal == null || String.valueOf(devVal).isBlank()) {
				throw new BizException("B_Storage_SubTableNameEmpty", "多子表写入时每行必须包含有效的设备标识列：" + deviceIdCol);
			}
			String subName = (prefix != null && !prefix.isBlank()) ? prefix.trim() + "_" + devVal
					: String.valueOf(devVal).trim();
			grouped.computeIfAbsent(subName, k -> new ArrayList<>()).add(row);
		}
		return grouped;
	}

	private Map<String, Object> mergeRowTags(Map<String, Object> commonTags, List<String> tagKeys,
			Map<String, Object> sampleRow) {
		Map<String, Object> merged = new LinkedHashMap<>(commonTags);
		if (sampleRow != null) {
			for (String tagKey : tagKeys) {
				if (sampleRow.containsKey(tagKey)) {
					merged.put(tagKey, sampleRow.get(tagKey));
				}
			}
		}
		return merged;
	}

	private boolean useSqlBatchMode(BatchInsertRequest request) {
		String protocol = getConfig().getPropertyAsString("protocol", "ws").toLowerCase(Locale.ROOT);
		if ("rs".equals(protocol) || "restful".equals(protocol)) {
			return true;
		}
		String mode = request.getWriteMode();
		if (mode == null || mode.isBlank()) {
			mode = getConfig().getPropertyAsString("writeMode", "stmt2");
		}
		String normalized = mode.trim().toLowerCase(Locale.ROOT);
		return "sql".equals(normalized) || "jdbc".equals(normalized);
	}

	private boolean isDuplicateColumnMessage(Throwable ex) {
		Throwable current = ex;
		while (current != null) {
			String msg = current.getMessage();
			if (msg != null) {
				String lower = msg.toLowerCase(Locale.ROOT);
				if (lower.contains("already exists") || lower.contains("duplicated column")) {
					return true;
				}
			}
			current = current.getCause();
		}
		return false;
	}

}
