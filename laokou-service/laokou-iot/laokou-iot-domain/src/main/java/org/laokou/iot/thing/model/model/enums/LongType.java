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

import lombok.Data;
import org.laokou.common.i18n.util.ParamValidator;
import org.laokou.common.i18n.util.StringExtUtils;
import org.springframework.util.StringUtils;

import java.io.Serial;
import java.io.Serializable;
import java.util.Arrays;

/**
 * @author laokou
 */
@Data
public class LongType implements Serializable {

	@Serial
	private static final long serialVersionUID = -1L;

	private String min;

	private String max;

	private String unit;

	private String step;

	private String precision;

	public ParamValidator.Validate checkValue() {
		String min = getMin();
		String max = getMax();
		String step = getStep();
		String precision = getPrecision();
		long minVal = getMinVal();
		long maxVal = getMaxVal();
		Long minValue = null;
		Long maxValue = null;
		if (StringUtils.hasText(min)) {
			minValue = Long.parseLong(min);
		}
		if (StringUtils.hasText(max)) {
			maxValue = Long.parseLong(max);
		}
		if (minValue != null && (minValue < minVal || minValue > maxVal)) {
			return ParamValidator.invalidate(String.format("最小值超出范围，最小值必须为%d~%d", minVal, maxVal));
		}
		if (maxValue != null && (maxValue < minVal || maxValue > maxVal)) {
			return ParamValidator.invalidate(String.format("最大值超出范围，最大值必须为%d~%d", minVal, maxVal));
		}
		if (minValue != null && maxValue != null && minValue >= maxValue) {
			return ParamValidator.invalidate("最大值必须大于最小值");
		}
		if (StringExtUtils.isEmpty(step) && StringUtils.hasText(precision)) {
			return ParamValidator.invalidate("请选择步长");
		}
		if (StringUtils.hasText(step) && !Arrays.stream(Step.values()).map(Step::getCode).toList().contains(step)) {
			return ParamValidator.invalidate("步长不存在");
		}
		if (StringUtils.hasText(step) && StringExtUtils.isEmpty(precision)) {
			return ParamValidator.invalidate("请选择精度");
		}
		if (StringUtils.hasText(step) && StringUtils.hasText(precision)
				&& !Arrays.stream(Precision.values()).map(Precision::getCode).toList().contains(precision)) {
			return ParamValidator.invalidate("精度不存在");
		}
		return ParamValidator.validate();
	}

	protected long getMinVal() {
		return -10000000000000000L;
	}

	protected long getMaxVal() {
		return 10000000000000000L;
	}

}
