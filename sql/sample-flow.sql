-- ============================================================================
-- 体检系统 P1-7：条码与样本流转（sys_no_seq 号段 + 采集-确认-送检-上机-回传）
--
-- 说明：
--   1) 本脚本可重复执行（幂等）。MySQL8 不支持 ADD COLUMN IF NOT EXISTS，
--      统一用 information_schema 判列 + 预处理语句动态执行。
--   2) 后端启动时 SampleFlowController#bootstrap 也会做同样的补列与标本类型回填，
--      正常情况下无需手工执行；本脚本用于新环境初始化 / 结构留档。
--   3) 条码规则：BC + yyMMdd + 样本类型(1 血/2 尿/3 便/4 其他) + 5 位每日流水，
--      流水落在 sys_no_seq（rule_key = BC{yyMMdd}{type}），例如 BC270101100001。
-- ============================================================================

-- ---------------------------------------------------------------- pe_sample
-- 流转新增留痕列：送检人 / 上机人 / 上机时间 / 仪器号 / 回传人 / 回传时间 / 作废留痕 / 打印次数
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
               WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'pe_sample' AND COLUMN_NAME = 'send_by') > 0,
  'SELECT 1', 'ALTER TABLE pe_sample ADD COLUMN send_by VARCHAR(50) NULL COMMENT ''送检人''');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
               WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'pe_sample' AND COLUMN_NAME = 'upload_by') > 0,
  'SELECT 1', 'ALTER TABLE pe_sample ADD COLUMN upload_by VARCHAR(50) NULL COMMENT ''上机人''');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
               WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'pe_sample' AND COLUMN_NAME = 'upload_time') > 0,
  'SELECT 1', 'ALTER TABLE pe_sample ADD COLUMN upload_time DATETIME NULL COMMENT ''上机时间''');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
               WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'pe_sample' AND COLUMN_NAME = 'machine_no') > 0,
  'SELECT 1', 'ALTER TABLE pe_sample ADD COLUMN machine_no VARCHAR(50) NULL COMMENT ''仪器编号''');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
               WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'pe_sample' AND COLUMN_NAME = 'report_by') > 0,
  'SELECT 1', 'ALTER TABLE pe_sample ADD COLUMN report_by VARCHAR(50) NULL COMMENT ''回传人''');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
               WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'pe_sample' AND COLUMN_NAME = 'report_time') > 0,
  'SELECT 1', 'ALTER TABLE pe_sample ADD COLUMN report_time DATETIME NULL COMMENT ''结果回传时间''');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
               WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'pe_sample' AND COLUMN_NAME = 'void_by') > 0,
  'SELECT 1', 'ALTER TABLE pe_sample ADD COLUMN void_by VARCHAR(50) NULL COMMENT ''作废人''');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
               WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'pe_sample' AND COLUMN_NAME = 'void_time') > 0,
  'SELECT 1', 'ALTER TABLE pe_sample ADD COLUMN void_time DATETIME NULL COMMENT ''作废时间''');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
               WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'pe_sample' AND COLUMN_NAME = 'print_count') > 0,
  'SELECT 1', 'ALTER TABLE pe_sample ADD COLUMN print_count INT NOT NULL DEFAULT 0 COMMENT ''条码打印次数''');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
               WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'pe_sample' AND COLUMN_NAME = 'print_time') > 0,
  'SELECT 1', 'ALTER TABLE pe_sample ADD COLUMN print_time DATETIME NULL COMMENT ''最后打印时间''');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

-- 扫码台按 barcode 精确检索
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.STATISTICS
               WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'pe_sample' AND INDEX_NAME = 'idx_sample_barcode') > 0,
  'SELECT 1', 'ALTER TABLE pe_sample ADD INDEX idx_sample_barcode (barcode)');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

-- ------------------------------------------------------------- pe_exam_item
-- 采样容器（主数据体检项目维护；未维护时按标本类型给默认容器）
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
               WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'pe_exam_item' AND COLUMN_NAME = 'container_name') > 0,
  'SELECT 1', 'ALTER TABLE pe_exam_item ADD COLUMN container_name VARCHAR(20) NULL COMMENT ''采样容器''');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

-- 标本类型回填（只补未维护的行，不覆盖人工维护值）
-- 规则：检验科按名称「便/粪 → 尿 → 血」优先判定（粪便隐血含"血"但属便标本），其他科室一律"其他"
UPDATE pe_exam_item SET specimen_type = '2', container_name = IFNULL(container_name, '尿杯')
 WHERE status_flag = 1 AND (specimen_type IS NULL OR specimen_type = '')
   AND exec_dept_name LIKE '%检验%' AND item_name LIKE '%尿%';

UPDATE pe_exam_item SET specimen_type = '3', container_name = IFNULL(container_name, '便盒')
 WHERE status_flag = 1 AND (specimen_type IS NULL OR specimen_type = '')
   AND exec_dept_name LIKE '%检验%' AND (item_name LIKE '%便%' OR item_name LIKE '%粪%');

UPDATE pe_exam_item SET specimen_type = '1', container_name = IFNULL(container_name, '紫管')
 WHERE status_flag = 1 AND (specimen_type IS NULL OR specimen_type = '')
   AND exec_dept_name LIKE '%检验%';

UPDATE pe_exam_item SET specimen_type = '4'
 WHERE status_flag = 1 AND (specimen_type IS NULL OR specimen_type = '');

-- ------------------------------------------------------------------ 号段表
-- sys_no_seq 结构（已由 UnitContractBootstrap 建表，此处仅留档）：
--   rule_key VARCHAR(32) PK / seq BIGINT NOT NULL DEFAULT 0 / update_time DATETIME
-- 样本条码无需预置行：取号时 INSERT ... ON DUPLICATE KEY UPDATE seq = seq + 1 后回读。
-- 需要从指定流水起号时手工执行：
--   INSERT INTO sys_no_seq(rule_key, seq) VALUES ('BC27010110001', 500)
--     ON DUPLICATE KEY UPDATE seq = 500;

-- ------------------------------------------------------------------ 校验查询
-- 标本类型分布：
--   SELECT specimen_type, container_name, COUNT(*) FROM pe_exam_item WHERE status_flag = 1
--    GROUP BY specimen_type, container_name;
-- 样本流转状态分布：
--   SELECT collect_status, collect_status_name, COUNT(*) FROM pe_sample GROUP BY collect_status;
-- 当天取号情况：
--   SELECT * FROM sys_no_seq WHERE rule_key LIKE 'BC%' ORDER BY rule_key;
