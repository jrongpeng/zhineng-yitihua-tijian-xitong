-- =============================================================================
-- 页面后端能力 DDL：单位登记1 / 在检管理1 / 科室体检1
-- 幂等：每列一个守卫块，已存在则跳过；可重复执行。
--
-- 1) organization_archives 补齐联系人、客户经理、备注、建档状态
-- 2) grp_contract 补齐合同金额、约定人数、已收金额
-- 3) pe_person 补齐指引单号、软删除标记、体检日期
-- 4) pe_his_settlement（在检管理1 的 HIS 结算区）
-- 5) pe_dept_combo / pe_dept_combo_item（科室体检1 组合状态与逐项结果）
-- 6) pe_org_settlement 补齐结算口径字段
-- =============================================================================

-- 1. 单位档案 ---------------------------------------------------------------
SET @d1 := IF((SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='organization_archives' AND column_name='contact_name')=0, 'ALTER TABLE organization_archives ADD COLUMN contact_name VARCHAR(50) DEFAULT NULL COMMENT ''联系人''', 'DO 0');
PREPARE p1 FROM @d1; EXECUTE p1; DEALLOCATE PREPARE p1;
SET @d2 := IF((SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='organization_archives' AND column_name='contact_phone')=0, 'ALTER TABLE organization_archives ADD COLUMN contact_phone VARCHAR(30) DEFAULT NULL COMMENT ''联系电话''', 'DO 0');
PREPARE p2 FROM @d2; EXECUTE p2; DEALLOCATE PREPARE p2;
SET @d3 := IF((SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='organization_archives' AND column_name='customer_manager')=0, 'ALTER TABLE organization_archives ADD COLUMN customer_manager VARCHAR(50) DEFAULT NULL COMMENT ''客户经理''', 'DO 0');
PREPARE p3 FROM @d3; EXECUTE p3; DEALLOCATE PREPARE p3;
SET @d4 := IF((SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='organization_archives' AND column_name='customer_level')=0, 'ALTER TABLE organization_archives ADD COLUMN customer_level VARCHAR(20) DEFAULT NULL COMMENT ''客户等级''', 'DO 0');
PREPARE p4 FROM @d4; EXECUTE p4; DEALLOCATE PREPARE p4;
SET @d5 := IF((SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='organization_archives' AND column_name='remark')=0, 'ALTER TABLE organization_archives ADD COLUMN remark VARCHAR(500) DEFAULT NULL COMMENT ''备注''', 'DO 0');
PREPARE p5 FROM @d5; EXECUTE p5; DEALLOCATE PREPARE p5;
SET @d6 := IF((SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='organization_archives' AND column_name='submit_flag')=0, 'ALTER TABLE organization_archives ADD COLUMN submit_flag TINYINT NOT NULL DEFAULT 0 COMMENT ''0草稿/1已提交''', 'DO 0');
PREPARE p6 FROM @d6; EXECUTE p6; DEALLOCATE PREPARE p6;

-- 2. 团体合同金额列 ----------------------------------------------------------
SET @c1 := IF((SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='grp_contract' AND column_name='contract_amount')=0, 'ALTER TABLE grp_contract ADD COLUMN contract_amount DECIMAL(12,2) NOT NULL DEFAULT 0.00 COMMENT ''合同金额''', 'DO 0');
PREPARE c1 FROM @c1; EXECUTE c1; DEALLOCATE PREPARE c1;
SET @c2 := IF((SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='grp_contract' AND column_name='contract_people')=0, 'ALTER TABLE grp_contract ADD COLUMN contract_people INT NOT NULL DEFAULT 0 COMMENT ''约定人数''', 'DO 0');
PREPARE c2 FROM @c2; EXECUTE c2; DEALLOCATE PREPARE c2;
SET @c3 := IF((SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='grp_contract' AND column_name='received_amount')=0, 'ALTER TABLE grp_contract ADD COLUMN received_amount DECIMAL(12,2) NOT NULL DEFAULT 0.00 COMMENT ''已收金额''', 'DO 0');
PREPARE c3 FROM @c3; EXECUTE c3; DEALLOCATE PREPARE c3;
SET @c4 := IF((SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='grp_contract' AND column_name='contact_name')=0, 'ALTER TABLE grp_contract ADD COLUMN contact_name VARCHAR(50) DEFAULT NULL COMMENT ''合同联系人''', 'DO 0');
PREPARE c4 FROM @c4; EXECUTE c4; DEALLOCATE PREPARE c4;
SET @c5 := IF((SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='grp_contract' AND column_name='contact_phone')=0, 'ALTER TABLE grp_contract ADD COLUMN contact_phone VARCHAR(30) DEFAULT NULL COMMENT ''合同联系电话''', 'DO 0');
PREPARE c5 FROM @c5; EXECUTE c5; DEALLOCATE PREPARE c5;

