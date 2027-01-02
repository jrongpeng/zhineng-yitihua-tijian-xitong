SELECT param_group, COUNT(*) n FROM sys_param GROUP BY param_group;
SELECT param_key,param_name,param_value,param_group FROM sys_param ORDER BY param_key LIMIT 40;
