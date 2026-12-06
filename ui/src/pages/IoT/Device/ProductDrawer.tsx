import { modifyProduct, saveProduct } from '@/services/iot/product';
import { useIntl } from '@@/exports';
import {
	LockOutlined,
	MinusCircleOutlined,
	PlusOutlined,
} from '@ant-design/icons';
import {
	DrawerForm,
	ProFormText,
	ProFormTreeSelect,
} from '@ant-design/pro-components';
import { ProFormTextArea } from '@ant-design/pro-form';
import { Button, Form, message, Select, Space, Tag, Typography } from 'antd';
import React, { useEffect, useMemo, useRef, useState } from 'react';
import { v7 as uuidV7 } from 'uuid';

export type ThingModelOption = {
	label: string;
	value: number | string;
	code?: string;
	name?: string;
};

type ModelBindingItem = {
	modelId?: number | string;
	locked?: boolean;
};

type TableColumns = {
	id?: number;
	name: string | undefined;
	categoryId: number | undefined;
	imgUrl: string | undefined;
	remark: string | undefined;
	modelIds?: (number | string)[];
	createTime: string | undefined;
};

type ProductFormValues = TableColumns & {
	modelBindings?: ModelBindingItem[];
};

interface ProductDrawerProps {
	modalVisit: boolean;
	setModalVisit: (visible: boolean) => void;
	title: string;
	readOnly: boolean;
	dataSource: TableColumns;
	categoryTree: any[];
	thingModelOptions?: ThingModelOption[];
	onComponent: () => void;
	requestId: string;
	setRequestId: (requestId: string) => void;
}

