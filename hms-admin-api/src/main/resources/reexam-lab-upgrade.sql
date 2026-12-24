-- ============================================================
-- 复检流程 · 检验类区分（2026-12-23）
-- 把「原标本复测 / 重新采样复查 / 同标本加项」分开，并补标本与数值对比字段。
-- 由 ReexamFlowController 启动时幂等执行；也可手动 mysql < reexam-lab-upgrade.sql
-- ============================================================

-- 1) 申请单补：复检模式 + 来源 ------------------------------------------------
SET @s = (SELECT IF(COUNT(*)=0, 'ALTER TABLE pe_reexam_apply ADD COLUMN recheck_mode CHAR(2) NOT NULL DEFAULT ''L2'' COMMENT ''L1原标本复测 L2重新采样复查 L3同标本加项'' AFTER recheck_type', 'SELECT 1') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='pe_reexam_apply' AND COLUMN_NAME='recheck_mode');
PREPARE st FROM @s;
EXECUTE st;
DEALLOCATE PREPARE st;

SET @s = (SELECT IF(COUNT(*)=0, 'ALTER TABLE pe_reexam_apply ADD COLUMN apply_source CHAR(1) NOT NULL DEFAULT ''1'' COMMENT ''1总检医师 2检验科复测 3受检者要求'' AFTER recheck_mode', 'SELECT 1') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='pe_reexam_apply' AND COLUMN_NAME='apply_source');
PREPARE st FROM @s;
EXECUTE st;
DEALLOCATE PREPARE st;

-- 2) 明细补：标本信息、复测原因、数值对比、危急值 -------------------------------
SET @s = (SELECT IF(COUNT(*)=0, 'ALTER TABLE pe_reexam_apply_item ADD COLUMN specimen_type VARCHAR(32) DEFAULT NULL COMMENT ''标本类型：静脉血/末梢血/尿液/粪便/呼气'' AFTER ref_range', 'SELECT 1') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='pe_reexam_apply_item' AND COLUMN_NAME='specimen_type');
PREPARE st FROM @s;
EXECUTE st;
DEALLOCATE PREPARE st;

SET @s = (SELECT IF(COUNT(*)=0, 'ALTER TABLE pe_reexam_apply_item ADD COLUMN container VARCHAR(64) DEFAULT NULL COMMENT ''采血管/容器，如 EDTA-K2紫管'' AFTER specimen_type', 'SELECT 1') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='pe_reexam_apply_item' AND COLUMN_NAME='container');
PREPARE st FROM @s;
EXECUTE st;
DEALLOCATE PREPARE st;

SET @s = (SELECT IF(COUNT(*)=0, 'ALTER TABLE pe_reexam_apply_item ADD COLUMN barcode_no VARCHAR(64) DEFAULT NULL COMMENT ''原管条码（L1/L3必填）'' AFTER container', 'SELECT 1') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='pe_reexam_apply_item' AND COLUMN_NAME='barcode_no');
PREPARE st FROM @s;
EXECUTE st;
DEALLOCATE PREPARE st;

SET @s = (SELECT IF(COUNT(*)=0, 'ALTER TABLE pe_reexam_apply_item ADD COLUMN collect_time DATETIME DEFAULT NULL COMMENT ''采样时间（稳定期起算）'' AFTER barcode_no', 'SELECT 1') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='pe_reexam_apply_item' AND COLUMN_NAME='collect_time');
PREPARE st FROM @s;
EXECUTE st;
DEALLOCATE PREPARE st;

SET @s = (SELECT IF(COUNT(*)=0, 'ALTER TABLE pe_reexam_apply_item ADD COLUMN stability_hours INT DEFAULT NULL COMMENT ''标本稳定期(小时)，空按4小时'' AFTER collect_time', 'SELECT 1') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='pe_reexam_apply_item' AND COLUMN_NAME='stability_hours');
PREPARE st FROM @s;
EXECUTE st;
DEALLOCATE PREPARE st;

SET @s = (SELECT IF(COUNT(*)=0, 'ALTER TABLE pe_reexam_apply_item ADD COLUMN collect_condition VARCHAR(64) DEFAULT NULL COMMENT ''采集条件：空腹8h/餐后2h/晨尿中段/随机'' AFTER stability_hours', 'SELECT 1') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='pe_reexam_apply_item' AND COLUMN_NAME='collect_condition');
PREPARE st FROM @s;
EXECUTE st;
DEALLOCATE PREPARE st;

