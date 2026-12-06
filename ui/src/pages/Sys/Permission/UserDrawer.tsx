import { UploadAvatarDrawer } from '@/pages/Sys/Permission/UploadAvatarDrawer';
import { modifyUser, saveUser } from '@/services/admin/user';
import { useAccess, useIntl } from '@@/exports';
import {
	DrawerForm,
	ProFormRadio,
	ProFormSelect,
	ProFormText,
	ProFormTreeSelect,
} from '@ant-design/pro-components';
import { ProFormItem } from '@ant-design/pro-form';
import { Image, message, UploadFile } from 'antd';
import React, { useState } from 'react';
import { v7 as uuidV7 } from 'uuid';

interface UserDrawerProps {
	modalVisit: boolean;
	edit: boolean;
	setModalVisit: (visible: boolean) => void;
	title: string;
	readOnly: boolean;
	saveOnly: boolean;
	dataSource: TableColumns;
	onComponent: () => void;
	deptTreeList: any[];
	roleList: any[];
	fileList: UploadFile[];
	setFileList: (fileList: UploadFile[]) => void;
	requestId: string;
	setRequestId: (requestId: string) => void;
	logId: number;
	setLogId: (logId: number) => void;
}

type TableColumns = {
	id: number;
	username: string | undefined;
	password: string | undefined;
	status: number | undefined;
	mail: string | undefined;
	mobile: string | undefined;
	avatar: string | undefined;
	deptId: number;
	roleIds: string[];
	createTime: string | undefined;
};

export const UserDrawer: React.FC<UserDrawerProps> = ({
	modalVisit,
	setModalVisit,
	title,
	readOnly,
	dataSource,
	onComponent,
	edit,
	roleList,
	deptTreeList,
	fileList,
	setFileList,
	requestId,
	setRequestId,
	logId,
	setLogId,
	saveOnly
}) => {
	const access = useAccess();
	const intl = useIntl();
	const t = (id: string, values?: Record<string, any>) =>
		intl.formatMessage({ id }, values);
	const [previewOpen, setPreviewOpen] = useState(false);
	const [previewImage, setPreviewImage] = useState('');
	const [loading, setLoading] = useState(false);

	return (
		<DrawerForm<TableColumns>
			open={modalVisit}
			title={title}
			drawerProps={{
				destroyOnHidden: true,
				closable: false,
				mask: {
					closable: false,
				}
			}}
			initialValues={dataSource}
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
				setLoading(true);
				const co = {
					id: value?.id,
					username: value.username,
					password: value?.password,
					status: value?.status,
					mail: value?.mail,
					mobile: value?.mobile,
					avatar: logId,
					deptId: value?.deptId,
				};
				if (value.id === undefined) {
					// @ts-ignore
					saveUser({ co: co }, requestId)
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
					// @ts-ignore
					modifyUser({ co: co })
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
				name="username"
				label={t('sys.user.username')}
				tooltip={t('sys.user.tooltip.username')}
				disabled={edit}
				readonly={readOnly}
				placeholder={t('sys.user.placeholder.username')}
				rules={[
					{ required: true, message: t('sys.user.required.username') },
				]}
			/>

			{ saveOnly && (<ProFormText.Password
				initialValue={'123456'}
				name="password"
				label={t('sys.user.password')}
				tooltip={t('sys.user.tooltip.password')}
				placeholder={t('sys.user.placeholder.password')}
				rules={[
					{ required: true, message: t('sys.user.required.password') },
				]}
			/>)}

			<ProFormText
				disabled={loading}
				name="mail"
				label={t('sys.user.mail')}
				tooltip={t('sys.user.tooltip.mail')}
				readonly={readOnly}
				placeholder={t('sys.user.placeholder.mail')}
				rules={[
					{ required: true, message: t('sys.user.required.mail') },
					{
						pattern:
							/^\w+(-+.\w+)*@\w+(-.\w+)*.\w+(-.\w+)*$/,
						message: t('login.mail.invalid'),
					},
				]}
			/>

			<ProFormText
				disabled={loading}
				name="mobile"
				label={t('sys.user.mobile')}
				tooltip={t('sys.user.tooltip.mobile')}
				readonly={readOnly}
				placeholder={t('sys.user.placeholder.mobile')}
				rules={[
					{ required: true, message: t('sys.user.required.mobile') },
					{
						pattern: /^1\d{10}$/,
						message: t('login.mobile.invalid'),
					},
				]}
			/>

			<ProFormTreeSelect
				disabled={loading}
				readonly={readOnly}
				name="deptId"
				label={t('sys.user.dept')}
				allowClear={true}
				placeholder={t('sys.user.placeholder.dept')}
				rules={[
					{ required: true, message: t('sys.user.required.dept') },
				]}
				fieldProps={{
					fieldNames: {
						label: 'name',
						value: 'id',
						children: 'children',
					},
				}}
				request={async () => {
					return deptTreeList;
				}}
			/>

			{!readOnly &&
				(access.canUserModify || access.canUserModify) &&
				access.canOssUpload && (
					<ProFormItem label={t('sys.user.avatar')}>
						<UploadAvatarDrawer
							setPreviewImage={setPreviewImage}
							setPreviewOpen={setPreviewOpen}
							fileList={fileList}
							setLogId={setLogId}
							setFileList={setFileList}
						/>
					</ProFormItem>
				)}

			{readOnly && fileList.length > 0 && (
				<ProFormItem label={t('sys.user.avatar')}>
					<Image width={100} src={fileList[0].url} />
				</ProFormItem>
			)}

			<ProFormRadio.Group
				disabled={loading}
				name="status"
				label={t('sys.user.status')}
				readonly={readOnly}
				rules={[
					{ required: true, message: t('sys.user.required.status') },
				]}
				options={[
					{ label: t('common.enable'), value: 0 },
					{ label: t('common.disable'), value: 1 },
				]}
			/>

			{previewImage && (
				<Image
					wrapperStyle={{ display: 'none' }}
					preview={{
						visible: previewOpen,
						onVisibleChange: (visible) => setPreviewOpen(visible),
						afterOpenChange: (visible) =>
							!visible && setPreviewImage(''),
					}}
					src={previewImage}
				/>
			)}

			{readOnly && (
				<ProFormSelect
					disabled={loading}
					name="roleIds"
					allowClear={true}
					label={t('sys.user.roles')}
					mode={'multiple'}
					readonly={readOnly}
					options={roleList}
					placeholder={t('sys.user.placeholder.roles')}
					rules={[
						{ required: true, message: t('sys.user.required.roles') },
					]}
					fieldProps={{
						fieldNames: {
							label: 'name',
							value: 'id',
						},
					}}
				/>
			)}

			{readOnly && (
				<ProFormText
					disabled={loading}
					readonly={true}
					name="createTime"
					rules={[
						{
							required: true,
							message: t('sys.role.validate.createTimeRequired'),
						},
					]}
					label={t('common.createTime')}
				/>
			)}
		</DrawerForm>
	);
};
