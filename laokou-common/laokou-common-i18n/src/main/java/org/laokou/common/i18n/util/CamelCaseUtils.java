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

package org.laokou.common.i18n.util;

/**
 * 驼峰命名转换工具类.
 *
 * @author laokou
 */
public final class CamelCaseUtils {

	private static final char UNDERSCORE = '_';

	private CamelCaseUtils() {
	}

	/**
	 * 驼峰转小写下划线（如 {@code userName -> user_name}，{@code HTTPServer -> http_server}）.
	 * @param str 驼峰字符串
	 * @return 小写下划线字符串
	 */
	public static String toUnderscore(String str) {
		return convert(str, false);
	}

	/**
	 * 驼峰转大写下划线（如 {@code userName -> USER_NAME}，{@code HTTPServer -> HTTP_SERVER}）.
	 * @param str 驼峰字符串
	 * @return 大写下划线字符串
	 */
	public static String toUpperUnderscore(String str) {
		return convert(str, true);
	}

	private static String convert(String str, boolean upperCase) {
		if (StringExtUtils.isEmpty(str)) {
			return str;
		}
		int len = str.length();
		StringBuilder sb = new StringBuilder(len + 4);
		for (int i = 0; i < len; i++) {
			char c = str.charAt(i);
			if (Character.isUpperCase(c)) {
				if (shouldInsertUnderscore(str, i, len)) {
					sb.append(UNDERSCORE);
				}
				sb.append(upperCase ? c : Character.toLowerCase(c));
			}
			else {
				sb.append(upperCase ? Character.toUpperCase(c) : c);
			}
		}
		return sb.toString();
	}

	private static boolean shouldInsertUnderscore(String str, int index, int len) {
		if (index == 0) {
			return false;
		}
		char prev = str.charAt(index - 1);
		if (prev == UNDERSCORE) {
			return false;
		}
		if (Character.isLowerCase(prev) || Character.isDigit(prev)) {
			return true;
		}
		return Character.isUpperCase(prev) && index + 1 < len && Character.isLowerCase(str.charAt(index + 1));
	}

}
