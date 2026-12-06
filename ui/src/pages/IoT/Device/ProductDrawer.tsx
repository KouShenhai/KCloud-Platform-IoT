import {
	type BoundThingModelItem,
	ThingModelSelectModal,
} from '@/pages/IoT/Device/ThingModelSelectModal';
import { modifyProduct, saveProduct } from '@/services/iot/product';
import { useIntl } from '@@/exports';
import { LockOutlined, PlusOutlined } from '@ant-design/icons';
import {
	DrawerForm,
	ProFormText,
	ProFormTreeSelect,
} from '@ant-design/pro-components';
import { ProFormTextArea } from '@ant-design/pro-form';
import { Button, Form, message, Table, Tag, Typography } from 'antd';
import type { ColumnsType } from 'antd/es/table';
import React, { useEffect, useMemo, useState } from 'react';
import { v7 as uuidV7 } from 'uuid';

type TableColumns = {
	id?: number;
	name: string | undefined;
	categoryId: number | undefined;
	imgUrl: string | undefined;
	remark: string | undefined;
	modelIds?: (number | string)[];
	thingModels?: {
		id?: number | string;
		code?: string;
		name?: string;
		dataType?: string;
		remark?: string;
	}[];
	createTime: string | undefined;
};

type ProductFormValues = TableColumns & {
	boundThingModels?: BoundThingModelItem[];
};

interface BoundThingModelTableProps {
	value?: BoundThingModelItem[];
	onChange?: (nextValue: BoundThingModelItem[]) => void;
	readOnly: boolean;
	loading: boolean;
	lockedModelIdSet: Set<string>;
	onOpenSelectModal: () => void;
}

const BoundThingModelTable: React.FC<BoundThingModelTableProps> = ({
	value = [],
	onChange,
	readOnly,
	loading,
	lockedModelIdSet,
	onOpenSelectModal,
}) => {
	const intl = useIntl();
	const t = (id: string, values?: Record<string, any>) =>
		intl.formatMessage({ id }, values);

	const isRowLocked = (record: BoundThingModelItem) =>
		Boolean(record.locked) || lockedModelIdSet.has(String(record.id));

	const handleRemove = (id: number | string) => {
		const targetKey = String(id);
		if (lockedModelIdSet.has(targetKey)) {
			return;
		}
		onChange?.(value.filter((item) => String(item.id) !== targetKey));
	};

	const columns = useMemo<ColumnsType<BoundThingModelItem>>(() => {
		const baseColumns: ColumnsType<BoundThingModelItem> = [
			{
				title: t('iot.thingModel.code'),
				dataIndex: 'code',
				ellipsis: true,
				render: (text, record) => text || String(record.id),
			},
			{
				title: t('iot.thingModel.name'),
				dataIndex: 'name',
				ellipsis: true,
				render: (text) => text || '-',
			},
			{
				title: t('iot.thingModel.dataType'),
				dataIndex: 'dataType',
				width: 120,
				ellipsis: true,
				render: (text) => text || '-',
			},
		];

		if (!readOnly) {
			baseColumns.push(
				{
					title: t('iot.product.thingModel.status'),
					dataIndex: 'locked',
					width: 100,
					render: (_, record) =>
						isRowLocked(record) ? (
							<Tag icon={<LockOutlined />}>
								{t('iot.product.thingModel.locked')}
							</Tag>
						) : (
							<Tag color="processing">
								{t('iot.product.thingModel.pending')}
							</Tag>
						),
				},
				{
					title: t('common.operation'),
					key: 'action',
					width: 72,
					render: (_, record) =>
						isRowLocked(record) ? (
							'-'
						) : (
							<Button
								type="link"
								size="small"
								danger
								disabled={loading}
								style={{ paddingInline: 0 }}
								onClick={() => handleRemove(record.id)}
							>
								{t('common.delete')}
							</Button>
						),
				},
			);
		}

		return baseColumns;
	}, [readOnly, loading, lockedModelIdSet, value, intl]);

	return (
		<div style={{ width: '100%' }}>
			{!readOnly && (
				<div
					style={{
						display: 'flex',
						justifyContent: 'space-between',
						alignItems: 'center',
						marginBottom: 8,
					}}
				>
					<Typography.Text type="secondary" style={{ fontSize: 12 }}>
						{t('iot.product.thingModel.boundCount', {
							count: value.length,
						})}
					</Typography.Text>
					<Button
						type="primary"
						ghost
						size="small"
						disabled={loading}
						icon={<PlusOutlined />}
						onClick={onOpenSelectModal}
					>
						{t('iot.product.thingModel.add')}
					</Button>
				</div>
			)}
			<Table<BoundThingModelItem>
				rowKey="id"
				size="small"
				bordered
				columns={columns}
				dataSource={value}
				locale={{ emptyText: t('iot.product.thingModel.empty') }}
				pagination={{
					pageSize: 10,
					hideOnSinglePage: true,
					size: 'small',
				}}
			/>
		</div>
	);
};

