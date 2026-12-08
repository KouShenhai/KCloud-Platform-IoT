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

package org.laokou.iot.thing.model.model.enums;

import lombok.Getter;
import org.laokou.common.i18n.util.EnumParser;
import org.laokou.common.i18n.util.JacksonUtils;
import org.laokou.common.i18n.util.ObjectUtils;
import org.laokou.common.i18n.util.ParamValidator;
import org.laokou.iot.thing.model.model.valueobject.ColumnTypeV;

/**
 * @author laokou
 */
@Getter
public enum DataType {

	INT("int", "整数型") {
		@Override
		public ParamValidator.Validate validate(String spec) {
			return JacksonUtils.toBean(spec, IntType.class).checkValue();
		}

		@Override
		public ColumnTypeV getColumnType(String spec) {
			LongType type = JacksonUtils.toBean(spec, IntType.class);
			String step = type.getStep();
			String precision = type.getPrecision();
			if (ObjectUtils.equals(Precision.STANDARD.getCode(), precision)) {
				return ColumnTypeV.builder().type(ColumnType.FLOAT).build();
			}
			else if (ObjectUtils.equals(Precision.HIGH.getCode(), precision)) {
				return ColumnTypeV.builder()
					.type(ColumnType.DECIMAL)
					.length(18)
					.scale(step.substring(2).length())
					.build();
			}
			return ColumnTypeV.builder().type(ColumnType.INT).build();
		}
	},
	LONG("long", "长整数型") {
		@Override
		public ParamValidator.Validate validate(String spec) {
			return JacksonUtils.toBean(spec, LongType.class).checkValue();
		}

		@Override
		public ColumnTypeV getColumnType(String spec) {
			LongType type = JacksonUtils.toBean(spec, LongType.class);
			String step = type.getStep();
			String precision = type.getPrecision();
			if (ObjectUtils.equals(Precision.STANDARD.getCode(), precision)) {
				return ColumnTypeV.builder().type(ColumnType.DOUBLE).build();
			}
			else if (ObjectUtils.equals(Precision.HIGH.getCode(), precision)) {
				return ColumnTypeV.builder()
					.type(ColumnType.DECIMAL)
					.length(24)
					.scale(step.substring(2).length())
					.build();
			}
			return ColumnTypeV.builder().type(ColumnType.BIGINT).build();
		}
	},
	TEXT("text", "文本型") {
		@Override
		public ParamValidator.Validate validate(String spec) {
			return JacksonUtils.toBean(spec, TextType.class).checkValue();
		}

		@Override
		public ColumnTypeV getColumnType(String spec) {
			TextType type = JacksonUtils.toBean(spec, TextType.class);
			int length = Integer.parseInt(type.getLength());
			if (length > 4000) {
				return ColumnTypeV.builder().type(ColumnType.TEXT).length(length).build();
			}
			return ColumnTypeV.builder().type(ColumnType.VARCHAR).length(length).build();
		}
	},
	BOOLEAN("boolean", "布尔型") {
		@Override
		public ParamValidator.Validate validate(String spec) {
			return JacksonUtils.toBean(spec, BooleanType.class).checkValue();
		}

		@Override
		public ColumnTypeV getColumnType(String spec) {
			return ColumnTypeV.builder().type(ColumnType.BOOLEAN).build();
		}
	},
	ENUM("enum", "枚举") {
		@Override
		public ParamValidator.Validate validate(String spec) {
			return JacksonUtils.toBean(spec, EnumType.class).checkValue();
		}

		@Override
		public ColumnTypeV getColumnType(String spec) {
			EnumType type = JacksonUtils.toBean(spec, EnumType.class);
			return ColumnTypeV.builder().type(ColumnType.VARCHAR).length(Integer.parseInt(type.getLength())).build();
		}
	};

	private final String code;

	private final String desc;

	DataType(String code, String desc) {
		this.code = code;
		this.desc = desc;
	}

	public abstract ParamValidator.Validate validate(String spec);

	public abstract ColumnTypeV getColumnType(String spec);

	public static DataType getByCode(String code) {
		return EnumParser.parse(DataType.class, DataType::getCode, code);
	}

}
