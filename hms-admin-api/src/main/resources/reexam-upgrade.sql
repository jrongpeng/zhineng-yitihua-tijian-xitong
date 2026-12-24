-- ============================================================
-- 复查（复检）轮次改造（2026-12-23）
-- 体检号不变：同一 pe_no 下用 round_no 区分「初检 / 第1次复查 / 第2次复查…」
-- 由 ReexamController 启动时幂等执行；也可手动 mysql < reexam-upgrade.sql
-- ============================================================

-- 1) 复查批次表：一条记录 = 某个体检号的一次复查
CREATE TABLE IF NOT EXISTS pe_reexam_batch (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',
  visit_no VARCHAR(32) NOT NULL COMMENT '体检号（与初检相同）',
  round_no INT NOT NULL DEFAULT 2 COMMENT '轮次：1初检，2第1次复查，3第2次复查…',
  origin_visit_no VARCHAR(32) DEFAULT NULL COMMENT '原体检号（一般同上）',
  origin_round_no INT NOT NULL DEFAULT 1 COMMENT '对照的原始轮次',
  origin_report_no VARCHAR(64) DEFAULT NULL COMMENT '原报告编号',
  reexam_reason VARCHAR(255) DEFAULT NULL COMMENT '复查原因',
  plan_date DATE DEFAULT NULL COMMENT '计划复查日期',
  exam_status CHAR(1) NOT NULL DEFAULT '0' COMMENT '0待检 1在检 2已检 3已出报告 4已作废',
  chief_doctor VARCHAR(64) DEFAULT NULL COMMENT '主检/总检医生',
  item_count INT NOT NULL DEFAULT 0 COMMENT '本次复查项目数',
  remark VARCHAR(500) DEFAULT NULL COMMENT '备注',
  is_deleted TINYINT NOT NULL DEFAULT 0 COMMENT '逻辑删除',
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_reexam_visit_round (visit_no, round_no),
  KEY idx_reexam_plan (plan_date, exam_status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='复查批次（体检号不变，按轮次区分）';

-- 2) 幂等加列：pe_dept_combo.round_no / batch_id
SET @s = (SELECT IF(COUNT(*)=0, 'ALTER TABLE pe_dept_combo ADD COLUMN round_no TINYINT NOT NULL DEFAULT 1 COMMENT ''轮次：1初检 2第1次复查…'' AFTER visit_no', 'SELECT 1') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='pe_dept_combo' AND COLUMN_NAME='round_no');
PREPARE st FROM @s;
EXECUTE st;
DEALLOCATE PREPARE st;

SET @s = (SELECT IF(COUNT(*)=0, 'ALTER TABLE pe_dept_combo ADD COLUMN batch_id BIGINT DEFAULT NULL COMMENT ''复查批次ID（pe_reexam_batch.id）'' AFTER round_no', 'SELECT 1') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='pe_dept_combo' AND COLUMN_NAME='batch_id');
PREPARE st FROM @s;
EXECUTE st;
DEALLOCATE PREPARE st;

-- 3) 幂等加列：pe_dept_combo_item 轮次 / 批次 / 原值快照 / 变化判定
SET @s = (SELECT IF(COUNT(*)=0, 'ALTER TABLE pe_dept_combo_item ADD COLUMN round_no TINYINT NOT NULL DEFAULT 1 COMMENT ''轮次，与组合一致'' AFTER visit_no', 'SELECT 1') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='pe_dept_combo_item' AND COLUMN_NAME='round_no');
PREPARE st FROM @s;
EXECUTE st;
DEALLOCATE PREPARE st;

SET @s = (SELECT IF(COUNT(*)=0, 'ALTER TABLE pe_dept_combo_item ADD COLUMN batch_id BIGINT DEFAULT NULL COMMENT ''复查批次ID'' AFTER round_no', 'SELECT 1') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='pe_dept_combo_item' AND COLUMN_NAME='batch_id');
PREPARE st FROM @s;
EXECUTE st;
DEALLOCATE PREPARE st;

SET @s = (SELECT IF(COUNT(*)=0, 'ALTER TABLE pe_dept_combo_item ADD COLUMN origin_value VARCHAR(255) DEFAULT NULL COMMENT ''原结果（登记复查时快照）'' AFTER templates', 'SELECT 1') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='pe_dept_combo_item' AND COLUMN_NAME='origin_value');
PREPARE st FROM @s;
EXECUTE st;
DEALLOCATE PREPARE st;

SET @s = (SELECT IF(COUNT(*)=0, 'ALTER TABLE pe_dept_combo_item ADD COLUMN origin_unit VARCHAR(32) DEFAULT NULL COMMENT ''原单位'' AFTER origin_value', 'SELECT 1') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='pe_dept_combo_item' AND COLUMN_NAME='origin_unit');
PREPARE st FROM @s;
EXECUTE st;
DEALLOCATE PREPARE st;

