-- =====================================================================
-- P1-6 LIS / PACS 接口对接：结构初始化脚本
-- 说明：
--   1) 本脚本只建新表（幂等 CREATE TABLE IF NOT EXISTS），可重复执行。
--   2) sys_app_key / api_receive_log 的补列由服务启动自举完成
--      （LisIntegrationController.bootstrap 按 information_schema 判列后 ALTER），
--      因为 MySQL 8 不支持 ADD COLUMN IF NOT EXISTS，放 Java 里执行更稳。
--   3) 若需手工补列，可执行文末「附录」中的语句（已存在的列会报错，忽略即可）。
-- =====================================================================

-- 外部项目编码映射：外部系统（LIS/PACS）编码 → 体检项目编码
CREATE TABLE IF NOT EXISTS `pe_api_item_map` (
  `id`          BIGINT       NOT NULL COMMENT '主键（雪花）',
  `system_code` VARCHAR(16)  NOT NULL COMMENT '外部系统：LIS/PACS/HIS/DEVICE',
  `out_code`    VARCHAR(64)  NOT NULL COMMENT '外部项目编码',
  `out_name`    VARCHAR(120) NULL COMMENT '外部项目名称',
  `item_code`   VARCHAR(64)  NOT NULL COMMENT '体检项目编码（pe_exam_item.item_code）',
  `item_name`   VARCHAR(200) NULL COMMENT '体检项目名称（冗余便于查看）',
  `result_type` TINYINT      NULL COMMENT '结果类型 1数值 2文本（空则随体检项目）',
  `unit`        VARCHAR(32)  NULL COMMENT '单位（空则随体检项目）',
  `ref_range`   VARCHAR(64)  NULL COMMENT '参考范围（空则随体检项目）',
  `enabled`     TINYINT      NOT NULL DEFAULT 1 COMMENT '1启用 0停用',
  `remark`      VARCHAR(200) NULL COMMENT '备注',
  `created_at`  DATETIME     NULL,
  `updated_at`  DATETIME     NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_sys_out` (`system_code`, `out_code`),
  KEY `idx_item_code` (`item_code`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='LIS/PACS 项目编码映射';

-- 失败补偿队列：解析失败的报文不丢，进队列可重试
CREATE TABLE IF NOT EXISTS `pe_api_retry_task` (
  `id`             BIGINT       NOT NULL COMMENT '主键（雪花）',
  `api_code`       VARCHAR(32)  NOT NULL COMMENT '接口编码 LIS_RESULT/...',
  `system_code`    VARCHAR(16)  NULL COMMENT '外部系统',
  `idempotent_key` VARCHAR(160) NOT NULL COMMENT '幂等键（体检号|外部编码|结果时间）',
  `institution_id` BIGINT       NULL COMMENT '机构',
  `payload`        TEXT         NULL COMMENT '原始单条报文 {visitNo,item}',
  `fail_reason`    VARCHAR(900) NULL COMMENT '失败原因',
  `retry_count`    INT          NOT NULL DEFAULT 0 COMMENT '已重试次数',
  `max_retry`      INT          NOT NULL DEFAULT 5 COMMENT '最大重试次数',
  `status`         TINYINT      NOT NULL DEFAULT 0 COMMENT '0待重试 1已完成 2已放弃',
  `next_retry_at`  DATETIME     NULL COMMENT '下次重试时间',
  `created_at`     DATETIME     NULL,
  `updated_at`     DATETIME     NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_retry_idem` (`api_code`, `idempotent_key`),
  KEY `idx_retry_status` (`status`, `next_retry_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='LIS/PACS 回传失败补偿队列';

-- 存量密钥补口径：机构 + 系统 + 名称
UPDATE `sys_app_key` SET `institution_id` = 1000000000000000001 WHERE `institution_id` IS NULL;
UPDATE `sys_app_key` SET `system_code` = 'LIS' WHERE `system_code` IS NULL;

-- ---------------------------------------------------------------------
-- 附录：手工补列（仅当未启动新版本服务时使用，已存在的列会报 1060 错误，可忽略）
-- ---------------------------------------------------------------------
-- ALTER TABLE `sys_app_key` ADD COLUMN `institution_id` BIGINT NULL COMMENT '对接机构';
-- ALTER TABLE `sys_app_key` ADD COLUMN `system_code` VARCHAR(16) NULL COMMENT 'LIS/PACS/HIS/DEVICE';
-- ALTER TABLE `sys_app_key` ADD COLUMN `app_name` VARCHAR(64) NULL COMMENT '接入名称';
-- ALTER TABLE `sys_app_key` ADD COLUMN `last_used_at` DATETIME NULL COMMENT '最近调用时间';
-- ALTER TABLE `sys_app_key` ADD COLUMN `call_count` BIGINT NOT NULL DEFAULT 0 COMMENT '累计调用次数';
-- ALTER TABLE `api_receive_log` ADD COLUMN `app_key` VARCHAR(64) NULL COMMENT '调用方AppKey';
-- ALTER TABLE `api_receive_log` ADD COLUMN `system_code` VARCHAR(16) NULL COMMENT '外部系统';
-- ALTER TABLE `api_receive_log` ADD COLUMN `idempotent_key` VARCHAR(160) NULL COMMENT '幂等键';
