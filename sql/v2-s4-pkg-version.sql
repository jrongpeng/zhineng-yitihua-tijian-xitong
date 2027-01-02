-- ============================================================
-- S4 / N7 套餐版本化与价格审批（2027-01-02）
-- 目标：套餐改价、改项目有版本留痕与审批；历史订单可按当时版本还原价格
-- ============================================================
SET NAMES utf8mb4;

-- 1) 套餐版本快照：一次「定格」记录当时的套餐价、原价、折扣与组合明细
CREATE TABLE IF NOT EXISTS `pe_package_version` (
  `id` BIGINT NOT NULL AUTO_INCREMENT,
  `package_code` VARCHAR(30) NOT NULL COMMENT '套餐编码',
  `package_name` VARCHAR(100) DEFAULT NULL,
  `version_no` INT NOT NULL COMMENT '版本号，从 1 递增',
  `package_price` DECIMAL(10,2) NOT NULL DEFAULT 0.00 COMMENT '版本生效价',
  `original_price` DECIMAL(10,2) NOT NULL DEFAULT 0.00 COMMENT '版本原价（组合单价合计）',
  `discount` DECIMAL(4,2) NOT NULL DEFAULT 1.00,
  `combo_count` INT NOT NULL DEFAULT 0 COMMENT '组合项目数',
  `combo_snapshot` JSON DEFAULT NULL COMMENT '组合明细快照 [{comboCode,comboName,qty,unitPrice,optionalFlag}]',
  `effective_date` DATE DEFAULT NULL COMMENT '生效日期',
  `status_flag` TINYINT NOT NULL DEFAULT 0 COMMENT '1 当前生效 / 0 历史版本',
  `memo` VARCHAR(200) DEFAULT NULL,
  `creator` VARCHAR(64) DEFAULT NULL,
  `create_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_pv_code_ver` (`package_code`, `version_no`),
  KEY `idx_pv_code` (`package_code`),
  KEY `idx_pv_status` (`status_flag`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='套餐版本快照';

-- 2) 改价审批单
CREATE TABLE IF NOT EXISTS `pe_pkg_price_apply` (
  `id` BIGINT NOT NULL AUTO_INCREMENT,
  `apply_no` VARCHAR(32) NOT NULL COMMENT '申请单号 PA-yyyyMMdd-000n',
  `package_code` VARCHAR(30) NOT NULL,
  `package_name` VARCHAR(100) DEFAULT NULL,
  `old_price` DECIMAL(10,2) DEFAULT NULL COMMENT '原套餐价',
  `new_price` DECIMAL(10,2) NOT NULL COMMENT '申请新价',
  `old_original_price` DECIMAL(10,2) DEFAULT NULL COMMENT '原原价（用于算折扣）',
  `reason` VARCHAR(500) DEFAULT NULL COMMENT '改价理由（审批要有依据）',
  `applicant` VARCHAR(64) DEFAULT NULL,
  `apply_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `status` TINYINT NOT NULL DEFAULT 1 COMMENT '1 待审批 / 2 已通过 / 3 已驳回',
  `approver` VARCHAR(64) DEFAULT NULL,
  `audit_time` DATETIME DEFAULT NULL,
  `audit_note` VARCHAR(300) DEFAULT NULL,
  `version_id` BIGINT DEFAULT NULL COMMENT '通过后生成的版本 ID',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_ppa_no` (`apply_no`),
  KEY `idx_ppa_code` (`package_code`),
  KEY `idx_ppa_status` (`status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='套餐改价审批单';

-- 3) 参数：是否需要审批（部分机构老板一句话就改价）
INSERT INTO `sys_param` (`param_key`, `param_value`, `param_name`, `group_code`, `remark`)
VALUES ('pkg.price.audit', 'true', '套餐改价需审批', 'package', 'true 需审批 / false 直接生效')
ON DUPLICATE KEY UPDATE `remark` = VALUES(`remark`);
