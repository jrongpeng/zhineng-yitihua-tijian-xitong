-- =============================================================================
-- V3 功能优化增量 DDL（幂等，可重复导入）
--
-- 覆盖需求：
--   1/2 导检单与条码单分离、拖拽设计的模板持久化（sys_slip_template）
--   3   组合项目「导检单排序 / 报告单排序」（guide_sort_no / report_sort_no）
--   4   体检科室（图一编辑科室：疾病史 / 家族史 / 手术史 三项病史）
--   5   科室结果录入记录（dept_result_record）
--
-- 幂等约定：
--   * 新表 CREATE TABLE IF NOT EXISTS
--   * 已存在表加列用 information_schema 判断 + PREPARE 动态执行
--   * DDL 字符串不含内嵌中文 COMMENT，中文说明一律放到行注释
-- =============================================================================

-- -----------------------------------------------------------------------------
-- 1. 导检单 / 条码单模板（拖拽设计结果以 fields_json 持久化）
-- -----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS sys_slip_template (
  id               BIGINT       NOT NULL                COMMENT 'primary key',
  template_type    VARCHAR(24)  NOT NULL                COMMENT 'GUIDE / BARCODE',
  template_name    VARCHAR(128) NOT NULL                COMMENT 'template display name',
  page_width       DECIMAL(8,2) NOT NULL DEFAULT 210.00 COMMENT 'paper width in mm',
  page_height      DECIMAL(8,2) NOT NULL DEFAULT 297.00 COMMENT 'paper height in mm',
  page_orientation VARCHAR(16)  NOT NULL DEFAULT 'portrait',
  title            VARCHAR(128)          DEFAULT NULL,
  font_size        INT          NOT NULL DEFAULT 13,
  fields_json      TEXT                                COMMENT 'designed field layout json',
  barcode_style    VARCHAR(32)  NOT NULL DEFAULT 'CODE128',
  barcode_height   INT          NOT NULL DEFAULT 40,
  barcode_show_text TINYINT     NOT NULL DEFAULT 1      COMMENT '1 show human readable text',
  is_default       TINYINT      NOT NULL DEFAULT 0,
  created_at       DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at       DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_slip_template_type (template_type)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='导检单与条码单打印模板';

-- -----------------------------------------------------------------------------
-- 2. exam_department 增加病史三项（图一「编辑科室」弹窗）
--    通用字段说明：general_flag 全科体检标记、sort_no 排序号、remark 科室备注已存在
-- -----------------------------------------------------------------------------
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='exam_department' AND COLUMN_NAME='disease_history')=0,
  'ALTER TABLE exam_department ADD COLUMN disease_history VARCHAR(8) NOT NULL DEFAULT ''无''',
  'SELECT 1');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='exam_department' AND COLUMN_NAME='family_history')=0,
  'ALTER TABLE exam_department ADD COLUMN family_history VARCHAR(8) NOT NULL DEFAULT ''无''',
  'SELECT 1');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='exam_department' AND COLUMN_NAME='surgery_history')=0,
  'ALTER TABLE exam_department ADD COLUMN surgery_history VARCHAR(8) NOT NULL DEFAULT ''无''',
  'SELECT 1');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

-- -----------------------------------------------------------------------------
-- 3. 组合项目 / 体检项目增加「导检单排序」「报告单排序」
-- -----------------------------------------------------------------------------
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='kb_combo_item' AND COLUMN_NAME='guide_sort_no')=0,
  'ALTER TABLE kb_combo_item ADD COLUMN guide_sort_no INT NOT NULL DEFAULT 0',
  'SELECT 1');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='kb_combo_item' AND COLUMN_NAME='report_sort_no')=0,
  'ALTER TABLE kb_combo_item ADD COLUMN report_sort_no INT NOT NULL DEFAULT 0',
  'SELECT 1');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='kb_exam_item' AND COLUMN_NAME='guide_sort_no')=0,
  'ALTER TABLE kb_exam_item ADD COLUMN guide_sort_no INT NOT NULL DEFAULT 0',
  'SELECT 1');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='kb_exam_item' AND COLUMN_NAME='report_sort_no')=0,
  'ALTER TABLE kb_exam_item ADD COLUMN report_sort_no INT NOT NULL DEFAULT 0',
  'SELECT 1');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