export const ProductDrawer: React.FC<ProductDrawerProps> = ({
	modalVisit,
	setModalVisit,
	title,
	readOnly,
	dataSource,
	categoryTree,
	thingModelOptions = [],
	onComponent,
	requestId,
	setRequestId,
}) => {
	const intl = useIntl();
	const t = (id: string, values?: Record<string, any>) =>
		intl.formatMessage({ id }, values);
	const [form] = Form.useForm<ProductFormValues>();
	const [loading, setLoading] = useState(false);

	const thingModelOptionMap = useMemo(() => {
		const map = new Map<string, ThingModelOption>();
		thingModelOptions.forEach((option) => {
			map.set(String(option.value), option);
		});
		return map;
	}, [thingModelOptions]);

	const thingModelOptionMapRef = useRef(thingModelOptionMap);
	thingModelOptionMapRef.current = thingModelOptionMap;

	const isSavedProduct =
		dataSource?.id !== undefined && dataSource?.id !== null;

	const lockedModelIds = useMemo<(number | string)[]>(() => {
		if (!isSavedProduct || !Array.isArray(dataSource?.modelIds)) {
			return [];
		}
		return dataSource.modelIds;
	}, [isSavedProduct, dataSource?.modelIds]);

	const lockedModelIdSet = useMemo(() => {
		return new Set(lockedModelIds.map((id) => String(id)));
	}, [lockedModelIds]);

	const initialValues = useMemo<ProductFormValues>(() => {
		const rawModelIds = Array.isArray(dataSource?.modelIds)
			? dataSource.modelIds
			: [];
		const modelBindings: ModelBindingItem[] =
			rawModelIds.length > 0
				? rawModelIds.map((modelId) => {
						const matched = thingModelOptionMapRef.current.get(
							String(modelId),
						);
						return {
							modelId: matched ? matched.value : modelId,
							locked: isSavedProduct,
						};
					})
				: readOnly
					? []
					: [{ modelId: undefined, locked: false }];
		return {
			...dataSource,
			modelBindings,
		};
	}, [dataSource, isSavedProduct, readOnly]);

	const watchedModelBindings = Form.useWatch('modelBindings', form) || [];

	useEffect(() => {
		if (modalVisit) {
			form.setFieldsValue(initialValues);
		} else {
			form.resetFields();
		}
	}, [modalVisit, initialValues, form]);

	return (
		<DrawerForm<ProductFormValues>
			form={form}
			open={modalVisit}
			title={title}
			drawerProps={{
				destroyOnClose: true,
				closable: false,
				maskClosable: false,
			}}
			initialValues={initialValues}
			onOpenChange={setModalVisit}
			autoFocusFirstInput
			submitter={{
				submitButtonProps: {
					disabled: loading,
					style: {
						display: readOnly ? 'none' : 'inline-block',
					},
				},
			}}
			onFinish={async (value) => {
				const submittedModelIds = (value.modelBindings || [])
					.map((item) => item?.modelId)
					.filter(
						(id): id is number | string =>
							id !== undefined && id !== null && id !== '',
					);

				if (submittedModelIds.length === 0) {
					message
						.warning(t('iot.product.required.thingModelAtLeastOne'))
						.then();
					return false;
				}

				const seen = new Set<string>();
				for (const id of submittedModelIds) {
					const key = String(id);
					if (seen.has(key)) {
						message.warning(t('iot.product.duplicate.thingModel')).then();
						return false;
					}
					seen.add(key);
				}

				if (
					value.id !== undefined &&
					lockedModelIds.some((id) => !seen.has(String(id)))
				) {
					message.error(t('iot.product.thingModel.lockedError')).then();
					return false;
				}

				const { modelBindings: _ignored, ...rest } = value;
				const co: API.ProductCO = {
					...rest,
					modelIds: submittedModelIds as number[],
				};

				setLoading(true);
				if (value.id === undefined) {
					saveProduct({ co }, requestId)
						.then((res) => {
							if (res.code === 'OK') {
								message.success(t('toast.saveSuccess')).then();
								setModalVisit(false);
								onComponent();
							}
						})
						.finally(() => {
							setRequestId(uuidV7());
							setLoading(false);
						});
				} else {
					modifyProduct({ co })
						.then((res) => {
							if (res.code === 'OK') {
								message.success(t('toast.modifySuccess')).then();
								setModalVisit(false);
								onComponent();
							}
						})
						.finally(() => {
							setLoading(false);
						});
				}
			}}
		>
			<ProFormText
				disabled={loading}
				name="id"
				label="ID"
				hidden={true}
			/>

			<ProFormText
				disabled={loading}
				readonly={readOnly}
				name="name"
				label={t('iot.product.name')}
				placeholder={t('iot.product.placeholder.name')}
				fieldProps={{ maxLength: 50 }}
				rules={[
					{
						required: true,
						message: t('iot.product.required.name'),
					},
				]}
			/>

			<ProFormTreeSelect
				disabled={loading}
				name="categoryId"
				label={t('iot.product.categoryId')}
				readonly={readOnly}
				allowClear={true}
				placeholder={t('iot.product.placeholder.categoryId')}
				rules={[
					{
						required: true,
						message: t('iot.product.required.categoryId'),
					},
				]}
				fieldProps={{
					treeDefaultExpandAll: true,
					treeData: categoryTree,
					fieldNames: {
						label: 'name',
						value: 'id',
						children: 'children',
					},
				}}
			/>

			<Form.Item
				label={t('iot.product.thingModel')}
				required={!readOnly}
				extra={
					!readOnly && lockedModelIds.length > 0 ? (
						<Typography.Text type="secondary" style={{ fontSize: 12 }}>
							{t('iot.product.thingModel.lockedTip')}
						</Typography.Text>
					) : undefined
				}
			>
				{readOnly ? (
					initialValues.modelBindings &&
					initialValues.modelBindings.length > 0 ? (
						<Space wrap>
							{initialValues.modelBindings.map((item, idx) => {
								const key = String(item.modelId ?? idx);
								const label =
									item.modelId !== undefined
										? thingModelOptionMap.get(String(item.modelId))
												?.label || String(item.modelId)
										: '-';
								return (
									<Tag key={key} icon={<LockOutlined />}>
										{label}
									</Tag>
								);
							})}
						</Space>
					) : (
						'-'
					)
				) : (
					<Form.List
						name="modelBindings"
						rules={[
							{
								validator: async (_, items) => {
									if (!Array.isArray(items) || items.length === 0) {
										return Promise.reject(
											new Error(
												t(
													'iot.product.required.thingModelAtLeastOne',
												),
											),
										);
									}
								},
							},
						]}
					>
						{(fields, { add, remove }, { errors }) => {
							const noMoreOptions =
								thingModelOptions.length === 0 ||
								fields.length >= thingModelOptions.length;
							return (
								<div
									style={{
										display: 'flex',
										flexDirection: 'column',
										gap: 8,
										width: '100%',
									}}
								>
									{fields.map(({ key, name, ...restField }) => {
										const currentItem =
											watchedModelBindings[name];
										const isLocked =
											Boolean(currentItem?.locked) ||
											(currentItem?.modelId !== undefined &&
												currentItem?.modelId !== null &&
												lockedModelIdSet.has(
													String(currentItem.modelId),
												));

										const otherSelectedIds = new Set<string>();
										watchedModelBindings.forEach((item, idx) => {
											if (
												idx !== name &&
												item?.modelId !== undefined &&
												item?.modelId !== null &&
												item?.modelId !== ''
											) {
												otherSelectedIds.add(String(item.modelId));
											}
										});

										const rowOptions = thingModelOptions.map(
											(opt) => ({
												...opt,
												disabled: otherSelectedIds.has(
													String(opt.value),
												),
											}),
										);

										return (
											<div
												key={key}
												style={{
													display: 'flex',
													alignItems: 'flex-start',
													gap: 8,
												}}
											>
												<Form.Item
													{...restField}
													name={[name, 'modelId']}
													style={{ flex: 1, marginBottom: 0 }}
													rules={[
														{
															required: true,
															message: t(
																'iot.product.required.thingModel',
															),
														},
														{
															validator: async (_, val) => {
																if (
																	val === undefined ||
																	val === null ||
																	val === ''
																) {
																	return;
																}
																const list: ModelBindingItem[] =
																	form.getFieldValue(
																		'modelBindings',
																	) || [];
																const count = list.filter(
																	(item) =>
																		item?.modelId !==
																			undefined &&
																		item?.modelId !== null &&
																		String(item.modelId) ===
																			String(val),
																).length;
																if (count > 1) {
																	throw new Error(
																		t(
																			'iot.product.duplicate.thingModel',
																		),
																	);
																}
															},
														},
													]}
												>
													<Select
														disabled={loading || isLocked}
														allowClear={!isLocked}
														showSearch
														optionFilterProp="label"
														placeholder={t(
															'iot.product.placeholder.thingModel',
														)}
														options={rowOptions}
													/>
												</Form.Item>
												{isLocked ? (
													<Tag
														icon={<LockOutlined />}
														style={{
															marginTop: 5,
															marginInlineEnd: 0,
														}}
													>
														{t('iot.product.thingModel.locked')}
													</Tag>
												) : (
													<Button
														type="text"
														danger
														disabled={loading}
														icon={<MinusCircleOutlined />}
														onClick={() => remove(name)}
													/>
												)}
											</div>
										);
									})}
									<Button
										type="dashed"
										block
										disabled={loading || noMoreOptions}
										icon={<PlusOutlined />}
										onClick={() =>
											add({ modelId: undefined, locked: false })
										}
									>
										{fields.length >= thingModelOptions.length &&
										thingModelOptions.length > 0
											? t('iot.product.thingModel.noMore')
											: t('iot.product.thingModel.add')}
									</Button>
									<Form.ErrorList errors={errors} />
								</div>
							);
						}}
					</Form.List>
				)}
			</Form.Item>

			<ProFormTextArea
				disabled={loading}
				readonly={readOnly}
				name="remark"
				label={t('iot.product.remark')}
				placeholder={t('iot.product.placeholder.remark')}
				fieldProps={{ maxLength: 400 }}
			/>

			{readOnly && (
				<ProFormText
					disabled={loading}
					readonly={true}
					name="createTime"
					label={t('common.createTime')}
				/>
			)}
		</DrawerForm>
	);
};
