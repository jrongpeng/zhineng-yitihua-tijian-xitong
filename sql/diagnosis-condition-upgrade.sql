-- 诊断判断条件：扩展字段（自动生成来源 / 项目编码 / 方向 / 参考区间），幂等执行
ALTER TABLE diagnosis_condition ADD COLUMN item_code VARCHAR(64) DEFAULT '' COMMENT '体检项目编码';
ALTER TABLE diagnosis_condition ADD COLUMN direction VARCHAR(8) DEFAULT '' COMMENT 'HIGH/LOW/ABNORMAL';
ALTER TABLE diagnosis_condition ADD COLUMN ref_min VARCHAR(32) DEFAULT '' COMMENT '参考区间下限';
ALTER TABLE diagnosis_condition ADD COLUMN ref_max VARCHAR(32) DEFAULT '' COMMENT '参考区间上限';
ALTER TABLE diagnosis_condition ADD COLUMN source VARCHAR(16) DEFAULT 'MANUAL' COMMENT 'MANUAL/AUTO';
ALTER TABLE diagnosis_condition ADD COLUMN match_note VARCHAR(200) DEFAULT '' COMMENT '命中说明（自动生成时的依据）';

-- 原系统「阳性配置」导入表：444 条项目级阳性/关键字规则，作为诊断判断条件的推导来源
CREATE TABLE IF NOT EXISTS positive_config (
  id BIGINT NOT NULL AUTO_INCREMENT,
  config_code VARCHAR(32) NOT NULL DEFAULT '' COMMENT '原系统维护编码',
  dept_name VARCHAR(64) DEFAULT '' COMMENT '科室',
  item_name VARCHAR(128) DEFAULT '' COMMENT '项目名称（可为空，表示科室级）',
  data_type VARCHAR(16) DEFAULT '' COMMENT '数字/文本',
  grade CHAR(1) DEFAULT '' COMMENT '阳性标记 A/B/C',
  keyword VARCHAR(128) DEFAULT '' COMMENT '主关键字（结论）',
  sub_keyword VARCHAR(128) DEFAULT '' COMMENT '副关键字',
  exclude_keyword VARCHAR(128) DEFAULT '' COMMENT '剔除关键字',
  min_value VARCHAR(32) DEFAULT '' COMMENT '最小值',
  max_value VARCHAR(32) DEFAULT '' COMMENT '最大值',
  ratio VARCHAR(16) DEFAULT '1' COMMENT '倍率',
  sex_limit VARCHAR(16) DEFAULT '不限',
  age_limit_flag VARCHAR(8) DEFAULT '否',
  min_age VARCHAR(16) DEFAULT '',
  max_age VARCHAR(16) DEFAULT '',
  need_bind VARCHAR(8) DEFAULT '否',
  bind_item VARCHAR(255) DEFAULT '',
  abnormal_suggest VARCHAR(255) DEFAULT '' COMMENT '异常推荐（原系统给出的诊断名）',
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  KEY idx_pc_item (item_name),
  KEY idx_pc_keyword (keyword)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='原系统阳性配置（项目级关键字/阈值规则）';
