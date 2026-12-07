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

package org.laokou.common.storage.util;

import org.laokou.common.i18n.common.exception.BizException;

import java.util.regex.Pattern;

/**
 * 标识符与 SQL 字面量安全校验工具，防止 DDL/DML 拼接引发 SQL 注入.
 *
 * @author laokou
 */
public final class IdentifierValidator {

	private static final Pattern SAFE_IDENTIFIER = Pattern.compile("^[a-zA-Z_][a-zA-Z0-9_$.-]{0,127}$");

	private static final Pattern SAFE_PATH = Pattern.compile("^[a-zA-Z_][a-zA-Z0-9_$.-]{0,255}$");

	private static final Pattern SAFE_DEFAULT_EXPR = Pattern.compile("^[a-zA-Z0-9_\\s'\".,:+\\-()]{1,128}$");

	private IdentifierValidator() {
	}

	public static String requireIdentifier(String identifier, String label) {
		if (identifier == null || identifier.isBlank()) {
			throw new BizException("B_Storage_InvalidIdentifier", label + "不能为空");
		}
		String trimmed = identifier.trim();
		if (!SAFE_IDENTIFIER.matcher(trimmed).matches()) {
			throw new BizException("B_Storage_InvalidIdentifier", "非法的" + label + "：" + trimmed);
		}
		return trimmed;
	}

	public static String requirePath(String path, String label) {
		if (path == null || path.isBlank()) {
			throw new BizException("B_Storage_InvalidPath", label + "不能为空");
		}
		String trimmed = path.trim();
		if (!SAFE_PATH.matcher(trimmed).matches() || trimmed.contains("..")) {
			throw new BizException("B_Storage_InvalidPath", "非法的" + label + "：" + trimmed);
		}
		return trimmed;
	}

	public static String requireDefaultExpression(String expr) {
		String trimmed = expr.trim();
		if (!SAFE_DEFAULT_EXPR.matcher(trimmed).matches() || trimmed.contains("--") || trimmed.contains("/*")) {
			throw new BizException("B_Storage_InvalidDefaultValue", "非法的默认值表达式：" + trimmed);
		}
		return trimmed;
	}

	public static String escapeSqlString(String value) {
		if (value == null) {
			return "";
		}
		return value.replace("'", "''");
	}

}
