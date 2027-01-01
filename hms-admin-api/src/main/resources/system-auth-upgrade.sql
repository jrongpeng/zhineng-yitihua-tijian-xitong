-- ============================================================
-- P1-5 用户 / 角色 / 数据权限：初始数据自举（幂等）
-- 由 SystemUserController @PostConstruct 启动时执行
-- 依赖已存在表：sys_user / sys_role / sys_user_role / sys_role_menu / sys_menu / sys_user_data_scope
-- ============================================================

-- 1. 六个内置角色补齐（机构 1000000000000000001，role_code 唯一）
INSERT IGNORE INTO sys_role (institution_id, role_code, role_name, role_type, status, created_by)
VALUES (1000000000000000001, 'ADMIN', '系统管理员', 1, 1, 0);
INSERT IGNORE INTO sys_role (institution_id, role_code, role_name, role_type, status, created_by)
VALUES (1000000000000000001, 'FRONT_DESK', '前台登记', 1, 1, 0);
INSERT IGNORE INTO sys_role (institution_id, role_code, role_name, role_type, status, created_by)
VALUES (1000000000000000001, 'DOCTOR', '总检医生', 1, 1, 0);
INSERT IGNORE INTO sys_role (institution_id, role_code, role_name, role_type, status, created_by)
VALUES (1000000000000000001, 'HEALTH_MANAGER', '健康管理师', 1, 1, 0);
INSERT IGNORE INTO sys_role (institution_id, role_code, role_name, role_type, status, created_by)
VALUES (1000000000000000001, 'SERVICE', '客服', 1, 1, 0);
INSERT IGNORE INTO sys_role (institution_id, role_code, role_name, role_type, status, created_by)
VALUES (1000000000000000001, 'ENT_ADMIN', '企业对接人', 2, 1, 0);

-- 2. 管理员拥有全部功能点（不覆盖个性化授权，只补齐缺失项）
INSERT IGNORE INTO sys_role_menu (role_id, menu_id)
SELECT r.id, m.id FROM sys_role r CROSS JOIN sys_menu m
WHERE r.role_code = 'ADMIN' AND r.is_deleted = 0;

-- 3. admin 账号必须绑定管理员角色（防止被清空后无法登录后台）
INSERT IGNORE INTO sys_user_role (user_id, role_id)
SELECT u.id, r.id FROM sys_user u CROSS JOIN sys_role r
WHERE u.username = 'admin' AND u.is_deleted = 0 AND r.role_code = 'ADMIN' AND r.is_deleted = 0;

-- 4. admin 账号补齐全院数据权限（完整查看，临时授权不限时）
INSERT INTO sys_user_data_scope (user_id, data_level, scope_type, scope_ids, start_time, end_time, grant_by)
SELECT u.id, 1, 1, NULL, NULL, NULL, u.id FROM sys_user u
WHERE u.username = 'admin' AND u.is_deleted = 0
  AND NOT EXISTS (SELECT 1 FROM sys_user_data_scope s WHERE s.user_id = u.id);
