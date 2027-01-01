-- ============================================================
-- P1-6 LIS/PACS 真实对接：外部编码映射 + 失败补偿队列
-- 由 LisIntegrationController @PostConstruct bootstrap() 启动执行
-- 补列（sys_app_key / api_receive_log）在 Java 侧按 information_schema 判断后 ALTER，幂等
-- ============================================================

-- 1. 外部项目编码 ↔ 体检项目对照
CREATE TABLE IF NOT EXISTS pe_api_item_map (
  id          BIGINT       NOT NULL COMMENT '主键',
  system_code VARCHAR(16)  NOT NULL COMMENT 'LIS / PACS / DEVICE',
  out_code    VARCHAR(64)  NOT NULL COMMENT '外部项目编码',
  out_name    VARCHAR(128) DEFAULT NULL COMMENT '外部项目名称',
  item_code   VARCHAR(32)  NOT NULL COMMENT '体检项目编码',
  item_name   VARCHAR(128) DEFAULT NULL COMMENT '体检项目名称（冗余）',
  result_type TINYINT      DEFAULT NULL COMMENT '1数值 2定性 3文本 4影像所见',
  unit        VARCHAR(32)  DEFAULT NULL COMMENT '单位覆盖',
  ref_range   VARCHAR(128) DEFAULT NULL COMMENT '参考范围覆盖',
  enabled     TINYINT      NOT NULL DEFAULT 1 COMMENT '1启用 0停用',
  remark      VARCHAR(255) DEFAULT NULL COMMENT '备注',
  created_at  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_sys_out (system_code, out_code),
  KEY idx_item_code (item_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='外部系统项目编码映射';

-- 2. 接口失败补偿队列
CREATE TABLE IF NOT EXISTS pe_api_retry_task (
  id             BIGINT       NOT NULL COMMENT '主键',
  api_code       VARCHAR(32)  NOT NULL COMMENT 'LIS_RESULT / LIS_CRITICAL / PACS_REPORT',
  system_code    VARCHAR(16)  DEFAULT NULL COMMENT '外部系统',
  idempotent_key VARCHAR(160) DEFAULT NULL COMMENT '体检号+外部项目编码+结果时间',
  institution_id BIGINT       NOT NULL DEFAULT 0,
  payload        TEXT         DEFAULT NULL COMMENT '单条原始报文',
  fail_reason    VARCHAR(500) DEFAULT NULL,
  retry_count    INT          NOT NULL DEFAULT 0,
  max_retry      INT          NOT NULL DEFAULT 5,
  status         TINYINT      NOT NULL DEFAULT 0 COMMENT '0待重试 1成功 2放弃',
  next_retry_at  DATETIME     DEFAULT NULL,
  created_at     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_retry_idem (api_code, idempotent_key),
  KEY idx_retry_status (status, next_retry_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='对外接口失败补偿任务';

-- 3. 存量密钥补机构（否则回传报文无法定位机构）
UPDATE sys_app_key SET institution_id = 1000000000000000001 WHERE institution_id IS NULL;
UPDATE sys_app_key SET system_code = 'LIS' WHERE system_code IS NULL;
