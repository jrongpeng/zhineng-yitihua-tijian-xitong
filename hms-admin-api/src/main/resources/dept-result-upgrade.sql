-- 科室录结果 v1.0：结果模板配置表 + 结果记录扩展字段
-- 幂等脚本：启动时由 DeptResultController 自举执行；也可手动导入。

CREATE TABLE IF NOT EXISTS dept_result_template (
  id BIGINT NOT NULL AUTO_INCREMENT,
  template_code VARCHAR(32) NOT NULL COMMENT '模板编码 MB+6位',
  item_code VARCHAR(32) DEFAULT NULL COMMENT '关联体检项目编码，空=通用模板',
  item_name VARCHAR(128) DEFAULT NULL COMMENT '关联项目名称（冗余展示）',
  template_name VARCHAR(128) DEFAULT NULL COMMENT '模板名称',
  template_text VARCHAR(512) NOT NULL COMMENT '结果模板文本',
  pinyin_code VARCHAR(128) DEFAULT NULL COMMENT '模板拼音码，便于检索',
  dept_name VARCHAR(64) DEFAULT NULL COMMENT '适用科室，空=全科室',
  result_type VARCHAR(2) DEFAULT NULL COMMENT '适用结果类型，空=不限',
  positive_flag VARCHAR(2) DEFAULT '正常' COMMENT '选中后建议阳性标志：正常/A/B/C/D',
  abnormal_level VARCHAR(4) DEFAULT '正常' COMMENT '异常等级：正常/A/B/C/D',
  status_flag TINYINT NOT NULL DEFAULT 1 COMMENT '1启用 0停用',
  sort_no INT NOT NULL DEFAULT 10,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_template_code (template_code),
  KEY idx_item_code (item_code),
  KEY idx_status (status_flag)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='科室结果录入-结果模板';

-- 主数据行内维护：模板名称与异常等级（正常/A/B/C/D）；已有库由 ResultTemplateController 幂等补列。
UPDATE dept_result_template SET template_name=template_text WHERE template_name IS NULL OR template_name='';
UPDATE dept_result_template SET abnormal_level=positive_flag WHERE abnormal_level IS NULL OR abnormal_level='';

-- 通用模板（item_code 为空，所有项目可用）
INSERT IGNORE INTO dept_result_template (template_code,item_code,item_name,template_text,pinyin_code,dept_name,positive_flag,sort_no) VALUES
('MB000001',NULL,NULL,'未见明显异常','weijianmingxianyichang',NULL,'正常',10),
('MB000002',NULL,NULL,'正常','zhengchang',NULL,'正常',20),
('MB000003',NULL,NULL,'无','wu',NULL,'正常',30),
('MB000004',NULL,NULL,'阴性','yinxing',NULL,'正常',40),
('MB000005',NULL,NULL,'未及明显异常','weijimingxianyichang',NULL,'正常',50),
('MB000006',NULL,NULL,'未见异常','weijianyichang',NULL,'正常',60),
('MB000007',NULL,NULL,'大致正常','dazhizhengchang',NULL,'正常',70),
('MB000008',NULL,NULL,'轻度异常','qingduyichang',NULL,'A',80),
('MB000009',NULL,NULL,'中度异常','zhongduyichang',NULL,'B',90),
('MB000010',NULL,NULL,'重度异常','zhongduyichang2',NULL,'C',100);

-- 项目专有模板（示例：常见体检项目，命中项目时优先展示）
INSERT IGNORE INTO dept_result_template (template_code,item_code,item_name,template_text,pinyin_code,dept_name,positive_flag,sort_no)
SELECT CONCAT('MBTJ', SUBSTRING(i.item_code, 3)), i.item_code, i.item_name, i.default_result, 'defaultresult', i.dept_name, '正常', 5
FROM pe_exam_item i WHERE i.default_result IS NOT NULL AND i.default_result<>'' AND i.status_flag=1;

-- 结果记录表扩展：阳性标志(A-D)、是否科室小结、结果模板编码、组合项目名
ALTER TABLE dept_result_record ADD COLUMN combo_name VARCHAR(128) DEFAULT NULL COMMENT '组合项目名称';
ALTER TABLE dept_result_record ADD COLUMN positive_flag VARCHAR(4) DEFAULT '正常' COMMENT '阳性标志：正常/A/B/C/D';
ALTER TABLE dept_result_record ADD COLUMN dept_summary VARCHAR(4) DEFAULT '是' COMMENT '是否科室小结：是/否';
ALTER TABLE dept_result_record ADD COLUMN template_code VARCHAR(32) DEFAULT NULL COMMENT '命中的结果模板编码';

-- 科室小结与诊断建议（按体检号 + 科室 + 组合项目保存最新一条）
CREATE TABLE IF NOT EXISTS dept_result_summary (
  id BIGINT NOT NULL AUTO_INCREMENT,
  visit_no VARCHAR(32) NOT NULL COMMENT '体检号',
  dept_name VARCHAR(128) DEFAULT '' COMMENT '科室名称',
  combo_name VARCHAR(128) DEFAULT '' COMMENT '组合项目名称',
  combo_code VARCHAR(64) DEFAULT '' COMMENT '组合项目编码',
  summary_text TEXT COMMENT '科室小结',
  advice_json TEXT COMMENT '诊断建议（JSON 数组）',
  operator VARCHAR(64) DEFAULT NULL COMMENT '操作人',
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  KEY idx_drs_visit (visit_no, dept_name, combo_name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='科室结果录入-科室小结与诊断建议';
