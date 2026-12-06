import { SessionDrawer } from '@/pages/IoT/Device/SessionDrawer';
import {
	closeSession,
	getSessionById,
	openSession,
	pageSession,
	removeSession,
} from '@/services/iot/session';
import { trim } from '@/utils/format';
import { useAccess, useIntl } from '@@/exports';
import { DeleteOutlined, PlusOutlined } from '@ant-design/icons';
import { ProColumns, ProTable } from '@ant-design/pro-components';
import type { ActionType } from '@ant-design/pro-components';
import { Button, message, Modal } from 'antd';
import { TableRowSelection } from 'antd/es/table/interface';
import { useRef, useState } from 'react';
import { v7 as uuidV7 } from 'uuid';

type TableColumns = {
	id: number;
	name: string | undefined;
	host: string | undefined;
	port: number | undefined;
	username: string | undefined;
	password: string | undefined;
	state: number | undefined;
	createTime: string | undefined;
};

export default () => {
	const access = useAccess();
	const intl = useIntl();
	const t = (id: string, values?: Record<string, any>) =>
		intl.formatMessage({ id }, values);
	const actionRef = useRef<ActionType | null>(null);
	const [modalVisit, setModalVisit] = useState(false);
	const [dataSource, setDataSource] = useState<any>({});
	const [title, setTitle] = useState('');
	const [readOnly, setReadOnly] = useState(false);
	const [ids, setIds] = useState<any>([]);
	const [requestId, setRequestId] = useState('');
	const [pendingIds, setPendingIds] = useState<number[]>([]);

	const changeSessionState = async (record: TableColumns) => {
		setPendingIds((ids) => [...ids, record.id]);
		try {
			const res = await (record.state === 0
				? openSession(record.id)
				: closeSession(record.id));
			if (res.code === 'OK') {
				message.success(
					t(
						record.state === 0
							? 'iot.session.openSuccess'
							: 'iot.session.closeSuccess',
					),
				);
				actionRef.current?.reload();
			}
		} finally {
			setPendingIds((ids) => ids.filter((id) => id !== record.id));
		}
	};

	const getPageQueryParam = (params: any) => {
		return {
			pageSize: params?.pageSize,
			pageNum: params?.current,
			pageIndex: params?.pageSize * (params?.current - 1),
			id: params?.id,
			name: trim(params?.name),
			state: params?.stateValue,
			params: {
				startTime: params?.startDate
					? `${params.startDate} 00:00:00`
					: undefined,
				endTime: params?.endDate
					? `${params.endDate} 23:59:59`
					: undefined,
			},
		};
	};

	const rowSelection: TableRowSelection<TableColumns> = {
		onChange: (selectedRowKeys) => {
			const ids: number[] = [];
			selectedRowKeys.forEach((item) => {
				ids.push(item as number);
			});
			setIds(ids);
		},
	};

	const columns: ProColumns<TableColumns>[] = [
		{
			title: t('common.number'),
			dataIndex: 'index',
			valueType: 'indexBorder',
			width: 85,
		},
		{
			title: t('iot.session.id'),
			dataIndex: 'id',
			valueType: 'text',
			width: 150,
		},
		{
			title: t('iot.session.name'),
			dataIndex: 'name',
			valueType: 'text',
			ellipsis: true,
			fieldProps: {
				placeholder: t('iot.session.placeholder.name'),
			},
		},
		{
			title: t('iot.session.host'),
			dataIndex: 'host',
			valueType: 'text',
			ellipsis: true,
			search: false,
		},
		{
			title: t('iot.session.port'),
			dataIndex: 'port',
			valueType: 'digit',
			search: false,
			width: 120,
			fieldProps: {
				stringMode: true,
			},
		},
		{
			title: t('iot.session.state'),
			key: 'stateValue',
			dataIndex: 'stateValue',
			valueType: 'select',
			hideInTable: true,
			fieldProps: {
				valueType: 'select',
				mode: 'single',
				placeholder: t('iot.session.placeholder.state'),
				options: [
					{
						value: 0,
						label: t('iot.session.close'),
					},
					{
						value: 1,
						label: t('iot.session.open'),
					},
				],
			}
		},
		{
			title: t('iot.session.state'),
			dataIndex: 'state',
			search: false,
			ellipsis: true,
			valueEnum: {
				'0': { text: t('iot.session.close'), status: 'Error' },
				'1': { text: t('iot.session.open'), status: 'Success' },
			},
		},
		{
			title: t('common.createTime'),
			key: 'createTime',
			dataIndex: 'createTime',
			valueType: 'dateTime',
			search: false,
			width: 160,
			ellipsis: true,
		},
		{
			title: t('common.createTime'),
			key: 'createTimeValue',
			dataIndex: 'createTimeValue',
			valueType: 'dateRange',
			hideInTable: true,
			fieldProps: {
				placeholder: [
					t('common.selectStartTime'),
					t('common.selectEndTime'),
				],
			},
			search: {
				transform: (value) => {
					return {
						startDate: value[0],
						endDate: value[1],
					};
				},
			},
		},
		{
			title: t('common.operation'),
			valueType: 'option',
			key: 'option',
			render: (_, record) => [
				access.canSessionModify &&
					(record.state === 0 || record.state === 1) && (
						<Button
							key={record.state === 0 ? 'open' : 'close'}
							type="link"
							size="small"
							loading={pendingIds.includes(record.id)}
							onClick={() => changeSessionState(record)}
						>
							{record.state === 0
								? t('iot.session.open')
								: t('iot.session.close')}
						</Button>
					),
				access.canSessionGetDetail && (
					<a
						key="get"
						onClick={() => {
							getSessionById({ id: record?.id }).then((res) => {
								setTitle(t('iot.session.view'));
								setDataSource(res?.data);
								setModalVisit(true);
								setReadOnly(true);
							});
						}}
					>
						{t('common.view')}
					</a>
				),
				access.canSessionModify && (
					<a
						key="modify"
						onClick={() => {
							getSessionById({ id: record?.id }).then((res) => {
								setTitle(t('iot.session.modify'));
								setDataSource(res?.data);
								setModalVisit(true);
								setReadOnly(false);
							});
						}}
					>
						{t('common.modify')}
					</a>
				),
				access.canSessionRemove && (
					<a
						key="remove"
						onClick={() => {
							Modal.confirm({
								title: t('confirm.deleteTitle'),
								content: t('confirm.deleteContent'),
								okText: t('common.ok'),
								cancelText: t('common.cancel'),
								onOk: () => {
									removeSession([record?.id]).then((res) => {
										if (res.code === 'OK') {
											message
												.success(
													t('toast.deleteSuccess'),
												)
												.then();
											// @ts-ignore
											actionRef?.current?.reload();
										}
									});
								},
							});
						}}
					>
						{t('common.delete')}
					</a>
				),
			],
		},
	];

	return (
		<>
			<SessionDrawer
				modalVisit={modalVisit}
				setModalVisit={setModalVisit}
				title={title}
				readOnly={readOnly}
				dataSource={dataSource}
				onComponent={async () => {
					// @ts-ignore
					actionRef?.current?.reload();
				}}
				requestId={requestId}
				setRequestId={setRequestId}
			/>

			<ProTable<TableColumns>
				actionRef={actionRef}
				columns={columns}
				request={async (params) => {
					return pageSession(getPageQueryParam(params)).then(
						(res) => {
							return Promise.resolve({
								data: res?.data?.records,
								total: parseInt(res?.data?.total || 0),
								success: true,
							});
						},
					);
				}}
				rowKey="id"
				pagination={{
					showQuickJumper: true,
					showSizeChanger: false,
					pageSize: 10,
				}}
				search={{
					layout: 'vertical',
					defaultCollapsed: true,
				}}
				rowSelection={{ ...rowSelection }}
				toolBarRender={() => [
					access.canSessionSave && (
						<Button
							key="save"
							type="primary"
							icon={<PlusOutlined />}
							onClick={() => {
								setTitle(t('iot.session.insert'));
								setRequestId(uuidV7());
								setReadOnly(false);
								setModalVisit(true);
								setDataSource({
									id: undefined,
									name: '',
									host: '127.0.0.1',
									port: 1883,
									username: '',
									password: '',
									state: 0,
								});
							}}
						>
							{t('common.insert')}
						</Button>
					),
					access.canSessionRemove && (
						<Button
							key="remove"
							type="primary"
							danger
							icon={<DeleteOutlined />}
							onClick={() => {
								if (ids.length === 0) {
									message
										.warning(t('toast.selectAtLeastOne'))
										.then();
									return;
								}
								Modal.confirm({
									title: t('confirm.deleteTitle'),
									content: t('confirm.deleteContent'),
									okText: t('common.ok'),
									cancelText: t('common.cancel'),
									onOk: async () => {
										removeSession(ids).then((res) => {
											if (res.code === 'OK') {
												message
													.success(
														t(
															'toast.deleteSuccess',
														),
													)
													.then();
												// @ts-ignore
												actionRef?.current?.reload();
											}
										});
									},
								});
							}}
						>
							{t('common.delete')}
						</Button>
					),
				]}
				dateFormatter="string"
				toolbar={{
					title: t('menu.iot.device.session'),
					tooltip: t('menu.iot.device.session'),
				}}
			/>
		</>
	);
};
