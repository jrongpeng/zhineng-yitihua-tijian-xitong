-- ============================================================
-- P1-4 TAT 时效与质控看板（阶段阈值 / 报告抽检 / 口径查询）
-- 与 resources/tat-upgrade.sql 内容一致；本文件供手工执行对齐
-- 后端 TatController 通过 @PostConstruct bootstrap() 自举执行
-- ============================================================

-- 1. 五段时效阈值（可在页面「TAT 时效 › 阈值配置」页签维护）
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

-- 2. 报告抽检记录（自动按比例抽样 / 手工添加，判定留痕）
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

-- 3. 五段默认阈值（S0 为全流程参考口径，不计入分段考核）
INSERT INTO pe_tat_config (stage_code, stage_name, target_min, warn_min, sort_no, enabled, remark) VALUES
  ('S1', '预约→到检',          1440, 2880, 10, 1, '从预约成功到前台到检'),
  ('S2', '到检→开单',            30,   60, 20, 1, '到检后完成登记开单'),
  ('S3', '开单→科室完成',       180,  360, 30, 1, '各科室检查录入完毕'),
  ('S4', '科室完成→报告生成',   720, 1440, 40, 1, '总检汇总出报告'),
  ('S5', '报告生成→发出',      1440, 2880, 50, 1, '打印/推送/交付到人')
ON DUPLICATE KEY UPDATE stage_name = VALUES(stage_name), sort_no = VALUES(sort_no);

-- 4. 口径说明（人级串联键：pe_person.pe_no = 各业务表 visit_no / pe_no 同值）
--  S1 起始：exam_appointment.appointment_time → 无则取 pe_person.exam_date 0 点（估算）
--     终点：exam_appointment.checkin_at → pe_queue_ticket.issued_at → exam_date 0 点
--  S2 起始：同上到检时刻；终点：pe_exam_order.register_time
--  S3 起始：pe_exam_order.register_time；终点：MAX(dept_result_record.created_at)
--  S4 起始：MAX(dept_result_record.created_at)；终点：general_report.created_at
--  S5 起始：general_report.created_at；终点：exam_report.publish_time
--      → report_delivery.created_at → pe_report_dispatch.grant_time
--  合计：统计区间按 DATE(COALESCE(register_time, pe_person.create_time)) 过滤

-- 5. 常用核查 SQL
-- 5.1 某日各阶段样本量与超阈率
-- SELECT stage_code, target_min, warn_min FROM pe_tat_config WHERE enabled = 1 ORDER BY sort_no;
-- 5.2 某人体检全链路时间点
-- SELECT p.pe_no, p.name, o.register_time,
--        MAX(d.created_at) AS dept_done_at,
--        MAX(g.created_at) AS report_gen_at,
--        MAX(e.publish_time) AS report_out_at
--   FROM pe_person p
--   LEFT JOIN pe_exam_order o ON o.pe_no = p.pe_no
--   LEFT JOIN dept_result_record d ON d.visit_no = p.pe_no
--   LEFT JOIN general_report g ON g.visit_no = p.pe_no
--   LEFT JOIN exam_report e ON e.visit_no = p.pe_no
--  WHERE p.pe_no = 'TJ202612290010'
--  GROUP BY p.pe_no, p.name, o.register_time;
-- 5.3 抽检当日通过率
-- SELECT sample_date, COUNT(*) total,
--        SUM(judge = 1) pass, SUM(judge = 2) fail, SUM(judge = 0) pending
--   FROM pe_qc_sample GROUP BY sample_date ORDER BY sample_date DESC;
