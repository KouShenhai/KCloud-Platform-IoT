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

package org.laokou.common.i18n;

import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.laokou.common.i18n.util.CamelCaseUtils;

/**
 * @author laokou
 */
class CamelCaseUtilsTest {

	@Test
	void test_toUnderscore_withNullOrEmpty() {
		Assertions.assertThat(CamelCaseUtils.toUnderscore(null)).isNull();
		Assertions.assertThat(CamelCaseUtils.toUnderscore("")).isEmpty();
		Assertions.assertThat(CamelCaseUtils.toUnderscore("   ")).isEqualTo("   ");
	}

	@Test
	void test_toUnderscore_withLowerCamelCase() {
		Assertions.assertThat(CamelCaseUtils.toUnderscore("userName")).isEqualTo("user_name");
		Assertions.assertThat(CamelCaseUtils.toUnderscore("helloWorldTest")).isEqualTo("hello_world_test");
		Assertions.assertThat(CamelCaseUtils.toUnderscore("aB")).isEqualTo("a_b");
		Assertions.assertThat(CamelCaseUtils.toUnderscore("a")).isEqualTo("a");
		Assertions.assertThat(CamelCaseUtils.toUnderscore("username")).isEqualTo("username");
	}

	@Test
	void test_toUnderscore_withPascalCase() {
		Assertions.assertThat(CamelCaseUtils.toUnderscore("UserName")).isEqualTo("user_name");
		Assertions.assertThat(CamelCaseUtils.toUnderscore("HelloWorldTest")).isEqualTo("hello_world_test");
		Assertions.assertThat(CamelCaseUtils.toUnderscore("A")).isEqualTo("a");
	}

	@Test
	void test_toUnderscore_withAcronyms() {
		Assertions.assertThat(CamelCaseUtils.toUnderscore("HTTPServer")).isEqualTo("http_server");
		Assertions.assertThat(CamelCaseUtils.toUnderscore("getHTTPResponseCode")).isEqualTo("get_http_response_code");
		Assertions.assertThat(CamelCaseUtils.toUnderscore("XMLHttpRequest")).isEqualTo("xml_http_request");
		Assertions.assertThat(CamelCaseUtils.toUnderscore("deviceID")).isEqualTo("device_id");
		Assertions.assertThat(CamelCaseUtils.toUnderscore("userIPAddress")).isEqualTo("user_ip_address");
		Assertions.assertThat(CamelCaseUtils.toUnderscore("ID")).isEqualTo("id");
		Assertions.assertThat(CamelCaseUtils.toUnderscore("getATest")).isEqualTo("get_a_test");
	}

	@Test
	void test_toUnderscore_withDigits() {
		Assertions.assertThat(CamelCaseUtils.toUnderscore("ipv4Address")).isEqualTo("ipv4_address");
		Assertions.assertThat(CamelCaseUtils.toUnderscore("HTTP2Server")).isEqualTo("http2_server");
		Assertions.assertThat(CamelCaseUtils.toUnderscore("v2API")).isEqualTo("v2_api");
		Assertions.assertThat(CamelCaseUtils.toUnderscore("user123")).isEqualTo("user123");
	}

	@Test
	void test_toUnderscore_withExistingUnderscores() {
		Assertions.assertThat(CamelCaseUtils.toUnderscore("already_snake_case")).isEqualTo("already_snake_case");
		Assertions.assertThat(CamelCaseUtils.toUnderscore("ALREADY_SNAKE_CASE")).isEqualTo("already_snake_case");
		Assertions.assertThat(CamelCaseUtils.toUnderscore("User_Name")).isEqualTo("user_name");
		Assertions.assertThat(CamelCaseUtils.toUnderscore("_userName")).isEqualTo("_user_name");
		Assertions.assertThat(CamelCaseUtils.toUnderscore("_UserName")).isEqualTo("_user_name");
		Assertions.assertThat(CamelCaseUtils.toUnderscore("userName_")).isEqualTo("user_name_");
	}

	@Test
	void test_toUnderscore_withSpecialCharacters() {
		Assertions.assertThat(CamelCaseUtils.toUnderscore("user-Name")).isEqualTo("user-name");
		Assertions.assertThat(CamelCaseUtils.toUnderscore("user Name")).isEqualTo("user name");
	}

	@Test
	void test_toUpperUnderscore() {
		Assertions.assertThat(CamelCaseUtils.toUpperUnderscore(null)).isNull();
		Assertions.assertThat(CamelCaseUtils.toUpperUnderscore("")).isEmpty();
		Assertions.assertThat(CamelCaseUtils.toUpperUnderscore("userName")).isEqualTo("USER_NAME");
		Assertions.assertThat(CamelCaseUtils.toUpperUnderscore("UserName")).isEqualTo("USER_NAME");
		Assertions.assertThat(CamelCaseUtils.toUpperUnderscore("HTTPServer")).isEqualTo("HTTP_SERVER");
		Assertions.assertThat(CamelCaseUtils.toUpperUnderscore("getHTTPResponseCode"))
			.isEqualTo("GET_HTTP_RESPONSE_CODE");
		Assertions.assertThat(CamelCaseUtils.toUpperUnderscore("already_snake_case")).isEqualTo("ALREADY_SNAKE_CASE");
	}

}
