-- 职业病危害因素配置（GBZ 188—2025）：危害因素主数据 + 危害因素×组合项目关联
CREATE TABLE IF NOT EXISTS pe_occ_factor (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',
  factor_code VARCHAR(20) NOT NULL COMMENT 'GBZ188 条款号，如 5.1',
  factor_name VARCHAR(160) NOT NULL COMMENT '危害因素名称',
  factor_scope VARCHAR(24) NOT NULL DEFAULT '' COMMENT '检查因素类：化学因素类/粉尘类/物理因素类/生物因素类/特殊作业类',
  risk_type VARCHAR(24) NOT NULL DEFAULT '' COMMENT '因素类型：化学/粉尘/物理/生物/特殊作业',
  pinyin_code VARCHAR(60) NOT NULL DEFAULT '' COMMENT '拼音简码',
  onjob_cycle VARCHAR(60) NOT NULL DEFAULT '' COMMENT '在岗期间检查周期',
  offjob_cycle VARCHAR(60) NOT NULL DEFAULT '' COMMENT '离岗后/离岗时随访周期',
  ban_disease TEXT COMMENT '职业禁忌证（GBZ188 目标疾病）',
  occ_disease TEXT COMMENT '职业病（GBZ188 目标疾病）',
  judge_std TEXT COMMENT '判断标准',
  protect TEXT COMMENT '防护措施',
  symptoms TEXT COMMENT '关联症状',
  sort_no INT NOT NULL DEFAULT 10 COMMENT '排序号',
  status_flag TINYINT NOT NULL DEFAULT 1 COMMENT '启停用',
  remark VARCHAR(500) DEFAULT '' COMMENT '备注',
  creator VARCHAR(64) DEFAULT 'system',
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  modifier VARCHAR(64) DEFAULT NULL,
  modify_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_occ_factor_code (factor_code),
  KEY idx_occ_factor_scope (factor_scope)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='职业病危害因素（GBZ188-2025）';

CREATE TABLE IF NOT EXISTS pe_occ_factor_combo (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',
  factor_id BIGINT NOT NULL COMMENT '危害因素ID',
  check_category VARCHAR(20) NOT NULL DEFAULT '上岗前' COMMENT '体检类别：上岗前/在岗期间/离岗时/应急',
  combo_code VARCHAR(30) NOT NULL COMMENT '组合项目编码',
  must_flag TINYINT NOT NULL DEFAULT 1 COMMENT '是否必检',
  ref_name VARCHAR(200) NOT NULL DEFAULT '' COMMENT 'GBZ188 必检项目原文名称',
  match_type VARCHAR(10) NOT NULL DEFAULT 'manual' COMMENT 'exact=名称一致 / approx=名称近似 / manual=手工添加',
  sort_no INT NOT NULL DEFAULT 10,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_occ_factor_combo (factor_id, check_category, combo_code),
  KEY idx_occ_combo_code (combo_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='职业病危害因素与组合项目关联';

-- 基本信息补充字段（重复执行会报 1060，启动器按跳过处理）
ALTER TABLE pe_occ_factor ADD COLUMN occ_type VARCHAR(24) NOT NULL DEFAULT '' COMMENT '危害因素类型：化学物质/粉尘/物理因素/放射性因素/生物因素/特殊作业';
ALTER TABLE pe_occ_factor ADD COLUMN evaluate_std TEXT COMMENT '评价依据';
ALTER TABLE pe_occ_factor ADD COLUMN monitor_flag TINYINT NOT NULL DEFAULT 0 COMMENT '是否主动监测';

-- 复检项目（仅「复查」结论下带出，和四类体检项目独立）
CREATE TABLE IF NOT EXISTS pe_occ_factor_reexam (
  id BIGINT NOT NULL AUTO_INCREMENT,
  factor_id BIGINT NOT NULL COMMENT '危害因素ID',
  combo_code VARCHAR(30) NOT NULL COMMENT '组合项目编码',
  must_flag TINYINT NOT NULL DEFAULT 1 COMMENT '是否必检',
  sort_no INT NOT NULL DEFAULT 10,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_occ_reexam (factor_id, combo_code),
  KEY idx_occ_reexam_combo (combo_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='危害因素-复检项目';

-- 判断标准（体检项目在本危害因素下的判定阈值）
CREATE TABLE IF NOT EXISTS pe_occ_factor_standard (
  id BIGINT NOT NULL AUTO_INCREMENT,
  factor_id BIGINT NOT NULL COMMENT '危害因素ID',
  item_code VARCHAR(30) NOT NULL COMMENT '体检项目编码',
  item_name VARCHAR(100) NOT NULL DEFAULT '' COMMENT '体检项目名称',
  data_type VARCHAR(16) NOT NULL DEFAULT '数值' COMMENT '数据类型：数值/定性/文本',
  sex_flag VARCHAR(8) NOT NULL DEFAULT '0' COMMENT '性别限制：0不限/1男/2女',
  age_limit_flag VARCHAR(8) NOT NULL DEFAULT '0' COMMENT '年龄限制：0不限/1限制',
  age_min INT NULL COMMENT '年龄下限',
  age_max INT NULL COMMENT '年龄上限',
  result_low DECIMAL(12,2) NULL COMMENT '结果下限',
  result_high DECIMAL(12,2) NULL COMMENT '结果上限',
  kw VARCHAR(120) NOT NULL DEFAULT '' COMMENT '关键字（定性匹配）',
  qualitative VARCHAR(60) NOT NULL DEFAULT '' COMMENT '定性结论',
  occ_suggest_flag TINYINT NOT NULL DEFAULT 0 COMMENT '是否职业病建议',
  diagnose_result VARCHAR(120) NOT NULL DEFAULT '' COMMENT '诊断结果',
  diagnose_advice VARCHAR(300) NOT NULL DEFAULT '' COMMENT '诊断建议',
  sort_no INT NOT NULL DEFAULT 10,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  modify_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_occ_std (factor_id, item_code),
  KEY idx_occ_std_item (item_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='危害因素-判断标准（项目阈值）';

-- 病种库（职业禁忌症 / 疑似职业病）
CREATE TABLE IF NOT EXISTS pe_occ_disease (
  id BIGINT NOT NULL AUTO_INCREMENT,
  disease_code VARCHAR(30) NOT NULL DEFAULT '' COMMENT '病种编码',
  disease_name VARCHAR(200) NOT NULL COMMENT '病种名称',
  occ_code VARCHAR(40) NOT NULL DEFAULT '' COMMENT '职业病上传编码',
  contra_code VARCHAR(40) NOT NULL DEFAULT '' COMMENT '职业病禁忌症编码',
  disease_type VARCHAR(10) NOT NULL DEFAULT '1' COMMENT '1=职业禁忌症 2=职业病（疑似）',
  diagnose_result VARCHAR(120) NOT NULL DEFAULT '' COMMENT '诊断结果',
  pinyin_code VARCHAR(40) NOT NULL DEFAULT '' COMMENT '拼音简码',
  sort_no INT NOT NULL DEFAULT 10,
  status_flag TINYINT NOT NULL DEFAULT 1,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_occ_disease_name (disease_name, disease_type)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='职业病病种库（禁忌症/疑似职业病）';

-- 危害因素与病种关联
CREATE TABLE IF NOT EXISTS pe_occ_factor_disease (
  id BIGINT NOT NULL AUTO_INCREMENT,
  factor_id BIGINT NOT NULL,
  disease_kind VARCHAR(8) NOT NULL DEFAULT 'ban' COMMENT 'ban=职业禁忌证 / sus=疑似职业病',
  disease_id BIGINT NOT NULL,
  sort_no INT NOT NULL DEFAULT 10,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_occ_factor_disease (factor_id, disease_kind, disease_id),
  KEY idx_occ_fd_factor (factor_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='危害因素-病种（禁忌/疑似）关联';

-- 回填危害因素类型（与检查因素分类保持一致）
UPDATE pe_occ_factor SET occ_type = CASE WHEN IFNULL(occ_type,'')<>'' THEN occ_type WHEN factor_scope LIKE '%粉尘%' THEN '粉尘' WHEN factor_scope LIKE '%放射%' THEN '放射性因素' WHEN factor_scope LIKE '%化学%' THEN '化学物质' WHEN factor_scope LIKE '%物理%' THEN '物理因素' WHEN factor_scope LIKE '%生物%' THEN '生物因素' WHEN factor_scope LIKE '%特殊作业%' THEN '特殊作业' ELSE '' END;