SET @s = (SELECT IF(COUNT(*)=0, 'ALTER TABLE pe_dept_combo_item ADD COLUMN origin_ref VARCHAR(128) DEFAULT NULL COMMENT ''原参考区间'' AFTER origin_unit', 'SELECT 1') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='pe_dept_combo_item' AND COLUMN_NAME='origin_ref');
PREPARE st FROM @s;
EXECUTE st;
DEALLOCATE PREPARE st;

SET @s = (SELECT IF(COUNT(*)=0, 'ALTER TABLE pe_dept_combo_item ADD COLUMN origin_hint VARCHAR(32) DEFAULT NULL COMMENT ''原阳性级别'' AFTER origin_ref', 'SELECT 1') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='pe_dept_combo_item' AND COLUMN_NAME='origin_hint');
PREPARE st FROM @s;
EXECUTE st;
DEALLOCATE PREPARE st;

SET @s = (SELECT IF(COUNT(*)=0, 'ALTER TABLE pe_dept_combo_item ADD COLUMN change_flag VARCHAR(16) DEFAULT NULL COMMENT ''变化：转阴/好转/无变化/加重/新增异常/本次未查'' AFTER origin_hint', 'SELECT 1') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='pe_dept_combo_item' AND COLUMN_NAME='change_flag');
PREPARE st FROM @s;
EXECUTE st;
DEALLOCATE PREPARE st;

-- 4) 唯一键带上轮次：同一体检号可以有初检 + 多次复查的同科室同组合
--    旧键 uk_dept_combo(visit_no,dept_name,combo_code) 不含轮次，第二轮会被 INSERT IGNORE 吃掉，必须先换键
SET @old_key_has_round = (SELECT COUNT(*) FROM information_schema.STATISTICS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='pe_dept_combo' AND INDEX_NAME='uk_dept_combo' AND COLUMN_NAME='round_no');
SET @old_key_exists = (SELECT COUNT(*) FROM information_schema.STATISTICS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='pe_dept_combo' AND INDEX_NAME='uk_dept_combo');
SET @s = IF(@old_key_has_round=0 AND @old_key_exists>0, 'ALTER TABLE pe_dept_combo DROP INDEX uk_dept_combo', 'SELECT 1');
PREPARE st FROM @s;
EXECUTE st;
DEALLOCATE PREPARE st;

SET @new_key_has_round = (SELECT COUNT(*) FROM information_schema.STATISTICS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='pe_dept_combo' AND INDEX_NAME='uk_dept_combo' AND COLUMN_NAME='round_no');
SET @s = IF(@new_key_has_round=0, 'ALTER TABLE pe_dept_combo ADD UNIQUE KEY uk_dept_combo (visit_no, round_no, dept_name, combo_code)', 'SELECT 1');
PREPARE st FROM @s;
EXECUTE st;
DEALLOCATE PREPARE st;

SET @has_idx = (SELECT COUNT(*) FROM information_schema.STATISTICS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='pe_dept_combo' AND INDEX_NAME='idx_dept_combo_visit_round');
SET @s = IF(@has_idx=0, 'CREATE INDEX idx_dept_combo_visit_round ON pe_dept_combo (visit_no, round_no)', 'SELECT 1');
PREPARE st FROM @s;
EXECUTE st;
DEALLOCATE PREPARE st;

SET @has_idx = (SELECT COUNT(*) FROM information_schema.STATISTICS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='pe_dept_combo_item' AND INDEX_NAME='idx_dci_round');
SET @s = IF(@has_idx=0, 'CREATE INDEX idx_dci_round ON pe_dept_combo_item (visit_no, round_no)', 'SELECT 1');
PREPARE st FROM @s;
EXECUTE st;
DEALLOCATE PREPARE st;

-- 5) 历史数据回填：全部视为初检
UPDATE pe_dept_combo SET round_no = 1 WHERE IFNULL(round_no, 0) = 0;
UPDATE pe_dept_combo_item SET round_no = 1 WHERE IFNULL(round_no, 0) = 0;

-- 6) 科室结果流水表（科室体检 Vue 页 dept-result 用）也带轮次
SET @s = (SELECT IF(COUNT(*)=0, 'ALTER TABLE dept_result_record ADD COLUMN round_no TINYINT NOT NULL DEFAULT 1 COMMENT ''轮次：1初检 2第1次复查…''', 'SELECT 1') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='dept_result_record' AND COLUMN_NAME='round_no');
PREPARE st FROM @s;
EXECUTE st;
DEALLOCATE PREPARE st;

SET @has_idx = (SELECT COUNT(*) FROM information_schema.STATISTICS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='dept_result_record' AND INDEX_NAME='idx_drr_visit_round');
SET @s = IF(@has_idx=0, 'CREATE INDEX idx_drr_visit_round ON dept_result_record (visit_no, round_no)', 'SELECT 1');
PREPARE st FROM @s;
EXECUTE st;
DEALLOCATE PREPARE st;
