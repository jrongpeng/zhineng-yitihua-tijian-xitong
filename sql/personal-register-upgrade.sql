-- =============================================================================
-- 个人登记（接待管理 → 个人登记 / PersonalRegister.vue）前后端字段对齐增量 DDL
--
-- 目标：
--   1) visit_register 补齐前端表单全部登记字段（原先仅 12 列，其余全塞 ext_json），
--      新增 id_types / read_channels 两个多选列（证件类型、证件读取 CHECKBOX），
--      以及已选项目、费用项、价格汇总等结构化列。
--   2) 新增 sys_cert_channel（证件读取渠道）、sys_cert_type（证件类型）、
--      sys_register_meta（字典 / 单位 / 介绍人 / 套餐 / 组合项目 / 费用项 / 支付方式 / 互斥组）
--      三张配置表，使前端下拉、CHECKBOX 选项与三栏项目区均有后端数据来源。
--   3) 幂等：information_schema + PREPARE 批量加列、CREATE TABLE IF NOT EXISTS、INSERT IGNORE。
--      可重复执行，不影响已有数据。
-- =============================================================================

-- ---------- 1. visit_register 批量补列（幂等） ----------
DROP PROCEDURE IF EXISTS hms_add_col_pr;
DELIMITER $$
CREATE PROCEDURE hms_add_col_pr(IN p_table VARCHAR(64), IN p_col VARCHAR(64), IN p_ddl TEXT)
BEGIN
  IF NOT EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = p_table AND COLUMN_NAME = p_col
  ) THEN
    SET @ddl = CONCAT('ALTER TABLE `', p_table, '` ADD COLUMN `', p_col, '` ', p_ddl);
    PREPARE stmt FROM @ddl;
    EXECUTE stmt;
    DEALLOCATE PREPARE stmt;
  END IF;
END$$
DELIMITER ;

