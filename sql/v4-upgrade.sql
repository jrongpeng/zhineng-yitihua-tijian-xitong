-- =============================================================================
-- V4 功能优化增量 DDL（幂等，可重复导入）
--
-- 覆盖需求：
--   1 体检号规则：体检类型序号 + yyyyMMdd + 4 位流水（读 visit_register 取当天最大流水）
--   2 知识库编码自动生成：TJ / ZH / KS + 6 位数字，6 位数字全局不重复
--
-- 幂等约定：
--   * 新表 CREATE TABLE IF NOT EXISTS
--   * 已存在表加列 / 加索引用 information_schema 判断 + PREPARE 动态执行
--   * DDL 字符串不含内嵌中文 COMMENT，中文说明一律放到行注释
-- =============================================================================

-- -----------------------------------------------------------------------------
-- 1. 知识库编码全局序列（每生成一次编码插入一行，取自增 ID 为 6 位数字）
--    跨 TJ / ZH / KS 三类共用同一序列，保证 6 位数字不重复
-- -----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS sys_code_seq (
  id          BIGINT      NOT NULL AUTO_INCREMENT COMMENT 'primary key',
  created_at  DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='knowledge base code sequence';

-- -----------------------------------------------------------------------------
-- 2. 体检科室增加科室编码（KS + 6 位数字），新增时由后端自动生成
-- -----------------------------------------------------------------------------
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='sys_exam_dept' AND COLUMN_NAME='dept_code')=0,
  'ALTER TABLE sys_exam_dept ADD COLUMN dept_code VARCHAR(32) NULL',
  'SELECT 1');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

SET @ddl = IF((SELECT COUNT(*) FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='sys_exam_dept' AND INDEX_NAME='uk_sys_exam_dept_code')=0,
  'ALTER TABLE sys_exam_dept ADD UNIQUE KEY uk_sys_exam_dept_code (dept_code)',
  'SELECT 1');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;
