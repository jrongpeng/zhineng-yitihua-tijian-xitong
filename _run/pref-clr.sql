DELETE FROM sys_user_menu_sort WHERE user_id=1000000000000000100;
DELETE FROM sys_menu_click_log WHERE user_id=1000000000000000100;
DELETE FROM sys_table_filter_memory WHERE page_code='reg.list';
SELECT 'sort' k, COUNT(*) n FROM sys_user_menu_sort
UNION ALL SELECT 'clicklog', COUNT(*) FROM sys_menu_click_log
UNION ALL SELECT 'filtermem', COUNT(*) FROM sys_table_filter_memory
UNION ALL SELECT 'tablefilter', COUNT(*) FROM sys_table_filter
UNION ALL SELECT 'menuconfig', COUNT(*) FROM sys_menu_config;