SET @s = (SELECT IF(COUNT(*)=0, 'ALTER TABLE pe_reexam_apply_item ADD COLUMN rerun_reason VARCHAR(64) DEFAULT NULL COMMENT ''原标本复测原因：仪器报警/标本凝块/溶血/脂血/结果不符'' AFTER collect_condition', 'SELECT 1') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='pe_reexam_apply_item' AND COLUMN_NAME='rerun_reason');
PREPARE st FROM @s;
EXECUTE st;
DEALLOCATE PREPARE st;

SET @s = (SELECT IF(COUNT(*)=0, 'ALTER TABLE pe_reexam_apply_item ADD COLUMN critical_flag TINYINT NOT NULL DEFAULT 0 COMMENT ''1本次结果命中危急值'' AFTER change_flag', 'SELECT 1') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='pe_reexam_apply_item' AND COLUMN_NAME='critical_flag');
PREPARE st FROM @s;
EXECUTE st;
DEALLOCATE PREPARE st;

SET @s = (SELECT IF(COUNT(*)=0, 'ALTER TABLE pe_reexam_apply_item ADD COLUMN critical_level CHAR(1) DEFAULT NULL COMMENT ''A危急 B高危'' AFTER critical_flag', 'SELECT 1') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='pe_reexam_apply_item' AND COLUMN_NAME='critical_level');
PREPARE st FROM @s;
EXECUTE st;
DEALLOCATE PREPARE st;

SET @s = (SELECT IF(COUNT(*)=0, 'ALTER TABLE pe_reexam_apply_item ADD COLUMN result_numeric DECIMAL(18,4) DEFAULT NULL COMMENT ''本次数值'' AFTER critical_level', 'SELECT 1') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='pe_reexam_apply_item' AND COLUMN_NAME='result_numeric');
PREPARE st FROM @s;
EXECUTE st;
DEALLOCATE PREPARE st;

SET @s = (SELECT IF(COUNT(*)=0, 'ALTER TABLE pe_reexam_apply_item ADD COLUMN prev_numeric DECIMAL(18,4) DEFAULT NULL COMMENT ''原数值'' AFTER result_numeric', 'SELECT 1') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='pe_reexam_apply_item' AND COLUMN_NAME='prev_numeric');
PREPARE st FROM @s;
EXECUTE st;
DEALLOCATE PREPARE st;

SET @s = (SELECT IF(COUNT(*)=0, 'ALTER TABLE pe_reexam_apply_item ADD COLUMN delta_pct DECIMAL(10,2) DEFAULT NULL COMMENT ''相对原值变化百分比'' AFTER prev_numeric', 'SELECT 1') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='pe_reexam_apply_item' AND COLUMN_NAME='delta_pct');
PREPARE st FROM @s;
EXECUTE st;
DEALLOCATE PREPARE st;

-- 3) 索引 -------------------------------------------------------------------
SET @has_idx = (SELECT COUNT(*) FROM information_schema.STATISTICS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='pe_reexam_apply' AND INDEX_NAME='idx_apply_mode');
SET @s = IF(@has_idx=0, 'CREATE INDEX idx_apply_mode ON pe_reexam_apply (recheck_mode, flow_status)', 'SELECT 1');
PREPARE st FROM @s;
EXECUTE st;
DEALLOCATE PREPARE st;

SET @has_idx = (SELECT COUNT(*) FROM information_schema.STATISTICS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='pe_reexam_apply_item' AND INDEX_NAME='idx_rai_barcode');
SET @s = IF(@has_idx=0, 'CREATE INDEX idx_rai_barcode ON pe_reexam_apply_item (barcode_no)', 'SELECT 1');
PREPARE st FROM @s;
EXECUTE st;
DEALLOCATE PREPARE st;

-- 4) 历史数据：全部视为「重新采样复查 / 总检医师开单」 ---------------------------
UPDATE pe_reexam_apply SET recheck_mode='L2' WHERE IFNULL(recheck_mode,'')='';
UPDATE pe_reexam_apply SET apply_source='1' WHERE IFNULL(apply_source,'')='';

