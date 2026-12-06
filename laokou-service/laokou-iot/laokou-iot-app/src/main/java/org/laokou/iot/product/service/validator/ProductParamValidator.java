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

package org.laokou.iot.product.service.validator;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.laokou.common.context.util.UserUtils;
import org.laokou.common.core.util.CollectionExtUtils;
import org.laokou.common.i18n.util.ObjectUtils;
import org.laokou.common.i18n.util.ParamValidator;
import org.laokou.iot.product.category.gatewayimpl.database.ProductCategoryMapper;
import org.laokou.iot.product.category.gatewayimpl.database.dataobject.ProductCategoryDO;
import org.laokou.iot.product.gatewayimpl.database.ProductMapper;
import org.laokou.iot.product.gatewayimpl.database.ProductModelMapper;
import org.laokou.iot.product.gatewayimpl.database.dataobject.ProductDO;
import org.laokou.iot.product.model.ProductA;
import org.laokou.iot.product.model.entity.ProductE;
import org.laokou.iot.thing.model.gatewayimpl.database.ThingModelMapper;
import org.laokou.iot.thing.model.gatewayimpl.database.dataobject.ThingModelDO;
import org.springframework.util.StringUtils;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * @author laokou
 */
final class ProductParamValidator {

	private ProductParamValidator() {
	}

	static ParamValidator.Validate validateId(ProductA productA) {
		Long id = productA.getId();
		if (ObjectUtils.isNull(id)) {
			return ParamValidator.invalidate("产品ID不能为空");
		}
		return ParamValidator.validate();
	}

	static ParamValidator.Validate validateName(ProductA productA, ProductMapper productMapper) {
		ProductE productE = productA.getProductE();
		String name = productE.getName();
		if (!StringUtils.hasText(name)) {
			return ParamValidator.invalidate("产品名称不能为空");
		}
		if (name.length() > 50) {
			return ParamValidator.invalidate("产品名称长度不能超过50个字符");
		}
		if (productA.isSave() && productMapper.selectCount(Wrappers.lambdaQuery(ProductDO.class)
			.eq(ProductDO::getName, name)
			.eq(ProductDO::getTenantId, UserUtils.getTenantId())) > 0) {
			return ParamValidator.invalidate("产品名称已存在");
		}
		if (productA.isModify() && productMapper.selectCount(Wrappers.lambdaQuery(ProductDO.class)
			.eq(ProductDO::getName, name)
			.eq(ProductDO::getTenantId, UserUtils.getTenantId())
			.ne(ProductDO::getId, productE.getId())) > 0) {
			return ParamValidator.invalidate("产品名称已存在");
		}
		return ParamValidator.validate();
	}

	static ParamValidator.Validate validateCategoryId(ProductA productA, ProductCategoryMapper productCategoryMapper) {
		Long categoryId = productA.getProductE().getCategoryId();
		if (ObjectUtils.isNull(categoryId)) {
			return ParamValidator.invalidate("产品类别不能为空");
		}
		if (productCategoryMapper
			.selectCount(Wrappers.lambdaQuery(ProductCategoryDO.class).eq(ProductCategoryDO::getId, categoryId)) == 0) {
			return ParamValidator.invalidate("产品类别不存在");
		}
		return ParamValidator.validate();
	}

	static ParamValidator.Validate validateModelIds(ProductA productA, ThingModelMapper thingModelMapper,
			ProductModelMapper productModelMapper) {
		List<Long> modelIds = productA.getProductE().getModelIds();
		Set<Long> modelIdSet = new HashSet<>(modelIds.stream().filter(Objects::nonNull).toList());
		if (CollectionExtUtils.isEmpty(modelIdSet)) {
			return ParamValidator.invalidate("物模型IDS不能为空");
		}
		Long count = thingModelMapper
			.selectCount(Wrappers.lambdaQuery(ThingModelDO.class).in(ThingModelDO::getId, modelIdSet));
		if (count != modelIdSet.size()) {
			return ParamValidator.invalidate("物模型不存在");
		}
		if (productA.isModify()
				&& !modelIdSet.containsAll(productModelMapper.selectModelIdsByProductId(productA.getId()))) {
			return ParamValidator.invalidate("已绑定的物模型不允许删除");
		}
		return ParamValidator.validate();
	}

}
