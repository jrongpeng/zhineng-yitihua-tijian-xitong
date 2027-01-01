-- =====================================================================
-- 单位合同：按「单位合同信息」版式补齐字段（幂等，可重复执行）
-- 合同主体 / 期限与金额 / 人数统计 / 银行信息与备注
-- 2026-12-27
-- =====================================================================

-- 1. 是否用工单位
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE table_schema=DATABASE() AND table_name='grp_contract' AND column_name='is_employer')=0,
  'ALTER TABLE grp_contract ADD COLUMN is_employer TINYINT NOT NULL DEFAULT 1 COMMENT ''是否用工单位 1是 0否''',
  'SELECT 1');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

-- 2. 是否付费后体检
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE table_schema=DATABASE() AND table_name='grp_contract' AND column_name='pay_after')=0,
  'ALTER TABLE grp_contract ADD COLUMN pay_after TINYINT NOT NULL DEFAULT 0 COMMENT ''是否付费后体检''',
  'SELECT 1');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

-- 3. 是否主动监测
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE table_schema=DATABASE() AND table_name='grp_contract' AND column_name='active_monitor')=0,
  'ALTER TABLE grp_contract ADD COLUMN active_monitor TINYINT NOT NULL DEFAULT 0 COMMENT ''是否主动监测''',
  'SELECT 1');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

-- 4. 是否定额结算
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE table_schema=DATABASE() AND table_name='grp_contract' AND column_name='quota_settle')=0,
  'ALTER TABLE grp_contract ADD COLUMN quota_settle TINYINT NOT NULL DEFAULT 0 COMMENT ''是否定额结算''',
  'SELECT 1');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

-- 5. 是否放射体检
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE table_schema=DATABASE() AND table_name='grp_contract' AND column_name='radio_exam')=0,
  'ALTER TABLE grp_contract ADD COLUMN radio_exam TINYINT NOT NULL DEFAULT 0 COMMENT ''是否放射体检''',
  'SELECT 1');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

-- 6. 意向总价
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE table_schema=DATABASE() AND table_name='grp_contract' AND column_name='intent_amount')=0,
  'ALTER TABLE grp_contract ADD COLUMN intent_amount DECIMAL(12,2) NOT NULL DEFAULT 0.00 COMMENT ''意向总价''',
  'SELECT 1');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

-- 7. 预付额
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE table_schema=DATABASE() AND table_name='grp_contract' AND column_name='prepay_amount')=0,
  'ALTER TABLE grp_contract ADD COLUMN prepay_amount DECIMAL(12,2) NOT NULL DEFAULT 0.00 COMMENT ''预付额''',
  'SELECT 1');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

-- 8. 超额比例（%）
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE table_schema=DATABASE() AND table_name='grp_contract' AND column_name='over_rate')=0,
  'ALTER TABLE grp_contract ADD COLUMN over_rate DECIMAL(6,2) NOT NULL DEFAULT 0.00 COMMENT ''超额比例%''',
  'SELECT 1');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

-- 9~15. 人数统计七项
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE table_schema=DATABASE() AND table_name='grp_contract' AND column_name='staff_total')=0,
  'ALTER TABLE grp_contract ADD COLUMN staff_total INT NOT NULL DEFAULT 0 COMMENT ''职工总人数''',
  'SELECT 1');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE table_schema=DATABASE() AND table_name='grp_contract' AND column_name='staff_female')=0,
  'ALTER TABLE grp_contract ADD COLUMN staff_female INT NOT NULL DEFAULT 0 COMMENT ''职工女总人数''',
  'SELECT 1');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE table_schema=DATABASE() AND table_name='grp_contract' AND column_name='produce_total')=0,
  'ALTER TABLE grp_contract ADD COLUMN produce_total INT NOT NULL DEFAULT 0 COMMENT ''生产总人数''',
  'SELECT 1');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE table_schema=DATABASE() AND table_name='grp_contract' AND column_name='produce_female')=0,
  'ALTER TABLE grp_contract ADD COLUMN produce_female INT NOT NULL DEFAULT 0 COMMENT ''生产职工女总人数''',
  'SELECT 1');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE table_schema=DATABASE() AND table_name='grp_contract' AND column_name='hazard_total')=0,
  'ALTER TABLE grp_contract ADD COLUMN hazard_total INT NOT NULL DEFAULT 0 COMMENT ''接害总人数''',
  'SELECT 1');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE table_schema=DATABASE() AND table_name='grp_contract' AND column_name='hazard_female')=0,
  'ALTER TABLE grp_contract ADD COLUMN hazard_female INT NOT NULL DEFAULT 0 COMMENT ''接害女职工人数''',
  'SELECT 1');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE table_schema=DATABASE() AND table_name='grp_contract' AND column_name='outsource_count')=0,
  'ALTER TABLE grp_contract ADD COLUMN outsource_count INT NOT NULL DEFAULT 0 COMMENT ''外委人员数''',
  'SELECT 1');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

-- 16. 开户银行卡号
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE table_schema=DATABASE() AND table_name='grp_contract' AND column_name='bank_card')=0,
  'ALTER TABLE grp_contract ADD COLUMN bank_card VARCHAR(64) DEFAULT NULL COMMENT ''开户银行卡号''',
  'SELECT 1');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

-- 17. 开户银行名称
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE table_schema=DATABASE() AND table_name='grp_contract' AND column_name='bank_name')=0,
  'ALTER TABLE grp_contract ADD COLUMN bank_name VARCHAR(128) DEFAULT NULL COMMENT ''开户银行名称''',
  'SELECT 1');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

-- 18. 特殊要求
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE table_schema=DATABASE() AND table_name='grp_contract' AND column_name='special_req')=0,
  'ALTER TABLE grp_contract ADD COLUMN special_req VARCHAR(255) DEFAULT NULL COMMENT ''特殊要求''',
  'SELECT 1');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

SELECT COLUMN_NAME, COLUMN_TYPE, COLUMN_COMMENT FROM information_schema.COLUMNS
WHERE table_schema=DATABASE() AND table_name='grp_contract' ORDER BY ORDINAL_POSITION;
