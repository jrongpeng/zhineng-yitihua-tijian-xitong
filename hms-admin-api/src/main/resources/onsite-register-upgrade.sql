-- 现场登记页面（前端生成提示词 v1.0）· 五层单据表 + 页面字典值域
-- 幂等：可由 OnsiteRegisterController 启动时按分号拆分自动执行；失败语句忽略。
-- 关联键一律代理主键 person_id -> order_id -> item_id -> sub_id，pe_no 仅单头冗余展示列。

CREATE TABLE IF NOT EXISTS pe_person (
  person_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  pe_no VARCHAR(20) DEFAULT NULL COMMENT '体检号（冗余展示，非外键）',
  name VARCHAR(50) NOT NULL,
  en_name VARCHAR(100) DEFAULT NULL,
  pinyin_code VARCHAR(60) DEFAULT NULL,
  id_type_flag VARCHAR(2) DEFAULT NULL,
  id_card_no VARCHAR(30) DEFAULT NULL,
  sex_flag VARCHAR(1) DEFAULT NULL,
  birthday DATE DEFAULT NULL,
  age INT DEFAULT NULL,
  phone VARCHAR(20) DEFAULT NULL,
  nationality_flag VARCHAR(3) DEFAULT NULL,
  nation_flag VARCHAR(2) DEFAULT NULL,
  culture_flag VARCHAR(2) DEFAULT NULL,
  occupation_flag VARCHAR(6) DEFAULT NULL,
  marriage_flag VARCHAR(1) DEFAULT NULL,
  residence_type_flag VARCHAR(1) DEFAULT NULL,
  work_unit VARCHAR(200) DEFAULT NULL,
  dept_name VARCHAR(100) DEFAULT NULL,
  introducer_id VARCHAR(32) DEFAULT NULL,
  user_level_flag VARCHAR(2) DEFAULT NULL,
  report_get_flag VARCHAR(2) DEFAULT NULL,
  data_source_flag VARCHAR(2) DEFAULT NULL,
  precheck_period VARCHAR(20) DEFAULT NULL,
  pregnant_flag VARCHAR(1) DEFAULT '0',
  breakfast_flag VARCHAR(1) DEFAULT '0',
  group_num INT DEFAULT NULL,
  residence_address VARCHAR(200) DEFAULT NULL,
  home_address VARCHAR(200) DEFAULT NULL,
  remark VARCHAR(500) DEFAULT NULL,
  register_date DATE DEFAULT NULL,
  physical_type_flag VARCHAR(2) DEFAULT NULL,
  hospital_area_flag VARCHAR(2) DEFAULT NULL,
  creator VARCHAR(64) DEFAULT 'system',
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  modifier VARCHAR(64) DEFAULT NULL,
  modify_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  KEY idx_pe_person_idcard (id_card_no),
  KEY idx_pe_person_name (name),
  KEY idx_pe_person_pe_no (pe_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='L1 人员档案';

CREATE TABLE IF NOT EXISTS pe_exam_order (
  order_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  person_id BIGINT NOT NULL,
  pe_no VARCHAR(20) DEFAULT NULL,
  hospital_area_flag VARCHAR(2) DEFAULT NULL,
  physical_type_flag VARCHAR(2) DEFAULT NULL,
  package_id BIGINT DEFAULT NULL,
  package_code VARCHAR(30) DEFAULT NULL,
  package_name VARCHAR(100) DEFAULT NULL,
  package_price DECIMAL(10,2) NOT NULL DEFAULT 0.00,
  package_type VARCHAR(2) DEFAULT NULL,
  total_origin DECIMAL(12,2) NOT NULL DEFAULT 0.00,
  total_discount DECIMAL(12,2) NOT NULL DEFAULT 0.00,
  total_receivable DECIMAL(12,2) NOT NULL DEFAULT 0.00,
  total_paid DECIMAL(12,2) NOT NULL DEFAULT 0.00,
  change_amount DECIMAL(12,2) NOT NULL DEFAULT 0.00,
  status VARCHAR(2) NOT NULL DEFAULT '1',
  operator VARCHAR(64) DEFAULT NULL,
  register_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  package_remark VARCHAR(200) DEFAULT NULL,
  group_num INT DEFAULT NULL,
  KEY idx_pe_order_person (person_id),
  KEY idx_pe_order_pe_no (pe_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='L2 登记单';

CREATE TABLE IF NOT EXISTS pe_order_item (
  item_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  order_id BIGINT NOT NULL,
  parent_item_id BIGINT NOT NULL DEFAULT 0,
  parent_temp_id VARCHAR(64) DEFAULT NULL,
  item_type VARCHAR(1) NOT NULL DEFAULT '2' COMMENT '1套餐/2组合项目/3单项/4加项/5赠送',
  source_type VARCHAR(2) DEFAULT NULL,
  source_id VARCHAR(64) DEFAULT NULL,
  name_snapshot VARCHAR(100) DEFAULT NULL,
  dept_id VARCHAR(32) DEFAULT NULL,
  dept_name_snapshot VARCHAR(50) DEFAULT NULL,
  origin_price DECIMAL(10,2) NOT NULL DEFAULT 0.00,
  unit_price DECIMAL(10,2) NOT NULL DEFAULT 0.00,
  discount DECIMAL(6,4) NOT NULL DEFAULT 1.0000,
  final_price DECIMAL(10,2) NOT NULL DEFAULT 0.00,
  qty INT NOT NULL DEFAULT 1,
  pay_status VARCHAR(1) NOT NULL DEFAULT '0',
  exec_status VARCHAR(1) NOT NULL DEFAULT '0',
  audit_status VARCHAR(1) NOT NULL DEFAULT '0',
  discard_flag TINYINT NOT NULL DEFAULT 0,
  reverse_item_id BIGINT DEFAULT NULL,
  manual_discount TINYINT NOT NULL DEFAULT 0,
  price_changed TINYINT NOT NULL DEFAULT 0,
  remark VARCHAR(500) DEFAULT NULL,
  sort_no INT NOT NULL DEFAULT 10,
  KEY idx_pe_order_item_order (order_id),
  UNIQUE KEY uk_pe_order_item_dedup (order_id, item_type, source_id, dept_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='L3 订单明细（套餐行与组合行同表，parent_item_id 表达层级）';

CREATE TABLE IF NOT EXISTS pe_order_item_sub (
  sub_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  item_id BIGINT NOT NULL,
  sub_name VARCHAR(100) DEFAULT NULL,
  dept_name VARCHAR(50) DEFAULT NULL,
  price DECIMAL(10,2) NOT NULL DEFAULT 0.00,
  barcode VARCHAR(64) DEFAULT NULL,
  exec_status VARCHAR(1) NOT NULL DEFAULT '0',
  sort_no INT NOT NULL DEFAULT 10,
  KEY idx_pe_sub_item (item_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='L4 执行小项';

CREATE TABLE IF NOT EXISTS pe_payment (
  pay_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  order_id BIGINT NOT NULL,
  pay_type VARCHAR(2) NOT NULL DEFAULT '1',
  amount DECIMAL(12,2) NOT NULL DEFAULT 0.00,
  cashier VARCHAR(64) DEFAULT NULL,
  pay_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  reverse_flag TINYINT NOT NULL DEFAULT 0,
  KEY idx_pe_payment_order (order_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='L5 收费（支持分次与退费冲销）';

CREATE TABLE IF NOT EXISTS pe_reg_price_log (
  log_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  order_id BIGINT DEFAULT NULL,
  source_id VARCHAR(64) DEFAULT NULL,
  field_name VARCHAR(32) DEFAULT NULL,
  old_value VARCHAR(64) DEFAULT NULL,
  new_value VARCHAR(64) DEFAULT NULL,
  operator VARCHAR(64) DEFAULT NULL,
  operate_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='改价/改折扣操作留痕';

CREATE TABLE IF NOT EXISTS pe_reg_dict (
  id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  dict_code VARCHAR(40) NOT NULL,
  item_code VARCHAR(32) NOT NULL,
  item_name VARCHAR(64) NOT NULL,
  pinyin_code VARCHAR(64) DEFAULT NULL,
  sort_no INT NOT NULL DEFAULT 10,
  enabled TINYINT NOT NULL DEFAULT 1,
  UNIQUE KEY uk_pe_reg_dict (dict_code, item_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='现场登记页面字典值域（R1/R2 判定的数据来源）';

-- 值域 <= 5：普通下拉（R1）
INSERT IGNORE INTO pe_reg_dict (dict_code,item_code,item_name,pinyin_code,sort_no) VALUES
 ('physicalType','01','健康体检','jktj',1),('physicalType','02','职业病体检','zybtj',2),('physicalType','03','健康证体检','jkztj',3),('physicalType','04','学生体检','xstj',4),
 ('hospitalArea','01','总院区','zyq',1),('hospitalArea','02','东院区','dyq',2),('hospitalArea','03','西院区','xyq',3),
 ('sex','1','男','nan',1),('sex','2','女','nv',2),
 ('marriage','1','未婚','wh',1),('marriage','2','已婚','yh',2),('marriage','3','离异','ly',3),('marriage','4','丧偶','so',4),
 ('residenceType','1','本地','bd',1),('residenceType','2','外地','wd',2),('residenceType','3','港澳台','gat',3),
 ('reportGet','01','自取','zq',1),('reportGet','02','邮寄','yj',2),('reportGet','03','电子版','dzb',3),('reportGet','04','单位统一','dwty',4),
 ('pregnant','0','否','fou',1),('pregnant','1','是','shi',2),('pregnant','2','未知','wz',3),
 ('breakfast','0','否','fou',1),('breakfast','1','是','shi',2),
 ('payType','1','现金','xj',1),('payType','2','微信','wx',2),('payType','3','支付宝','zfb',3),('payType','4','银行卡','yhk',4),('payType','5','单位结算','dwjs',5);

-- 值域 > 5：可检索下拉（R2）
INSERT IGNORE INTO pe_reg_dict (dict_code,item_code,item_name,pinyin_code,sort_no) VALUES
 ('idType','01','居民身份证','jmsfz',1),('idType','02','护照','hz',2),('idType','03','港澳居民来往内地通行证','gajm',3),('idType','04','台湾居民来往大陆通行证','twjm',4),('idType','05','军官证','jgz',5),('idType','06','其他','qt',6),
 ('nationality','CHN','中国','zg',1),('nationality','USA','美国','mg',2),('nationality','JPN','日本','rb',3),('nationality','KOR','韩国','hg',4),('nationality','SGP','新加坡','xjp',5),('nationality','GBR','英国','yg',6),('nationality','CAN','加拿大','jnd',7),('nationality','AUS','澳大利亚','adly',8),('nationality','OTHER','其他','qt',9),
 ('nation','01','汉族','hz',1),('nation','02','蒙古族','mgz',2),('nation','03','回族','huiz',3),('nation','04','藏族','zz',4),('nation','05','维吾尔族','wwez',5),('nation','06','苗族','mz',6),('nation','07','彝族','yz',7),('nation','08','壮族','zz',8),('nation','09','布依族','byz',9),('nation','10','朝鲜族','cxz',10),('nation','11','满族','manz',11),('nation','12','侗族','dongz',12),('nation','99','其他','qt',99),
 ('culture','01','研究生及以上','yjs',1),('culture','02','本科','bk',2),('culture','03','大专','dz',3),('culture','04','高中/中专','gz',4),('culture','05','初中','cz',5),('culture','06','小学','xx',6),('culture','07','文盲/半文盲','wm',7),('culture','99','不详','bx',8),
 ('occupation','01','国家机关/党群组织','gjjg',1),('occupation','02','专业技术人员','zyjs',2),('occupation','03','办事人员','bsry',3),('occupation','04','商业/服务业','syfwy',4),('occupation','05','农林牧渔','nlmy',5),('occupation','06','生产运输设备操作','scys',6),('occupation','07','军人','jr',7),('occupation','08','学生','xs',8),('occupation','09','无业/待业','wy',9),('occupation','99','其他','qt',10),
 ('userLevel','01','普通用户','ptyh',1),('userLevel','02','银卡会员','ykhy',2),('userLevel','03','金卡会员','jkhy',3),('userLevel','04','钻石会员','zshy',4),('userLevel','05','VIP客户','vip',5),('userLevel','06','单位协议','dwxy',6),('userLevel','07','内部员工','nbyg',7),('userLevel','99','其他','qt',8),
 ('dataSource','01','现场登记','xcdj',1),('dataSource','02','团检导入','tjdr',2),('dataSource','03','HIS同步','histb',3),('dataSource','04','接口推送','jkts',4),('dataSource','05','自助机','zzj',5),('dataSource','06','微信预约','wxyy',6),('dataSource','99','其他','qt',7),
 ('precheckPeriod','01','07:30-08:30','0730',1),('precheckPeriod','02','08:30-09:30','0830',2),('precheckPeriod','03','09:30-10:30','0930',3),('precheckPeriod','04','10:30-11:30','1030',4),('precheckPeriod','05','13:30-14:30','1330',5),('precheckPeriod','06','14:30-15:30','1430',6);

-- 收费项目明细（费用名称 / 费用类型 / 关联项目 / 价格 / 是否允许打折）
INSERT IGNORE INTO pe_reg_dict (dict_code,item_code,item_name,pinyin_code,sort_no) VALUES
 ('feeType','01','体检费','tjf',1),('feeType','02','材料费','clf',2),('feeType','03','挂号费','ghf',3),('feeType','04','加项费','jxf',4),('feeType','05','报告邮寄费','bg yj f',5),('feeType','99','其他','qt',6);

-- ---------------------------------------------------------------------------
-- v1.1 语音推荐 + 打印留痕（2026-12 在检管理1 左侧抽屉登记）
-- 幂等：重复执行时列已存在会报 1060，由启动脚本捕获跳过。
-- ---------------------------------------------------------------------------
ALTER TABLE pe_exam_order ADD COLUMN source_channel VARCHAR(16) NOT NULL DEFAULT 'ONSITE' COMMENT '登记来源：ONSITE现场/VOICE语音/IMPORT导入';
ALTER TABLE pe_exam_order ADD COLUMN voice_text VARCHAR(1000) DEFAULT NULL COMMENT '语音对话原文（语音辅助登记留痕）';
ALTER TABLE pe_exam_order ADD COLUMN voice_confidence DECIMAL(5,2) DEFAULT NULL COMMENT '语音推荐置信度 0-100';
ALTER TABLE pe_exam_order ADD COLUMN print_count INT NOT NULL DEFAULT 0 COMMENT '导检单打印次数';
ALTER TABLE pe_exam_order ADD COLUMN last_print_time DATETIME DEFAULT NULL COMMENT '最近打印时间';
ALTER TABLE pe_order_item ADD COLUMN add_channel VARCHAR(16) NOT NULL DEFAULT 'MANUAL' COMMENT '加项来源：PACKAGE套餐/VOICE语音/MANUAL手工';

-- ---------------------------------------------------------------------------
-- v1.2 明细支付方式（现场登记3 项目表「支付」列真实落库）
-- 1 单位支付 / 2 自费 / 3 HIS 记账；幂等：列已存在报 1060 由启动脚本跳过。
-- ---------------------------------------------------------------------------
ALTER TABLE pe_order_item ADD COLUMN pay_way VARCHAR(8) NOT NULL DEFAULT '2' COMMENT '明细支付方式：1单位支付/2自费/3HIS记账';

-- ---------------------------------------------------------------------------
-- v1.3 定额结算：超定额自付（2026-12-28）
-- 合同「是否定额结算」=是时，单位只按人均定额支付；项目合计超出定额的差额
-- 落成一条独立费用行（fee_type=OVER_QUOTA，pay_way=2 个人自付），不进 pe_order_item，
-- 因此不参与检查、不打印导检单、不计入项目统计，只在结算单与报表体现。
-- 幂等：列已存在报 1060 / 表已存在报 1050，由启动脚本捕获跳过。
-- ---------------------------------------------------------------------------
ALTER TABLE grp_contract ADD COLUMN quota_amount DECIMAL(12,2) DEFAULT NULL COMMENT '人均定额（元，定额结算合同默认值）';
ALTER TABLE pe_exam_order ADD COLUMN quota_settle VARCHAR(1) NOT NULL DEFAULT '0' COMMENT '定额结算快照：1是 0否';
ALTER TABLE pe_exam_order ADD COLUMN quota_amount DECIMAL(12,2) NOT NULL DEFAULT 0.00 COMMENT '本次适用的人均定额';
ALTER TABLE pe_exam_order ADD COLUMN over_quota_amount DECIMAL(12,2) NOT NULL DEFAULT 0.00 COMMENT '超定额自付合计（费用行）';
ALTER TABLE exam_settlement ADD COLUMN quota_amount DECIMAL(12,2) DEFAULT NULL COMMENT '定额标准快照';
ALTER TABLE exam_settlement ADD COLUMN over_quota_amount DECIMAL(12,2) NOT NULL DEFAULT 0.00 COMMENT '超定额自付快照';

CREATE TABLE IF NOT EXISTS pe_order_fee (
  fee_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  order_id BIGINT NOT NULL,
  pe_no VARCHAR(20) DEFAULT NULL,
  fee_type VARCHAR(16) NOT NULL DEFAULT 'OVER_QUOTA' COMMENT '费用类型：OVER_QUOTA超定额自付/NORMAL检查项目',
  fee_name VARCHAR(64) DEFAULT NULL COMMENT '费用名称（结算单打印用）',
  amount DECIMAL(12,2) NOT NULL DEFAULT 0.00,
  pay_way VARCHAR(8) NOT NULL DEFAULT '2' COMMENT '1单位支付/2个人自付',
  remark VARCHAR(255) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  KEY idx_pe_order_fee_order (order_id),
  KEY idx_pe_order_fee_type (fee_type)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='订单费用行（不占检查项目：超定额自付等）';
