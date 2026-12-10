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

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import lombok.RequiredArgsConstructor;
import org.laokou.common.storage.core.model.ColumnDefinition;
import org.laokou.iot.device.model.DeviceA;
import org.laokou.iot.product.gateway.StorageGateway;
import org.laokou.iot.product.model.ProductA;
import org.laokou.iot.thing.model.convertor.ThingModelConvertor;
import org.laokou.iot.thing.model.gatewayimpl.database.ThingModelMapper;
import org.laokou.iot.thing.model.gatewayimpl.database.dataobject.ThingModelDO;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * @author laokou
 */
@Component
@RequiredArgsConstructor
public class StorageGatewayImpl implements StorageGateway {

	private final ThingModelMapper thingModelMapper;

	@Override
	public void createTable(ProductA productA) {

	}

	@Override
	public void createTable(DeviceA deviceA) {

	}

	@Override
	public void addColumns(ProductA productA) {
		List<ColumnDefinition> list = ThingModelConvertor
			.toDefinitions(getThingModelList(productA.getProductE().getModelIds()));
	}

	@Override
	public void addColumns(DeviceA deviceA) {

	}

	private List<ThingModelDO> getThingModelList(List<Long> modelIds) {
		return thingModelMapper.selectList(Wrappers.lambdaQuery(ThingModelDO.class)
			.in(ThingModelDO::getId, modelIds)
			.select(ThingModelDO::getCode, ThingModelDO::getName, ThingModelDO::getDataType, ThingModelDO::getSpec)
			.orderByAsc(ThingModelDO::getSort, ThingModelDO::getId));
	}

}
