-- ============================================================
-- 套打模板中心（主数据管理 → 套打模板）
-- 目标：sys_slip_template 由「每种单据只能有一行」升级为「每类可有多套模板 + 默认模板」
-- 幂等：可重复执行
-- ============================================================

-- 1) 去掉 template_type 唯一约束，改为普通索引（同类型允许存在多套模板）
SET @idx := (SELECT COUNT(*) FROM information_schema.statistics
             WHERE table_schema='hms' AND table_name='sys_slip_template' AND index_name='uk_slip_template_type');
SET @sql := IF(@idx > 0, 'ALTER TABLE sys_slip_template DROP INDEX uk_slip_template_type', 'SELECT 1');
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;

SET @idx2 := (SELECT COUNT(*) FROM information_schema.statistics
              WHERE table_schema='hms' AND table_name='sys_slip_template' AND index_name='idx_slip_template_type');
SET @sql2 := IF(@idx2 = 0, 'ALTER TABLE sys_slip_template ADD INDEX idx_slip_template_type (template_type)', 'SELECT 1');
PREPARE s2 FROM @sql2; EXECUTE s2; DEALLOCATE PREPARE s2;

-- 2) 补齐模板中心需要的新列
SET @c := (SELECT COUNT(*) FROM information_schema.columns
           WHERE table_schema='hms' AND table_name='sys_slip_template' AND column_name='sort_no');
SET @sqlc := IF(@c = 0, 'ALTER TABLE sys_slip_template ADD COLUMN sort_no INT NOT NULL DEFAULT 0', 'SELECT 1');
PREPARE sc FROM @sqlc; EXECUTE sc; DEALLOCATE PREPARE sc;

SET @c2 := (SELECT COUNT(*) FROM information_schema.columns
            WHERE table_schema='hms' AND table_name='sys_slip_template' AND column_name='remark');
SET @sqlc2 := IF(@c2 = 0, 'ALTER TABLE sys_slip_template ADD COLUMN remark VARCHAR(255) NULL', 'SELECT 1');
PREPARE sc2 FROM @sqlc2; EXECUTE sc2; DEALLOCATE PREPARE sc2;

SET @c3 := (SELECT COUNT(*) FROM information_schema.columns
            WHERE table_schema='hms' AND table_name='sys_slip_template' AND column_name='is_deleted');
SET @sqlc3 := IF(@c3 = 0, 'ALTER TABLE sys_slip_template ADD COLUMN is_deleted TINYINT NOT NULL DEFAULT 0', 'SELECT 1');
PREPARE sc3 FROM @sqlc3; EXECUTE sc3; DEALLOCATE PREPARE sc3;

SET @c4 := (SELECT COUNT(*) FROM information_schema.columns
            WHERE table_schema='hms' AND table_name='sys_slip_template' AND column_name='printer_name');
SET @sqlc4 := IF(@c4 = 0, 'ALTER TABLE sys_slip_template ADD COLUMN printer_name VARCHAR(128) NULL', 'SELECT 1');
PREPARE sc4 FROM @sqlc4; EXECUTE sc4; DEALLOCATE PREPARE sc4;

-- 3) 主键改自增（新建模板不再由应用侧手工取号）
ALTER TABLE sys_slip_template MODIFY COLUMN id BIGINT NOT NULL AUTO_INCREMENT;

-- 4) 为 8 类套打单据补齐默认模板（已存在同类模板的跳过）
INSERT INTO sys_slip_template
  (template_type, template_name, page_width, page_height, page_orientation, title, font_size,
   fields_json, barcode_style, barcode_height, barcode_show_text, is_default, sort_no, remark)
SELECT 'GUIDE', '标准导检单', 210, 297, 'portrait', '导检单', 13, '[]', 'CODE128', 40, 1, 1, 10, '健康体检导检单（A4 竖版）'
WHERE NOT EXISTS (SELECT 1 FROM sys_slip_template WHERE template_type='GUIDE' AND is_deleted=0);

INSERT INTO sys_slip_template
  (template_type, template_name, page_width, page_height, page_orientation, title, font_size,
   fields_json, barcode_style, barcode_height, barcode_show_text, is_default, sort_no, remark)
