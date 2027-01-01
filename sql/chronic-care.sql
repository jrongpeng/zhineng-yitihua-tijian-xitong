-- =====================================================================
-- P2-1 健康管理与慢病随访
--   1) chronic_risk        慢病风险分层（已有表，补列）
--   2) chronic_plan        干预计划（已有表，补列）
--   3) chronic_medication  用药记录（已有表，结构够用，不动）
--   4) chronic_follow_log  随访记录（新表）
--   + sys_message_template 追加慢病随访站内提醒模板 CHRONIC_FOLLOW
-- 补列用 ALTER TABLE ADD COLUMN，重复执行会报 Duplicate column，可忽略；
-- 后端启动时会按 information_schema 判列幂等补，本脚本用于留档与手工初始化。
-- 执行：mysql ... -e "source sql/chronic-care.sql"
-- =====================================================================

-- 1) 慢病风险
ALTER TABLE chronic_risk ADD COLUMN disease_name   VARCHAR(64)  NULL COMMENT '慢病名称（冗余便于展示）';
ALTER TABLE chronic_risk ADD COLUMN assess_by      VARCHAR(40)  NULL COMMENT '评估人';
ALTER TABLE chronic_risk ADD COLUMN assess_source  TINYINT      NOT NULL DEFAULT 2 COMMENT '1体检自动 2人工登记';
ALTER TABLE chronic_risk ADD COLUMN status         TINYINT      NOT NULL DEFAULT 1 COMMENT '1有效 9作废';
ALTER TABLE chronic_risk ADD COLUMN remark         VARCHAR(255) NULL COMMENT '备注';
ALTER TABLE chronic_risk ADD COLUMN create_time    DATETIME     DEFAULT CURRENT_TIMESTAMP;
ALTER TABLE chronic_risk ADD KEY idx_risk_archive (archive_id, status);

-- 2) 干预计划
ALTER TABLE chronic_plan ADD COLUMN plan_no           VARCHAR(32)  NULL COMMENT '计划号 PL+6 位';
ALTER TABLE chronic_plan ADD COLUMN disease_name      VARCHAR(64)  NULL;
ALTER TABLE chronic_plan ADD COLUMN manager_name      VARCHAR(40)  NULL COMMENT '责任健康管理师';
ALTER TABLE chronic_plan ADD COLUMN follow_type      VARCHAR(16)  DEFAULT '电话' COMMENT '随访方式';
ALTER TABLE chronic_plan ADD COLUMN next_follow_date  DATE         NULL COMMENT '下次随访日';
ALTER TABLE chronic_plan ADD COLUMN last_follow_date  DATE         NULL COMMENT '上次随访日';
ALTER TABLE chronic_plan ADD COLUMN last_remind_date  DATE         NULL COMMENT '最近提醒日（防重复推送）';
ALTER TABLE chronic_plan ADD COLUMN remark            VARCHAR(255) NULL;
ALTER TABLE chronic_plan ADD COLUMN create_time       DATETIME     DEFAULT CURRENT_TIMESTAMP;
ALTER TABLE chronic_plan ADD KEY idx_plan_next (next_follow_date, plan_status);

-- 4) 随访记录
CREATE TABLE IF NOT EXISTS chronic_follow_log (
  log_id        BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
  plan_id       BIGINT       NULL COMMENT '干预计划 ID',
  risk_id       BIGINT       NULL COMMENT '风险 ID',
  archive_id    BIGINT       NOT NULL COMMENT '健康档案 ID',
  follow_date   DATE         NOT NULL COMMENT '随访日期',
  follow_type   VARCHAR(16)  NULL COMMENT '电话/门诊/微信/短信',
  content       VARCHAR(500) NULL COMMENT '随访内容',
  result        VARCHAR(32)  NULL COMMENT '依从/部分依从/不依从/失联/已复查',
  next_date     DATE         NULL COMMENT '下次随访日',
  operator      VARCHAR(40)  NULL COMMENT '随访人',
  msg_id        BIGINT       NULL COMMENT '关联站内消息 ID',
  create_time   DATETIME     DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (log_id),
  KEY idx_log_plan (plan_id, follow_date),
  KEY idx_log_archive (archive_id, follow_date)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='慢病随访记录（P2-1）';

-- 站内提醒模板
INSERT INTO sys_message_template(template_code, channel, title, content, status, variables, sign_name, remark)
SELECT 'CHRONIC_FOLLOW', 4, '慢病随访到期提醒',
       '【智能体检】{name}（{diseaseName}）{dueInfo}，随访方式 {followType}，责任健康管理师 {managerName}，请在健康管理→慢病管理处理。',
       1, '{name},{diseaseName},{dueInfo},{followType},{managerName}', '', 'P2-1 健康管理与慢病随访自动生成' FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM sys_message_template WHERE template_code = 'CHRONIC_FOLLOW' AND channel = 4);
