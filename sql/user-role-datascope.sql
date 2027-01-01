-- ============================================================
-- P1-5 用户 / 角色 / 数据权限
-- 与 hms-admin-api/src/main/resources/system-auth-upgrade.sql 保持一致
-- 后端 SystemUserController 通过 @PostConstruct bootstrap() 自举执行
-- 本文件供新环境手工执行 / 结构对齐
-- ============================================================

-- 1. 系统用户（主键非自增，用雪花 ID；用户名在机构内唯一）
CREATE TABLE IF NOT EXISTS sys_user (
  id                      BIGINT       NOT NULL COMMENT '主键（雪花ID）',
  institution_id          BIGINT       NOT NULL COMMENT '所属机构',
  campus_id               BIGINT       DEFAULT NULL COMMENT '所属院区，空表示全院',
  username                VARCHAR(64)  NOT NULL COMMENT '登录账号',
  password                VARCHAR(128) NOT NULL COMMENT 'BCrypt 密文',
  real_name               VARCHAR(64)  NOT NULL COMMENT '姓名',
  phone                   VARCHAR(32)  DEFAULT NULL COMMENT '手机号',
  dept_id                 BIGINT       DEFAULT NULL COMMENT '所属科室',
  user_type               TINYINT      NOT NULL COMMENT '1院内 2企业 3客户',
  face_template_id        VARCHAR(128) DEFAULT NULL COMMENT '人脸底库ID',
  login_fail_count        INT          NOT NULL DEFAULT 0 COMMENT '连续登录失败次数',
  lock_until              DATETIME     DEFAULT NULL COMMENT '锁定到期时间',
  status                  TINYINT      NOT NULL DEFAULT 1 COMMENT '1启用 0停用',
  created_by              BIGINT       NOT NULL,
  created_at              DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_by              BIGINT       DEFAULT NULL,
  updated_at              DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  is_deleted              TINYINT      NOT NULL DEFAULT 0,
  max_discount_rate       DECIMAL(5,2) NOT NULL DEFAULT 100.00 COMMENT '最低折扣率（%）',
  max_discount_approve_level TINYINT   NOT NULL DEFAULT 1 COMMENT '最高折扣审批级别',
  job_no                  VARCHAR(32)  DEFAULT NULL COMMENT '工号',
  PRIMARY KEY (id),
  UNIQUE KEY uk_username (institution_id, username)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='系统用户';

-- 2. 角色（六内置 + 自定义，编码机构内唯一）
CREATE TABLE IF NOT EXISTS sys_role (
  id             BIGINT      NOT NULL AUTO_INCREMENT,
  institution_id BIGINT      NOT NULL COMMENT '所属机构',
  role_code      VARCHAR(64) NOT NULL COMMENT 'ADMIN/FRONT_DESK/DOCTOR/HEALTH_MANAGER/SERVICE/ENT_ADMIN 等',
  role_name      VARCHAR(64) NOT NULL,
  role_type      TINYINT     NOT NULL COMMENT '1院内 2企业 3客户',
  status         TINYINT     NOT NULL DEFAULT 1 COMMENT '1启用 0停用',
  created_by     BIGINT      NOT NULL,
  created_at     DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_by     BIGINT      DEFAULT NULL,
  updated_at     DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  is_deleted     TINYINT     NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_role_code (institution_id, role_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='角色';

-- 3. 用户-角色（多角色叠加）
CREATE TABLE IF NOT EXISTS sys_user_role (
  id      BIGINT NOT NULL AUTO_INCREMENT,
  user_id BIGINT NOT NULL,
  role_id BIGINT NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_user_role (user_id, role_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='用户角色关联';

-- 4. 角色-菜单（登录时汇总 menu_code 写进 JWT permissions）
CREATE TABLE IF NOT EXISTS sys_role_menu (
  id      BIGINT NOT NULL AUTO_INCREMENT,
  role_id BIGINT NOT NULL,
  menu_id BIGINT NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_role_menu (role_id, menu_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='角色功能权限';

-- 5. 人员数据权限（级别 + 范围 + 临时授权起止）
CREATE TABLE IF NOT EXISTS sys_user_data_scope (
  id         BIGINT       NOT NULL AUTO_INCREMENT,
  user_id    BIGINT       NOT NULL,
  data_level TINYINT      NOT NULL COMMENT '1完整查看 2仅项目结果 3不可查看',
  scope_type TINYINT      NOT NULL DEFAULT 1 COMMENT '1全院 2指定院区 3指定科室',
  scope_ids  VARCHAR(512) DEFAULT NULL COMMENT '院区/科室ID，逗号分隔',
  start_time DATETIME     DEFAULT NULL COMMENT '临时授权开始',
  end_time   DATETIME     DEFAULT NULL COMMENT '临时授权结束，到期自动失效',
  grant_by   BIGINT       NOT NULL COMMENT '授权人',
  PRIMARY KEY (id),
  KEY idx_user (user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='人员数据权限';

-- ============================================================
-- 初始数据（幂等，可重复执行）
-- ============================================================

-- 6. 六个内置角色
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

-- 7. 管理员拥有全部功能点（只补缺失，不覆盖个性化授权）
INSERT IGNORE INTO sys_role_menu (role_id, menu_id)
SELECT r.id, m.id FROM sys_role r CROSS JOIN sys_menu m
WHERE r.role_code = 'ADMIN' AND r.is_deleted = 0;

-- 8. admin 账号绑定管理员角色（防止被清空后无法进入后台）
INSERT IGNORE INTO sys_user_role (user_id, role_id)
SELECT u.id, r.id FROM sys_user u CROSS JOIN sys_role r
WHERE u.username = 'admin' AND u.is_deleted = 0 AND r.role_code = 'ADMIN' AND r.is_deleted = 0;

-- 9. admin 补齐全院数据权限（完整查看、不限时）
INSERT INTO sys_user_data_scope (user_id, data_level, scope_type, scope_ids, start_time, end_time, grant_by)
SELECT u.id, 1, 1, NULL, NULL, NULL, u.id FROM sys_user u
WHERE u.username = 'admin' AND u.is_deleted = 0
  AND NOT EXISTS (SELECT 1 FROM sys_user_data_scope s WHERE s.user_id = u.id);
