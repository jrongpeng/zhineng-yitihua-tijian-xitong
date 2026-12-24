-- admin 操作人员：可检科室 = 全部启用科室（幂等）
SET @codes := (SELECT GROUP_CONCAT(dept_code ORDER BY sort_no, id) FROM pe_exam_dept WHERE IFNULL(status_flag,1)=1);
SET @names := (SELECT GROUP_CONCAT(dept_name ORDER BY sort_no, id) FROM pe_exam_dept WHERE IFNULL(status_flag,1)=1);

INSERT INTO md_operator (operator_code, operator_name, phone, role_id, role_code, role_name,
  permission_codes, inspect_dept_codes, inspect_dept_names,
  discount_flag, discount_rate, status_flag, sort_no, remark, create_by, update_by)
SELECT 'admin', '系统管理员', NULL, 1, 'ADMIN', '系统管理员',
  (SELECT GROUP_CONCAT(m.menu_code) FROM sys_role_menu rm JOIN sys_menu m ON m.id = rm.menu_id
    WHERE rm.role_id = 1 AND m.menu_code LIKE '%:%'),
  @codes, @names, 0, 100.00, 1, 1, '系统管理员账号：可检科室为全部科室', 'system', 'system'
FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM md_operator WHERE operator_code = 'admin');

UPDATE md_operator
   SET inspect_dept_codes = @codes, inspect_dept_names = @names, update_by = 'system'
 WHERE operator_code = 'admin';
