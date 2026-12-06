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

package org.laokou.iot.product.gatewayimpl;

import com.baomidou.mybatisplus.core.batch.MybatisBatch;
import com.baomidou.mybatisplus.core.toolkit.MybatisBatchUtils;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import lombok.RequiredArgsConstructor;
import org.apache.ibatis.session.SqlSessionFactory;
import org.laokou.iot.product.convertor.ProductConvertor;
import org.laokou.iot.product.gateway.ProductModelGateway;
import org.laokou.iot.product.gatewayimpl.database.ProductModelMapper;
import org.laokou.iot.product.gatewayimpl.database.dataobject.ProductModelDO;
import org.laokou.iot.product.model.ProductA;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.List;

/**
 *
 * 产品模型网关实现.
 *
 * @author laokou
 */
@Component
@RequiredArgsConstructor
public class ProductModelGatewayImpl implements ProductModelGateway {

	private final ProductModelMapper productModelMapper;

	private final SqlSessionFactory sqlSessionFactory;

	@Override
	public void createProductModel(ProductA productA) {
		insertProductModel(productA);
	}

	@Override
	public void updateProductModel(ProductA productA) {
		deleteProductModel(productA.getId());
		insertProductModel(productA);
	}

	@Override
	public void deleteProductModel(Long[] ids) {
		deleteProductModelBatch(Arrays.asList(ids));
	}

	private void insertProductModel(ProductA productA) {
		MybatisBatch.Method<ProductModelDO> mapperMethod = new MybatisBatch.Method<>(ProductModelMapper.class);
		MybatisBatchUtils.execute(sqlSessionFactory, ProductConvertor.toDataObjects(productA), mapperMethod.insert());
	}

	private void deleteProductModel(Long productId) {
		productModelMapper.update(Wrappers.lambdaUpdate(ProductModelDO.class)
			.set(ProductModelDO::getDelFlag, 1)
			.set(ProductModelDO::getVersion, 1)
			.eq(ProductModelDO::getProductId, productId)
			.eq(ProductModelDO::getVersion, 0)
			.eq(ProductModelDO::getDelFlag, 0));
	}

	private void deleteProductModelBatch(List<Long> productIds) {
		productModelMapper.update(Wrappers.lambdaUpdate(ProductModelDO.class)
			.set(ProductModelDO::getDelFlag, 1)
			.set(ProductModelDO::getVersion, 1)
			.in(ProductModelDO::getProductId, productIds)
			.eq(ProductModelDO::getVersion, 0)
			.eq(ProductModelDO::getDelFlag, 0));
	}

}
