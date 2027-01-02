SELECT id,user_id,data_level,scope_type,scope_ids FROM sys_user_data_scope;
SELECT id,campus_name FROM org_campus;
SELECT campus_id, COUNT(*) c FROM pe_critical_value WHERE is_deleted=0 GROUP BY campus_id;
SELECT campus_id, COUNT(*) c FROM pe_positive_notice WHERE is_deleted=0 GROUP BY campus_id;
SELECT id,dept_name FROM pe_exam_dept LIMIT 5;
