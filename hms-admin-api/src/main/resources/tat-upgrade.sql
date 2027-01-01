-- ============================================================
-- P1-4 TAT 时效与质控（幂等自举脚本）
-- 表：pe_tat_config（阶段阈值）、pe_qc_sample（报告抽检）
-- ============================================================

CREATE TABLE IF NOT EXISTS pe_tat_config (
  id          BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
  stage_code  VARCHAR(8)   NOT NULL COMMENT '阶段编码 S1..S5',
  stage_name  VARCHAR(64)  NOT NULL COMMENT '阶段名称',
  target_min  INT          NOT NULL DEFAULT 0 COMMENT '目标时长（分钟）',
  warn_min    INT          NOT NULL DEFAULT 0 COMMENT '警戒时长（分钟）',
  sort_no     INT          NOT NULL DEFAULT 0 COMMENT '排序',
  enabled     TINYINT      NOT NULL DEFAULT 1 COMMENT '1启用 0停用',
  remark      VARCHAR(255) DEFAULT NULL COMMENT '备注',
  updated_at  DATETIME     DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  PRIMARY KEY (id),
  UNIQUE KEY uk_tat_stage (stage_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='TAT 五段时效阈值配置';

CREATE TABLE IF NOT EXISTS pe_qc_sample (
  id          BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
  sample_no   VARCHAR(32)  NOT NULL COMMENT '抽检单号 QC+日期+序号',
  pe_no       VARCHAR(32)  NOT NULL COMMENT '体检号',
  report_no   VARCHAR(64)  DEFAULT NULL COMMENT '报告号',
  person_name VARCHAR(64)  DEFAULT NULL COMMENT '姓名',
  unit_name   VARCHAR(128) DEFAULT NULL COMMENT '单位',
  sample_date DATE         NOT NULL COMMENT '抽检日期',
  source      VARCHAR(16)  NOT NULL DEFAULT 'auto' COMMENT 'auto 自动抽 / manual 手工加',
  checker     VARCHAR(64)  DEFAULT NULL COMMENT '抽检人',
  judge       TINYINT      NOT NULL DEFAULT 0 COMMENT '0待判 1通过 2不通过',
  issue_type  VARCHAR(64)  DEFAULT NULL COMMENT '问题类型',
  issue_desc  VARCHAR(500) DEFAULT NULL COMMENT '问题描述',
  created_at  DATETIME     DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  judged_at   DATETIME     DEFAULT NULL COMMENT '判定时间',
  PRIMARY KEY (id),
  UNIQUE KEY uk_qc_person_day (pe_no, sample_date),
  KEY idx_qc_date (sample_date),
  KEY idx_qc_judge (judge)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='报告抽检记录';