-- ① 体检与证件
CALL hms_add_col_pr('visit_register', 'exam_method',        "VARCHAR(32) DEFAULT NULL COMMENT '体检方式'");
CALL hms_add_col_pr('visit_register', 'id_types',           "VARCHAR(512) DEFAULT NULL COMMENT '证件类型（CHECKBOX 多选，JSON 数组）'");
CALL hms_add_col_pr('visit_register', 'read_channels',      "VARCHAR(512) DEFAULT NULL COMMENT '证件读取渠道（CHECKBOX 多选，JSON 数组）'");
CALL hms_add_col_pr('visit_register', 'pre_date',           "VARCHAR(16) DEFAULT NULL COMMENT '预检时间'");
CALL hms_add_col_pr('visit_register', 'pre_slot',           "VARCHAR(32) DEFAULT NULL COMMENT '预检时段'");
-- ② 基本信息
CALL hms_add_col_pr('visit_register', 'name_en',            "VARCHAR(128) DEFAULT NULL COMMENT '英文姓名'");
CALL hms_add_col_pr('visit_register', 'age',                "INT DEFAULT NULL COMMENT '年龄'");
CALL hms_add_col_pr('visit_register', 'age_unit',           "VARCHAR(8) DEFAULT '岁' COMMENT '年龄单位：岁/月'");
CALL hms_add_col_pr('visit_register', 'marriage',           "VARCHAR(16) DEFAULT NULL COMMENT '婚姻'");
CALL hms_add_col_pr('visit_register', 'nationality',        "VARCHAR(32) DEFAULT NULL COMMENT '国籍'");
CALL hms_add_col_pr('visit_register', 'education',          "VARCHAR(32) DEFAULT NULL COMMENT '文化程度'");
CALL hms_add_col_pr('visit_register', 'occupation',         "VARCHAR(64) DEFAULT NULL COMMENT '职业'");
CALL hms_add_col_pr('visit_register', 'pregnant',           "VARCHAR(16) DEFAULT NULL COMMENT '是否怀孕'");
-- ③ 工作与联系
CALL hms_add_col_pr('visit_register', 'dept',               "VARCHAR(64) DEFAULT NULL COMMENT '部门'");
CALL hms_add_col_pr('visit_register', 'company_name',       "VARCHAR(128) DEFAULT NULL COMMENT '工作单位'");
CALL hms_add_col_pr('visit_register', 'company_keep',       "TINYINT NOT NULL DEFAULT 0 COMMENT '保留工作单位标记'");
CALL hms_add_col_pr('visit_register', 'household_type',     "VARCHAR(32) DEFAULT NULL COMMENT '户口类型'");
CALL hms_add_col_pr('visit_register', 'household_address',  "VARCHAR(255) DEFAULT NULL COMMENT '户籍地址'");
CALL hms_add_col_pr('visit_register', 'home_address',       "VARCHAR(255) DEFAULT NULL COMMENT '家庭地址'");
CALL hms_add_col_pr('visit_register', 'introducer',         "VARCHAR(64) DEFAULT NULL COMMENT '介绍人'");
CALL hms_add_col_pr('visit_register', 'introducer_dept',    "VARCHAR(64) DEFAULT NULL COMMENT '介绍人科室'");
CALL hms_add_col_pr('visit_register', 'family_contact',     "VARCHAR(64) DEFAULT NULL COMMENT '家庭联系方式'");
-- ④ 其他信息
CALL hms_add_col_pr('visit_register', 'user_level',         "VARCHAR(32) DEFAULT NULL COMMENT '用户等级'");
CALL hms_add_col_pr('visit_register', 'identity_desc',      "VARCHAR(255) DEFAULT NULL COMMENT '身份说明'");
CALL hms_add_col_pr('visit_register', 'report_receive_way', "VARCHAR(32) DEFAULT NULL COMMENT '报告领取方式'");
CALL hms_add_col_pr('visit_register', 'free_breakfast',     "VARCHAR(8) DEFAULT NULL COMMENT '免费早餐标记'");
CALL hms_add_col_pr('visit_register', 'campus_type',        "VARCHAR(64) DEFAULT NULL COMMENT '院区类型'");
CALL hms_add_col_pr('visit_register', 'data_source',        "VARCHAR(32) DEFAULT NULL COMMENT '数据来源'");
CALL hms_add_col_pr('visit_register', 'use_place',          "VARCHAR(16) DEFAULT NULL COMMENT '使用地点'");
CALL hms_add_col_pr('visit_register', 'remark',             "VARCHAR(500) DEFAULT NULL COMMENT '备注'");
CALL hms_add_col_pr('visit_register', 'package_remark',     "VARCHAR(255) DEFAULT NULL COMMENT '套餐名称备注'");
-- 项目与价格
CALL hms_add_col_pr('visit_register', 'items_json',         "MEDIUMTEXT COMMENT '已选组合项目 JSON'");
CALL hms_add_col_pr('visit_register', 'fees_json',          "TEXT COMMENT '已选费用项 JSON'");
CALL hms_add_col_pr('visit_register', 'original_total',     "DECIMAL(12,2) DEFAULT NULL COMMENT '原价合计'");
CALL hms_add_col_pr('visit_register', 'discount',           "DECIMAL(6,2) DEFAULT NULL COMMENT '折扣比例'");
CALL hms_add_col_pr('visit_register', 'payable',            "DECIMAL(12,2) DEFAULT NULL COMMENT '折后价'");
CALL hms_add_col_pr('visit_register', 'update_archive',     "TINYINT NOT NULL DEFAULT 1 COMMENT '保存时同步回写个人档案'");
CALL hms_add_col_pr('visit_register', 'photo_flag',         "TINYINT NOT NULL DEFAULT 0 COMMENT '是否采集人像'");

DROP PROCEDURE IF EXISTS hms_add_col_pr;

