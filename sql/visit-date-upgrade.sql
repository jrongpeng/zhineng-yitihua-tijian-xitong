-- 体检列表日期列升级：补 pe_person.chief_date / audit_date，并回填历史
-- 幂等：可重复执行；后端启动时由 com.hms.admin.config.VisitDateBootstrap 自动执行同一套语句。

-- ① 总检日期（可空）
SET @has := (SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'pe_person' AND COLUMN_NAME = 'chief_date');
SET @sql := IF(@has = 0,
  'ALTER TABLE pe_person ADD COLUMN chief_date date DEFAULT NULL COMMENT ''总检日期'' AFTER exam_date', 'SELECT 1');
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;

-- ② 审核日期（可空）
SET @has := (SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'pe_person' AND COLUMN_NAME = 'audit_date');
SET @sql := IF(@has = 0,
  'ALTER TABLE pe_person ADD COLUMN audit_date date DEFAULT NULL COMMENT ''审核日期'' AFTER chief_date', 'SELECT 1');
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;

-- ③ 回填：已总检结束/审核结束但日期为空的人员，按最后修改时间落日期
UPDATE pe_person SET chief_date = DATE(modify_time)
WHERE chief_date IS NULL AND person_status IN ('60','70','80','90','100','110');

UPDATE pe_person SET audit_date = DATE(modify_time)
WHERE audit_date IS NULL AND person_status IN ('80','90','100','110');