interface ProductDrawerProps {
	modalVisit: boolean;
	setModalVisit: (visible: boolean) => void;
	title: string;
	readOnly: boolean;
	dataSource: TableColumns;
	categoryTree: any[];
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
	onComponent,
	requestId,
	setRequestId,
}) => {
	const intl = useIntl();
	const t = (id: string, values?: Record<string, any>) =>
		intl.formatMessage({ id }, values);
	const [form] = Form.useForm<ProductFormValues>();
	const [loading, setLoading] = useState(false);
	const [selectModalOpen, setSelectModalOpen] = useState(false);

	const isSavedProduct =
		dataSource?.id !== undefined && dataSource?.id !== null;

	const initialBoundThingModels = useMemo<BoundThingModelItem[]>(() => {
		if (
			Array.isArray(dataSource?.thingModels) &&
			dataSource.thingModels.length > 0
		) {
			return dataSource.thingModels
				.filter((item) => item?.id !== undefined && item?.id !== null)
				.map((item) => ({
					id: item.id as number | string,
					code: item.code,
					name: item.name,
					dataType: item.dataType,
					remark: item.remark,
					locked: isSavedProduct,
				}));
		}
		if (
			Array.isArray(dataSource?.modelIds) &&
			dataSource.modelIds.length > 0
		) {
			return dataSource.modelIds.map((modelId) => ({
				id: modelId,
				code: String(modelId),
				name: String(modelId),
				locked: isSavedProduct,
			}));
		}
		return [];
	}, [dataSource?.thingModels, dataSource?.modelIds, isSavedProduct]);

	const lockedModelIds = useMemo<(number | string)[]>(() => {
		if (!isSavedProduct) {
			return [];
		}
		return initialBoundThingModels.map((item) => item.id);
	}, [isSavedProduct, initialBoundThingModels]);

	const lockedModelIdSet = useMemo(() => {
		return new Set(lockedModelIds.map((id) => String(id)));
	}, [lockedModelIds]);

	const initialValues = useMemo<ProductFormValues>(() => {
		return {
			...dataSource,
			boundThingModels: initialBoundThingModels,
		};
	}, [dataSource, initialBoundThingModels]);

	const watchedBoundModels = Form.useWatch('boundThingModels', form) || [];

	const currentBoundIdSet = useMemo(() => {
		return new Set(watchedBoundModels.map((item) => String(item.id)));
	}, [watchedBoundModels]);

	useEffect(() => {
		if (modalVisit) {
			form.setFieldsValue(initialValues);
		} else {
			setSelectModalOpen(false);
			form.resetFields();
		}
	}, [modalVisit, initialValues, form]);

	const handleConfirmSelect = (selectedItems: BoundThingModelItem[]) => {
		const currentList: BoundThingModelItem[] =
			form.getFieldValue('boundThingModels') || [];
		const existingSet = new Set(currentList.map((item) => String(item.id)));
		const uniqueNewItems = selectedItems
			.filter((item) => !existingSet.has(String(item.id)))
			.map((item) => ({ ...item, locked: false }));
		if (uniqueNewItems.length > 0) {
			form.setFieldValue('boundThingModels', [
				...currentList,
				...uniqueNewItems,
			]);
			form.validateFields(['boundThingModels']).catch(() => {});
		}
		setSelectModalOpen(false);
	};

	return (
		<>
			<DrawerForm<ProductFormValues>
				form={form}
				width={800}
				open={modalVisit}
				title={title}
				drawerProps={{
					destroyOnHidden: true,
					closable: false,
					mask: {
					closable: false,
				}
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
					const submittedModelIds = (value.boundThingModels || [])
						.map((item) => item?.id)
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
							message
								.warning(t('iot.product.duplicate.thingModel'))
								.then();
							return false;
						}
						seen.add(key);
					}

					if (
						value.id !== undefined &&
						lockedModelIds.some((id) => !seen.has(String(id)))
					) {
						message
							.error(t('iot.product.thingModel.lockedError'))
							.then();
						return false;
					}

					const {
						boundThingModels: _ignored,
						thingModels: _ignoredThingModels,
						...rest
					} = value;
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
					name="boundThingModels"
					label={t('iot.product.thingModel')}
					required={!readOnly}
					extra={
						!readOnly && lockedModelIds.length > 0 ? (
							<Typography.Text
								type="secondary"
								style={{ fontSize: 12 }}
							>
								{t('iot.product.thingModel.lockedTip')}
							</Typography.Text>
						) : undefined
					}
					rules={
						readOnly
							? undefined
							: [
									{
										validator: async (_, items) => {
											if (
												!Array.isArray(items) ||
												items.length === 0
											) {
												return Promise.reject(
													new Error(
														t(
															'iot.product.required.thingModelAtLeastOne',
														),
													),
												);
											}
											const seen = new Set<string>();
											for (const item of items) {
												const key = String(item?.id);
												if (seen.has(key)) {
													return Promise.reject(
														new Error(
															t(
																'iot.product.duplicate.thingModel',
															),
														),
													);
												}
												seen.add(key);
											}
										},
									},
								]
					}
				>
					<BoundThingModelTable
						readOnly={readOnly}
						loading={loading}
						lockedModelIdSet={lockedModelIdSet}
						onOpenSelectModal={() => setSelectModalOpen(true)}
					/>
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

			<ThingModelSelectModal
				open={selectModalOpen}
				onCancel={() => setSelectModalOpen(false)}
				onConfirm={handleConfirmSelect}
				boundIds={currentBoundIdSet}
			/>
		</>
	);
};
