SELECT setval(
	pg_get_serial_sequence('public.sys_dict_item', 'id'),
	COALESCE((SELECT MAX(id) FROM public.sys_dict_item), 1),
	true
);

INSERT INTO public.sys_dict_item (
	creator, editor, create_time, update_time, del_flag, version, tenant_id, dept_id,
	name, code, sort, remark, status, dict_id
)
SELECT 1, 1, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 0, 0, 1, 1,
	'IoTDB Table model', 'table_model', 3, 'IoTDB Table model', 0, 4
WHERE NOT EXISTS (
	SELECT 1
	FROM public.sys_dict_item
	WHERE dict_id = 4 AND code = 'table_model'
)
ON CONFLICT (id) DO NOTHING;
