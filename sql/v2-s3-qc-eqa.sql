-- =====================================================================
-- N1 室内质控补充：室间质评（EQA）批次 + 报告质量缺陷台账
-- 幂等脚本：可重复执行
-- =====================================================================

CREATE TABLE IF NOT EXISTS qc_eqa_batch (
  id             BIGINT       NOT NULL COMMENT '主键',
  campus_id      BIGINT       NULL     COMMENT '院区',
  dept_name      VARCHAR(64)  NULL     COMMENT '专业组 / 科室',
  item_code      VARCHAR(64)  NULL     COMMENT '项目编码',
  item_name      VARCHAR(128) NULL     COMMENT '项目名称',
  provider       VARCHAR(128) NULL     COMMENT '组织单位（如省临检中心 / CAP）',
  batch_year     INT          NULL     COMMENT '年度',
  round_no       VARCHAR(32)  NULL     COMMENT '轮次，如 2027-1',
  sample_no      VARCHAR(64)  NULL     COMMENT '调查样本号',
  target_value   DECIMAL(14,4) NULL    COMMENT '靶值（参考值）',
  sd_value       DECIMAL(14,4) NULL    COMMENT '标准差',
  my_value       DECIMAL(14,4) NULL    COMMENT '本室结果',
  tea            DECIMAL(14,4) NULL    COMMENT '允许总误差 TEa（%，按偏差百分比判定）',
  sdi            DECIMAL(10,3) NULL    COMMENT '标准差指数 SDI = (我值-靶值)/SD',
  bias_pct       DECIMAL(10,3) NULL    COMMENT '偏差百分比 %',
  pt_score       DECIMAL(10,2) NULL    COMMENT 'PT 成绩 0~100',
  evaluation     VARCHAR(16)  NOT NULL DEFAULT 'PENDING' COMMENT 'SATISFACTORY / UNSATISFACTORY / PENDING',
  report_date    DATE         NULL     COMMENT '回报日期',
  rectify_status VARCHAR(16)  NOT NULL DEFAULT '' COMMENT '空 / RECTIFIED 已整改',
  rectify_action VARCHAR(1000) NULL   COMMENT '整改措施',
  operator       VARCHAR(64)  NULL     COMMENT '录入人',
  remark         VARCHAR(500) NULL,
  is_deleted     TINYINT      NOT NULL DEFAULT 0,
  create_time    DATETIME     NULL,
  update_time    DATETIME     NULL,
  PRIMARY KEY (id),
  KEY idx_eqa_campus (campus_id),
  KEY idx_eqa_year (batch_year),
  KEY idx_eqa_eval (evaluation)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='室间质评 EQA 批次结果';

CREATE TABLE IF NOT EXISTS qc_defect (
  id          BIGINT       NOT NULL COMMENT '主键',
  campus_id   BIGINT       NULL     COMMENT '院区',
  pe_no       VARCHAR(40)  NULL     COMMENT '体检号（可不填，用于科室级缺陷）',
  person_name VARCHAR(64)  NULL     COMMENT '姓名',
  dept_name   VARCHAR(64)  NULL     COMMENT '责任科室 / 专业组',
  defect_type VARCHAR(32)  NOT NULL DEFAULT 'ITEM' COMMENT 'ITEM 项目缺漏 / CONCLUSION 结论 / SIGN 签名 / TAT 超时 / FORMAT 格式',
  defect_level VARCHAR(16) NOT NULL DEFAULT 'MINOR' COMMENT 'MINOR / MAJOR / CRITICAL',
  found_by    VARCHAR(64)  NULL     COMMENT '发现人',
  found_time  DATETIME     NULL     COMMENT '发现时间',
  status      VARCHAR(16)  NOT NULL DEFAULT 'OPEN' COMMENT 'OPEN 待整改 / RECTIFIED 已整改 / CLOSED 已关闭',
  action      VARCHAR(1000) NULL    COMMENT '整改措施',
  handle_by   VARCHAR(64)  NULL     COMMENT '整改人',
  handle_time DATETIME     NULL     COMMENT '整改时间',
  remark      VARCHAR(500) NULL,
  is_deleted  TINYINT      NOT NULL DEFAULT 0,
  create_time DATETIME     NULL,
  update_time DATETIME     NULL,
  PRIMARY KEY (id),
  KEY idx_def_campus (campus_id),
  KEY idx_def_pe (pe_no),
  KEY idx_def_status (status),
  KEY idx_def_type (defect_type)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='报告质量缺陷台账';
