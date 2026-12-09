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
import lombok.extern.slf4j.Slf4j;
import org.laokou.common.storage.core.model.StorageConfig;
import org.laokou.common.storage.jdbc.JdbcDialect;
import org.laokou.common.storage.jdbc.JdbcStorageClient;

// @formatter:off
/**
 * TDengine 高并发存储客户端：
 * <ul>
 * <li>WebSocket 模式默认采用原生 {@link TaosPrepareStatement}（Stmt2 列式二进制参数绑定）， 免 SQL拼接与解析，支持单子表与多子表合批写入；</li>
 * </ul>
 * @author laokou
 */
// @formatter:on
@Slf4j
public class TDengineStorageClient extends JdbcStorageClient {

	public TDengineStorageClient(StorageConfig config, JdbcDialect dialect) {
		super(config, dialect);
	}

}
