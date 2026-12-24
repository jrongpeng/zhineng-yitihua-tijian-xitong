-- 体检知识库主数据管理 v1.0（幂等，可由 MasterDataController 启动时自动执行）
-- 独立 pe_* 表体系：不动现有 xlsx 导入清单（exam_department / kb_exam_item / kb_combo_item / kb_package）
-- 编码前缀：科室 KS、体检项目 TJ、组合项目 ZH、套餐 TC，后接 6 位全局流水

CREATE TABLE IF NOT EXISTS pe_exam_dept (
  id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  dept_code VARCHAR(20) NOT NULL,
  dept_name VARCHAR(50) NOT NULL,
  sort_no INT NOT NULL DEFAULT 10,
  location_tip VARCHAR(200) DEFAULT NULL,
  audit_doctor_id VARCHAR(32) DEFAULT NULL,
  audit_doctor_name VARCHAR(64) DEFAULT NULL,
  exec_dept_code VARCHAR(20) DEFAULT NULL,
  exec_dept_name VARCHAR(50) DEFAULT NULL,
  status_flag TINYINT NOT NULL DEFAULT 1,
  fingerprint_flag TINYINT NOT NULL DEFAULT 1,
  face_flag TINYINT NOT NULL DEFAULT 1,
  creator VARCHAR(64) DEFAULT 'system',
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  modifier VARCHAR(64) DEFAULT NULL,
  modify_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  UNIQUE KEY uk_pe_dept_code (dept_code),
  UNIQUE KEY uk_pe_dept_name (dept_name),
  KEY idx_pe_dept_sort (sort_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='体检科室主数据';

CREATE TABLE IF NOT EXISTS pe_exam_item (
  id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  item_code VARCHAR(30) NOT NULL,
  item_name VARCHAR(100) NOT NULL,
  en_name VARCHAR(100) DEFAULT NULL,
  short_code VARCHAR(20) DEFAULT NULL,
  pinyin_code VARCHAR(40) DEFAULT NULL,
  dept_id VARCHAR(32) DEFAULT NULL,
  dept_name VARCHAR(50) DEFAULT NULL,
  category_flag VARCHAR(2) DEFAULT NULL,
  item_type_flag VARCHAR(2) DEFAULT NULL,
  result_type VARCHAR(1) DEFAULT NULL,
  unit VARCHAR(20) DEFAULT NULL,
  ref_low DECIMAL(10,2) DEFAULT NULL,
  ref_high DECIMAL(10,2) DEFAULT NULL,
  ref_range VARCHAR(200) DEFAULT NULL,
  default_result VARCHAR(50) DEFAULT NULL,
  specimen_type VARCHAR(2) DEFAULT NULL,
  clinical_sign VARCHAR(500) DEFAULT NULL,
  price DECIMAL(10,2) NOT NULL DEFAULT 0.00,
  exec_dept_id VARCHAR(32) DEFAULT NULL,
  exec_dept_name VARCHAR(50) DEFAULT NULL,
  sex_flag VARCHAR(1) NOT NULL DEFAULT '0',
  sort_no INT NOT NULL DEFAULT 10,
  status_flag TINYINT NOT NULL DEFAULT 1,
  remark VARCHAR(500) DEFAULT NULL,
  options_json TEXT,
  creator VARCHAR(64) DEFAULT 'system',
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  modifier VARCHAR(64) DEFAULT NULL,
  modify_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  UNIQUE KEY uk_pe_item_code (item_code),
  UNIQUE KEY uk_pe_item_name (item_name, dept_id),
  KEY idx_pe_item_dept (dept_id),
  KEY idx_pe_item_sort (sort_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='体检项目小项主数据';

CREATE TABLE IF NOT EXISTS pe_item_option (
  id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  item_code VARCHAR(30) NOT NULL,
  option_value VARCHAR(64) NOT NULL,
  option_label VARCHAR(64) DEFAULT NULL,
  default_flag TINYINT NOT NULL DEFAULT 0,
  sort_no INT NOT NULL DEFAULT 1,
  UNIQUE KEY uk_pe_option (item_code, option_value)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='体检项目可选项（结果类型=选项）';

CREATE TABLE IF NOT EXISTS pe_combo (
  id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  combo_code VARCHAR(30) NOT NULL,
  combo_name VARCHAR(100) NOT NULL,
  short_code VARCHAR(20) DEFAULT NULL,
  pinyin_code VARCHAR(40) DEFAULT NULL,
  exec_dept_id VARCHAR(32) DEFAULT NULL,
  exec_dept_name VARCHAR(50) DEFAULT NULL,
  sex_flag VARCHAR(1) NOT NULL DEFAULT '0',
  marriage_flag VARCHAR(1) NOT NULL DEFAULT '0',
  price_mode VARCHAR(1) NOT NULL DEFAULT '1',
  combo_price DECIMAL(10,2) NOT NULL DEFAULT 0.00,
  allow_discount TINYINT NOT NULL DEFAULT 1,
  status_flag TINYINT NOT NULL DEFAULT 1,
  sort_no INT NOT NULL DEFAULT 10,
  remark VARCHAR(500) DEFAULT NULL,
  creator VARCHAR(64) DEFAULT 'system',
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  modifier VARCHAR(64) DEFAULT NULL,
  modify_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  UNIQUE KEY uk_pe_combo_code (combo_code),
  UNIQUE KEY uk_pe_combo_name (combo_name),
  KEY idx_pe_combo_dept (exec_dept_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='组合项目主数据';

CREATE TABLE IF NOT EXISTS pe_combo_item (
  id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  combo_code VARCHAR(30) NOT NULL,
  item_code VARCHAR(30) NOT NULL,
  qty INT NOT NULL DEFAULT 1,
  unit_price DECIMAL(10,2) NOT NULL DEFAULT 0.00,
  price_override TINYINT NOT NULL DEFAULT 0,
  default_flag TINYINT NOT NULL DEFAULT 1,
  sort_no INT NOT NULL DEFAULT 1,
  UNIQUE KEY uk_pe_combo_item (combo_code, item_code),
  KEY idx_pe_combo_item_item (item_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='组合项目-体检项目明细（1:N）';

CREATE TABLE IF NOT EXISTS pe_package (
  id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  package_code VARCHAR(30) NOT NULL,
  package_name VARCHAR(100) NOT NULL,
  physical_type_flag VARCHAR(2) NOT NULL DEFAULT '1',
  package_type VARCHAR(2) NOT NULL DEFAULT '1',
  sex_flag VARCHAR(1) NOT NULL DEFAULT '0',
  marriage_flag VARCHAR(1) NOT NULL DEFAULT '0',
  original_price DECIMAL(10,2) NOT NULL DEFAULT 0.00,
  package_price DECIMAL(10,2) NOT NULL DEFAULT 0.00,
  discount DECIMAL(4,2) NOT NULL DEFAULT 1.00,
  sort_no INT NOT NULL DEFAULT 10,
  status_flag TINYINT NOT NULL DEFAULT 1,
  description VARCHAR(500) DEFAULT NULL,
  creator VARCHAR(64) DEFAULT 'system',
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  modifier VARCHAR(64) DEFAULT NULL,
  modify_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  UNIQUE KEY uk_pe_package_code (package_code),
  UNIQUE KEY uk_pe_package_name (package_name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='体检套餐主数据';

CREATE TABLE IF NOT EXISTS pe_package_combo (
  id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  package_code VARCHAR(30) NOT NULL,
  combo_code VARCHAR(30) NOT NULL,
  qty INT NOT NULL DEFAULT 1,
  unit_price DECIMAL(10,2) NOT NULL DEFAULT 0.00,
  optional_flag TINYINT NOT NULL DEFAULT 0,
  sort_no INT NOT NULL DEFAULT 1,
  UNIQUE KEY uk_pe_package_combo (package_code, combo_code),
  KEY idx_pe_package_combo_combo (combo_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='体检套餐-组合项目明细（N:M）';

-- 演示种子已停用：主数据改为从源系统（同德医院）导入，避免后端重启后回写演示数据。
-- -- 演示种子（INSERT IGNORE 幂等；真实清单存在时由后端额外导入真实数据）
-- INSERT IGNORE INTO pe_exam_dept (dept_code,dept_name,sort_no,location_tip,exec_dept_code,exec_dept_name,status_flag,fingerprint_flag,face_flag) VALUES
-- ('KS000001','内科',10,'请到3号诊室检查','HIS-NK','内科',1,1,1),
-- ('KS000002','外科',20,'请到4号诊室检查','HIS-WK','外科',1,1,1),
-- ('KS000003','检验科',30,'请到1楼采血处','HIS-JY','检验科',1,1,0),
-- ('KS000004','影像科',40,'请到2楼放射区','HIS-YX','影像科',1,0,1),
-- ('KS000005','心电科',50,'请到5号诊室检查','HIS-XD','心电科',1,1,1),
-- ('KS000006','耳鼻喉科',60,'请到6号诊室检查','HIS-EBH','耳鼻喉科',1,0,0),
-- ('KS000007','眼科',70,'请到7号诊室检查','HIS-YK','眼科',1,0,0),
-- ('KS000008','妇科',80,'请到8号诊室检查','HIS-FK','妇科',1,1,0);

-- INSERT IGNORE INTO pe_exam_item (item_code,item_name,en_name,short_code,pinyin_code,dept_id,dept_name,category_flag,item_type_flag,result_type,unit,ref_low,ref_high,ref_range,specimen_type,price,exec_dept_id,exec_dept_name,sex_flag,sort_no,status_flag,clinical_sign) VALUES
-- ('TJ000001','血常规','Blood Routine','XC','xuecg','KS000003','检验科','1','1','1','10^9/L',4.00,10.00,'4.00-10.00','1',25.00,'KS000003','检验科','0',10,1,'用于筛查感染、贫血及血液系统异常'),
-- ('TJ000002','尿常规','Urine Routine','NC','niaocg','KS000003','检验科','1','1','2',NULL,NULL,NULL,'阴性','2',15.00,'KS000003','检验科','0',20,1,'反映泌尿系统及代谢状况'),
-- ('TJ000003','肝功能五项','Liver Function','GGN','ganneng','KS000003','检验科','1','1','1','U/L',0.00,40.00,'0.00-40.00','1',60.00,'KS000003','检验科','0',30,1,'评估肝细胞损伤与代谢功能'),
-- ('TJ000004','肾功能三项','Renal Function','SGN','shengneng','KS000003','检验科','1','1','1','umol/L',44.00,133.00,'44.00-133.00','1',55.00,'KS000003','检验科','0',40,1,'评估肾小球滤过功能'),
-- ('TJ000005','血脂四项','Blood Lipid','XZ','xuezhi','KS000003','检验科','1','1','1','mmol/L',0.00,5.20,'0.00-5.20','1',48.00,'KS000003','检验科','0',50,1,'评估血脂代谢与心血管风险'),
-- ('TJ000006','空腹血糖','Fasting Glucose','KFX','kongfuxuetang','KS000003','检验科','1','1','1','mmol/L',3.90,6.10,'3.90-6.10','1',12.00,'KS000003','检验科','0',60,1,'筛查糖尿病及糖代谢异常'),
-- ('TJ000007','胸部DR','Chest DR','XB','xiongbu','KS000004','影像科','3','1','2',NULL,NULL,NULL,'未见明显异常',NULL,90.00,'KS000004','影像科','0',70,1,'筛查肺部及胸廓病变'),
-- ('TJ000008','腹部B超','Abdominal Ultrasound','FB','fubu','KS000004','影像科','3','1','2',NULL,NULL,NULL,'未见明显异常',NULL,120.00,'KS000004','影像科','0',80,1,'检查肝胆胰脾肾形态'),
-- ('TJ000009','心电图','ECG','XD','xindiantu','KS000005','心电科','4','1','3',NULL,NULL,NULL,'窦性心律',NULL,35.00,'KS000005','心电科','0',90,1,'筛查心律失常与心肌缺血'),
-- ('TJ000010','内科查体','Internal Exam','NK','neike','KS000001','内科','2','1','2',NULL,NULL,NULL,'未见异常',NULL,20.00,'KS000001','内科','0',100,1,'基础内科物理检查'),
-- ('TJ000011','外科查体','Surgical Exam','WK','waike','KS000002','外科','2','1','2',NULL,NULL,NULL,'未见异常',NULL,20.00,'KS000002','外科','0',110,1,'基础外科物理检查'),
-- ('TJ000012','视力检查','Visual Acuity','SL','shili','KS000007','眼科','4','1','1',NULL,4.00,5.30,'4.00-5.30',NULL,10.00,'KS000007','眼科','0',120,1,'评估视功能');

-- INSERT IGNORE INTO pe_combo (combo_code,combo_name,short_code,pinyin_code,exec_dept_id,exec_dept_name,sex_flag,marriage_flag,price_mode,combo_price,allow_discount,status_flag,remark) VALUES
-- ('ZH000001','基础检验组合','JCJY','jichujianyan','KS000003','检验科','0','0','1',160.00,1,1,'含血常规、尿常规、肝肾功能与血糖'),
-- ('ZH000002','影像检查组合','YXJC','yingxiang','KS000004','影像科','0','0','1',210.00,1,1,'含胸部DR与腹部B超'),
-- ('ZH000003','心电功能组合','XDGN','xindian','KS000005','心电科','0','0','1',35.00,1,1,'含常规心电图'),
-- ('ZH000004','入职基础组合','RZJC','ruzhi','KS000001','内科','0','0','2',180.00,1,1,'手工定价：入职场景优惠价');

-- INSERT IGNORE INTO pe_combo_item (combo_code,item_code,qty,unit_price,price_override,default_flag,sort_no) VALUES
-- ('ZH000001','TJ000001',1,25.00,0,1,1),
-- ('ZH000001','TJ000002',1,15.00,0,1,2),
-- ('ZH000001','TJ000003',1,60.00,0,1,3),
-- ('ZH000001','TJ000004',1,55.00,0,0,4),
-- ('ZH000001','TJ000006',1,12.00,0,1,5),
-- ('ZH000002','TJ000007',1,90.00,0,1,1),
-- ('ZH000002','TJ000008',1,120.00,0,1,2),
-- ('ZH000003','TJ000009',1,35.00,0,1,1),
-- ('ZH000004','TJ000001',1,25.00,0,1,1),
-- ('ZH000004','TJ000010',1,20.00,0,1,2),
-- ('ZH000004','TJ000011',1,20.00,0,1,3),
-- ('ZH000004','TJ000007',1,90.00,0,0,4);

-- INSERT IGNORE INTO pe_package (package_code,package_name,physical_type_flag,package_type,sex_flag,marriage_flag,original_price,package_price,discount,sort_no,status_flag,description) VALUES
-- ('TC000001','入职体检套餐','1','4','0','0',385.00,350.00,0.91,10,1,'适用于入职体检，含基础检验、影像、心电与内外科查体'),
-- ('TC000002','健康体检基础套餐','1','1','0','0',330.00,298.00,0.90,20,1,'面向普通健康体检人群的基础项目组合'),
-- ('TC000003','高端体检套餐','1','3','0','0',595.00,528.00,0.89,30,1,'覆盖检验、影像、心电及全面查体的高端方案');

-- INSERT IGNORE INTO pe_package_combo (package_code,combo_code,qty,unit_price,optional_flag,sort_no) VALUES
-- ('TC000001','ZH000001',1,160.00,0,1),
-- ('TC000001','ZH000002',1,210.00,0,2),
-- ('TC000001','ZH000003',1,35.00,1,3),
-- ('TC000001','ZH000004',1,180.00,0,4),
-- ('TC000002','ZH000001',1,160.00,0,1),
-- ('TC000002','ZH000002',1,210.00,0,2),
-- ('TC000003','ZH000001',1,160.00,0,1),
-- ('TC000003','ZH000002',1,210.00,0,2),
-- ('TC000003','ZH000003',1,35.00,1,3),
-- ('TC000003','ZH000004',1,180.00,0,4);


-- 收费项目主表与组合项目收费明细关联表
CREATE TABLE IF NOT EXISTS pe_charge_item (
  id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  charge_code VARCHAR(30) NOT NULL COMMENT '收费项目编码',
  charge_name VARCHAR(100) NOT NULL COMMENT '收费项目名称',
  charge_type VARCHAR(2) DEFAULT '01' COMMENT '收费类型：01体检费 02材料费 03挂号费 04加项费 05报告邮寄费 99其他',
  unit VARCHAR(20) DEFAULT '次' COMMENT '单位',
  price DECIMAL(10,2) NOT NULL DEFAULT 0 COMMENT '单价',
  status_flag TINYINT NOT NULL DEFAULT 1 COMMENT '启停用',
  remark VARCHAR(255) DEFAULT NULL COMMENT '备注',
  sort_no INT NOT NULL DEFAULT 10,
  creator VARCHAR(64) DEFAULT 'system',
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  modifier VARCHAR(64) DEFAULT NULL,
  modify_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  UNIQUE KEY uk_pe_charge_code (charge_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='收费项目主数据';

CREATE TABLE IF NOT EXISTS pe_combo_charge (
  id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  combo_code VARCHAR(30) NOT NULL COMMENT '组合项目编码',
  charge_code VARCHAR(30) NOT NULL COMMENT '收费项目编码',
  qty INT NOT NULL DEFAULT 1 COMMENT '数量',
  unit_price DECIMAL(10,2) NOT NULL DEFAULT 0 COMMENT '单价',
  sort_no INT NOT NULL DEFAULT 10,
  UNIQUE KEY uk_combo_charge (combo_code, charge_code),
  KEY idx_combo_charge_combo (combo_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='组合项目收费项目明细';

INSERT IGNORE INTO pe_charge_item (charge_code,charge_name,charge_type,unit,price,status_flag,remark,sort_no) VALUES
('SF000001','体检费','01','次',0.00,1,'基础体检服务费',10),
('SF000002','静脉采血费','02','次',5.00,1,'一次性采血耗材与服务',20),
('SF000003','一次性材料费','02','次',3.00,1,'一次性耗材',30),
('SF000004','建档费','03','人',10.00,1,'健康档案建立',40),
('SF000005','加急费','04','次',50.00,1,'加急出报告',50),
('SF000006','报告邮寄费','05','份',12.00,1,'报告快递邮寄',60);
