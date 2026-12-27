-- =====================================================================
-- 单位 / 合同 / 人员 / 单位套餐：编号规则与合同关联补强（幂等，可重复执行）
-- 规则：单位编号 DW + 6 位；合同编号 HT + 年份后两位 + 4 位；单位套餐编号 DT + 6 位
-- 人员挂合同：pe_person.contract_id / contract_code 已存在；名单表 pe_org_roster 同步挂合同
-- 2026-12-24
-- =====================================================================

-- 1. 业务编号流水表：一份规则一行，取号即 +1
CREATE TABLE IF NOT EXISTS sys_no_seq (
  rule_key    varchar(32)  NOT NULL COMMENT '规则键：DW=单位，HT+年份后两位=合同，DT=单位套餐',
  seq         bigint       NOT NULL DEFAULT 0 COMMENT '当前流水值',
  update_time datetime     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (rule_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='业务编号流水（单位/合同/单位套餐）';

-- 2. 单位套餐补「所属合同」字段（幂等）
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE table_schema=DATABASE() AND table_name='pe_org_combo' AND column_name='contract_id')=0,
  'ALTER TABLE pe_org_combo ADD COLUMN contract_id BIGINT DEFAULT NULL COMMENT ''所属合同ID(grp_contract.id)''',
  'SELECT 1');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE table_schema=DATABASE() AND table_name='pe_org_combo' AND column_name='contract_no')=0,
  'ALTER TABLE pe_org_combo ADD COLUMN contract_no VARCHAR(32) DEFAULT NULL COMMENT ''所属合同编号''',
  'SELECT 1');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

SET @ddl = IF((SELECT COUNT(*) FROM information_schema.STATISTICS
    WHERE table_schema=DATABASE() AND table_name='pe_org_combo' AND index_name='idx_org_combo_contract')=0,
  'ALTER TABLE pe_org_combo ADD INDEX idx_org_combo_contract (contract_id)',
  'SELECT 1');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

-- 3. 名单表补合同编号快照（合同名已存在，编号缺失时补）
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE table_schema=DATABASE() AND table_name='pe_org_roster' AND column_name='contract_no')=0,
  'ALTER TABLE pe_org_roster ADD COLUMN contract_no VARCHAR(32) DEFAULT NULL COMMENT ''所属合同编号''',
  'SELECT 1');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

-- 4. 导入批次表补合同编号快照
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE table_schema=DATABASE() AND table_name='pe_org_roster_batch' AND column_name='contract_no')=0,
  'ALTER TABLE pe_org_roster_batch ADD COLUMN contract_no VARCHAR(32) DEFAULT NULL COMMENT ''所属合同编号''',
  'SELECT 1');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

-- 5. 人员表补合同关联（已有则跳过）
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE table_schema=DATABASE() AND table_name='pe_person' AND column_name='contract_id')=0,
  'ALTER TABLE pe_person ADD COLUMN contract_id BIGINT DEFAULT NULL COMMENT ''所属合同ID''',
  'SELECT 1');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE table_schema=DATABASE() AND table_name='pe_person' AND column_name='contract_code')=0,
  'ALTER TABLE pe_person ADD COLUMN contract_code VARCHAR(32) DEFAULT NULL COMMENT ''所属合同编号''',
  'SELECT 1');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

-- 6. 初始化流水：单位取现有 DW 最大号
INSERT INTO sys_no_seq(rule_key, seq)
SELECT 'DW', IFNULL(MAX(CAST(SUBSTRING(organization_code, 3) AS UNSIGNED)), 0)
FROM organization_archives WHERE organization_code REGEXP '^DW[0-9]{6}$'
ON DUPLICATE KEY UPDATE seq = GREATEST(sys_no_seq.seq, VALUES(seq));

-- 7. 初始化流水：单位套餐取现有 DT 最大号（历史 TC5 编号不参与）
INSERT INTO sys_no_seq(rule_key, seq)
SELECT 'DT', IFNULL(MAX(CAST(SUBSTRING(unit_package_code, 3) AS UNSIGNED)), 0)
FROM pe_org_combo WHERE unit_package_code REGEXP '^DT[0-9]{6}$'
ON DUPLICATE KEY UPDATE seq = GREATEST(sys_no_seq.seq, VALUES(seq));

-- 8. 初始化流水：合同按年份各一行（HT+年份后两位），取该年已存在的 HTyyNNNN 最大号
INSERT INTO sys_no_seq(rule_key, seq)
SELECT CONCAT('HT', DATE_FORMAT(CURDATE(), '%y')),
       IFNULL(MAX(CAST(SUBSTRING(contract_no, 5) AS UNSIGNED)), 0)
FROM grp_contract
WHERE contract_no REGEXP CONCAT('^HT', DATE_FORMAT(CURDATE(), '%y'), '[0-9]{4}$')
ON DUPLICATE KEY UPDATE seq = GREATEST(sys_no_seq.seq, VALUES(seq));

SELECT rule_key, seq FROM sys_no_seq ORDER BY rule_key;
