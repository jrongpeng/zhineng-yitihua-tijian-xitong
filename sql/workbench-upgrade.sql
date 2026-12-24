-- 现场登记照片 / 单位登记工作台 / 诊断判断条件 升级脚本（幂等，启动自举执行）
CREATE TABLE IF NOT EXISTS pe_person_photo (
  photo_id BIGINT NOT NULL AUTO_INCREMENT,
  id_card_no VARCHAR(32) NOT NULL,
  pe_no VARCHAR(32) DEFAULT '',
  idcard_photo LONGTEXT,
  site_photo LONGTEXT,
  remark VARCHAR(200) DEFAULT '',
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (photo_id),
  UNIQUE KEY uk_photo_card (id_card_no),
  KEY idx_photo_pe (pe_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='现场登记-身份证读卡照与现场摄像头照片';

ALTER TABLE pe_person ADD COLUMN idcard_photo LONGTEXT NULL;
ALTER TABLE pe_person ADD COLUMN site_photo LONGTEXT NULL;

CREATE TABLE IF NOT EXISTS diagnosis_condition (
  condition_id BIGINT NOT NULL AUTO_INCREMENT,
  diag_code VARCHAR(64) NOT NULL,
  field_name VARCHAR(64) NOT NULL DEFAULT '',
  field_label VARCHAR(128) DEFAULT '',
  operator VARCHAR(16) NOT NULL DEFAULT '=',
  threshold VARCHAR(128) DEFAULT '',
  logic VARCHAR(8) DEFAULT 'AND',
  enabled TINYINT DEFAULT 1,
  sort_no INT DEFAULT 0,
  remark VARCHAR(200) DEFAULT '',
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (condition_id),
  KEY idx_diag_cond (diag_code, sort_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='诊断管理-自动判断条件（满足全部/任一条件自动跳出诊断）';

-- 单位合同扩展字段：体检人数统计与联系人
ALTER TABLE grp_contract ADD COLUMN contact_name VARCHAR(64) DEFAULT '';
ALTER TABLE grp_contract ADD COLUMN contact_phone VARCHAR(32) DEFAULT '';
ALTER TABLE grp_contract ADD COLUMN exam_total_count INT DEFAULT 0;
ALTER TABLE grp_contract ADD COLUMN male_count INT DEFAULT 0;
ALTER TABLE grp_contract ADD COLUMN female_count INT DEFAULT 0;
ALTER TABLE grp_contract ADD COLUMN contact_person VARCHAR(64) DEFAULT '';

-- 单位套餐 TC 编码（TC5 + 5 位；小于 TC500000 为个人套餐）
ALTER TABLE pe_org_combo ADD COLUMN unit_package_code VARCHAR(20) DEFAULT '';
ALTER TABLE pe_org_combo ADD COLUMN package_type VARCHAR(10) DEFAULT 'unit';

-- 11 种人员体检状态字典（状态色只允许从字典读取，前端不写死）
CREATE TABLE IF NOT EXISTS pe_person_status_dict (
  status_id BIGINT NOT NULL,
  status_code VARCHAR(8) NOT NULL,
  status_name VARCHAR(32) NOT NULL,
  status_color VARCHAR(16) NOT NULL,
  sort INT NOT NULL DEFAULT 0,
  can_report_flag TINYINT NOT NULL DEFAULT 0,
  allow_back_flag TINYINT NOT NULL DEFAULT 1,
  memo VARCHAR(128) DEFAULT '',
  PRIMARY KEY (status_id),
  UNIQUE KEY uk_person_status_code (status_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='人员体检状态字典（11种状态+颜色）';
INSERT IGNORE INTO pe_person_status_dict (status_id,status_code,status_name,status_color,sort,can_report_flag,allow_back_flag,memo) VALUES
(1,'10','登记','#86909C',10,0,1,'已登记未开始检查'),
(2,'20','在检','#1D6FE0',20,0,1,'至少一个科室已开始'),
(3,'30','科室结束','#00A6A6',30,0,1,'全部科室已结束'),
(4,'40','预总检通过','#0E9F6E',40,0,1,'预总检校验通过'),
(5,'50','总检中','#C47F00',50,0,1,'总检医生处理中'),
(6,'60','总检结束','#E8590C',60,0,1,'总检结论已出'),
(7,'70','审核中','#7048E8',70,0,1,'上级医生审核'),
(8,'80','审核结束','#4C6EF5',80,1,1,'审核通过'),
(9,'90','可发报告','#2F9E44',90,1,1,'可打印/发放'),
(10,'100','已发报告','#0B7285',100,1,1,'报告已发放'),
(11,'110','报告已拿','#495057',110,1,1,'客户已签收');

ALTER TABLE pe_person ADD COLUMN person_status VARCHAR(8) DEFAULT '10';
UPDATE pe_person p SET p.person_status='100' WHERE EXISTS (SELECT 1 FROM exam_report r WHERE r.visit_no=p.pe_no AND r.report_status>=2);
UPDATE pe_person p SET p.person_status='20' WHERE p.person_status='10' AND EXISTS (
  SELECT 1 FROM pe_exam_order o JOIN pe_order_item i ON i.order_id=o.order_id
  WHERE o.person_id=p.person_id AND i.item_type='2' AND IFNULL(i.exec_status,'0')<>'0');

-- 体检日期：登记时为空，来检确认/首个项目已检/自助机打印时回填当天
ALTER TABLE pe_person ADD COLUMN exam_date DATE DEFAULT NULL;
UPDATE pe_person p SET p.exam_date=(SELECT DATE(MAX(o.register_time)) FROM pe_exam_order o WHERE o.person_id=p.person_id) WHERE p.exam_date IS NULL;

-- 合同结算：支持按所选合同汇总人员及结算要素
ALTER TABLE pe_org_settlement ADD COLUMN contract_ids VARCHAR(255) DEFAULT '';
ALTER TABLE pe_org_settlement ADD COLUMN contract_names VARCHAR(500) DEFAULT '';
ALTER TABLE pe_org_settlement_item ADD COLUMN gender VARCHAR(8) DEFAULT '';
ALTER TABLE pe_org_settlement_item ADD COLUMN settlement_no VARCHAR(64) DEFAULT '';
ALTER TABLE pe_org_settlement_item ADD COLUMN settle_time DATETIME DEFAULT NULL;
ALTER TABLE pe_org_settlement_item ADD COLUMN original_price DECIMAL(12,2) DEFAULT 0.00;
ALTER TABLE pe_org_settlement_item ADD COLUMN agreement_price DECIMAL(12,2) DEFAULT 0.00;
ALTER TABLE pe_org_settlement_item ADD COLUMN settle_status VARCHAR(16) DEFAULT '未结算';

-- 名单导入绑定到具体合同；结算支持按套餐/按项目与反结算
ALTER TABLE pe_org_roster ADD COLUMN contract_id BIGINT DEFAULT NULL;
ALTER TABLE pe_org_roster ADD COLUMN contract_name VARCHAR(128) DEFAULT '';
ALTER TABLE pe_org_roster_batch ADD COLUMN contract_id BIGINT DEFAULT NULL;
ALTER TABLE pe_org_roster_batch ADD COLUMN contract_name VARCHAR(128) DEFAULT '';
ALTER TABLE pe_org_settlement_item ADD COLUMN settle_mode VARCHAR(16) DEFAULT 'package';
ALTER TABLE pe_org_settlement_item ADD COLUMN reverse_flag TINYINT DEFAULT 0;
ALTER TABLE pe_org_settlement_item ADD COLUMN reverse_time DATETIME DEFAULT NULL;
