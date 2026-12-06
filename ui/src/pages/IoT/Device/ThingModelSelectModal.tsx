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
	remark?: string;
	locked?: boolean;
};

type ThingModelRecord = {
	id: number | string;
	code?: string;
	name?: string;
	dataType?: string;
	remark?: string;
};

interface ThingModelSelectModalProps {
	open: boolean;
	onCancel: () => void;
	onConfirm: (selectedItems: BoundThingModelItem[]) => void;
	boundIds: Set<string>;
}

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

	useEffect(() => {
		if (open) {
			setSelectedMap(new Map());
			actionRef.current?.reloadAndRest?.();
		}
	}, [open]);

	const selectedRowKeys = useMemo(
		() => Array.from(selectedMap.values()).map((item) => item.id),
		[selectedMap],
	);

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
			width: 110,
			ellipsis: true,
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
			width={860}
			destroyOnHidden
			maskClosable={false}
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
