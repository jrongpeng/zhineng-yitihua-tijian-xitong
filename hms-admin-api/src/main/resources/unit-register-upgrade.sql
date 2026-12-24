-- =============================================================================
-- 单位登记（受检单位主数据）增量 DDL，幂等可重复导入
--
-- 字段口径：《体检系统表结构字典.xlsx》「单位档案」24 项，逐条对齐、界面不增不减。
-- 编码规则：organization_code = DW + 6 位数字（复用 sys_code_seq 全局流水）。
-- 注意：DDL 内的 COMMENT 一律英文，中文说明放行注释，避免脚本编码问题。
-- =============================================================================

-- -----------------------------------------------------------------------------
-- 1. 单位档案主表（24 业务字段 + 2 个系统时间字段，时间字段不下发界面）
-- -----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS organization_archives (
  organization_archives_id BIGINT NOT NULL AUTO_INCREMENT COMMENT 'unit archive id',
  organization_code VARCHAR(32) DEFAULT NULL COMMENT 'DW + 6 digits',
  credit_code VARCHAR(18) DEFAULT NULL COMMENT 'unified social credit code',
  organization_type INT NOT NULL DEFAULT 1 COMMENT 'dict organizationType',
  organization_type_name VARCHAR(50) DEFAULT NULL COMMENT 'read-only name',
  name VARCHAR(100) NOT NULL COMMENT 'unit name, unique',
  area VARCHAR(100) NOT NULL COMMENT 'area name',
  area_code VARCHAR(6) DEFAULT NULL COMMENT 'administrative division code',
  alphabet VARCHAR(10) DEFAULT NULL COMMENT 'pinyin initials',
  organization_structure_code VARCHAR(30) DEFAULT NULL COMMENT 'group structure code',
  industry_category VARCHAR(50) DEFAULT NULL COMMENT 'dict industryCategory name',
  industry_category_id VARCHAR(64) DEFAULT NULL COMMENT 'dict industryCategory id',
  economic_type VARCHAR(50) DEFAULT NULL COMMENT 'dict economicType name',
  economic_type_id VARCHAR(64) DEFAULT NULL COMMENT 'dict economicType id',
  enterprise_scale VARCHAR(50) DEFAULT NULL COMMENT 'dict enterpriseScale name',
  enterprise_scale_id VARCHAR(64) DEFAULT NULL COMMENT 'dict enterpriseScale id',
  address VARCHAR(200) DEFAULT NULL COMMENT 'address',
  post_code VARCHAR(6) DEFAULT NULL COMMENT 'post code',
  email VARCHAR(60) DEFAULT NULL COMMENT 'email',
  fax VARCHAR(30) DEFAULT NULL COMMENT 'fax',
  legal_person VARCHAR(30) DEFAULT NULL COMMENT 'legal person',
  legal_person_certificate_no VARCHAR(18) DEFAULT NULL COMMENT 'legal person certificate no',
  hide_flag TINYINT NOT NULL DEFAULT 0 COMMENT '0 visible / 1 hidden',
  hide_flag_name VARCHAR(10) NOT NULL DEFAULT '否' COMMENT 'read-only hide flag name',
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  modify_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (organization_archives_id),
  UNIQUE KEY uk_oa_name (name),
  UNIQUE KEY uk_oa_code (organization_code),
  UNIQUE KEY uk_oa_credit (credit_code),
  KEY idx_oa_hide (hide_flag)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- -----------------------------------------------------------------------------
-- 2. 单位登记字典（R3 可检索下拉统一数据源）
--    dict_key: organizationType / area / industryCategory / economicType / enterpriseScale
-- -----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS sys_unit_dict (
  dict_key VARCHAR(32) NOT NULL,
  dict_code VARCHAR(32) NOT NULL,
  dict_name VARCHAR(100) NOT NULL,
  dict_id VARCHAR(64) DEFAULT NULL,
  area_code VARCHAR(6) DEFAULT NULL,
  sort_no INT NOT NULL DEFAULT 10,
  PRIMARY KEY (dict_key, dict_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 单位类型 6 项（R1 编码 + Name 成对）
INSERT IGNORE INTO sys_unit_dict (dict_key,dict_code,dict_name,sort_no) VALUES
 ('organizationType','1','单位',10),('organizationType','2','机关',20),
 ('organizationType','3','学校',30),('organizationType','4','医院',40),
 ('organizationType','5','社会团体',50),('organizationType','6','其他组织',60);

-- 地区 12 项（名称 + 6 位行政区划码，名称/编码双字段检索）
INSERT IGNORE INTO sys_unit_dict (dict_key,dict_code,dict_name,area_code,sort_no) VALUES
 ('area','110000','北京市','110000',10),('area','120000','天津市','120000',20),
 ('area','310000','上海市','310000',30),('area','500000','重庆市','500000',40),
 ('area','320100','南京市','320100',50),('area','320500','苏州市','320500',60),
 ('area','330100','杭州市','330100',70),('area','420100','武汉市','420100',80),
 ('area','440100','广州市','440100',90),('area','440300','深圳市','440300',100),
 ('area','510100','成都市','510100',110),('area','610100','西安市','610100',120);

-- 行业类别 9 项（R2 名称 + 字典 ID 成对）
INSERT IGNORE INTO sys_unit_dict (dict_key,dict_code,dict_name,dict_id,sort_no) VALUES
 ('industryCategory','IND01','制造业','DICT-IND-001',10),
 ('industryCategory','IND02','信息技术','DICT-IND-002',20),
 ('industryCategory','IND03','金融业','DICT-IND-003',30),
 ('industryCategory','IND04','教育','DICT-IND-004',40),
 ('industryCategory','IND05','医疗卫生','DICT-IND-005',50),
 ('industryCategory','IND06','批发零售','DICT-IND-006',60),
 ('industryCategory','IND07','交通运输','DICT-IND-007',70),
 ('industryCategory','IND08','建筑业','DICT-IND-008',80),
 ('industryCategory','IND09','其他行业','DICT-IND-009',90);

-- 经济类型 6 项
INSERT IGNORE INTO sys_unit_dict (dict_key,dict_code,dict_name,dict_id,sort_no) VALUES
 ('economicType','ECO01','国有','DICT-ECO-001',10),
 ('economicType','ECO02','集体','DICT-ECO-002',20),
 ('economicType','ECO03','民营','DICT-ECO-003',30),
 ('economicType','ECO04','外资','DICT-ECO-004',40),
 ('economicType','ECO05','混合所有制','DICT-ECO-005',50),
 ('economicType','ECO06','其他','DICT-ECO-006',60);

-- 企业规模 4 项（R4 普通下拉）
INSERT IGNORE INTO sys_unit_dict (dict_key,dict_code,dict_name,dict_id,sort_no) VALUES
 ('enterpriseScale','S01','大型','DICT-SCALE-001',10),
 ('enterpriseScale','S02','中型','DICT-SCALE-002',20),
 ('enterpriseScale','S03','小型','DICT-SCALE-003',30),
 ('enterpriseScale','S04','微型','DICT-SCALE-004',40);

-- -----------------------------------------------------------------------------
-- 3. 现场登记人员表补单位回写字段（第七章衔接：工作单位 / 单位编码 / 单位ID）
-- -----------------------------------------------------------------------------
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='pe_person' AND COLUMN_NAME='unit_id')=0,
  'ALTER TABLE pe_person ADD COLUMN unit_id VARCHAR(64) DEFAULT NULL', 'SELECT 1');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='pe_person' AND COLUMN_NAME='unit_code')=0,
  'ALTER TABLE pe_person ADD COLUMN unit_code VARCHAR(32) DEFAULT NULL', 'SELECT 1');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

