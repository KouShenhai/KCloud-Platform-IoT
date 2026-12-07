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

import org.laokou.common.i18n.common.exception.BizException;
import org.laokou.common.storage.util.IdentifierValidator;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Date;
import java.util.List;
import java.util.Map;

/**
 * MySQL 原生 LOAD DATA LOCAL INFILE（TSV 流式协议）零落盘流式编码器.
 *
 * @author laokou
 */
public final class MySqlLocalInfileFormatter {

	public static final int DEFAULT_BUFFER_SIZE = 65536;

	private static final String NULL_TOKEN = "\\N";

	private static final DateTimeFormatter MYSQL_DATETIME_FORMATTER = DateTimeFormatter
		.ofPattern("yyyy-MM-dd HH:mm:ss.SSS");

	private MySqlLocalInfileFormatter() {
	}

	/**
	 * 构建 MySQL 原生 LOAD DATA LOCAL INFILE SQL.
	 */
	public static String buildLoadDataSql(String tableName, List<String> columns) {
		String safeTable = "`" + IdentifierValidator.requireIdentifier(tableName, "表名") + "`";
		if (columns == null || columns.isEmpty()) {
			throw new BizException("B_Storage_InsertColumnsEmpty", "LOAD DATA 写入列不能为空");
		}
		StringBuilder cols = new StringBuilder();
		for (int i = 0; i < columns.size(); i++) {
			if (i > 0) {
				cols.append(", ");
			}
			cols.append("`").append(IdentifierValidator.requireIdentifier(columns.get(i), "字段名")).append("`");
		}
		return "LOAD DATA LOCAL INFILE 'laokou_storage_stream.tsv' INTO TABLE " + safeTable
				+ " CHARACTER SET utf8mb4 FIELDS TERMINATED BY '\\t' ESCAPED BY '\\\\' LINES TERMINATED BY '\\n' ("
				+ cols + ")";
	}

	/**
	 * 将单行数据编码为 MySQL LOAD DATA TSV 行.
	 */
	public static void appendRow(StringBuilder sb, List<String> columns, Map<String, Object> row) {
		for (int i = 0; i < columns.size(); i++) {
			if (i > 0) {
				sb.append('\t');
			}
			Object value = row != null ? row.get(columns.get(i)) : null;
			appendValue(sb, value);
		}
		sb.append('\n');
	}

	/**
	 * 创建流式 UTF-8 InputStream，边读取边按块编码，无临时文件落盘、无大对象 OOM.
	 */
	public static InputStream createLocalInfileStream(List<String> columns, List<Map<String, Object>> rows) {
		return new LocalInfileRowsInputStream(columns, rows, DEFAULT_BUFFER_SIZE);
	}

	private static void appendValue(StringBuilder sb, Object value) {
		if (value == null) {
			sb.append(NULL_TOKEN);
			return;
		}
		if (value instanceof Boolean boolVal) {
			sb.append(boolVal ? '1' : '0');
			return;
		}
		if (value instanceof Number numVal) {
			sb.append(numVal);
			return;
		}
		if (value instanceof Instant instant) {
			sb.append(MYSQL_DATETIME_FORMATTER.format(LocalDateTime.ofInstant(instant, ZoneId.systemDefault())));
			return;
		}
		if (value instanceof OffsetDateTime odt) {
			sb.append(MYSQL_DATETIME_FORMATTER.format(odt.atZoneSameInstant(ZoneId.systemDefault()).toLocalDateTime()));
			return;
		}
		if (value instanceof ZonedDateTime zdt) {
			sb.append(
					MYSQL_DATETIME_FORMATTER.format(zdt.withZoneSameInstant(ZoneId.systemDefault()).toLocalDateTime()));
			return;
		}
		if (value instanceof Timestamp ts) {
			sb.append(MYSQL_DATETIME_FORMATTER.format(ts.toLocalDateTime()));
			return;
		}
		if (value instanceof java.sql.Date sqlDate) {
			sb.append(sqlDate.toLocalDate());
			return;
		}
		if (value instanceof Date date) {
			sb.append(MYSQL_DATETIME_FORMATTER
				.format(LocalDateTime.ofInstant(Instant.ofEpochMilli(date.getTime()), ZoneId.systemDefault())));
			return;
		}
		if (value instanceof LocalDateTime ldt) {
			sb.append(MYSQL_DATETIME_FORMATTER.format(ldt));
			return;
		}
		if (value instanceof LocalDate ld) {
			sb.append(ld);
			return;
		}
		if (value instanceof byte[] bytes) {
			appendEscapedText(sb, new String(bytes, StandardCharsets.UTF_8));
			return;
		}
		if (value instanceof Enum<?> enumVal) {
			appendEscapedText(sb, enumVal.name());
			return;
		}
		appendEscapedText(sb, String.valueOf(value));
	}

	private static void appendEscapedText(StringBuilder sb, String text) {
		for (int i = 0; i < text.length(); i++) {
			char ch = text.charAt(i);
			switch (ch) {
				case '\\' -> sb.append("\\\\");
				case '\t' -> sb.append("\\t");
				case '\n' -> sb.append("\\n");
				case '\r' -> sb.append("\\r");
				case '\0' -> sb.append("\\0");
				default -> sb.append(ch);
			}
		}
	}

	private static final class LocalInfileRowsInputStream extends InputStream {

		private final List<String> columns;

		private final List<Map<String, Object>> rows;

		private final int targetChunkChars;

		private final StringBuilder charBuffer;

		private int rowCursor;

		private byte[] currentBytes = new byte[0];

		private int byteOffset;

		private LocalInfileRowsInputStream(List<String> columns, List<Map<String, Object>> rows, int targetChunkChars) {
			this.columns = columns;
			this.rows = rows;
			this.targetChunkChars = Math.max(4096, targetChunkChars);
			this.charBuffer = new StringBuilder(this.targetChunkChars + 1024);
		}

		@Override
		public int read() throws IOException {
			if (!ensureBuffer()) {
				return -1;
			}
			return currentBytes[byteOffset++] & 0xFF;
		}

		@Override
		public int read(byte[] b, int off, int len) throws IOException {
			if (len == 0) {
				return 0;
			}
			if (!ensureBuffer()) {
				return -1;
			}
			int available = currentBytes.length - byteOffset;
			int toCopy = Math.min(len, available);
			System.arraycopy(currentBytes, byteOffset, b, off, toCopy);
			byteOffset += toCopy;
			return toCopy;
		}

		private boolean ensureBuffer() {
			while (byteOffset >= currentBytes.length) {
				if (rowCursor >= rows.size()) {
					return false;
				}
				charBuffer.setLength(0);
				while (rowCursor < rows.size() && charBuffer.length() < targetChunkChars) {
					appendRow(charBuffer, columns, rows.get(rowCursor++));
				}
				currentBytes = charBuffer.toString().getBytes(StandardCharsets.UTF_8);
				byteOffset = 0;
			}
			return true;
		}

	}

}
