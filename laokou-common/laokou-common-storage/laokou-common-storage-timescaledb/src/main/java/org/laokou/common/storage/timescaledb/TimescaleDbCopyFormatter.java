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
import org.laokou.common.storage.util.IdentifierValidator;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZonedDateTime;
import java.util.Date;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

/**
 * TimescaleDB / PostgreSQL 原生 COPY FROM STDIN（TEXT 格式）零拷贝流式编码器.
 *
 * @author laokou
 */
public final class TimescaleDbCopyFormatter {

	public static final int DEFAULT_BUFFER_SIZE = 65536;

	private static final String NULL_TOKEN = "\\N";

	private TimescaleDbCopyFormatter() {
	}

	/**
	 * 构建 PostgreSQL 原生 COPY FROM STDIN SQL.
	 */
	public static String buildCopySql(String tableName, List<String> columns) {
		String safeTable = "\"" + IdentifierValidator.requireIdentifier(tableName, "表名") + "\"";
		if (columns == null || columns.isEmpty()) {
			throw new BizException("B_Storage_InsertColumnsEmpty", "COPY 写入列不能为空");
		}
		StringBuilder cols = new StringBuilder();
		for (int i = 0; i < columns.size(); i++) {
			if (i > 0) {
				cols.append(", ");
			}
			cols.append("\"").append(IdentifierValidator.requireIdentifier(columns.get(i), "字段名")).append("\"");
		}
		return "COPY " + safeTable + " (" + cols + ") FROM STDIN WITH (FORMAT TEXT, NULL '\\N')";
	}

	/**
	 * 将单行数据编码为 PostgreSQL COPY TEXT 格式（Tab 分隔 + LF 换行）.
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
	 * 创建流式 UTF-8 InputStream，边读取边按块编码，避免大批量写入导致内存峰值 OOM.
	 */
	public static InputStream createCopyInputStream(List<String> columns, List<Map<String, Object>> rows) {
		return new CopyRowsInputStream(columns, rows, DEFAULT_BUFFER_SIZE);
	}

	private static void appendValue(StringBuilder sb, Object value) {
		if (value == null) {
			sb.append(NULL_TOKEN);
			return;
		}
		if (value instanceof Boolean boolVal) {
			sb.append(boolVal ? 't' : 'f');
			return;
		}
		if (value instanceof Number numVal) {
			sb.append(numVal);
			return;
		}
		if (value instanceof Instant instant) {
			sb.append(instant);
			return;
		}
		if (value instanceof OffsetDateTime odt) {
			sb.append(odt);
			return;
		}
		if (value instanceof ZonedDateTime zdt) {
			sb.append(zdt.toOffsetDateTime());
			return;
		}
		if (value instanceof Timestamp ts) {
			sb.append(ts.toInstant());
			return;
		}
		if (value instanceof java.sql.Date sqlDate) {
			sb.append(sqlDate.toLocalDate());
			return;
		}
		if (value instanceof Date date) {
			sb.append(Instant.ofEpochMilli(date.getTime()));
			return;
		}
		if (value instanceof LocalDateTime ldt) {
			sb.append(ldt);
			return;
		}
		if (value instanceof LocalDate ld) {
			sb.append(ld);
			return;
		}
		if (value instanceof byte[] bytes) {
			// COPY TEXT 格式下 bytea 十六进制前缀 \x 需转义反斜杠为 \\x
			sb.append("\\\\x").append(HexFormat.of().formatHex(bytes));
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
				case '\b' -> sb.append("\\b");
				case '\f' -> sb.append("\\f");
				default -> sb.append(ch);
			}
		}
	}

	private static final class CopyRowsInputStream extends InputStream {

		private final List<String> columns;

		private final List<Map<String, Object>> rows;

		private final int targetChunkChars;

		private final StringBuilder charBuffer;

		private int rowCursor;

		private byte[] currentBytes = new byte[0];

		private int byteOffset;

		private CopyRowsInputStream(List<String> columns, List<Map<String, Object>> rows, int targetChunkChars) {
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
