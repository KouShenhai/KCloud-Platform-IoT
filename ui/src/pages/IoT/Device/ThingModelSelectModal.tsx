import { listDictItem } from '@/services/admin/dictItem';
import { pageThingModel } from '@/services/iot/thingModel';
import { trim } from '@/utils/format';
import { useIntl } from '@@/exports';
import { LockOutlined } from '@ant-design/icons';
import {
	type ActionType,
	type ProColumns,
	ProTable,
} from '@ant-design/pro-components';
import { Modal, Tag } from 'antd';
import React, { useEffect, useMemo, useRef, useState } from 'react';

export type BoundThingModelItem = {
	id: number | string;
	code?: string;
	name?: string;
	dataType?: string;
	spec?: string;
	remark?: string;
	locked?: boolean;
};

type ThingModelRecord = {
	id: number | string;
	code?: string;
	name?: string;
	dataType?: string;
	spec?: string;
	remark?: string;
};

type DictOption = {
	label: string;
	value: string;
};

interface ThingModelSelectModalProps {
	open: boolean;
	onCancel: () => void;
	onConfirm: (selectedItems: BoundThingModelItem[]) => void;
	boundIds: Set<string>;
}

const parseSpec = (spec?: string): Record<string, any> => {
	if (typeof spec !== 'string' || !spec.trim()) {
		return {};
	}
	try {
		const parsed = JSON.parse(spec);
		return parsed && typeof parsed === 'object' ? parsed : {};
	} catch {
		return {};
	}
};

const hasSpecValue = (val: unknown) =>
	val !== undefined && val !== null && val !== '';

