-- 导入字段映射（单位登记1 → 导入人员名单 → 字段映射）
-- 程序启动时 ImportMappingBootstrap 会自动建表并写默认映射，本脚本用于手工补建/重置。

CREATE TABLE IF NOT EXISTS sys_import_mapping (
  id bigint NOT NULL AUTO_INCREMENT COMMENT '主键',
  biz_code varchar(32) NOT NULL COMMENT '业务编码：unit_roster=单位名单导入',
  target_field varchar(64) NOT NULL COMMENT '系统字段键',
  target_label varchar(64) NOT NULL COMMENT '系统字段中文名',
  source_header varchar(255) DEFAULT NULL COMMENT '名单文件列名，多个别名用逗号分隔',
  required_flag tinyint NOT NULL DEFAULT 0 COMMENT '1=必填',
  auto_flag tinyint NOT NULL DEFAULT 0 COMMENT '1=由身份证等自动推导，不取文件列',
  rule_text varchar(255) DEFAULT NULL COMMENT '校验/取值说明',
  sort_no int NOT NULL DEFAULT 0 COMMENT '排序',
  create_time datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_time datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_biz_field (biz_code, target_field)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='导入字段映射配置';

INSERT INTO sys_import_mapping
  (biz_code, target_field, target_label, source_header, required_flag, auto_flag, rule_text, sort_no)
VALUES
  ('unit_roster','personName','姓名','姓名,人员姓名,名字',1,0,'必填，2-20 字',10),
  ('unit_roster','idCard','身份证号','身份证号,身份证,证件号码,证件号',0,0,'18 位 + 校验位 + 出生日期，错误不导入',20),
  ('unit_roster','department','部门','部门,所属部门,科室',0,0,'可空，空值归入未分组',30),
  ('unit_roster','phone','手机号','手机号,联系电话,电话,手机',0,0,'可空，填了须 11 位',40),
  ('unit_roster','comboName','体检套餐','体检套餐,套餐',0,0,'缺省按单位默认套餐',50),
  ('unit_roster','sexAge','性别 / 年龄','',0,1,'由身份证号自动推（第 17 位奇偶 / 出生日期）',60)
ON DUPLICATE KEY UPDATE
  target_label = VALUES(target_label),
  source_header = VALUES(source_header),
  required_flag = VALUES(required_flag),
  auto_flag = VALUES(auto_flag),
  rule_text = VALUES(rule_text),
  sort_no = VALUES(sort_no);
