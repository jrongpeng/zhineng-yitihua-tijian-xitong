-- ============================================================================
-- P2-2 企业健康运营端（团体健康年报 / 异常率趋势 / 职业健康合规 / 续约预警）
-- ----------------------------------------------------------------------------
-- 说明：本文件为留档脚本。生产环境不必手工执行 —— EnterpriseOpsController 的
--       bootstrap() 会在启动时按 information_schema 判表幂等建这两张表，并 seed
--       站内模板 RENEWAL_ALERT、把 SITE 通道置为可用。
--       重复执行本脚本的 CREATE TABLE IF NOT EXISTS 是安全的。
-- ============================================================================

-- 1. 团体健康年报快照（单位 × 年度，一年一份，可回溯/重打）
CREATE TABLE IF NOT EXISTS ent_annual_report (
  id              bigint       NOT NULL COMMENT '主键（应用侧生成）',
  institution_id  bigint       NOT NULL DEFAULT 1,
  unit_id         varchar(64)  NOT NULL COMMENT '单位标识（pe_person.unit_id）',
  unit_code       varchar(64)  DEFAULT NULL COMMENT '单位编码（DW 开头）',
  unit_name       varchar(200) DEFAULT NULL,
  report_year     int          NOT NULL COMMENT '报告年度',
  contract_id     varchar(64)  DEFAULT NULL,
  contract_no     varchar(64)  DEFAULT NULL,
  person_total    int          NOT NULL DEFAULT 0 COMMENT '应检人数',
  examined_total  int          NOT NULL DEFAULT 0 COMMENT '已检人数',
  complete_rate   decimal(6,2) NOT NULL DEFAULT 0.00 COMMENT '参检完成率 %',
  abnormal_total  int          NOT NULL DEFAULT 0 COMMENT '异常人数（有诊断星标）',
  abnormal_rate   decimal(6,2) NOT NULL DEFAULT 0.00 COMMENT '异常检出率 %',
  high_risk_total int          NOT NULL DEFAULT 0 COMMENT '高危异常人数（星标≥2）',
  occ_total       int          NOT NULL DEFAULT 0 COMMENT '职业健康应检人数',
  occ_examined    int          NOT NULL DEFAULT 0 COMMENT '职业健康已检人数',
  occ_abnormal    int          NOT NULL DEFAULT 0 COMMENT '职业健康异常人数',
  data_json       json         DEFAULT NULL COMMENT '年报明细快照',
  status          tinyint      NOT NULL DEFAULT 1 COMMENT '1 有效 9 作废',
  generated_at    datetime     DEFAULT NULL,
  generated_by    bigint       NOT NULL DEFAULT 0,
  created_at      datetime     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at      datetime     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_year_unit (institution_id, unit_id, report_year),
  KEY idx_year (report_year)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='团体健康年报快照';

-- 2. 续约预警（合同维度，跟进状态留痕）
CREATE TABLE IF NOT EXISTS ent_renewal_alert (
  id              bigint        NOT NULL COMMENT '主键（应用侧生成）',
  institution_id  bigint        NOT NULL DEFAULT 1,
  contract_id     varchar(64)   NOT NULL,
  contract_no     varchar(64)   DEFAULT NULL,
  contract_name   varchar(200)  DEFAULT NULL,
  company_id      bigint        NOT NULL DEFAULT 0,
  unit_id         varchar(64)   DEFAULT NULL,
  unit_name       varchar(200)  DEFAULT NULL,
  start_date      date          DEFAULT NULL,
  end_date        date          DEFAULT NULL,
  days_left       int           NOT NULL DEFAULT 0 COMMENT '距到期天数（负数=已过期）',
  alert_level     tinyint       NOT NULL DEFAULT 1 COMMENT '1 正常 2 关注(31-90) 3 紧急(0-30) 4 已到期',
  person_total    int           NOT NULL DEFAULT 0,
  examined_total  int           NOT NULL DEFAULT 0,
  complete_rate   decimal(6,2)  NOT NULL DEFAULT 0.00,
  amount          decimal(12,2) NOT NULL DEFAULT 0.00,
  received_amount decimal(12,2) NOT NULL DEFAULT 0.00,
  handle_status   tinyint       NOT NULL DEFAULT 1 COMMENT '1 待跟进 2 已联系 3 已续签 4 已流失 5 忽略',
  handle_by       bigint        NOT NULL DEFAULT 0,
  handle_time     datetime      DEFAULT NULL,
  remark          varchar(500)  DEFAULT NULL,
  last_push_time  datetime      DEFAULT NULL,
  created_at      datetime      NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at      datetime      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_contract (institution_id, contract_id),
  KEY idx_level (alert_level, handle_status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='团体续约预警';

-- 3. 站内模板（bootstrap 也会 seed，这里留档）
INSERT INTO sys_message_template(template_code, channel, title, content, status, variables, sign_name, remark)
SELECT 'RENEWAL_ALERT', 4, '团体合同续约提醒',
       '【{unitName}】合同 {contractNo} 将于 {endDate} 到期（{daysLeft}），应检 {personTotal} 人、已检 {examinedTotal} 人，请及时跟进续约。',
       1, 'unitName,contractNo,endDate,daysLeft,personTotal,examinedTotal', NULL, 'P2-2 续约预警'
WHERE NOT EXISTS (SELECT 1 FROM sys_message_template WHERE template_code='RENEWAL_ALERT' AND channel=4);
