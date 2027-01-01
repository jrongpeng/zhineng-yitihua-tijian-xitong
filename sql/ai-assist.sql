-- ============================================================
-- P2-5 AI 能力 · 报告辅助解读（留档，服务启动亦会按 information_schema 幂等自建）
--   1) ai_interpret_rule  解读知识条目（关键词 → 通俗解释/可能原因/建议/生活方式/风险等级）
--   2) ai_interpret_task  解读任务与结果（一人可多次生成，留存版本）
-- 库：hms  字符集：utf8mb4
-- ============================================================

CREATE TABLE IF NOT EXISTS ai_interpret_rule (
  rule_id      BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
  keyword      VARCHAR(120) NOT NULL COMMENT '诊断/项目关键词',
  match_type   TINYINT      NOT NULL DEFAULT 1 COMMENT '匹配方式 1包含 2正则',
  category     VARCHAR(40)  NULL COMMENT '归类（心血管/代谢/肝胆/内分泌/血液/影像/泌尿/其他）',
  title        VARCHAR(120) NULL COMMENT '通俗标题',
  explain_text TEXT         NULL COMMENT '通俗解释',
  cause        TEXT         NULL COMMENT '常见原因',
  advice       TEXT         NULL COMMENT '复查与就医建议',
  lifestyle    TEXT         NULL COMMENT '生活方式建议',
  risk_level   TINYINT      NOT NULL DEFAULT 1 COMMENT '风险权重 1低 2中 3高',
  status_flag  TINYINT      NOT NULL DEFAULT 1 COMMENT '1启用 9停用',
  sort_no      INT          NOT NULL DEFAULT 0 COMMENT '排序（越小越优先命中）',
  created_at   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (rule_id),
  KEY idx_ai_rule_status (status_flag, sort_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='AI 报告辅助解读知识条目';

CREATE TABLE IF NOT EXISTS ai_interpret_task (
  task_id        BIGINT      NOT NULL AUTO_INCREMENT COMMENT '主键',
  task_no        VARCHAR(32) NOT NULL COMMENT '解读编号 IT + yyyyMMdd + 4 位',
  pe_no          VARCHAR(20) NOT NULL COMMENT '体检号',
  name           VARCHAR(50) NULL COMMENT '姓名',
  sex_name       VARCHAR(8)  NULL COMMENT '性别',
  age            INT         NULL COMMENT '年龄',
  unit_name      VARCHAR(200) NULL COMMENT '单位',
  pkg_name       VARCHAR(200) NULL COMMENT '套餐',
  exam_date      DATE        NULL COMMENT '体检日期',
  diag_cnt       INT         NOT NULL DEFAULT 0 COMMENT '结论条数',
  positive_cnt   INT         NOT NULL DEFAULT 0 COMMENT '阳性结果条数',
  critical_cnt   INT         NOT NULL DEFAULT 0 COMMENT '危急值条数',
  risk_level     TINYINT     NOT NULL DEFAULT 1 COMMENT '综合风险 1低 2中 3高',
  risk_label     VARCHAR(16) NULL COMMENT '低风险/需关注/重点关注',
  summary        VARCHAR(1000) NULL COMMENT '一句话总述',
  sections_json  LONGTEXT    NULL COMMENT '分组解读（JSON）',
  advice_json    TEXT        NULL COMMENT '复查·就医·生活方式建议（JSON）',
  caveat         VARCHAR(600) NULL COMMENT '免责说明',
  source         VARCHAR(16) NOT NULL DEFAULT 'RULE' COMMENT '生成方式 RULE / LLM',
  model          VARCHAR(80) NULL COMMENT '规则版本或模型名',
  cost_ms        INT         NOT NULL DEFAULT 0 COMMENT '生成耗时（毫秒）',
  raw_json       LONGTEXT    NULL COMMENT '生成时的原始材料快照（JSON）',
  operator       VARCHAR(64) NULL COMMENT '生成人',
  created_at     DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (task_id),
  UNIQUE KEY uk_ai_task_no (task_no),
  KEY idx_ai_task_pe (pe_no, created_at),
  KEY idx_ai_task_created (created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='AI 报告辅助解读任务';
