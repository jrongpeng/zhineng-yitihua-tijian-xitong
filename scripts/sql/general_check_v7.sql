-- 总检三角色工作台（预备总检1 / 总检工作台1 / 审核工作台1）所需的库表扩展
-- 1) general_check_record 增补预备核对、计数缓存、审核字段
ALTER TABLE general_check_record
  ADD COLUMN pre_status TINYINT NOT NULL DEFAULT 0 COMMENT '预备核对 0待核对 1已放行 2已退回',
  ADD COLUMN pre_note VARCHAR(512) NULL COMMENT '预备核对意见/退回原因',
  ADD COLUMN pre_by VARCHAR(64) NULL COMMENT '预备核对人',
  ADD COLUMN pre_at DATETIME NULL COMMENT '预备核对时间',
  ADD COLUMN miss_count INT NOT NULL DEFAULT 0 COMMENT '缺项数',
  ADD COLUMN photo_missing TINYINT NOT NULL DEFAULT 0 COMMENT '缺图 1是',
  ADD COLUMN conflict_count INT NOT NULL DEFAULT 0 COMMENT '结果矛盾数',
  ADD COLUMN dept_total INT NOT NULL DEFAULT 0 COMMENT '应收项目数',
  ADD COLUMN dept_done INT NOT NULL DEFAULT 0 COMMENT '已完成项目数',
  ADD COLUMN abnormal_count INT NOT NULL DEFAULT 0 COMMENT '异常结果数',
  ADD COLUMN positive_count INT NOT NULL DEFAULT 0 COMMENT '阳性发现数',
  ADD COLUMN diag_count INT NOT NULL DEFAULT 0 COMMENT '已选诊断数',
  ADD COLUMN ai_flag TINYINT NOT NULL DEFAULT 0 COMMENT 'AI 待处理 1是',
  ADD COLUMN follow_flag TINYINT NOT NULL DEFAULT 0 COMMENT '需安排随访 1是',
  ADD COLUMN audit_by VARCHAR(64) NULL COMMENT '审核人',
  ADD COLUMN audit_at DATETIME NULL COMMENT '审核时间';

-- 2) 报告快照（总检报告正文，供总检工作台保存、审核工作台预览）
CREATE TABLE IF NOT EXISTS general_report (
  id BIGINT NOT NULL COMMENT '雪花ID',
  visit_no VARCHAR(64) NOT NULL COMMENT '体检号',
  report_no VARCHAR(32) NOT NULL COMMENT '报告号',
  report_status VARCHAR(16) NOT NULL DEFAULT 'draft' COMMENT 'draft草稿/pending待审核/approved已审核',
  conclusion TEXT COMMENT '总检结论',
  advice VARCHAR(1000) COMMENT '健康建议',
  follow_plan VARCHAR(500) COMMENT '随访安排',
  summary_html MEDIUMTEXT COMMENT '报告正文快照（HTML）',
  abnormal_count INT NOT NULL DEFAULT 0,
  diag_count INT NOT NULL DEFAULT 0,
  version INT NOT NULL DEFAULT 1,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_gr_visit (visit_no),
  KEY idx_gr_status (report_status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='总检报告快照（V7）';
