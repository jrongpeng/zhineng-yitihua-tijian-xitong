-- =====================================================================
-- 人员信息表（pe_person）业务字段补齐（幂等，可重复执行）
-- 依据「合同配置」查询条件清单：预约时间 报告状态 外部工号 学校 年级 班级 专业 生源
--   学籍证号 工种 单位套餐 其他单位套餐 导入顺序号 危害因素 导入人员 企退状态 是否合单 备注2/3 定额金额
-- 2026-12-24
-- =====================================================================

-- 1. appoint_time
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE table_schema=DATABASE() AND table_name='pe_person' AND column_name='appoint_time')=0,
  'ALTER TABLE pe_person ADD COLUMN appoint_time datetime DEFAULT NULL COMMENT ''预约时间''',
  'SELECT 1');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

-- 2. report_status
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE table_schema=DATABASE() AND table_name='pe_person' AND column_name='report_status')=0,
  'ALTER TABLE pe_person ADD COLUMN report_status varchar(8) DEFAULT NULL COMMENT ''报告状态码''',
  'SELECT 1');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

-- 3. report_status_name
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE table_schema=DATABASE() AND table_name='pe_person' AND column_name='report_status_name')=0,
  'ALTER TABLE pe_person ADD COLUMN report_status_name varchar(32) DEFAULT NULL COMMENT ''报告状态名称''',
  'SELECT 1');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

-- 4. out_emp_no
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE table_schema=DATABASE() AND table_name='pe_person' AND column_name='out_emp_no')=0,
  'ALTER TABLE pe_person ADD COLUMN out_emp_no varchar(32) DEFAULT NULL COMMENT ''外部工号''',
  'SELECT 1');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

-- 5. school_name
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE table_schema=DATABASE() AND table_name='pe_person' AND column_name='school_name')=0,
  'ALTER TABLE pe_person ADD COLUMN school_name varchar(100) DEFAULT NULL COMMENT ''学校名称''',
  'SELECT 1');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

-- 6. grade_name
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE table_schema=DATABASE() AND table_name='pe_person' AND column_name='grade_name')=0,
  'ALTER TABLE pe_person ADD COLUMN grade_name varchar(32) DEFAULT NULL COMMENT ''年级''',
  'SELECT 1');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

-- 7. class_name
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE table_schema=DATABASE() AND table_name='pe_person' AND column_name='class_name')=0,
  'ALTER TABLE pe_person ADD COLUMN class_name varchar(64) DEFAULT NULL COMMENT ''班级名称''',
  'SELECT 1');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

-- 8. major
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE table_schema=DATABASE() AND table_name='pe_person' AND column_name='major')=0,
  'ALTER TABLE pe_person ADD COLUMN major varchar(64) DEFAULT NULL COMMENT ''专业''',
  'SELECT 1');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

-- 9. student_source
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE table_schema=DATABASE() AND table_name='pe_person' AND column_name='student_source')=0,
  'ALTER TABLE pe_person ADD COLUMN student_source varchar(64) DEFAULT NULL COMMENT ''生源''',
  'SELECT 1');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

-- 10. student_no
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE table_schema=DATABASE() AND table_name='pe_person' AND column_name='student_no')=0,
  'ALTER TABLE pe_person ADD COLUMN student_no varchar(32) DEFAULT NULL COMMENT ''学籍证号''',
  'SELECT 1');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

-- 11. work_type
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE table_schema=DATABASE() AND table_name='pe_person' AND column_name='work_type')=0,
  'ALTER TABLE pe_person ADD COLUMN work_type varchar(64) DEFAULT NULL COMMENT ''工种''',
  'SELECT 1');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

-- 12. unit_package_code
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE table_schema=DATABASE() AND table_name='pe_person' AND column_name='unit_package_code')=0,
  'ALTER TABLE pe_person ADD COLUMN unit_package_code varchar(32) DEFAULT NULL COMMENT ''单位套餐编号''',
  'SELECT 1');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

