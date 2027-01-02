-- =====================================================================
-- S5 N8 C 端闭环：预约 / 报告 / 解读 —— 解读申请单 + C 端预约来源标记
-- 2027-01-02
-- =====================================================================

-- 报告解读申请（C 端提交，医生回复）
CREATE TABLE IF NOT EXISTS `pe_c_interpret` (
  `id`             BIGINT        NOT NULL AUTO_INCREMENT COMMENT '主键',
  `institution_id` BIGINT        NOT NULL DEFAULT 0 COMMENT '机构',
  `no`             VARCHAR(32)   NOT NULL COMMENT '体检号',
  `report_no`      VARCHAR(32)   NULL COMMENT '报告号（可空）',
  `name`           VARCHAR(64)   NULL COMMENT '姓名',
  `phone`          VARCHAR(32)   NULL COMMENT '手机',
  `question`       TEXT          NULL COMMENT '受检者提问',
  `answer`         TEXT          NULL COMMENT '医生答复',
  `status`         TINYINT       NOT NULL DEFAULT 0 COMMENT '0待解读 1已答复 2已关闭',
  `channel`        VARCHAR(16)   NULL DEFAULT 'H5' COMMENT 'MINIAPP/MP_H5/H5',
  `ask_time`       DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '提交时间',
  `reply_by`       VARCHAR(64)   NULL COMMENT '答复人',
  `reply_time`     DATETIME      NULL COMMENT '答复时间',
  `remark`         VARCHAR(255)  NULL COMMENT '备注',
  `create_time`    DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time`    DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_ci_no` (`no`),
  KEY `idx_ci_status` (`status`),
  KEY `idx_ci_ask` (`ask_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='C 端报告解读申请与答复';

-- C 端相关参数（幂等插入；已有则不覆盖值）
INSERT INTO `sys_param` (`institution_id`, `param_key`, `param_value`, `param_type`, `default_value`,
                         `overridable`, `group_code`, `param_name`, `remark`)
SELECT 1000000000000000001, 'c.appoint.enabled', '1', 5, '1', 1, 'cend', 'C 端是否开放预约', '1 开放 0 关闭'
WHERE NOT EXISTS (SELECT 1 FROM `sys_param` WHERE `param_key` = 'c.appoint.enabled');

INSERT INTO `sys_param` (`institution_id`, `param_key`, `param_value`, `param_type`, `default_value`,
                         `overridable`, `group_code`, `param_name`, `remark`)
SELECT 1000000000000000001, 'c.appoint.days', '14', 1, '14', 1, 'cend', 'C 端可预约天数', '未来 N 天可约'
WHERE NOT EXISTS (SELECT 1 FROM `sys_param` WHERE `param_key` = 'c.appoint.days');

INSERT INTO `sys_param` (`institution_id`, `param_key`, `param_value`, `param_type`, `default_value`,
                         `overridable`, `group_code`, `param_name`, `remark`)
SELECT 1000000000000000001, 'c.interpret.enabled', '1', 5, '1', 1, 'cend', 'C 端是否开放报告解读', '1 开放 0 关闭'
WHERE NOT EXISTS (SELECT 1 FROM `sys_param` WHERE `param_key` = 'c.interpret.enabled');

