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

import com.microsoft.sqlserver.jdbc.ISQLServerBulkData;
import org.laokou.common.storage.model.ColumnDefinition;
import org.laokou.common.storage.model.ColumnType;

import java.io.Serial;
import java.math.BigDecimal;
import java.sql.Date;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZonedDateTime;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * SQL Server 原生 {@link ISQLServerBulkData} 零拷贝流式行适配器，直接对接 TDS Bulk Load 协议.
 *
 * @author laokou
 */
public final class SqlServerBulkDataAdapter implements ISQLServerBulkData {

	@Serial
	private static final long serialVersionUID = 1L;

	private final transient List<String> columns;

	private final transient List<Map<String, Object>> rows;

	private final transient int[] columnTypes;

	private final transient int[] precisions;

	private final transient int[] scales;

	private final transient Set<Integer> ordinals;

	private final transient Object[] rowBuffer;

	private transient int cursor = -1;

	public SqlServerBulkDataAdapter(List<String> columns, List<Map<String, Object>> rows,
			List<ColumnDefinition> columnDefinitions) {
		this.columns = columns;
		this.rows = rows;
		int colCount = columns.size();
		this.columnTypes = new int[colCount];
		this.precisions = new int[colCount];
		this.scales = new int[colCount];
		this.ordinals = new LinkedHashSet<>(colCount);
		this.rowBuffer = new Object[colCount];

		Map<String, ColumnDefinition> defMap = new LinkedHashMap<>();
		if (columnDefinitions != null) {
			for (ColumnDefinition def : columnDefinitions) {
				if (def != null && def.getName() != null) {
					defMap.put(def.getName().trim(), def);
				}
			}
		}

		for (int i = 0; i < colCount; i++) {
			this.ordinals.add(i + 1);
			String colName = columns.get(i);
			ColumnDefinition def = defMap.get(colName);
			if (def != null && def.getType() != null) {
				initColumnMetadataFromDef(i, def);
			}
			else {
				initColumnMetadataFromSample(i, findFirstNonNull(rows, colName));
			}
		}
	}

	@Override
	public Set<Integer> getColumnOrdinals() {
		return ordinals;
	}

	@Override
	public String getColumnName(int column) {
		return columns.get(column - 1);
	}

	@Override
	public int getColumnType(int column) {
		return columnTypes[column - 1];
	}

	@Override
	public int getPrecision(int column) {
		return precisions[column - 1];
	}

	@Override
	public int getScale(int column) {
		return scales[column - 1];
	}

	@Override
	public Object[] getRowData() {
		Map<String, Object> row = rows.get(cursor);
		for (int i = 0; i < columns.size(); i++) {
			Object raw = row != null ? row.get(columns.get(i)) : null;
			rowBuffer[i] = convertBulkValue(raw);
		}
		return rowBuffer;
	}

	@Override
	public boolean next() {
		cursor++;
		return cursor < rows.size();
	}

	private void initColumnMetadataFromDef(int index, ColumnDefinition def) {
		ColumnType type = def.getType();
		switch (type) {
			case BOOLEAN -> columnTypes[index] = Types.BIT;
			case TINYINT -> columnTypes[index] = Types.TINYINT;
			case SMALLINT -> columnTypes[index] = Types.SMALLINT;
			case INT -> columnTypes[index] = Types.INTEGER;
			case BIGINT -> columnTypes[index] = Types.BIGINT;
			case FLOAT -> columnTypes[index] = Types.REAL;
			case DOUBLE -> columnTypes[index] = Types.DOUBLE;
			case DECIMAL -> {
				columnTypes[index] = Types.DECIMAL;
				precisions[index] = (def.getLength() != null && def.getLength() > 0) ? def.getLength() : 18;
				scales[index] = (def.getScale() != null && def.getScale() >= 0) ? def.getScale() : 4;
			}
			case VARCHAR -> {
				columnTypes[index] = Types.NVARCHAR;
				precisions[index] = (def.getLength() != null && def.getLength() > 0) ? def.getLength() : 255;
			}
			case TEXT, JSON -> {
				columnTypes[index] = Types.NVARCHAR;
				precisions[index] = Integer.MAX_VALUE;
			}
			case TIMESTAMP -> {
				columnTypes[index] = Types.TIMESTAMP;
				precisions[index] = 27;
				scales[index] = 3;
			}
			case DATE -> columnTypes[index] = Types.DATE;
			case BINARY -> {
				columnTypes[index] = Types.VARBINARY;
				precisions[index] = Integer.MAX_VALUE;
			}
		}
	}

	private void initColumnMetadataFromSample(int index, Object sample) {
		if (sample == null) {
			columnTypes[index] = Types.NVARCHAR;
			precisions[index] = 4000;
			return;
		}
		if (sample instanceof Boolean) {
			columnTypes[index] = Types.BIT;
		}
		else if (sample instanceof Byte) {
			columnTypes[index] = Types.TINYINT;
		}
		else if (sample instanceof Short) {
			columnTypes[index] = Types.SMALLINT;
		}
		else if (sample instanceof Integer) {
			columnTypes[index] = Types.INTEGER;
		}
		else if (sample instanceof Long) {
			columnTypes[index] = Types.BIGINT;
		}
		else if (sample instanceof Float) {
			columnTypes[index] = Types.REAL;
		}
		else if (sample instanceof Double) {
			columnTypes[index] = Types.DOUBLE;
		}
		else if (sample instanceof BigDecimal dec) {
			columnTypes[index] = Types.DECIMAL;
			precisions[index] = Math.max(18, dec.precision());
			scales[index] = Math.max(4, Math.max(0, dec.scale()));
		}
		else if (sample instanceof LocalDate || sample instanceof Date) {
			columnTypes[index] = Types.DATE;
		}
		else if (sample instanceof Instant || sample instanceof Timestamp || sample instanceof LocalDateTime
				|| sample instanceof OffsetDateTime || sample instanceof ZonedDateTime
				|| sample instanceof java.util.Date) {
			columnTypes[index] = Types.TIMESTAMP;
			precisions[index] = 27;
			scales[index] = 3;
		}
		else if (sample instanceof byte[]) {
			columnTypes[index] = Types.VARBINARY;
			precisions[index] = Integer.MAX_VALUE;
		}
		else {
			columnTypes[index] = Types.NVARCHAR;
			precisions[index] = 4000;
		}
	}

	private Object convertBulkValue(Object value) {
		if (value == null) {
			return null;
		}
		if (value instanceof Instant instant) {
			return Timestamp.from(instant);
		}
		if (value instanceof LocalDateTime ldt) {
			return Timestamp.valueOf(ldt);
		}
		if (value instanceof LocalDate ld) {
			return Date.valueOf(ld);
		}
		if (value instanceof OffsetDateTime odt) {
			return Timestamp.from(odt.toInstant());
		}
		if (value instanceof ZonedDateTime zdt) {
			return Timestamp.from(zdt.toInstant());
		}
		if (value instanceof java.util.Date date && !(value instanceof Date) && !(value instanceof Timestamp)) {
			return new Timestamp(date.getTime());
		}
		if (value instanceof Enum<?> enumVal) {
			return enumVal.name();
		}
		return value;
	}

	private Object findFirstNonNull(List<Map<String, Object>> rowList, String colName) {
		for (Map<String, Object> row : rowList) {
			if (row != null) {
				Object val = row.get(colName);
				if (val != null) {
					return val;
				}
			}
		}
		return null;
	}

}