-- 3. 人员补充列 --------------------------------------------------------------
SET @u1 := IF((SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='pe_person' AND column_name='guide_no')=0, 'ALTER TABLE pe_person ADD COLUMN guide_no VARCHAR(32) DEFAULT NULL COMMENT ''指引单号''', 'DO 0');
PREPARE u1 FROM @u1; EXECUTE u1; DEALLOCATE PREPARE u1;
SET @u2 := IF((SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='pe_person' AND column_name='is_deleted')=0, 'ALTER TABLE pe_person ADD COLUMN is_deleted TINYINT NOT NULL DEFAULT 0 COMMENT ''软删除''', 'DO 0');
PREPARE u2 FROM @u2; EXECUTE u2; DEALLOCATE PREPARE u2;
SET @u3 := IF((SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='pe_person' AND column_name='exam_date')=0, 'ALTER TABLE pe_person ADD COLUMN exam_date DATE DEFAULT NULL COMMENT ''体检日期''', 'DO 0');
PREPARE u3 FROM @u3; EXECUTE u3; DEALLOCATE PREPARE u3;

-- 4. HIS 结算 ----------------------------------------------------------------
CREATE TABLE IF NOT EXISTS pe_his_settlement (
  id BIGINT NOT NULL AUTO_INCREMENT,
  visit_no VARCHAR(32) NOT NULL COMMENT '体检号',
  order_id BIGINT DEFAULT NULL COMMENT '登记单ID',
  pay_no VARCHAR(32) DEFAULT NULL COMMENT '付费体检号',
  person_name VARCHAR(50) DEFAULT NULL COMMENT '付费姓名',
  settle_no VARCHAR(32) DEFAULT NULL COMMENT '结算编号',
  settle_status VARCHAR(16) NOT NULL DEFAULT '已结算' COMMENT '结算状态',
  pay_status VARCHAR(16) NOT NULL DEFAULT '已支付' COMMENT '付费状态',
  pay_way VARCHAR(32) DEFAULT NULL COMMENT '付费方式',
  settle_way VARCHAR(32) DEFAULT NULL COMMENT '结算方式：HIS/现金/转账/挂账',
  amount DECIMAL(12,2) NOT NULL DEFAULT 0.00 COMMENT '金额',
  reverse_flag TINYINT NOT NULL DEFAULT 0 COMMENT '1已反结算',
  refund_flag TINYINT NOT NULL DEFAULT 0 COMMENT '1已退费',
  operator VARCHAR(64) DEFAULT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  is_deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  KEY idx_his_visit (visit_no),
  KEY idx_his_settle_no (settle_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='在检管理-HIS结算记录';

-- 5. 科室体检工作项 ----------------------------------------------------------
CREATE TABLE IF NOT EXISTS pe_dept_combo (
  id BIGINT NOT NULL AUTO_INCREMENT,
  visit_no VARCHAR(32) NOT NULL COMMENT '体检号',
  person_id BIGINT DEFAULT NULL,
  person_name VARCHAR(50) DEFAULT NULL,
  dept_name VARCHAR(64) NOT NULL DEFAULT '' COMMENT '科室',
  combo_code VARCHAR(64) DEFAULT NULL COMMENT '组合编码',
  combo_name VARCHAR(128) DEFAULT NULL COMMENT '组合项目名称',
  item_count INT NOT NULL DEFAULT 0 COMMENT '项目数',
  done_count INT NOT NULL DEFAULT 0 COMMENT '已录项数',
  exam_status VARCHAR(8) NOT NULL DEFAULT '0' COMMENT '0未检1在检2已检3弃检',
  doctor VARCHAR(64) DEFAULT NULL COMMENT '检查医生',
  exam_time DATETIME DEFAULT NULL COMMENT '操作时间',
  discard_reason VARCHAR(200) DEFAULT NULL COMMENT '弃检理由',
  synced_flag TINYINT NOT NULL DEFAULT 0 COMMENT '是否已同步总检',
  is_deleted TINYINT NOT NULL DEFAULT 0,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_dept_combo (visit_no, dept_name, combo_code),
  KEY idx_dept_status (dept_name, exam_status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='科室体检-组合项目状态';

CREATE TABLE IF NOT EXISTS pe_dept_combo_item (
  id BIGINT NOT NULL AUTO_INCREMENT,
  combo_id BIGINT NOT NULL,
  visit_no VARCHAR(32) NOT NULL,
  dept_name VARCHAR(64) DEFAULT NULL,
  item_code VARCHAR(64) DEFAULT NULL,
  item_name VARCHAR(128) DEFAULT NULL,
  unit VARCHAR(32) DEFAULT NULL,
  ref_range VARCHAR(128) DEFAULT NULL,
  result_value VARCHAR(255) DEFAULT NULL,
  hint_level VARCHAR(16) DEFAULT NULL COMMENT 'H偏高/L偏低/C提示',
  prev_value VARCHAR(255) DEFAULT NULL,
  prev2_value VARCHAR(255) DEFAULT NULL,
  templates VARCHAR(512) DEFAULT NULL COMMENT '常用结果候选，竖线分隔',
  sort_no INT NOT NULL DEFAULT 10,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  KEY idx_dci_combo (combo_id, sort_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='科室体检-组合项目逐项结果';

-- 7. 健康档案四张表（在检管理1 · 档案详情） ----------------------------------
CREATE TABLE IF NOT EXISTS pe_health_disease (
  id BIGINT NOT NULL AUTO_INCREMENT,
  person_id BIGINT NOT NULL,
  pe_no VARCHAR(32) DEFAULT NULL,
  disease_name VARCHAR(128) NOT NULL COMMENT '疾病名称',
  onset_date VARCHAR(20) DEFAULT NULL COMMENT '确诊日期',
  state VARCHAR(32) DEFAULT NULL COMMENT '当前状态',
  remark VARCHAR(255) DEFAULT NULL,
  operator VARCHAR(64) DEFAULT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  is_deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  KEY idx_hd_person (person_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='健康档案-疾病史';

CREATE TABLE IF NOT EXISTS pe_health_surgery (
  id BIGINT NOT NULL AUTO_INCREMENT,
  person_id BIGINT NOT NULL,
  pe_no VARCHAR(32) DEFAULT NULL,
  surgery_name VARCHAR(128) NOT NULL COMMENT '手术名称',
  surgery_date VARCHAR(20) DEFAULT NULL COMMENT '手术日期',
  hospital VARCHAR(128) DEFAULT NULL COMMENT '医院',
  remark VARCHAR(255) DEFAULT NULL,
  operator VARCHAR(64) DEFAULT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  is_deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  KEY idx_hs_person (person_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='健康档案-手术史';

CREATE TABLE IF NOT EXISTS pe_health_family (
  id BIGINT NOT NULL AUTO_INCREMENT,
  person_id BIGINT NOT NULL,
  pe_no VARCHAR(32) DEFAULT NULL,
  relation_name VARCHAR(32) DEFAULT NULL COMMENT '亲属关系',
  disease_name VARCHAR(128) DEFAULT NULL COMMENT '疾病名称',
  alive_flag VARCHAR(8) DEFAULT NULL COMMENT '是否健在',
  remark VARCHAR(255) DEFAULT NULL,
  operator VARCHAR(64) DEFAULT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  is_deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  KEY idx_hf_person (person_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='健康档案-家族史';

CREATE TABLE IF NOT EXISTS pe_health_relation (
  id BIGINT NOT NULL AUTO_INCREMENT,
  person_id BIGINT NOT NULL,
  pe_no VARCHAR(32) DEFAULT NULL,
  relation_name VARCHAR(32) DEFAULT NULL COMMENT '关系',
  member_name VARCHAR(50) DEFAULT NULL COMMENT '姓名',
  phone VARCHAR(30) DEFAULT NULL COMMENT '联系电话',
  remark VARCHAR(255) DEFAULT NULL,
  operator VARCHAR(64) DEFAULT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  is_deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  KEY idx_hr_person (person_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='健康档案-家属关系';

-- 8. 单位结算单口径列 --------------------------------------------------------

SET @s1 := IF((SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='pe_org_settlement' AND column_name='settle_mode')=0, 'ALTER TABLE pe_org_settlement ADD COLUMN settle_mode VARCHAR(16) DEFAULT NULL COMMENT ''ITEM/PERSON/COMBO/FIXED''', 'DO 0');
PREPARE s1 FROM @s1; EXECUTE s1; DEALLOCATE PREPARE s1;
SET @s2 := IF((SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='pe_org_settlement' AND column_name='contract_id')=0, 'ALTER TABLE pe_org_settlement ADD COLUMN contract_id VARCHAR(64) DEFAULT NULL', 'DO 0');
PREPARE s2 FROM @s2; EXECUTE s2; DEALLOCATE PREPARE s2;
SET @s3 := IF((SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='pe_org_settlement' AND column_name='contract_amount')=0, 'ALTER TABLE pe_org_settlement ADD COLUMN contract_amount DECIMAL(12,2) NOT NULL DEFAULT 0.00', 'DO 0');
PREPARE s3 FROM @s3; EXECUTE s3; DEALLOCATE PREPARE s3;
SET @s4 := IF((SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='pe_org_settlement' AND column_name='fixed_price')=0, 'ALTER TABLE pe_org_settlement ADD COLUMN fixed_price DECIMAL(12,2) DEFAULT NULL', 'DO 0');
PREPARE s4 FROM @s4; EXECUTE s4; DEALLOCATE PREPARE s4;
SET @s5 := IF((SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='pe_org_settlement' AND column_name='fixed_people')=0, 'ALTER TABLE pe_org_settlement ADD COLUMN fixed_people INT DEFAULT NULL', 'DO 0');
PREPARE s5 FROM @s5; EXECUTE s5; DEALLOCATE PREPARE s5;
SET @s6 := IF((SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='pe_org_settlement' AND column_name='adjust_amount')=0, 'ALTER TABLE pe_org_settlement ADD COLUMN adjust_amount DECIMAL(12,2) NOT NULL DEFAULT 0.00', 'DO 0');
PREPARE s6 FROM @s6; EXECUTE s6; DEALLOCATE PREPARE s6;
SET @s7 := IF((SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='pe_org_settlement' AND column_name='mode_detail')=0, 'ALTER TABLE pe_org_settlement ADD COLUMN mode_detail MEDIUMTEXT', 'DO 0');
PREPARE s7 FROM @s7; EXECUTE s7; DEALLOCATE PREPARE s7;

-- ===== 发放报告1：报告发放登记 + 操作日志 =====
CREATE TABLE IF NOT EXISTS pe_report_dispatch (
  id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  person_id BIGINT DEFAULT NULL,
  pe_no VARCHAR(20) DEFAULT NULL,
  person_name VARCHAR(50) DEFAULT NULL,
  report_status VARCHAR(10) DEFAULT '1' COMMENT '1待发放 2已发放 3已领取 4已入柜 5待审核 6已封存 7已作废',
  grant_method VARCHAR(20) DEFAULT NULL COMMENT '自取/邮寄/单位代领',
  cabinet_no VARCHAR(30) DEFAULT NULL,
  print_count INT NOT NULL DEFAULT 0,
  signed_flag TINYINT NOT NULL DEFAULT 0,
  sealed_flag TINYINT NOT NULL DEFAULT 0,
  audit_flag TINYINT NOT NULL DEFAULT 0,
  source_flag VARCHAR(2) DEFAULT '1' COMMENT '1个人 2团体',
  grant_time DATETIME DEFAULT NULL,
  claim_time DATETIME DEFAULT NULL,
  cabinet_time DATETIME DEFAULT NULL,
  seal_time DATETIME DEFAULT NULL,
  audit_time DATETIME DEFAULT NULL,
  operator VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  modify_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  KEY idx_rd_pe_no (pe_no),
  KEY idx_rd_status (report_status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='报告发放登记';

CREATE TABLE IF NOT EXISTS pe_report_log (
  id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  pe_no VARCHAR(20) DEFAULT NULL,
  person_name VARCHAR(50) DEFAULT NULL,
  category VARCHAR(10) DEFAULT '个人' COMMENT '个人/单位',
  action VARCHAR(20) DEFAULT NULL,
  detail VARCHAR(500) DEFAULT NULL,
  operator VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  KEY idx_rl_pe_no (pe_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='报告发放操作日志';

-- 发放报告1：登记字段补齐（签字/作废/报告编号/审核备注；日志状态快照）
SET @rd1 := IF((SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='pe_report_dispatch' AND column_name='sign_time')=0, 'ALTER TABLE pe_report_dispatch ADD COLUMN sign_time DATETIME NULL COMMENT ''签字时间''', 'DO 0');
PREPARE rd1 FROM @rd1; EXECUTE rd1; DEALLOCATE PREPARE rd1;
SET @rd2 := IF((SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='pe_report_dispatch' AND column_name='void_time')=0, 'ALTER TABLE pe_report_dispatch ADD COLUMN void_time DATETIME NULL COMMENT ''作废时间''', 'DO 0');
PREPARE rd2 FROM @rd2; EXECUTE rd2; DEALLOCATE PREPARE rd2;
SET @rd3 := IF((SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='pe_report_dispatch' AND column_name='void_reason')=0, 'ALTER TABLE pe_report_dispatch ADD COLUMN void_reason VARCHAR(255) NULL COMMENT ''作废原因''', 'DO 0');
PREPARE rd3 FROM @rd3; EXECUTE rd3; DEALLOCATE PREPARE rd3;
SET @rd4 := IF((SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='pe_report_dispatch' AND column_name='report_no')=0, 'ALTER TABLE pe_report_dispatch ADD COLUMN report_no VARCHAR(32) NULL COMMENT ''报告编号''', 'DO 0');
PREPARE rd4 FROM @rd4; EXECUTE rd4; DEALLOCATE PREPARE rd4;
SET @rd5 := IF((SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='pe_report_dispatch' AND column_name='audit_remark')=0, 'ALTER TABLE pe_report_dispatch ADD COLUMN audit_remark VARCHAR(255) NULL COMMENT ''审核备注''', 'DO 0');
PREPARE rd5 FROM @rd5; EXECUTE rd5; DEALLOCATE PREPARE rd5;
SET @rl1 := IF((SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='pe_report_log' AND column_name='before_status')=0, 'ALTER TABLE pe_report_log ADD COLUMN before_status VARCHAR(10) NULL COMMENT ''操作前状态''', 'DO 0');
PREPARE rl1 FROM @rl1; EXECUTE rl1; DEALLOCATE PREPARE rl1;
SET @rl2 := IF((SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='pe_report_log' AND column_name='after_status')=0, 'ALTER TABLE pe_report_log ADD COLUMN after_status VARCHAR(10) NULL COMMENT ''操作后状态''', 'DO 0');
PREPARE rl2 FROM @rl2; EXECUTE rl2; DEALLOCATE PREPARE rl2;

