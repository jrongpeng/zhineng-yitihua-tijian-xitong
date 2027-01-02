SELECT table_name, column_name, column_type, is_nullable, column_key
FROM information_schema.columns WHERE table_schema='hms'
AND table_name IN ('sys_table_filter','sys_table_filter_memory','sys_menu_click_log','sys_user_menu_sort','sys_menu_config','sys_table_column_pref','report_template_ref')
ORDER BY table_name, ordinal_position;