-- ---------- 2. 证件读取渠道（CHECKBOX 数据源 / 支持排序持久化） ----------
CREATE TABLE IF NOT EXISTS sys_cert_channel (
  id           BIGINT NOT NULL AUTO_INCREMENT,
  channel_code VARCHAR(32)  NOT NULL COMMENT '渠道编码',
  channel_name VARCHAR(64)  NOT NULL COMMENT '渠道名称',
  description  VARCHAR(255) DEFAULT NULL COMMENT '渠道说明',
  sort_no      INT NOT NULL DEFAULT 0 COMMENT '显示顺序（配置排序持久化）',
  enabled      TINYINT NOT NULL DEFAULT 1 COMMENT '是否启用',
  campus_id    VARCHAR(8) NOT NULL DEFAULT '0' COMMENT '院区标识',
  is_deleted   TINYINT NOT NULL DEFAULT 0,
  created_at   DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at   DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_cert_channel (channel_code, campus_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='证件读取渠道（个人登记 CHECKBOX 多选）';

INSERT IGNORE INTO sys_cert_channel (channel_code, channel_name, description, sort_no) VALUES
  ('IDCARD',   '身份证读取',   '读取居民身份证芯片信息，回填证件与基本信息。', 1),
  ('CITIZEN',  '市民卡',       '读取市民卡信息，回填证件与基本信息。', 2),
  ('PHOTO',    '拍照',         '无证件设备时，通过人像采集与手工录入建档。', 3),
  ('MEDICARE', '医保卡读取',   '读取医保卡信息，回填身份与医保信息。', 4),
  ('PASSPORT', '护照读取',     '读取护照机读码，回填英文姓名与证件信息。', 5),
  ('EHEALTH',  '医保电子凭证', '扫码读取医保电子凭证信息。', 6),
  ('FACECMP',  '人证对比',     '核验证件人像与持证人一致性。', 7),
  ('SOCIAL',   '社保卡读取',   '读取社保卡信息，回填身份信息。', 8);

-- ---------- 3. 证件类型（CHECKBOX 数据源） ----------
CREATE TABLE IF NOT EXISTS sys_cert_type (
  id         BIGINT NOT NULL AUTO_INCREMENT,
  type_code  VARCHAR(32) NOT NULL COMMENT '证件类型编码',
  type_name  VARCHAR(64) NOT NULL COMMENT '证件类型名称',
  sort_no    INT NOT NULL DEFAULT 0,
  enabled    TINYINT NOT NULL DEFAULT 1,
  is_deleted TINYINT NOT NULL DEFAULT 0,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_cert_type (type_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='证件类型（个人登记 CHECKBOX 多选）';

INSERT IGNORE INTO sys_cert_type (type_code, type_name, sort_no) VALUES
  ('IDCARD',    '居民身份证',       1),
  ('PASSPORT',  '护照',             2),
  ('HKMO',      '港澳居民居住证',   3),
  ('TAIWAN',    '台湾居民居住证',   4),
  ('OFFICER',   '军官证',           5),
  ('CITIZEN',   '市民卡',           6);

-- ---------- 4. 个人登记通用元数据（字典 / 单位 / 介绍人 / 项目 / 费用） ----------
-- meta_type：option（下拉字典，item_value=分组码）、unit、introducer、package、combo、fee、payway、exclusion
CREATE TABLE IF NOT EXISTS sys_register_meta (
  id         BIGINT NOT NULL AUTO_INCREMENT,
  meta_type  VARCHAR(32) NOT NULL COMMENT '元数据类型',
  item_code  VARCHAR(128) NOT NULL COMMENT '选项编码（option 为 分组码:选项名）',
  item_name  VARCHAR(128) NOT NULL COMMENT '选项名称',
  item_value VARCHAR(64) DEFAULT NULL COMMENT '值：option 分组码 / 单位类型 / 介绍人科室 / 价格',
  ext_json   TEXT COMMENT '扩展属性（套餐 children / 组合项目属性 / 互斥组成员）',
  sort_no    INT NOT NULL DEFAULT 0,
  enabled    TINYINT NOT NULL DEFAULT 1,
  campus_id  VARCHAR(8) NOT NULL DEFAULT '0',
  is_deleted TINYINT NOT NULL DEFAULT 0,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_register_meta (meta_type, item_code, campus_id),
  KEY idx_register_meta_type (meta_type)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='个人登记元数据（字典/单位/介绍人/套餐/组合项目/费用项）';

-- 下拉字典（与 PersonalRegister.vue 的 opts 一致）
INSERT IGNORE INTO sys_register_meta (meta_type, item_code, item_name, item_value, sort_no) VALUES
  ('option','examMethod:常规体检','常规体检','examMethod',1),
  ('option','examMethod:入职体检','入职体检','examMethod',2),
  ('option','examMethod:健康证体检','健康证体检','examMethod',3),
  ('option','examMethod:职业病体检','职业病体检','examMethod',4),
  ('option','preSlot:08:00-09:00','08:00-09:00','preSlot',1),
  ('option','preSlot:09:00-10:00','09:00-10:00','preSlot',2),
  ('option','preSlot:10:00-11:00','10:00-11:00','preSlot',3),
  ('option','preSlot:14:00-15:00','14:00-15:00','preSlot',4),
  ('option','preSlot:15:00-16:00','15:00-16:00','preSlot',5),
  ('option','gender:男','男','gender',1),
  ('option','gender:女','女','gender',2),
  ('option','nationality:中国','中国','nationality',1),
  ('option','nationality:外籍','外籍','nationality',2),
  ('option','education:小学','小学','education',1),
  ('option','education:初中','初中','education',2),
  ('option','education:高中/中专','高中/中专','education',3),
  ('option','education:大专','大专','education',4),
  ('option','education:本科','本科','education',5),
  ('option','education:硕士','硕士','education',6),
  ('option','education:博士','博士','education',7),
  ('option','occupation:企事业单位人员','企事业单位人员','occupation',1),
  ('option','occupation:公务员','公务员','occupation',2),
  ('option','occupation:工人','工人','occupation',3),
  ('option','occupation:农民','农民','occupation',4),
  ('option','occupation:学生','学生','occupation',5),
  ('option','occupation:自由职业','自由职业','occupation',6),
  ('option','occupation:其他','其他','occupation',7),
  ('option','householdType:农业户口','农业户口','householdType',1),
  ('option','householdType:非农业户口','非农业户口','householdType',2),
  ('option','householdType:居民户口','居民户口','householdType',3),
  ('option','introducerDept:市场部','市场部','introducerDept',1),
  ('option','introducerDept:体检中心','体检中心','introducerDept',2),
  ('option','introducerDept:医务科','医务科','introducerDept',3),
  ('option','introducerDept:客服部','客服部','introducerDept',4),
  ('option','introducerDept:-','-','introducerDept',5),
  ('option','marriage:未婚','未婚','marriage',1),
  ('option','marriage:已婚','已婚','marriage',2),
  ('option','marriage:离异','离异','marriage',3),
  ('option','marriage:丧偶','丧偶','marriage',4),
  ('option','userLevel:普通','普通','userLevel',1),
  ('option','userLevel:VIP','VIP','userLevel',2),
  ('option','userLevel:银卡','银卡','userLevel',3),
  ('option','userLevel:金卡','金卡','userLevel',4),
  ('option','userLevel:钻石','钻石','userLevel',5),
  ('option','reportReceiveWay:自取','自取','reportReceiveWay',1),
  ('option','reportReceiveWay:邮寄','邮寄','reportReceiveWay',2),
  ('option','reportReceiveWay:电子报告','电子报告','reportReceiveWay',3),
  ('option','pregnant:否','否','pregnant',1),
  ('option','pregnant:是','是','pregnant',2),
  ('option','pregnant:不适用','不适用','pregnant',3),
  ('option','freeBreakfast:否','否','freeBreakfast',1),
  ('option','freeBreakfast:是','是','freeBreakfast',2),
  ('option','dataSource:现场登记','现场登记','dataSource',1),
  ('option','dataSource:身份证读卡','身份证读卡','dataSource',2),
  ('option','dataSource:市民卡','市民卡','dataSource',3),
  ('option','dataSource:名单导入','名单导入','dataSource',4),
  ('option','dataSource:预约导入','预约导入','dataSource',5),
  ('option','usePlace:院内','院内','usePlace',1),
  ('option','usePlace:院外','院外','usePlace',2);

-- 单位档案
INSERT IGNORE INTO sys_register_meta (meta_type, item_code, item_name, item_value, sort_no) VALUES
  ('unit','个人（无单位）','个人（无单位）','个人',1),
  ('unit','星辰科技有限公司','星辰科技有限公司','企业',2),
  ('unit','明德教育集团','明德教育集团','事业单位',3),
  ('unit','市第一人民医院','市第一人民医院','医疗机构',4);

-- 介绍人（item_value = 联动科室）
INSERT IGNORE INTO sys_register_meta (meta_type, item_code, item_name, item_value, sort_no) VALUES
  ('introducer','无','无','-',1),
  ('introducer','张经理（业务员）','张经理（业务员）','市场部',2),
  ('introducer','李医生（推荐人）','李医生（推荐人）','体检中心',3),
  ('introducer','王主任','王主任','医务科',4);

-- 支付方式
INSERT IGNORE INTO sys_register_meta (meta_type, item_code, item_name, sort_no) VALUES
  ('payway','个人自费','个人自费',1),
  ('payway','单位结算','单位结算',2),
  ('payway','医保支付','医保支付',3);

-- 费用项（item_value = 价格）
INSERT IGNORE INTO sys_register_meta (meta_type, item_code, item_name, item_value, sort_no) VALUES
  ('fee','FEE-001','加急报告费','50',1),
  ('fee','FEE-002','纸质报告邮寄费','20',2),
  ('fee','FEE-003','一次性耗材费','10',3);

-- 体检套餐
INSERT IGNORE INTO sys_register_meta (meta_type, item_code, item_name, item_value, ext_json, sort_no) VALUES
  ('package','PKG-001','入职体检套餐','280','{"short":"RZ","examType":"HEALTH","gender":"不限","marriage":"不限","group":"DEFAULT","children":["COMBO-001","COMBO-005"]}',1),
  ('package','PKG-002','女性健康体检套餐','520','{"short":"NX","examType":"HEALTH","gender":"女","marriage":"不限","group":"COMMON","children":["COMBO-001","COMBO-002"]}',2),
  ('package','PKG-003','已婚女性关爱套餐','880','{"short":"HN","examType":"HEALTH","gender":"女","marriage":"已婚","group":"COMMON","children":["COMBO-001","COMBO-004"]}',3),
  ('package','PKG-004','职业健康体检套餐','460','{"short":"ZY","examType":"OCCUP","gender":"不限","marriage":"不限","group":"DEFAULT","children":["COMBO-006"]}',4),
  ('package','PKG-005','健康证办理套餐','120','{"short":"JZ","examType":"CERT","gender":"不限","marriage":"不限","group":"DEFAULT","children":["COMBO-007"]}',5),
  ('package','PKG-006','学生体检套餐','80','{"short":"XS","examType":"STUDENT","gender":"不限","marriage":"不限","group":"DEFAULT","children":["COMBO-008"]}',6);

-- 组合项目
INSERT IGNORE INTO sys_register_meta (meta_type, item_code, item_name, item_value, ext_json, sort_no) VALUES
  ('combo','COMBO-001','基础检验组合','0','{"required":true,"deptName":"检验科","examType":"HEALTH","gender":"不限","marriage":"不限","radioactive":false}',1),
  ('combo','COMBO-002','妇科专项组合','180','{"required":false,"deptName":"妇科","examType":"HEALTH","gender":"女","marriage":"不限","radioactive":false}',2),
  ('combo','COMBO-003','前列腺检查组合','150','{"required":false,"deptName":"泌尿外科","examType":"HEALTH","gender":"男","marriage":"不限","radioactive":false}',3),
  ('combo','COMBO-004','已婚女性两癌筛查','320','{"required":false,"deptName":"妇科","examType":"HEALTH","gender":"女","marriage":"已婚","radioactive":false}',4),
  ('combo','COMBO-005','胸片放射检查','90','{"required":false,"deptName":"影像科","examType":"HEALTH","gender":"不限","marriage":"不限","radioactive":true}',5),
  ('combo','COMBO-006','职业健康危害筛查','260','{"required":true,"deptName":"职业病科","examType":"OCCUP","gender":"不限","marriage":"不限","radioactive":false}',6),
  ('combo','COMBO-007','健康证办理组合','120','{"required":true,"deptName":"预防保健科","examType":"CERT","gender":"不限","marriage":"不限","radioactive":false}',7),
  ('combo','COMBO-008','学生体检组合','80','{"required":true,"deptName":"校医室","examType":"STUDENT","gender":"不限","marriage":"不限","radioactive":false}',8);

-- 互斥排除组
INSERT IGNORE INTO sys_register_meta (meta_type, item_code, item_name, ext_json, sort_no) VALUES
  ('exclusion','EX-001','互斥组 1','{"members":["COMBO-002","COMBO-004"]}',1);