export const ThingModelSelectModal: React.FC<ThingModelSelectModalProps> = ({
	open,
	onCancel,
	onConfirm,
	boundIds,
}) => {
	const intl = useIntl();
	const t = (id: string, values?: Record<string, any>) =>
		intl.formatMessage({ id }, values);
	const actionRef = useRef<ActionType | null>(null);
	const [selectedMap, setSelectedMap] = useState<
		Map<string, BoundThingModelItem>
	>(new Map());
	const [dataUnitOptions, setDataUnitOptions] = useState<DictOption[]>([]);
	const [numberPrecisions, setNumberPrecisions] = useState<DictOption[]>([]);
	const dictLoadedRef = useRef(false);

	useEffect(() => {
		if (!open) {
			return;
		}
		setSelectedMap(new Map());
		actionRef.current?.reloadAndRest?.();
		if (!dictLoadedRef.current) {
			dictLoadedRef.current = true;
			getDataUnit().catch(console.log)
			getNumberPrecision().catch(console.log)
		}
	}, [open]);

	const getNumberPrecision = async () => {
		const  res = await listDictItem({dictCode: 'thing_model_number_precision'});
		setNumberPrecisions(res?.data?.map((item: any) => ({
			label: item.name,
			value: item.code
		})))
	}

	const getDataUnit = async () => {
		const  res = await listDictItem({dictCode: 'thing_model_data_unit'});
		setDataUnitOptions(res?.data?.map((item: any) => ({
			label: item.name,
			value: item.code
		})))
	}

	const dataUnitMap = useMemo(() => {
		const map = new Map<string, string>();
		dataUnitOptions.forEach((opt) => {
			map.set(opt.value, opt.label);
		});
		return map;
	}, [dataUnitOptions]);

	const numberPrecisionMap = useMemo(() => {
		const map = new Map<string, string>();
		numberPrecisions.forEach((opt) => {
			map.set(opt.value, opt.label);
		});
		return map;
	}, [numberPrecisions]);

	const selectedRowKeys = useMemo(
		() => Array.from(selectedMap.values()).map((item) => item.id),
		[selectedMap],
	);

	const renderSpec = (record: ThingModelRecord) => {
		const data = parseSpec(record?.spec);
		const lines: React.ReactNode[] = [];

		if (record?.dataType === 'enum') {
			if (hasSpecValue(data?.length)) {
				lines.push(
					<div key="length" style={{ fontSize: 12 }}>
						{t('iot.thingModel.length')}：
						<span style={{ color: '#fd5251' }}>{data.length}</span>
					</div>,
				);
			}
			if (Array.isArray(data?.list)) {
				data.list.forEach((item: any, index: number) => {
					lines.push(
						<div key={item?.code ?? index} style={{ fontSize: 12 }}>
							{item?.desc}：
							<span style={{ color: '#fd5251' }}>{item?.code}</span>
						</div>,
					);
				});
			}
		} else if (record?.dataType === 'int' || record?.dataType === 'long') {
			if (hasSpecValue(data?.min)) {
				lines.push(
					<div key="min" style={{ fontSize: 12 }}>
						{t('iot.thingModel.min')}：
						<span style={{ color: '#fd5251' }}>{data.min}</span>
					</div>,
				);
			}
			if (hasSpecValue(data?.max)) {
				lines.push(
					<div key="max" style={{ fontSize: 12 }}>
						{t('iot.thingModel.max')}：
						<span style={{ color: '#fd5251' }}>{data.max}</span>
					</div>,
				);
			}
			if (hasSpecValue(data?.step)) {
				lines.push(
					<div key="step" style={{ fontSize: 12 }}>
						{t('iot.thingModel.step')}：
						<span style={{ color: '#fd5251' }}>{data.step}</span>
					</div>,
				);
			}
			if (hasSpecValue(data?.unit)) {
				lines.push(
					<div key="unit" style={{ fontSize: 12 }}>
						{t('iot.thingModel.unit')}：
						<span style={{ color: '#fd5251' }}>
							{dataUnitMap.get(String(data.unit)) || data.unit}
						</span>
					</div>,
				);
			}
			if (hasSpecValue(data?.precision)) {
				lines.push(
					<div key="precision" style={{ fontSize: 12 }}>
						精度：
						<span style={{ color: '#fd5251' }}>
							{numberPrecisionMap.get(String(data.precision)) || data.precision}
						</span>
					</div>,
				);
			}
		} else if (record?.dataType === 'boolean') {
			if (hasSpecValue(data?.falseText)) {
				lines.push(
					<div key="falseText" style={{ fontSize: 12 }}>
						{t('iot.thingModel.falseText')}：
						<span style={{ color: '#fd5251' }}>{data.falseText}</span>
					</div>,
				);
			}
			if (hasSpecValue(data?.trueText)) {
				lines.push(
					<div key="trueText" style={{ fontSize: 12 }}>
						{t('iot.thingModel.trueText')}：
						<span style={{ color: '#fd5251' }}>{data.trueText}</span>
					</div>,
				);
			}
		} else if (record?.dataType === 'text') {
			if (hasSpecValue(data?.length)) {
				lines.push(
					<div key="length" style={{ fontSize: 12 }}>
						{t('iot.thingModel.length')}：
						<span style={{ color: '#fd5251' }}>{data.length}</span>
					</div>,
				);
			}
		}

		return lines.length > 0 ? <>{lines}</> : '-';
	};

	const columns: ProColumns<ThingModelRecord>[] = [
		{
			title: t('iot.thingModel.code'),
			dataIndex: 'code',
			valueType: 'text',
			ellipsis: true,
			fieldProps: {
				placeholder: t('iot.thingModel.placeholder.code'),
			},
		},
		{
			title: t('iot.thingModel.name'),
			dataIndex: 'name',
			valueType: 'text',
			ellipsis: true,
			fieldProps: {
				placeholder: t('iot.thingModel.placeholder.name'),
			},
		},
		{
			title: t('iot.thingModel.dataType'),
			dataIndex: 'dataType',
			valueType: 'text',
			search: false,
			width: 120,
			ellipsis: true,
		},
		{
			title: t('iot.thingModel.spec'),
			dataIndex: 'spec',
			valueType: 'text',
			search: false,
			width: 180,
			render: (_, record) => renderSpec(record),
		},
		{
			title: t('iot.thingModel.remark'),
			dataIndex: 'remark',
			valueType: 'text',
			search: false,
			ellipsis: true,
		},
		{
			title: t('iot.product.thingModel.status'),
			dataIndex: 'bindingStatus',
			search: false,
			width: 100,
			render: (_, record) =>
				boundIds.has(String(record.id)) ? (
					<Tag icon={<LockOutlined />}>
						{t('iot.product.thingModel.bound')}
					</Tag>
				) : (
					'-'
				),
		},
	];

	return (
		<Modal
			open={open}
			title={t('iot.product.thingModel.selectTitle')}
			width={1000}
			destroyOnHidden
			mask={{
				closable: false
			}}
			onCancel={onCancel}
			okText={
				selectedMap.size > 0
					? `${t('common.ok')} (${t('iot.product.thingModel.selectedCount', {
							count: selectedMap.size,
						})})`
					: t('common.ok')
			}
			cancelText={t('common.cancel')}
			okButtonProps={{ disabled: selectedMap.size === 0 }}
			onOk={() => {
				onConfirm(Array.from(selectedMap.values()));
				setSelectedMap(new Map());
			}}
		>
			<ProTable<ThingModelRecord>
				actionRef={actionRef}
				rowKey="id"
				size="small"
				columns={columns}
				options={false}
				tableAlertRender={false}
				search={{
					labelWidth: 'auto',
					defaultCollapsed: false,
					span: 8,
				}}
				pagination={{
					pageSize: 10,
					showQuickJumper: true,
					showSizeChanger: false,
				}}
				rowSelection={{
					preserveSelectedRowKeys: true,
					selectedRowKeys,
					getCheckboxProps: (record) => ({
						disabled: boundIds.has(String(record.id)),
					}),
					onSelect: (record, selected) => {
						const key = String(record.id);
						if (boundIds.has(key)) {
							return;
						}
						setSelectedMap((prev) => {
							const next = new Map(prev);
							if (selected) {
								next.set(key, {
									id: record.id,
									code: record.code,
									name: record.name,
									dataType: record.dataType,
									spec: record.spec,
									remark: record.remark,
									locked: false,
								});
							} else {
								next.delete(key);
							}
							return next;
						});
					},
					onSelectAll: (selected, _selectedRows, changeRows) => {
						setSelectedMap((prev) => {
							const next = new Map(prev);
							changeRows.forEach((record) => {
								const key = String(record.id);
								if (boundIds.has(key)) {
									return;
								}
								if (selected) {
									next.set(key, {
										id: record.id,
										code: record.code,
										name: record.name,
										dataType: record.dataType,
										spec: record.spec,
										remark: record.remark,
										locked: false,
									});
								} else {
									next.delete(key);
								}
							});
							return next;
						});
					},
				}}
				request={async (params) => {
					const pageSize = params?.pageSize || 10;
					const pageNum = params?.current || 1;
					const res = await pageThingModel({
						pageSize,
						pageNum,
						pageIndex: pageSize * (pageNum - 1),
						code: trim(params?.code),
						name: trim(params?.name),
						params: {},
					});
					return {
						data: res?.data?.records || [],
						total: parseInt(res?.data?.total || 0, 10),
						success: true,
					};
				}}
			/>
		</Modal>
	);
};
