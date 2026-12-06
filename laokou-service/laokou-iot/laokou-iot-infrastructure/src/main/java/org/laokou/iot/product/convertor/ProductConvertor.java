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

package org.laokou.iot.product.convertor;

import org.laokou.iot.product.dto.clientobject.ProductCO;
import org.laokou.iot.product.factory.ProductDomainFactory;
import org.laokou.iot.product.gatewayimpl.database.dataobject.ProductDO;
import org.laokou.iot.product.model.ProductA;
import org.laokou.iot.product.model.entity.ProductE;
import org.laokou.iot.product.gatewayimpl.database.dataobject.ProductModelDO;
import org.laokou.iot.thing.model.convertor.ThingModelConvertor;
import org.laokou.iot.thing.model.gatewayimpl.database.dataobject.ThingModelDO;

import java.util.ArrayList;
import java.util.List;

/**
 *
 * 产品转换器.
 *
 * @author laokou
 */
public final class ProductConvertor {

	private ProductConvertor() {
	}

	public static ProductDO toDataObject(ProductA productA) {
		ProductDO productDO = new ProductDO();
		ProductE productE = productA.getProductE();
		productDO.setId(productA.getId());
		productDO.setName(productE.getName());
		productDO.setCategoryId(productE.getCategoryId());
		productDO.setImgUrl(productE.getImgUrl());
		productDO.setRemark(productE.getRemark());
		return productDO;
	}

	public static List<ProductCO> toClientObjects(List<ProductDO> list) {
		return list.stream().map(ProductConvertor::toClientObj).toList();
	}

	public static ProductCO toClientObject(ProductDO productDO, List<ThingModelDO> thingModels) {
		ProductCO productCO = toClientObj(productDO);
		productCO.setThingModels(ThingModelConvertor.toClientObjects(thingModels));
		productCO.setModelIds(thingModels.stream().map(ThingModelDO::getId).toList());
		return productCO;
	}

	public static ProductCO toClientObj(ProductDO productDO) {
		ProductCO productCO = new ProductCO();
		productCO.setId(productDO.getId());
		productCO.setName(productDO.getName());
		productCO.setCategoryId(productDO.getCategoryId());
		productCO.setImgUrl(productDO.getImgUrl());
		productCO.setRemark(productDO.getRemark());
		productCO.setCreateTime(productDO.getCreateTime());
		return productCO;
	}

	public static List<ProductModelDO> toDataObjects(ProductA productA) {
		Long productId = productA.getId();
		List<Long> modelIds = productA.getProductE().getModelIds();
		int num = modelIds.size();
		List<Long> ids = productA.createBatchProductModelIds(num);
		List<ProductModelDO> list = new ArrayList<>(num);
		for (int i = 0; i < num; i++) {
			ProductModelDO productModelDO = new ProductModelDO();
			productModelDO.setId(ids.get(i));
			productModelDO.setProductId(productId);
			productModelDO.setModelId(modelIds.get(i));
			list.add(productModelDO);
		}
		return list;
	}

	public static ProductE toEntity(ProductCO productCO) {
		return ProductDomainFactory.createProductE()
			.toBuilder()
			.id(productCO.getId())
			.name(productCO.getName())
			.categoryId(productCO.getCategoryId())
			.imgUrl(productCO.getImgUrl())
			.remark(productCO.getRemark())
			.modelIds(productCO.getModelIds())
			.build();
	}

}