-- 13. unit_package_name
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE table_schema=DATABASE() AND table_name='pe_person' AND column_name='unit_package_name')=0,
  'ALTER TABLE pe_person ADD COLUMN unit_package_name varchar(100) DEFAULT NULL COMMENT ''单位套餐名称''',
  'SELECT 1');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

-- 14. other_package_name
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE table_schema=DATABASE() AND table_name='pe_person' AND column_name='other_package_name')=0,
  'ALTER TABLE pe_person ADD COLUMN other_package_name varchar(100) DEFAULT NULL COMMENT ''其他单位套餐''',
  'SELECT 1');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

-- 15. import_seq
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE table_schema=DATABASE() AND table_name='pe_person' AND column_name='import_seq')=0,
  'ALTER TABLE pe_person ADD COLUMN import_seq int DEFAULT NULL COMMENT ''导入顺序号''',
  'SELECT 1');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

-- 16. hazard_factor
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE table_schema=DATABASE() AND table_name='pe_person' AND column_name='hazard_factor')=0,
  'ALTER TABLE pe_person ADD COLUMN hazard_factor varchar(64) DEFAULT NULL COMMENT ''危害因素''',
  'SELECT 1');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

-- 17. import_operator
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE table_schema=DATABASE() AND table_name='pe_person' AND column_name='import_operator')=0,
  'ALTER TABLE pe_person ADD COLUMN import_operator varchar(64) DEFAULT NULL COMMENT ''导入人员''',
  'SELECT 1');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

-- 18. retire_status
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE table_schema=DATABASE() AND table_name='pe_person' AND column_name='retire_status')=0,
  'ALTER TABLE pe_person ADD COLUMN retire_status varchar(8) DEFAULT NULL COMMENT ''企退状态码''',
  'SELECT 1');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

-- 19. retire_status_name
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE table_schema=DATABASE() AND table_name='pe_person' AND column_name='retire_status_name')=0,
  'ALTER TABLE pe_person ADD COLUMN retire_status_name varchar(32) DEFAULT NULL COMMENT ''企退状态名称''',
  'SELECT 1');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

-- 20. merge_bill_flag
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE table_schema=DATABASE() AND table_name='pe_person' AND column_name='merge_bill_flag')=0,
  'ALTER TABLE pe_person ADD COLUMN merge_bill_flag varchar(1) DEFAULT NULL COMMENT ''是否合单：1是 0否''',
  'SELECT 1');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

-- 21. remark2
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE table_schema=DATABASE() AND table_name='pe_person' AND column_name='remark2')=0,
  'ALTER TABLE pe_person ADD COLUMN remark2 varchar(500) DEFAULT NULL COMMENT ''备注2''',
  'SELECT 1');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

-- 22. remark3
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE table_schema=DATABASE() AND table_name='pe_person' AND column_name='remark3')=0,
  'ALTER TABLE pe_person ADD COLUMN remark3 varchar(500) DEFAULT NULL COMMENT ''备注3''',
  'SELECT 1');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

-- 23. quota_amount
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE table_schema=DATABASE() AND table_name='pe_person' AND column_name='quota_amount')=0,
  'ALTER TABLE pe_person ADD COLUMN quota_amount decimal(12,2) DEFAULT NULL COMMENT ''定额金额''',
  'SELECT 1');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

-- 校验：列出人员信息表业务扩展字段
SELECT column_name, column_type, column_comment FROM information_schema.COLUMNS
WHERE table_schema=DATABASE() AND table_name='pe_person'
  AND column_name IN ('appoint_time','report_status','report_status_name','out_emp_no','school_name','grade_name','class_name','major','student_source','student_no','work_type','unit_package_code','unit_package_name','other_package_name','import_seq','hazard_factor','import_operator','retire_status','retire_status_name','merge_bill_flag','remark2','remark3','quota_amount')
ORDER BY ordinal_position;