-- -----------------------------------------------------------------------------
-- 4. 演示单位（含 1 条已隐藏，供「选择单位」过滤验收）
-- -----------------------------------------------------------------------------
-- [已停用演示种子] INSERT IGNORE INTO organization_archives (
-- [已停用演示种子]   organization_code,credit_code,organization_type,organization_type_name,name,area,area_code,alphabet,
-- [已停用演示种子]   organization_structure_code,industry_category,industry_category_id,economic_type,economic_type_id,
-- [已停用演示种子]   enterprise_scale,enterprise_scale_id,address,post_code,email,fax,legal_person,legal_person_certificate_no,
-- [已停用演示种子]   hide_flag,hide_flag_name) VALUES
-- [已停用演示种子]  ('DW000001','91310000MA1K1234X1',1,'单位','上海示例科技有限公司','上海市','310000','SHDSJS',
-- [已停用演示种子]   'GRP-001','信息技术','DICT-IND-002','民营','DICT-ECO-003','大型','DICT-SCALE-001',
-- [已停用演示种子]   '上海市浦东新区张江路 100 号','201203','contact@example.com','021-58888888','李建国','310101199001011234',0,'否'),
-- [已停用演示种子]  ('DW000002','91440300MA5F1234X2',1,'单位','深圳市第一人民医院','深圳市','440300','SZSYYY',
-- [已停用演示种子]   'GRP-002','医疗卫生','DICT-IND-005','国有','DICT-ECO-001','大型','DICT-SCALE-001',
-- [已停用演示种子]   '深圳市南山区南海大道 88 号','518000','office@hospital.cn','0755-66666666','王志强','440301198203074321',0,'否'),
-- [已停用演示种子]  ('DW000003','91330100MA2G1234X3',3,'学校','杭州电子科技大学','杭州市','330100','HZDZKJ',
-- [已停用演示种子]   'GRP-003','教育','DICT-IND-004','国有','DICT-ECO-001','中型','DICT-SCALE-002',
-- [已停用演示种子]   '杭州市钱塘区白杨街道 2 号','310018','hr@hdu.edu.cn','0571-88888888','陈明','330106197512066543',0,'否'),
-- [已停用演示种子]  ('DW000004','91110100MA01ABCD4X',2,'机关','北京市朝阳区卫生健康委员会','北京市','110000','BJCQWJ',
-- [已停用演示种子]   'GRP-004','医疗卫生','DICT-IND-005','国有','DICT-ECO-001','中型','DICT-SCALE-002',
-- [已停用演示种子]   '北京市朝阳区建国路 36 号','100022','admin@bj.gov.cn','010-85999999','赵红','110105198806123456',0,'否'),
-- [已停用演示种子]  ('DW000005','91320100MA1M1234X5',1,'单位','南京某某制造集团','南京市','320100','NJZZJT',
-- [已停用演示种子]   'GRP-005','制造业','DICT-IND-001','混合所有制','DICT-ECO-005','大型','DICT-SCALE-001',
-- [已停用演示种子]   '南京市江宁区将军大道 18 号','211100','hr@njzz.com','025-52222222','刘海','320121197907154321',0,'否'),
-- [已停用演示种子]  ('DW000006','91510100MA6C1234X6',1,'单位','成都远望信息技术有限公司','成都市','510100','CDYWXX',
-- [已停用演示种子]   'GRP-006','信息技术','DICT-IND-002','民营','DICT-ECO-003','小型','DICT-SCALE-003',
-- [已停用演示种子]   '成都市高新区天府大道 66 号','610000','hr@ywinfo.cn','028-63333333','孙杰','510107198411095678',0,'否'),
-- [已停用演示种子]  ('DW000007','91320500MA1N1234X7',1,'单位','苏州工业园区职工服务中心','苏州市','320500','SZGYZG',
-- [已停用演示种子]   'GRP-007','其他行业','DICT-IND-009','集体','DICT-ECO-002','小型','DICT-SCALE-003',
-- [已停用演示种子]   '苏州市工业园区星湖街 218 号','215000','service@szip.gov.cn','0512-67777777','周敏','320594199202033344',1,'是'),
-- [已停用演示种子]  ('DW000008','91610100MA7A1234X8',5,'社会团体','西安市健康行业协会','西安市','610100','XAJKXH',
-- [已停用演示种子]   'GRP-008','其他行业','DICT-IND-009','其他','DICT-ECO-006','微型','DICT-SCALE-004',
-- [已停用演示种子]   '西安市雁塔区科技路 12 号','710000','contact@xajk.org','029-85555555','吴涛','610113198705124567',0,'否');
