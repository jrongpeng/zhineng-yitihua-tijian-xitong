-- 现场登记：受检人记录单位合同（单位编号 / 合同编号同时落库）
-- 幂等：列已存在则跳过
SET @db := DATABASE();

SET @sql := (SELECT IF(
  (SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = @db AND TABLE_NAME = 'pe_person' AND COLUMN_NAME = 'contract_id') = 0,
  'ALTER TABLE pe_person ADD COLUMN contract_id varchar(64) NULL COMMENT ''单位合同ID(grp_contract.id)'' AFTER unit_code',
  'SELECT ''contract_id 已存在'''));
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;

SET @sql := (SELECT IF(
  (SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = @db AND TABLE_NAME = 'pe_person' AND COLUMN_NAME = 'contract_code') = 0,
  'ALTER TABLE pe_person ADD COLUMN contract_code varchar(32) NULL COMMENT ''单位合同编号(grp_contract.contract_no)'' AFTER contract_id',
  'SELECT ''contract_code 已存在'''));
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;