-- -----------------------------------------------------------------------------
-- 4. 科室结果录入（刷体检号后按科室过滤录入）
-- -----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS dept_result_record (
  id           BIGINT       NOT NULL                COMMENT 'primary key',
  visit_no     VARCHAR(32)  NOT NULL                COMMENT 'visit number',
  dept_name    VARCHAR(128)          DEFAULT NULL,
  item_code    VARCHAR(64)           DEFAULT NULL,
  item_name    VARCHAR(128)          DEFAULT NULL,
  raw_text     VARCHAR(255)          DEFAULT NULL,
  unit         VARCHAR(32)           DEFAULT NULL,
  ref_range    VARCHAR(128)          DEFAULT NULL,
  abnormal     VARCHAR(32)           DEFAULT NULL,
  operator     VARCHAR(64)           DEFAULT NULL,
  created_at   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  KEY idx_dept_result_visit (visit_no),
  KEY idx_dept_result_dept (dept_name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='科室结果录入记录';

-- -----------------------------------------------------------------------------
-- 5. 体检科室（图一「编辑科室」弹窗，独立于基础数据清单）
-- -----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS sys_exam_dept (
  id               BIGINT       NOT NULL AUTO_INCREMENT COMMENT 'primary key',
  dept_name        VARCHAR(128) NOT NULL                COMMENT 'dept name',
  sort_no          INT          NOT NULL DEFAULT 0      COMMENT 'display order',
  remark           VARCHAR(255)          DEFAULT NULL,
  general_flag     VARCHAR(8)   NOT NULL DEFAULT '否'   COMMENT 'general exam flag 是/否',
  disease_history  VARCHAR(8)   NOT NULL DEFAULT '无'   COMMENT 'disease history 无/有',
  family_history   VARCHAR(8)   NOT NULL DEFAULT '无'   COMMENT 'family history 无/有',
  surgery_history  VARCHAR(8)   NOT NULL DEFAULT '无'   COMMENT 'surgery history 无/有',
  status           TINYINT      NOT NULL DEFAULT 1,
  is_deleted       TINYINT      NOT NULL DEFAULT 0,
  created_at       DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at       DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_sys_exam_dept_name (dept_name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='体检科室维护';

-- -----------------------------------------------------------------------------
-- 6. 组合项目导检单 / 报告单双排序
-- -----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS sys_combo_sort (
  id             BIGINT      NOT NULL AUTO_INCREMENT COMMENT 'primary key',
  combo_code     VARCHAR(64) NOT NULL                COMMENT 'combo code',
  combo_name     VARCHAR(128)         DEFAULT NULL,
  guide_sort_no  INT         NOT NULL DEFAULT 0      COMMENT 'guide slip order',
  report_sort_no INT         NOT NULL DEFAULT 0      COMMENT 'report order',
  updated_at     DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_sys_combo_sort_code (combo_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='组合项目导检单与报告单排序';

-- -----------------------------------------------------------------------------
-- 7. 内置默认模板占位（字段布局 JSON 由前端默认值提供，此处仅占位避免空表）
-- -----------------------------------------------------------------------------
INSERT IGNORE INTO sys_slip_template
  (id, template_type, template_name, page_width, page_height, page_orientation,
   title, font_size, fields_json, barcode_style, barcode_height, barcode_show_text, is_default)
VALUES
  (1, 'GUIDE',   '标准导检单', 210.00, 297.00, 'portrait', '体检导检单', 13, '[]', 'CODE128', 40, 1, 1),
  (2, 'BARCODE', '标准条码单',  80.00,  50.00, 'landscape', '体检条码单', 12, '[]', 'CODE128', 36, 1, 1);