SELECT 'BARCODE', '标准条码单', 80, 50, 'landscape', '体检条码单', 12, '[]', 'CODE128', 36, 1, 1, 10, '标本条码单（小票横版）'
WHERE NOT EXISTS (SELECT 1 FROM sys_slip_template WHERE template_type='BARCODE' AND is_deleted=0);

INSERT INTO sys_slip_template
  (template_type, template_name, page_width, page_height, page_orientation, title, font_size,
   fields_json, barcode_style, barcode_height, barcode_show_text, is_default, sort_no, remark)
SELECT 'CHECK_SHEET', '标准检查单', 210, 297, 'portrait', '检查单', 11, '[]', 'CODE128', 0, 0, 1, 10, '科室检查单 / 电子申请单'
WHERE NOT EXISTS (SELECT 1 FROM sys_slip_template WHERE template_type='CHECK_SHEET' AND is_deleted=0);

INSERT INTO sys_slip_template
  (template_type, template_name, page_width, page_height, page_orientation, title, font_size,
   fields_json, barcode_style, barcode_height, barcode_show_text, is_default, sort_no, remark)
SELECT 'SETTLEMENT', '标准体检结算单（V2）', 210, 297, 'portrait', '体 检 结 算 单', 9, '[]', 'CODE128', 34, 0, 1, 10, '单位合同结算单'
WHERE NOT EXISTS (SELECT 1 FROM sys_slip_template WHERE template_type='SETTLEMENT' AND is_deleted=0);

INSERT INTO sys_slip_template
  (template_type, template_name, page_width, page_height, page_orientation, title, font_size,
   fields_json, barcode_style, barcode_height, barcode_show_text, is_default, sort_no, remark)
SELECT 'PERSONAL_REPORT', '个人图文报告', 210, 297, 'portrait', '健康体检报告', 10, '[]', 'CODE128', 0, 0, 1, 10, '个人健康体检图文报告（A4 竖版）'
WHERE NOT EXISTS (SELECT 1 FROM sys_slip_template WHERE template_type='PERSONAL_REPORT' AND is_deleted=0);

INSERT INTO sys_slip_template
  (template_type, template_name, page_width, page_height, page_orientation, title, font_size,
   fields_json, barcode_style, barcode_height, barcode_show_text, is_default, sort_no, remark)
SELECT 'GROUP_REPORT', '单位团体报告', 210, 297, 'portrait', '团体体检报告', 10, '[]', 'CODE128', 0, 0, 1, 10, '单位团体健康体检报告'
WHERE NOT EXISTS (SELECT 1 FROM sys_slip_template WHERE template_type='GROUP_REPORT' AND is_deleted=0);

INSERT INTO sys_slip_template
  (template_type, template_name, page_width, page_height, page_orientation, title, font_size,
   fields_json, barcode_style, barcode_height, barcode_show_text, is_default, sort_no, remark)
SELECT 'OCC_PERSONAL_REPORT', '职业体检个人报告', 210, 297, 'portrait', '职业健康检查报告', 10, '[]', 'CODE128', 0, 0, 1, 10, '职业病体检个人报告（GBZ 188）'
WHERE NOT EXISTS (SELECT 1 FROM sys_slip_template WHERE template_type='OCC_PERSONAL_REPORT' AND is_deleted=0);

INSERT INTO sys_slip_template
  (template_type, template_name, page_width, page_height, page_orientation, title, font_size,
   fields_json, barcode_style, barcode_height, barcode_show_text, is_default, sort_no, remark)
SELECT 'OCC_GROUP_REPORT', '职业体检团体报告', 210, 297, 'portrait', '职业健康检查团体报告', 10, '[]', 'CODE128', 0, 0, 1, 10, '职业病体检单位团体报告'
WHERE NOT EXISTS (SELECT 1 FROM sys_slip_template WHERE template_type='OCC_GROUP_REPORT' AND is_deleted=0);

-- 4) 每类只保留一个默认模板
UPDATE sys_slip_template t
JOIN (SELECT template_type, MIN(id) keep_id FROM sys_slip_template
      WHERE is_default=1 AND is_deleted=0 GROUP BY template_type) k
  ON k.template_type=t.template_type
SET t.is_default = IF(t.id=k.keep_id, 1, 0)
WHERE t.is_deleted=0;
