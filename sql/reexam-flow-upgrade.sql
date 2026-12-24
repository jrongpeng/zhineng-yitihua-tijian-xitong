-- ============================================================
-- 复检流程升级（2026-12-23）
-- 在已有「复查轮次」模型（pe_reexam_batch + pe_dept_combo.round_no）之上，补齐：
--   1) 复检申请单（必须绑定异常指征，杜绝无指征重复检查）
--   2) 通知留痕（电话/短信/微信/纸质，含确认状态与时限判定）
--   3) 预约排期（含空腹项目只能约上午）
--   4) 到检核验与项目放行（只放行申请单授权项目）
--   5) 复检窗口期字典（按项目给 min/max 天，医生不能随手填日期）
--   6) 质控统计所需字段（逾期、失访、告知及时率）
-- 由 ReexamFlowController 启动时幂等执行；也可手动 mysql < reexam-flow-upgrade.sql
-- ============================================================

-- 1) 复检申请单主表 -----------------------------------------------------------
CREATE TABLE IF NOT EXISTS pe_reexam_apply (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',
  apply_no VARCHAR(32) NOT NULL COMMENT '复检单号 FCR+yyyyMMdd+3位序号',
  visit_no VARCHAR(32) NOT NULL COMMENT '原体检号（与初检同号，不新建体检号）',
  person_id BIGINT DEFAULT NULL COMMENT 'pe_person.person_id',
  person_name VARCHAR(50) DEFAULT NULL,
  sex_flag VARCHAR(1) DEFAULT NULL,
  age INT DEFAULT NULL,
  phone VARCHAR(20) DEFAULT NULL,
  hospital_area_flag VARCHAR(2) DEFAULT NULL,
  institution_id BIGINT DEFAULT NULL,
  campus_id BIGINT DEFAULT NULL,
  source_round_no INT NOT NULL DEFAULT 1 COMMENT '指征所在轮次（1初检 2第1次复查…）',
  recheck_type CHAR(1) NOT NULL DEFAULT '2' COMMENT '1当场复测 2近期复查 3远期随访',
  abnormal_level CHAR(1) DEFAULT NULL COMMENT '异常等级 A/B/C；A类不得开复检单',
  apply_doctor VARCHAR(64) DEFAULT NULL COMMENT '开单医师',
  apply_doctor_title VARCHAR(32) DEFAULT NULL,
  apply_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '开单时间（告知时限起算）',
  sign_status TINYINT NOT NULL DEFAULT 0 COMMENT '0待签章 1已签章',
  sign_doctor VARCHAR(64) DEFAULT NULL COMMENT '签章医师（须副主任医师以上）',
  sign_doctor_title VARCHAR(32) DEFAULT NULL,
  sign_time DATETIME DEFAULT NULL,
  sign_sn VARCHAR(128) DEFAULT NULL COMMENT '电子签名/CA流水号',
  window_start DATE DEFAULT NULL COMMENT '复检窗口起',
  window_end DATE DEFAULT NULL COMMENT '复检窗口止',
  due_date DATE DEFAULT NULL COMMENT '承诺最晚完成日（=窗口止）',
  flow_status INT NOT NULL DEFAULT 10 COMMENT '10待签章 20待通知 30已通知 40已预约 50已到检 60检查中 70已出结果 80已出补充结论 90已交付 95逾期失访 99已作废',
  notice_status TINYINT NOT NULL DEFAULT 0 COMMENT '0未通知 1已通知 2已确认 3无法联系',
  appoint_date DATE DEFAULT NULL,
  time_slot VARCHAR(32) DEFAULT NULL,
  arrive_time DATETIME DEFAULT NULL,
  verify_type CHAR(1) DEFAULT NULL COMMENT '1身份证 2人脸 3人工核对',
  verify_result CHAR(1) DEFAULT NULL COMMENT '1通过 2不通过',
  verify_operator VARCHAR(64) DEFAULT NULL,
  verify_time DATETIME DEFAULT NULL,
  batch_id BIGINT DEFAULT NULL COMMENT '回写的复查批次 pe_reexam_batch.id',
  charge_flag TINYINT NOT NULL DEFAULT 0 COMMENT '0免收 1收费',
  charge_amount DECIMAL(10,2) NOT NULL DEFAULT 0.00,
  recheck_reason VARCHAR(255) DEFAULT NULL COMMENT '复检原因（汇总）',
  conclusion VARCHAR(1000) DEFAULT NULL COMMENT '补充/修订结论',
  report_version VARCHAR(16) DEFAULT NULL COMMENT '报告版本 V2/V3…（初检为V1，不覆盖）',
  operator VARCHAR(64) DEFAULT NULL,
  remark VARCHAR(500) DEFAULT NULL,
  is_deleted TINYINT NOT NULL DEFAULT 0,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_reexam_apply_no (apply_no),
  KEY idx_apply_visit (visit_no, flow_status),
  KEY idx_apply_due (due_date, flow_status),
  KEY idx_apply_plan (appoint_date, flow_status),
  KEY idx_apply_created (created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='复检申请单';

-- 2) 申请单明细：一行一个复检项目，必须带指征 --------------------------------
CREATE TABLE IF NOT EXISTS pe_reexam_apply_item (
  id BIGINT NOT NULL AUTO_INCREMENT,
  apply_id BIGINT NOT NULL,
  visit_no VARCHAR(32) NOT NULL,
  dept_name VARCHAR(64) DEFAULT NULL,
  item_code VARCHAR(64) NOT NULL,
  item_name VARCHAR(128) DEFAULT NULL,
  unit VARCHAR(32) DEFAULT NULL,
  ref_range VARCHAR(128) DEFAULT NULL,
  indication_result_id BIGINT DEFAULT NULL COMMENT '指征来源 pe_dept_combo_item.id',
  indication_round_no INT DEFAULT NULL,
  indication_value VARCHAR(255) DEFAULT NULL COMMENT '原结果值',
  indication_hint VARCHAR(16) DEFAULT NULL COMMENT '原阳性级别 H/L/C',
  indication_source CHAR(1) NOT NULL DEFAULT 'R' COMMENT 'R引用结果 M人工填写',
  indication_text VARCHAR(255) NOT NULL COMMENT '指征描述（不可为空）',
  window_min_days INT DEFAULT NULL,
  window_max_days INT DEFAULT NULL,
  fasting_flag TINYINT NOT NULL DEFAULT 0,
  charge_flag TINYINT NOT NULL DEFAULT 0,
  price DECIMAL(10,2) NOT NULL DEFAULT 0.00,
  exec_status TINYINT NOT NULL DEFAULT 0 COMMENT '0未做 1已做 2弃检',
  result_value VARCHAR(255) DEFAULT NULL,
  result_hint VARCHAR(16) DEFAULT NULL,
  result_id BIGINT DEFAULT NULL COMMENT '复检结果 pe_dept_combo_item.id',
  change_flag VARCHAR(16) DEFAULT NULL COMMENT '转阴/好转/无变化/加重/新增异常',
  remark VARCHAR(255) DEFAULT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  KEY idx_rai_apply (apply_id),
  KEY idx_rai_visit_item (visit_no, item_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='复检申请单明细（含异常指征）';

-- 3) 通知留痕 ---------------------------------------------------------------
CREATE TABLE IF NOT EXISTS pe_reexam_notice (
  id BIGINT NOT NULL AUTO_INCREMENT,
  apply_id BIGINT NOT NULL,
  visit_no VARCHAR(32) NOT NULL,
  notice_type CHAR(1) NOT NULL COMMENT '1电话 2短信 3微信 4纸质通知单 5当面告知',
  notice_target CHAR(1) NOT NULL DEFAULT '1' COMMENT '1本人 2家属 3单位联系人',
  receiver_name VARCHAR(64) DEFAULT NULL,
  receiver_phone VARCHAR(32) DEFAULT NULL,
  content VARCHAR(500) DEFAULT NULL,
  send_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  send_result TINYINT NOT NULL DEFAULT 1 COMMENT '1成功 2失败',
  confirm_status TINYINT NOT NULL DEFAULT 0 COMMENT '0未确认 1已确认 2拒接/无法联系',
  confirm_time DATETIME DEFAULT NULL,
  receipt VARCHAR(255) DEFAULT NULL COMMENT '回执/短信流水/录音路径',
  operator VARCHAR(64) DEFAULT NULL,
  operator_id BIGINT DEFAULT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  KEY idx_notice_apply (apply_id, send_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='复检通知留痕';

-- 4) 复检窗口期字典 ---------------------------------------------------------
CREATE TABLE IF NOT EXISTS pe_reexam_window (
  id BIGINT NOT NULL AUTO_INCREMENT,
  item_code VARCHAR(64) NOT NULL COMMENT '项目编码；* 为兜底默认',
  item_name VARCHAR(128) DEFAULT NULL,
  dept_name VARCHAR(64) DEFAULT NULL,
  min_days INT NOT NULL DEFAULT 1 COMMENT '最早第N天',
  max_days INT NOT NULL DEFAULT 7 COMMENT '最晚第N天',
  fasting_flag TINYINT NOT NULL DEFAULT 0 COMMENT '1需空腹（只能约上午）',
  note VARCHAR(255) DEFAULT NULL,
  enabled TINYINT NOT NULL DEFAULT 1,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_window_item (item_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='复检窗口期字典';

INSERT IGNORE INTO pe_reexam_window (item_code, item_name, dept_name, min_days, max_days, fasting_flag, note) VALUES
  ('*', '默认窗口', NULL, 1, 7, 0, '未维护项目的兜底窗口'),
  ('GLU', '空腹血糖', '检验科', 1, 3, 1, '需空腹8小时以上'),
  ('FPG', '空腹血糖', '检验科', 1, 3, 1, '需空腹8小时以上'),
  ('TG', '甘油三酯', '检验科', 3, 7, 1, '需空腹12小时'),
  ('TC', '总胆固醇', '检验科', 3, 7, 1, '需空腹12小时'),
  ('ALT', '丙氨酸氨基转移酶', '检验科', 3, 7, 1, '避免饮酒熬夜'),
  ('AST', '天门冬氨酸氨基转移酶', '检验科', 3, 7, 1, '避免饮酒熬夜'),
  ('URIC', '尿酸', '检验科', 3, 7, 1, '需空腹'),
  ('URT', '尿常规', '检验科', 1, 3, 0, '避开月经期，晨尿中段'),
  ('CBC', '血常规', '检验科', 1, 3, 0, '避免剧烈运动后即刻采血'),
  ('HP', '幽门螺杆菌呼气试验', '检验科', 21, 28, 1, '停用抗生素/铋剂4周、抑酸药2周'),
  ('ECG', '心电图', '心电图室', 1, 3, 0, '静息10分钟后检查'),
  ('US-THY', '甲状腺超声', '超声科', 90, 180, 0, '3~6个月随访结节变化'),
  ('US-BRE', '乳腺超声', '超声科', 90, 180, 0, '月经结束后3~7天'),
  ('CT-LD', '低剂量胸部CT', '放射科', 180, 365, 0, '肺结节按指南随访'),
  ('COLON', '肠镜', '内镜中心', 330, 400, 0, '息肉切除后1年复查');

-- 5) 复查批次补申请单关联与签章信息（幂等加列） ------------------------------
SET @s = (SELECT IF(COUNT(*)=0, 'ALTER TABLE pe_reexam_batch ADD COLUMN apply_id BIGINT DEFAULT NULL COMMENT ''来源复检申请单 pe_reexam_apply.id'' AFTER id', 'SELECT 1') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='pe_reexam_batch' AND COLUMN_NAME='apply_id');
PREPARE st FROM @s;
EXECUTE st;
DEALLOCATE PREPARE st;

SET @s = (SELECT IF(COUNT(*)=0, 'ALTER TABLE pe_reexam_batch ADD COLUMN report_version VARCHAR(16) DEFAULT ''V1'' COMMENT ''报告版本，初检V1，复检后升版不覆盖'' AFTER chief_doctor', 'SELECT 1') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='pe_reexam_batch' AND COLUMN_NAME='report_version');
PREPARE st FROM @s;
EXECUTE st;
DEALLOCATE PREPARE st;

SET @s = (SELECT IF(COUNT(*)=0, 'ALTER TABLE pe_reexam_batch ADD COLUMN sign_doctor VARCHAR(64) DEFAULT NULL COMMENT ''签章医师'' AFTER report_version', 'SELECT 1') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='pe_reexam_batch' AND COLUMN_NAME='sign_doctor');
PREPARE st FROM @s;
EXECUTE st;
DEALLOCATE PREPARE st;

SET @s = (SELECT IF(COUNT(*)=0, 'ALTER TABLE pe_reexam_batch ADD COLUMN sign_time DATETIME DEFAULT NULL COMMENT ''签章时间'' AFTER sign_doctor', 'SELECT 1') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='pe_reexam_batch' AND COLUMN_NAME='sign_time');
PREPARE st FROM @s;
EXECUTE st;
DEALLOCATE PREPARE st;

-- 6) 索引 -------------------------------------------------------------------
SET @has_idx = (SELECT COUNT(*) FROM information_schema.STATISTICS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='pe_reexam_batch' AND INDEX_NAME='idx_batch_apply');
SET @s = IF(@has_idx=0, 'CREATE INDEX idx_batch_apply ON pe_reexam_batch (apply_id)', 'SELECT 1');
PREPARE st FROM @s;
EXECUTE st;
DEALLOCATE PREPARE st;
