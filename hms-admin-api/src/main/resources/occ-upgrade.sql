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
