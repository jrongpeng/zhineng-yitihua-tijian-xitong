-- =============================================================================
-- 健康团体报告（单位团体体检报告）增量 DDL，幂等可重复导入
--
-- 数据来源（只读）：
--   单位档案 organization_archives
--   单位合同 grp_contract / grp_contract_package
--   人员信息 pe_person（pe_no 体检号、sex_flag 1男 2女、age、unit_id）
--   体检人员项目 pe_exam_order / pe_order_item（一级组合项目）
--   人员报告 exam_report（visit_no = pe_no）
--   人员诊断 general_check_diagnosis（visit_no = pe_no）
--
-- 新增表只存「报告成品与人工加工内容」：报告头、健康建议、诊断排除项、疾病分类知识。
-- =============================================================================

-- 1. 团体报告主表（每个单位 + 合同一份，重复生成覆盖同一条）
CREATE TABLE IF NOT EXISTS pe_group_report (
  report_id BIGINT NOT NULL AUTO_INCREMENT COMMENT 'report id',
  report_no VARCHAR(32) NOT NULL COMMENT 'report no, GR + date + seq',
  unit_id BIGINT NOT NULL COMMENT 'organization_archives_id',
  contract_id BIGINT NOT NULL DEFAULT 0 COMMENT 'grp_contract.id, 0 = none',
  period_start DATE DEFAULT NULL COMMENT 'contract start',
  period_end DATE DEFAULT NULL COMMENT 'contract end',
  base_year INT DEFAULT NULL COMMENT 'compare base year',
  total_people INT NOT NULL DEFAULT 0 COMMENT 'plan total',
  actual_people INT NOT NULL DEFAULT 0 COMMENT 'examined',
  uncheck_people INT NOT NULL DEFAULT 0 COMMENT 'not examined',
  male_people INT NOT NULL DEFAULT 0,
  female_people INT NOT NULL DEFAULT 0,
  item_count INT NOT NULL DEFAULT 0 COMMENT 'distinct combo items',
  exam_rate DECIMAL(6,2) NOT NULL DEFAULT 0.00 COMMENT 'percent',
  conclusion TEXT COMMENT 'unit exam conclusion',
  doctor VARCHAR(64) DEFAULT NULL COMMENT 'report doctor',
  auditor VARCHAR(64) DEFAULT NULL COMMENT 'audit doctor',
  stamp VARCHAR(128) DEFAULT NULL COMMENT 'center stamp text',
  status TINYINT NOT NULL DEFAULT 1 COMMENT '1 generated 2 audited 3 published',
  template_code VARCHAR(64) NOT NULL DEFAULT 'GROUP-A-7' COMMENT 'report template',
  creator VARCHAR(64) DEFAULT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (report_id),
  UNIQUE KEY uk_pgr_no (report_no),
  KEY idx_pgr_unit (unit_id, contract_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='团体报告';

-- 2. 健康建议（逐条可编辑，按单位 + 合同维护）
CREATE TABLE IF NOT EXISTS pe_group_report_advice (
  advice_id BIGINT NOT NULL AUTO_INCREMENT,
  unit_id BIGINT NOT NULL,
  contract_id BIGINT NOT NULL DEFAULT 0,
  sort_no INT NOT NULL DEFAULT 10,
  content VARCHAR(1000) NOT NULL,
  source VARCHAR(16) NOT NULL DEFAULT '人工' COMMENT '人工 / 系统',
  editor VARCHAR(64) DEFAULT NULL,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (advice_id),
  KEY idx_pgra_unit (unit_id, contract_id, sort_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='团体报告健康建议';

-- 3. 诊断排行排除项（误入项人工移除，恢复即删除）
CREATE TABLE IF NOT EXISTS pe_group_report_exclude (
  id BIGINT NOT NULL AUTO_INCREMENT,
  unit_id BIGINT NOT NULL,
  contract_id BIGINT NOT NULL DEFAULT 0,
  diag_name VARCHAR(128) NOT NULL,
  creator VARCHAR(64) DEFAULT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_pgre (unit_id, contract_id, diag_name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='团体报告诊断排除项';

-- 4. 疾病分类知识（按诊断所属科室归集，专家说明 / 提示可维护）
CREATE TABLE IF NOT EXISTS pe_group_report_class (
  class_name VARCHAR(64) NOT NULL COMMENT 'dept name of diagnosis',
  expert_desc VARCHAR(500) DEFAULT NULL COMMENT 'expert description',
  expert_tip VARCHAR(500) DEFAULT NULL COMMENT 'expert tip',
  sort_no INT NOT NULL DEFAULT 10,
  PRIMARY KEY (class_name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='团体报告疾病分类知识';

INSERT INTO pe_group_report_class (class_name, expert_desc, expert_tip, sort_no) VALUES
 ('内科', '血压、血脂、血糖、肝肾功能等内科常见异常归集', '控制体重与盐油摄入，3 个月复查相关指标', 10),
 ('外科', '甲状腺、乳腺、淋巴结、肛门直肠等外科检查异常归集', '专科随诊，必要时进一步影像或病理检查', 20),
 ('眼科', '视力、屈光、眼底、视野等眼科检查异常归集', '验光配镜，注意用眼卫生，定期查眼底', 30),
 ('耳鼻咽喉科', '听力、耳道、鼻腔、咽喉等检查异常归集', '避免噪声与烟酒刺激，专科随诊', 40),
 ('口腔科', '龋齿、牙结石、牙周等口腔检查异常归集', '洁牙与口腔卫生指导，半年复查', 50),
 ('超声科', '腹部、甲状腺、乳腺、泌尿等超声异常归集', '按超声提示定期复查，必要时增强检查', 60),
 ('医学影像科', '胸部 CT / DR 等影像异常归集', '按结节与病灶提示定期复查薄层 CT', 70),
 ('检验科', '血常规、尿常规、生化等检验异常归集', '结合临床复查，异常者专科随诊', 80),
 ('影像科', '胸部 DR / CT、骨密度等影像检查异常归集', '按结节与病灶提示定期复查薄层 CT，异常者专科随诊', 85),
 ('心电室', '心电图 ST-T 改变、心律失常等检查异常归集', '心内科随诊，必要时行动态心电图与心脏超声', 88),
 ('妇科', '妇科检查与宫颈、附件异常归集', '妇科专科复查，必要时超声随访', 90)
ON DUPLICATE KEY UPDATE class_name = VALUES(class_name);
