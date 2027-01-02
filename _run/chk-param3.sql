SELECT group_code, COUNT(*) n FROM sys_param GROUP BY group_code;
SELECT param_key,param_name,param_value,param_type,group_code FROM sys_param ORDER BY group_code,param_key;