-- 5) 危急值规则种子（院内常用成人危急值参考阈值，按院内真实编码落库） ---
--   注意：operator_type 1< 2<= 3> 4>= 5= 6区间；阈值统一放 value_low，已存在则不重复插入。
--   id 非自增，取当前最大值顺延。
SET @cid = (SELECT IFNULL(MAX(id),0) FROM exam_critical_rule);
SET @inst = (SELECT IFNULL(MIN(institution_id),1) FROM exam_item);

INSERT INTO exam_critical_rule (id,institution_id,item_code,operator_type,value_low,positive_level,enabled,created_by)
SELECT @cid:=@cid+1,@inst,'001890',1,2.0,'A',1,0 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM exam_critical_rule r WHERE r.item_code='001890' AND r.operator_type=1);

INSERT INTO exam_critical_rule (id,institution_id,item_code,operator_type,value_low,positive_level,enabled,created_by)
SELECT @cid:=@cid+1,@inst,'001890',3,30.0,'A',1,0 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM exam_critical_rule r WHERE r.item_code='001890' AND r.operator_type=3);

INSERT INTO exam_critical_rule (id,institution_id,item_code,operator_type,value_low,positive_level,enabled,created_by)
SELECT @cid:=@cid+1,@inst,'001893',1,50.0,'A',1,0 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM exam_critical_rule r WHERE r.item_code='001893' AND r.operator_type=1);

INSERT INTO exam_critical_rule (id,institution_id,item_code,operator_type,value_low,positive_level,enabled,created_by)
SELECT @cid:=@cid+1,@inst,'001905',1,20.0,'A',1,0 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM exam_critical_rule r WHERE r.item_code='001905' AND r.operator_type=1);

INSERT INTO exam_critical_rule (id,institution_id,item_code,operator_type,value_low,positive_level,enabled,created_by)
SELECT @cid:=@cid+1,@inst,'001905',3,1000.0,'A',1,0 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM exam_critical_rule r WHERE r.item_code='001905' AND r.operator_type=3);

INSERT INTO exam_critical_rule (id,institution_id,item_code,operator_type,value_low,positive_level,enabled,created_by)
SELECT @cid:=@cid+1,@inst,'001918',1,2.5,'A',1,0 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM exam_critical_rule r WHERE r.item_code='001918' AND r.operator_type=1);

INSERT INTO exam_critical_rule (id,institution_id,item_code,operator_type,value_low,positive_level,enabled,created_by)
SELECT @cid:=@cid+1,@inst,'001918',3,6.5,'A',1,0 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM exam_critical_rule r WHERE r.item_code='001918' AND r.operator_type=3);

INSERT INTO exam_critical_rule (id,institution_id,item_code,operator_type,value_low,positive_level,enabled,created_by)
SELECT @cid:=@cid+1,@inst,'001935',1,2.5,'A',1,0 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM exam_critical_rule r WHERE r.item_code='001935' AND r.operator_type=1);

INSERT INTO exam_critical_rule (id,institution_id,item_code,operator_type,value_low,positive_level,enabled,created_by)
SELECT @cid:=@cid+1,@inst,'001935',3,22.2,'A',1,0 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM exam_critical_rule r WHERE r.item_code='001935' AND r.operator_type=3);

INSERT INTO exam_critical_rule (id,institution_id,item_code,operator_type,value_low,positive_level,enabled,created_by)
SELECT @cid:=@cid+1,@inst,'002151',1,1.5,'B',1,0 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM exam_critical_rule r WHERE r.item_code='002151' AND r.operator_type=1);

INSERT INTO exam_critical_rule (id,institution_id,item_code,operator_type,value_low,positive_level,enabled,created_by)
SELECT @cid:=@cid+1,@inst,'002151',3,3.5,'B',1,0 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM exam_critical_rule r WHERE r.item_code='002151' AND r.operator_type=3);

INSERT INTO exam_critical_rule (id,institution_id,item_code,operator_type,value_low,positive_level,enabled,created_by)
SELECT @cid:=@cid+1,@inst,'TJ500601',3,707.0,'B',1,0 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM exam_critical_rule r WHERE r.item_code='TJ500601' AND r.operator_type=3);



