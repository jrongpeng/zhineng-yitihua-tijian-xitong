-- ============================================================
-- 管理员账号初始化（Web 后台登录用）
-- 默认账号：admin / Admin@123456
-- 密码为 BCrypt 哈希，首次登录后请立即修改
-- 可单独执行：mysql -uhms -p hms < sql/admin-init.sql
-- ============================================================
SET NAMES utf8mb4;

INSERT INTO sys_user (id, institution_id, campus_id, username, password, real_name, phone,
                      user_type, login_fail_count, status, created_by)
VALUES (1000000000000000100, 1000000000000000001, 1000000000000000002,
        'admin', '$2a$10$6IfkYJsho6Cex8OB/ztXpur6UnqsxGICv0E9keVDiqR4FnVmrORI2',
        '系统管理员', '13800000000', 1, 0, 1, 0)
ON DUPLICATE KEY UPDATE password = VALUES(password), status = 1,
                        real_name = VALUES(real_name), login_fail_count = 0, lock_until = NULL;

-- 绑定 ADMIN 角色（角色 ID=1，由 data.sql 初始化）
INSERT INTO sys_user_role (user_id, role_id) VALUES (1000000000000000100, 1)
ON DUPLICATE KEY UPDATE role_id = VALUES(role_id);
