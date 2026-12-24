-- ============================================================
-- 操作人员主数据（主数据管理 → 操作人员）
-- 字段：工号、姓名、角色、权限、体检科室、可检科室、签名、折扣权限
-- 幂等：CREATE TABLE IF NOT EXISTS + 演示数据仅在空表时插入
-- ============================================================

CREATE TABLE IF NOT EXISTS `md_operator` (
  `operator_id`          BIGINT       NOT NULL AUTO_INCREMENT COMMENT '操作人员ID',
  `operator_code`        VARCHAR(32)  NOT NULL COMMENT '工号',
  `operator_name`        VARCHAR(64)  NOT NULL COMMENT '姓名',
  `phone`                VARCHAR(20)  DEFAULT NULL COMMENT '手机号',
  `password`             VARCHAR(128) DEFAULT NULL COMMENT '登录密码（BCrypt 加密存储）',
  `role_id`              BIGINT       DEFAULT NULL COMMENT '角色ID（sys_role.id）',
  `role_code`            VARCHAR(64)  DEFAULT NULL COMMENT '角色编码',
  `role_name`            VARCHAR(64)  DEFAULT NULL COMMENT '角色名称',
  `permission_codes`     TEXT         COMMENT '权限标识集合（sys_menu.menu_code，逗号分隔）',
  `exam_dept_code`       VARCHAR(20)  DEFAULT NULL COMMENT '体检科室编码（pe_exam_dept.dept_code）',
  `exam_dept_name`       VARCHAR(50)  DEFAULT NULL COMMENT '体检科室名称',
  `inspect_dept_codes`   VARCHAR(500) DEFAULT NULL COMMENT '可检科室编码集合（逗号分隔）',
  `inspect_dept_names`   VARCHAR(500) DEFAULT NULL COMMENT '可检科室名称集合（逗号分隔）',
  `signature`            LONGTEXT     COMMENT '签名（图片 base64 dataURL 或签名文字）',
  `discount_flag`        TINYINT      NOT NULL DEFAULT 0 COMMENT '折扣权限：0无 1有',
  `discount_rate`        DECIMAL(5,2) NOT NULL DEFAULT 100.00 COMMENT '最高折扣率（%）',
  `status_flag`          TINYINT      NOT NULL DEFAULT 1 COMMENT '启停用：1启用 0停用',
  `sort_no`              INT          NOT NULL DEFAULT 10 COMMENT '排序号',
  `remark`               VARCHAR(255) DEFAULT NULL COMMENT '备注',
  `create_by`            VARCHAR(64)  DEFAULT NULL COMMENT '创建人',
  `create_time`          DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  `update_by`            VARCHAR(64)  DEFAULT NULL COMMENT '更新人',
  `update_time`          DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  PRIMARY KEY (`operator_id`),
  UNIQUE KEY `uk_operator_code` (`operator_code`),
  KEY `idx_operator_role` (`role_code`),
  KEY `idx_operator_dept` (`exam_dept_code`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='操作人员主数据';

-- 已有库幂等补列：手机号、登录密码（列已存在时执行报错会被启动自举跳过）
ALTER TABLE `md_operator` ADD COLUMN `phone` VARCHAR(20) DEFAULT NULL COMMENT '手机号';
ALTER TABLE `md_operator` ADD COLUMN `password` VARCHAR(128) DEFAULT NULL COMMENT '登录密码（BCrypt 加密存储）';

-- 演示数据：仅当表为空时插入，避免覆盖用户维护的数据
INSERT INTO `md_operator` (`operator_code`, `operator_name`, `role_id`, `role_code`, `role_name`,
  `permission_codes`, `exam_dept_code`, `exam_dept_name`, `inspect_dept_codes`, `inspect_dept_names`,
  `signature`, `discount_flag`, `discount_rate`, `status_flag`, `sort_no`, `remark`, `create_by`, `update_by`)
SELECT t.* FROM (
  SELECT 'OP0001' AS operator_code, '张明' AS operator_name, 3 AS role_id, 'DOCTOR' AS role_code, '总检医生' AS role_name,
         'exam:register:list,exam:result,exam:result:input,exam:chief,exam:chief:pre,exam:chief:audit,kb:conclusion' AS permission_codes,
         'KS000001' AS exam_dept_code, '内科' AS exam_dept_name,
         'KS000001,KS000002,KS000005' AS inspect_dept_codes, '内科,外科,心电科' AS inspect_dept_names,
         '张明' AS signature, 1 AS discount_flag, 90.00 AS discount_rate, 1 AS status_flag, 10 AS sort_no,
         '总检医生，可检内科/外科/心电科' AS remark, 'system' AS create_by, 'system' AS update_by
  UNION ALL
  SELECT 'OP0002', '李芳', 2, 'FRONT_DESK', '前台登记',
         'exam:register,exam:register:add,exam:register:list',
         'KS000003', '检验科',
         'KS000003,KS000004', '检验科,影像科',
         '李芳', 0, 100.00, 1, 20,
         '前台登记，可检检验科/影像科', 'system', 'system'
  UNION ALL
  SELECT 'OP0003', '王强', 4, 'HEALTH_MANAGER', '健康管理师',
         'exam:register:list,fu:task,fu:task:assign,report:export',
         'KS000005', '心电科',
         'KS000005,KS000004', '心电科,影像科',
         '王强', 1, 95.00, 1, 30,
         '健康管理师，可检心电科/影像科', 'system', 'system'
) t WHERE NOT EXISTS (SELECT 1 FROM `md_operator`);

-- 已有演示数据补齐手机号（密码由界面设置，留空表示未设置）
UPDATE `md_operator` SET `phone`='13800000001' WHERE `operator_code`='OP0001' AND (`phone` IS NULL OR `phone`='');
UPDATE `md_operator` SET `phone`='13800000002' WHERE `operator_code`='OP0002' AND (`phone` IS NULL OR `phone`='');
UPDATE `md_operator` SET `phone`='13800000003' WHERE `operator_code`='OP0003' AND (`phone` IS NULL OR `phone`='');

-- 系统管理员操作人员（工号 admin）：可检科室默认全部启用科室（仅缺失时补建，不覆盖后续人工调整）
INSERT INTO `md_operator` (`operator_code`, `operator_name`, `phone`, `role_id`, `role_code`, `role_name`,
  `permission_codes`, `inspect_dept_codes`, `inspect_dept_names`,
  `discount_flag`, `discount_rate`, `status_flag`, `sort_no`, `remark`, `create_by`, `update_by`)
SELECT 'admin', '系统管理员', NULL, 1, 'ADMIN', '系统管理员',
  (SELECT GROUP_CONCAT(m.menu_code) FROM sys_role_menu rm JOIN sys_menu m ON m.id = rm.menu_id
    WHERE rm.role_id = 1 AND m.menu_code LIKE '%:%'),
  (SELECT GROUP_CONCAT(dept_code ORDER BY sort_no, id) FROM pe_exam_dept WHERE IFNULL(status_flag,1)=1),
  (SELECT GROUP_CONCAT(dept_name ORDER BY sort_no, id) FROM pe_exam_dept WHERE IFNULL(status_flag,1)=1),
  0, 100.00, 1, 1, '系统管理员账号：可检科室为全部科室', 'system', 'system'
FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM `md_operator` WHERE `operator_code`='admin')
  AND EXISTS (SELECT 1 FROM pe_exam_dept WHERE IFNULL(status_flag,1)=1);
