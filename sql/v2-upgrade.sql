-- ============================================================
-- 健康管理系统 V2.0 增量升级脚本（含九项功能优化）
-- 在 V1.0 schema.sql / data.sql 已导入的基础上执行，可重复执行。
-- 变更：①「企业客户」更名为「团体客户」（保留原表名与接口路径兼容）
--       ②批次一：系统参数、字典、菜单点击/排序、折扣审批、操作日志扩充
--       ③批次二：追加项目、结算与折扣、团体合同与名单、知识库维护、体检类型
-- MySQL 8.0 / utf8mb4 / InnoDB；所有业务表逻辑删除；禁止外键约束
-- 执行方式：mysql -h127.0.0.1 -uhms -p hms < v2-upgrade.sql
-- ============================================================
SET NAMES utf8mb4;
SET FOREIGN_KEY_CHECKS = 0;

-- ------------------------------------------------------------
-- 0. 幂等加列写法
--    MySQL 8.0 不支持 ADD COLUMN IF NOT EXISTS；为兼容任意客户端的 sql_mode
--    与 DELIMITER 解析，统一用 information_schema 判断 + PREPARE 动态执行，
--    DDL 字符串是完整 ALTER 语句且不含内嵌单引号，中文说明以行注释给出。
--    模板：SET @ddl = IF(列不存在, 'ALTER TABLE ...', 'SELECT 1'); PREPARE ...
-- ------------------------------------------------------------
DROP PROCEDURE IF EXISTS hms_v2_add_col;

-- ------------------------------------------------------------
-- 1. 批次一：系统参数中心 sys_param
--    按机构维度存放键值、类型、默认值、是否可覆盖、分组与说明
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS sys_param (
  id BIGINT NOT NULL AUTO_INCREMENT,
  institution_id BIGINT NOT NULL DEFAULT 1000000000000000001 COMMENT '机构ID，0表示全局默认',
  param_key VARCHAR(128) NOT NULL COMMENT '参数键',
  param_value MEDIUMTEXT NOT NULL COMMENT '参数值（二维码图片等长文本用 MEDIUMTEXT）',
  param_type TINYINT NOT NULL DEFAULT 1 COMMENT '1字符串 2数字 3布尔 4JSON 5枚举',
  default_value VARCHAR(1024) DEFAULT NULL COMMENT '默认值，用于重置',
  overridable TINYINT NOT NULL DEFAULT 1 COMMENT '是否允许机构覆盖 1是 0否',
  group_code VARCHAR(64) NOT NULL DEFAULT 'common' COMMENT '参数分组',
  param_name VARCHAR(128) NOT NULL COMMENT '参数名称',
  remark VARCHAR(512) DEFAULT NULL COMMENT '说明',
  created_by BIGINT NOT NULL DEFAULT 0, created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_by BIGINT DEFAULT NULL, updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  is_deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_inst_param (institution_id, param_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='系统参数中心（V2.0 新增）';

-- ------------------------------------------------------------
-- 2. 批次一：字典与字典项 sys_dict / sys_dict_item
--    体检类型四类；ext_json 存放职业危害因素、发证标记等扩展项
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS sys_dict (
  id BIGINT NOT NULL AUTO_INCREMENT,
  institution_id BIGINT NOT NULL DEFAULT 0,
  dict_code VARCHAR(64) NOT NULL COMMENT '字典编码',
  dict_name VARCHAR(128) NOT NULL,
  remark VARCHAR(255) DEFAULT NULL,
  created_by BIGINT NOT NULL DEFAULT 0, created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_by BIGINT DEFAULT NULL, updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  is_deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id), UNIQUE KEY uk_dict_code (institution_id, dict_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='数据字典主表（V2.0 新增）';

CREATE TABLE IF NOT EXISTS sys_dict_item (
  id BIGINT NOT NULL AUTO_INCREMENT,
  dict_id BIGINT NOT NULL COMMENT '字典ID',
  item_code VARCHAR(64) NOT NULL COMMENT '字典项编码',
  item_name VARCHAR(128) NOT NULL,
  item_value VARCHAR(64) DEFAULT NULL COMMENT '数字编码，数据库存数字编码',
  ext_json JSON DEFAULT NULL COMMENT '扩展项：职业危害因素、发证标记等',
  sort_no INT NOT NULL DEFAULT 0,
  status TINYINT NOT NULL DEFAULT 1,
  created_by BIGINT NOT NULL DEFAULT 0, created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_by BIGINT DEFAULT NULL, updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  is_deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id), UNIQUE KEY uk_dict_item (dict_id, item_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='数据字典项（V2.0 新增）';

-- ------------------------------------------------------------
-- 3. 批次一：菜单点击日志与用户自定义菜单排序
--    menu_click_count 不落在菜单表，单独建表持久化（清缓存不丢失）
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS sys_menu_click_log (
  id BIGINT NOT NULL COMMENT '雪花ID',
  institution_id BIGINT NOT NULL DEFAULT 0,
  user_id BIGINT NOT NULL,
  menu_code VARCHAR(64) NOT NULL COMMENT '菜单权限标识',
  menu_name VARCHAR(128) DEFAULT NULL,
  terminal VARCHAR(32) DEFAULT 'web' COMMENT 'web/miniapp/kiosk',
  ip VARCHAR(64) DEFAULT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  KEY idx_user_menu (user_id, menu_code), KEY idx_created (created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='菜单点击日志（V2.0 新增）';

CREATE TABLE IF NOT EXISTS sys_user_menu_sort (
  id BIGINT NOT NULL AUTO_INCREMENT,
  institution_id BIGINT NOT NULL DEFAULT 0,
  user_id BIGINT NOT NULL,
  menu_code VARCHAR(64) NOT NULL,
  click_count INT NOT NULL DEFAULT 0 COMMENT '累计点击次数，持久化',
  sort_no INT NOT NULL DEFAULT 0 COMMENT '用户自定义排序值',
  pinned TINYINT NOT NULL DEFAULT 0 COMMENT '是否置顶 1是',
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (id), UNIQUE KEY uk_user_menu (institution_id, user_id, menu_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='用户常用功能排序与点击计数（V2.0 新增）';

-- ------------------------------------------------------------
-- 4. 批次一：sys_menu 图标扩展、sys_user 折扣率扩展
-- ------------------------------------------------------------
-- 说明：图标来源 1内置图标库 2后台自定义上传；icon_path 存自定义图标文件路径
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='sys_menu' AND COLUMN_NAME='icon_type')=0, 'ALTER TABLE sys_menu ADD COLUMN icon_type TINYINT NOT NULL DEFAULT 1', 'SELECT 1');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='sys_menu' AND COLUMN_NAME='icon_path')=0, 'ALTER TABLE sys_menu ADD COLUMN icon_path VARCHAR(255) DEFAULT NULL', 'SELECT 1');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;
-- 说明：个人最大折扣率(%)，如 85.00 表示最低可打 85 折；审批层级 1管理员 2主任 3护士长
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='sys_user' AND COLUMN_NAME='max_discount_rate')=0, 'ALTER TABLE sys_user ADD COLUMN max_discount_rate DECIMAL(5,2) NOT NULL DEFAULT 100.00', 'SELECT 1');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='sys_user' AND COLUMN_NAME='max_discount_approve_level')=0, 'ALTER TABLE sys_user ADD COLUMN max_discount_approve_level TINYINT NOT NULL DEFAULT 1', 'SELECT 1');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;
-- 说明：工号，写入操作日志
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='sys_user' AND COLUMN_NAME='job_no')=0, 'ALTER TABLE sys_user ADD COLUMN job_no VARCHAR(32) DEFAULT NULL', 'SELECT 1');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

-- ------------------------------------------------------------
-- 5. 批次一：全量操作日志 sys_oper_log
--    含 user_id/user_name/job_no/module/page_code/button_code/action/
--    request_uri/request_param/ip/user_agent/result_code/cost_ms/trace_id/created_at
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS sys_oper_log (
  id BIGINT NOT NULL COMMENT '雪花ID',
  institution_id BIGINT NOT NULL DEFAULT 0,
  user_id BIGINT DEFAULT NULL,
  user_name VARCHAR(64) DEFAULT NULL,
  job_no VARCHAR(32) DEFAULT NULL COMMENT '工号',
  module VARCHAR(64) DEFAULT NULL COMMENT '业务模块',
  page_code VARCHAR(64) DEFAULT NULL COMMENT '界面标识',
  button_code VARCHAR(64) DEFAULT NULL COMMENT '按钮标识',
  action VARCHAR(128) DEFAULT NULL COMMENT '操作描述',
  request_uri VARCHAR(255) DEFAULT NULL,
  request_param TEXT DEFAULT NULL,
  ip VARCHAR(64) DEFAULT NULL,
  user_agent VARCHAR(255) DEFAULT NULL,
  result_code VARCHAR(16) DEFAULT '0' COMMENT '0成功 其他失败',
  cost_ms INT DEFAULT 0,
  trace_id VARCHAR(64) DEFAULT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  KEY idx_page_button (page_code, button_code), KEY idx_user (user_id), KEY idx_created (created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='全量操作日志（V2.0 新增，可按界面与按钮检索）';

-- 兼容 V1.0 的 sys_audit_log：补足页面、按钮、工号字段
-- 说明：依次补充工号、界面标识、按钮标识、链路追踪ID、耗时毫秒
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='sys_audit_log' AND COLUMN_NAME='job_no')=0, 'ALTER TABLE sys_audit_log ADD COLUMN job_no VARCHAR(32) DEFAULT NULL', 'SELECT 1');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='sys_audit_log' AND COLUMN_NAME='page_code')=0, 'ALTER TABLE sys_audit_log ADD COLUMN page_code VARCHAR(64) DEFAULT NULL', 'SELECT 1');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='sys_audit_log' AND COLUMN_NAME='button_code')=0, 'ALTER TABLE sys_audit_log ADD COLUMN button_code VARCHAR(64) DEFAULT NULL', 'SELECT 1');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='sys_audit_log' AND COLUMN_NAME='trace_id')=0, 'ALTER TABLE sys_audit_log ADD COLUMN trace_id VARCHAR(64) DEFAULT NULL', 'SELECT 1');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='sys_audit_log' AND COLUMN_NAME='cost_ms')=0, 'ALTER TABLE sys_audit_log ADD COLUMN cost_ms INT DEFAULT 0', 'SELECT 1');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

-- ------------------------------------------------------------
-- 6. 批次一：折扣审批表 sys_discount_apply
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS sys_discount_apply (
  id BIGINT NOT NULL COMMENT '雪花ID',
  institution_id BIGINT NOT NULL DEFAULT 0,
  apply_user_id BIGINT NOT NULL,
  apply_user_name VARCHAR(64) DEFAULT NULL,
  visit_no VARCHAR(64) NOT NULL COMMENT '体检号',
  original_amount DECIMAL(12,2) NOT NULL COMMENT '原价',
  apply_discount DECIMAL(5,2) NOT NULL COMMENT '申请折扣率(%)',
  apply_amount DECIMAL(12,2) NOT NULL COMMENT '申请实付金额',
  apply_reason VARCHAR(512) DEFAULT NULL COMMENT '申请理由',
  approver_id BIGINT DEFAULT NULL COMMENT '审批人',
  approver_name VARCHAR(64) DEFAULT NULL,
  approve_status TINYINT NOT NULL DEFAULT 0 COMMENT '0待审批 1通过 2拒绝',
  approve_opinion VARCHAR(512) DEFAULT NULL,
  approve_time DATETIME DEFAULT NULL,
  created_by BIGINT NOT NULL DEFAULT 0, created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_by BIGINT DEFAULT NULL, updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  is_deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id), KEY idx_visit (visit_no), KEY idx_status (approve_status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='折扣审批单（V2.0 新增）';

-- ------------------------------------------------------------
-- 7. 批次二：登记后追加组合项目 exam_add_item
--    仅对本次体检订单生效，不修改套餐模板；含是否参与结算打折标记
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS exam_add_item (
  id BIGINT NOT NULL COMMENT '雪花ID',
  institution_id BIGINT NOT NULL DEFAULT 0,
  visit_no VARCHAR(64) NOT NULL COMMENT '体检号，仅本次订单生效',
  item_id BIGINT NOT NULL COMMENT '项目/组合项目ID',
  item_name VARCHAR(128) NOT NULL,
  item_type TINYINT NOT NULL DEFAULT 1 COMMENT '1单项 2组合项目',
  price DECIMAL(12,2) NOT NULL DEFAULT 0.00,
  join_discount TINYINT NOT NULL DEFAULT 1 COMMENT '是否参与结算打折 1是 0否',
  oper_user_id BIGINT DEFAULT NULL COMMENT '操作人',
  oper_user_name VARCHAR(64) DEFAULT NULL,
  oper_ip VARCHAR(64) DEFAULT NULL,
  page_code VARCHAR(64) DEFAULT NULL COMMENT '界面标识',
  button_code VARCHAR(64) DEFAULT NULL COMMENT '按钮标识',
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  is_deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id), KEY idx_visit (visit_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='登记后追加项目（V2.0 新增）';

-- ------------------------------------------------------------
-- 8. 批次二：结算单与结算明细
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS exam_settlement (
  id BIGINT NOT NULL COMMENT '雪花ID',
  institution_id BIGINT NOT NULL DEFAULT 0,
  settlement_no VARCHAR(64) NOT NULL COMMENT '结算单号',
  visit_no VARCHAR(64) NOT NULL,
  exam_type VARCHAR(64) DEFAULT NULL COMMENT '体检类型',
  original_amount DECIMAL(12,2) NOT NULL DEFAULT 0.00 COMMENT '原价合计',
  discount_mode TINYINT NOT NULL DEFAULT 0 COMMENT '0无折扣 1单项折扣 2整体折扣',
  overall_discount DECIMAL(5,2) DEFAULT NULL COMMENT '整体折扣率(%)',
  discount_amount DECIMAL(12,2) NOT NULL DEFAULT 0.00 COMMENT '优惠金额',
  payable_amount DECIMAL(12,2) NOT NULL DEFAULT 0.00 COMMENT '应收',
  paid_amount DECIMAL(12,2) NOT NULL DEFAULT 0.00 COMMENT '实收',
  change_amount DECIMAL(12,2) NOT NULL DEFAULT 0.00 COMMENT '找零',
  pay_method VARCHAR(32) DEFAULT NULL COMMENT 'cash/wechat/alipay/card',
  status TINYINT NOT NULL DEFAULT 1 COMMENT '1已结算 2已作废',
  apply_id BIGINT DEFAULT NULL COMMENT '关联折扣审批单',
  oper_user_id BIGINT DEFAULT NULL, oper_user_name VARCHAR(64) DEFAULT NULL, oper_ip VARCHAR(64) DEFAULT NULL,
  page_code VARCHAR(64) DEFAULT NULL, button_code VARCHAR(64) DEFAULT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  is_deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id), UNIQUE KEY uk_settlement_no (settlement_no), KEY idx_visit (visit_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='结算单（V2.0 新增）';

CREATE TABLE IF NOT EXISTS exam_settlement_item (
  id BIGINT NOT NULL COMMENT '雪花ID',
  settlement_id BIGINT NOT NULL,
  item_id BIGINT NOT NULL,
  item_name VARCHAR(128) NOT NULL,
  price DECIMAL(12,2) NOT NULL DEFAULT 0.00 COMMENT '原价',
  item_discount DECIMAL(5,2) DEFAULT NULL COMMENT '单项折扣率(%)',
  discount_price DECIMAL(12,2) NOT NULL DEFAULT 0.00 COMMENT '折后价',
  join_discount TINYINT NOT NULL DEFAULT 1 COMMENT '是否参与整体打折',
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id), KEY idx_settlement (settlement_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='结算明细（V2.0 新增）';

-- ------------------------------------------------------------
-- 9. 批次二：团体客户与团体合同（原「企业客户」更名，保留 ent_company 兼容）
--    一个团体可有多份合同；状态：启用/冻结/作废
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS grp_contract (
  id BIGINT NOT NULL COMMENT '雪花ID',
  institution_id BIGINT NOT NULL DEFAULT 0,
  company_id BIGINT NOT NULL COMMENT '团体客户ID，沿用 ent_company.id 保持兼容',
  contract_no VARCHAR(64) NOT NULL COMMENT '合同编号',
  contract_name VARCHAR(128) NOT NULL,
  start_date DATE NOT NULL COMMENT '有效期起',
  end_date DATE NOT NULL COMMENT '有效期止',
  status TINYINT NOT NULL DEFAULT 1 COMMENT '1启用 2冻结 3作废',
  exam_type VARCHAR(64) DEFAULT NULL COMMENT '关联体检类型',
  remark VARCHAR(512) DEFAULT NULL,
  created_by BIGINT NOT NULL DEFAULT 0, created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_by BIGINT DEFAULT NULL, updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  is_deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id), UNIQUE KEY uk_contract_no (contract_no), KEY idx_company (company_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='团体合同（V2.0 新增，一团体多合同）';

CREATE TABLE IF NOT EXISTS grp_contract_package (
  id BIGINT NOT NULL COMMENT '雪花ID',
  contract_id BIGINT NOT NULL,
  package_id BIGINT NOT NULL,
  package_name VARCHAR(128) NOT NULL COMMENT '合同套餐名称，名单匹配以此为准',
  exam_type VARCHAR(64) DEFAULT NULL,
  price DECIMAL(12,2) DEFAULT 0.00,
  share_scope TINYINT NOT NULL DEFAULT 2 COMMENT '1分院独享 2全院共享',
  campus_id BIGINT DEFAULT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  is_deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id), KEY idx_contract (contract_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='团体合同套餐（V2.0 新增）';

CREATE TABLE IF NOT EXISTS grp_roster (
  id BIGINT NOT NULL COMMENT '雪花ID',
  contract_id BIGINT NOT NULL,
  name VARCHAR(64) NOT NULL,
  id_card_hash VARCHAR(128) NOT NULL COMMENT '证件号哈希，用于档案复用',
  phone VARCHAR(32) DEFAULT NULL,
  dept_name VARCHAR(128) DEFAULT NULL,
  archive_no VARCHAR(64) DEFAULT NULL COMMENT '已存在档案直接复用',
  package_name VARCHAR(128) DEFAULT NULL COMMENT '名单中的套餐名称',
  matched_package_id BIGINT DEFAULT NULL,
  match_status TINYINT NOT NULL DEFAULT 0 COMMENT '0待匹配 1名称完全一致自动分配 2手工配对 3待配对',
  match_user_id BIGINT DEFAULT NULL COMMENT '手工配对人',
  match_user_name VARCHAR(64) DEFAULT NULL,
  match_time DATETIME DEFAULT NULL COMMENT '配对时间',
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  is_deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id), KEY idx_contract (contract_id), KEY idx_card (id_card_hash)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='团体名单与套餐配对（V2.0 新增）';

-- ------------------------------------------------------------
-- 10. 批次二：体检类型关联与报告模板按类型匹配
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS exam_type_ref (
  id BIGINT NOT NULL COMMENT '雪花ID',
  biz_type TINYINT NOT NULL COMMENT '1登记 2套餐 3团体合同 4报告模板',
  biz_id VARCHAR(64) NOT NULL COMMENT '业务ID或体检号',
  exam_type VARCHAR(64) NOT NULL COMMENT '体检类型编码',
  ext_json JSON DEFAULT NULL COMMENT '职业危害因素、发证标记等扩展项',
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id), KEY idx_biz (biz_type, biz_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='体检类型关联（V2.0 新增）';

CREATE TABLE IF NOT EXISTS report_template_ref (
  id BIGINT NOT NULL AUTO_INCREMENT,
  exam_type VARCHAR(64) NOT NULL COMMENT '体检类型编码',
  template_id VARCHAR(64) NOT NULL COMMENT '报告模板ID',
  template_version VARCHAR(32) NOT NULL COMMENT '模板版本',
  campus_id BIGINT DEFAULT NULL,
  status TINYINT NOT NULL DEFAULT 1,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id), UNIQUE KEY uk_type (exam_type, template_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='报告模板按体检类型匹配（V2.0 新增）';

-- ------------------------------------------------------------
-- 11. 批次二：知识库维护二级菜单三页数据（按院区权限过滤）
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS kb_exam_item (
  id BIGINT NOT NULL COMMENT '雪花ID',
  institution_id BIGINT NOT NULL DEFAULT 0,
  campus_id BIGINT DEFAULT NULL,
  item_code VARCHAR(64) NOT NULL,
  item_name VARCHAR(128) NOT NULL,
  exam_type VARCHAR(64) DEFAULT NULL,
  share_scope TINYINT NOT NULL DEFAULT 2 COMMENT '1分院独享 2全院共享',
  price DECIMAL(12,2) DEFAULT 0.00,
  status TINYINT NOT NULL DEFAULT 1,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  is_deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id), KEY idx_campus (institution_id, campus_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='知识库维护-体检项目（V2.0 新增）';

CREATE TABLE IF NOT EXISTS kb_combo_item (
  id BIGINT NOT NULL COMMENT '雪花ID',
  institution_id BIGINT NOT NULL DEFAULT 0,
  campus_id BIGINT DEFAULT NULL,
  combo_code VARCHAR(64) NOT NULL,
  combo_name VARCHAR(128) NOT NULL,
  item_codes JSON DEFAULT NULL COMMENT '包含的体检项目编码',
  share_scope TINYINT NOT NULL DEFAULT 2,
  status TINYINT NOT NULL DEFAULT 1,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  is_deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id), KEY idx_campus (institution_id, campus_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='知识库维护-组合项目（V2.0 新增）';

CREATE TABLE IF NOT EXISTS kb_package (
  id BIGINT NOT NULL COMMENT '雪花ID',
  institution_id BIGINT NOT NULL DEFAULT 0,
  campus_id BIGINT DEFAULT NULL,
  package_code VARCHAR(64) NOT NULL,
  package_name VARCHAR(128) NOT NULL,
  exam_type VARCHAR(64) DEFAULT NULL,
  combo_codes JSON DEFAULT NULL,
  share_scope TINYINT NOT NULL DEFAULT 2 COMMENT '沿用分院独享/全院共享配置',
  price DECIMAL(12,2) DEFAULT 0.00,
  status TINYINT NOT NULL DEFAULT 1,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  is_deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id), KEY idx_campus (institution_id, campus_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='知识库维护-套餐维护（V2.0 新增）';

-- ------------------------------------------------------------
-- 12. 批次二：表格列头筛选配置与用户条件记忆、菜单折叠配置
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS sys_table_filter (
  id BIGINT NOT NULL AUTO_INCREMENT,
  institution_id BIGINT NOT NULL DEFAULT 0,
  page_code VARCHAR(64) NOT NULL COMMENT '界面标识',
  column_prop VARCHAR(64) NOT NULL COMMENT '列字段',
  filter_disabled TINYINT NOT NULL DEFAULT 0 COMMENT '1禁用筛选（操作列、序号列默认禁用）',
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id), UNIQUE KEY uk_page_col (institution_id, page_code, column_prop)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='列筛选禁用配置（V2.0 新增）';

CREATE TABLE IF NOT EXISTS sys_table_filter_memory (
  id BIGINT NOT NULL AUTO_INCREMENT,
  institution_id BIGINT NOT NULL DEFAULT 0,
  user_id BIGINT NOT NULL,
  page_code VARCHAR(64) NOT NULL,
  conditions JSON DEFAULT NULL COMMENT '按用户与页面维度保存的筛选条件',
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (id), UNIQUE KEY uk_user_page (institution_id, user_id, page_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='列筛选条件记忆（V2.0 新增）';

CREATE TABLE IF NOT EXISTS sys_menu_config (
  id BIGINT NOT NULL AUTO_INCREMENT,
  institution_id BIGINT NOT NULL DEFAULT 0,
  user_id BIGINT NOT NULL DEFAULT 0 COMMENT '0表示全局菜单配置',
  config_key VARCHAR(64) NOT NULL COMMENT 'collapse_state / custom_icon_xxx',
  config_value TEXT DEFAULT NULL,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (id), UNIQUE KEY uk_user_key (institution_id, user_id, config_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='菜单折叠状态与自定义图标配置（V2.0 新增）';

-- ------------------------------------------------------------
-- 13. 初始数据：六个内置系统参数（幂等）
-- ------------------------------------------------------------
INSERT INTO sys_param (institution_id, param_key, param_value, param_type, default_value, overridable, group_code, param_name, remark) VALUES
(0, 'register.required.fields', 'name,idCard,phone,gender,birthday', 4, 'name,idCard,phone,gender,birthday', 1, 'register', '现场登记必填字段集合', '逗号分隔的字段编码，登记页动态渲染星号与校验规则'),
(0, 'table.filter.remember',   'true',  3, 'true',  1, 'table',   '列表筛选条件是否记忆', '开启时刷新与重新进入页面保留列头筛选条件'),
(0, 'menu.collapse.persist',   'local', 5, 'local', 1, 'menu',    '菜单折叠记忆策略',     'local 浏览器本地 / account 账号存储'),
(0, 'report.pdf.mode',         'online',5, 'online',1, 'report',  '报告下载模式',         'online 实时生成 / pre 预生成'),
(0, 'print.mode',              'local', 5, 'local', 1, 'kiosk',   '自助机打印模式',       'local 前端打印 / server 后端下发'),
(0, 'discount.personal.max',   '85.00', 2, '85.00', 1, 'settle',  '个人最大折扣率默认值(%)','实际折扣超过该值时生成折扣审批单'),
(0, 'tab.close.confirm',       'false', 3, 'false', 1, 'ui',      '关闭标签页是否提示',   'false 点关闭直接关标签（默认）/ true 每次关闭前弹窗确认')
ON DUPLICATE KEY UPDATE param_name = VALUES(param_name), default_value = VALUES(default_value), remark = VALUES(remark);

-- ------------------------------------------------------------
-- 13.1 初始数据：导检单打印参数（幂等；只补名称与默认值，不覆盖现场已改的值）
--     咨询电话 print.center.tel、重要提示 print.guide.tip、报告二维码 print.guide.qrcode
-- ------------------------------------------------------------
INSERT INTO sys_param (institution_id, param_key, param_value, param_type, default_value, overridable, group_code, param_name, remark) VALUES
(0, 'print.guide.engine', 'JIMU', 5, 'JIMU', 1, 'print', '导检单打印方式', 'JIMU 积木报表 / ITEXT 后端 iText PDF 模板 / HTML 前端本地模板'),
(0, 'print.guide.layout', 'STD',  5, 'STD',  1, 'print', '导检单版式',     'STD 标准表格 / ZONE 分区勾选 / TIMELINE 时段行程 / COMPACT 双栏紧凑 / CARD 卡片清单 / CUSTOM 自定义设计稿'),
(0, 'print.center.name',   '阳光健康体检中心', 1, '阳光健康体检中心', 1, 'print', '体检中心名称', '导检单、行程单、核对单抬头与页脚统一读取该名称'),
(0, 'print.center.nameEn', '', 1, '', 1, 'print', '体检中心英文名', '打印在中文名称下方的英文副标题，留空则不打印该行'),
(0, 'print.center.addr',   'XX 市 XX 区 XX 路 88 号', 1, 'XX 市 XX 区 XX 路 88 号', 1, 'print', '体检中心地址', '导检单页脚「地址」栏'),
(0, 'print.center.tel',    '400-800-1200', 1, '400-800-1200', 1, 'print', '体检中心咨询电话', '导检单、行程单、核对单页脚「咨询电话」栏统一读取该号码'),
(0, 'print.guide.tip',     '空腹项目（抽血、腹部彩超）请于 10:00 前完成，检查前禁食 8~12 小时；腹部彩超需憋尿，检查前 30 分钟饮水约 500ml；全部完成后将本单交回导检台。', 1, '', 1, 'print', '导检单重要提示', '导检单项目区上方的「重要提示」整段文案，五套版式共用；留空则按版式内置默认提示输出'),
(0, 'print.guide.qrcode',  '', 1, '', 1, 'print', '导检单报告二维码图片', '页脚「扫码查报告」二维码：参数中心上传图片即保存为 base64 data URL；留空则按体检号自动生成'),
(0, 'print.printer.name',  '', 1, '', 1, 'print', '出纸打印机名称', '填写本机打印机名称即真实送纸（DEFAULT=系统默认打印机）；留空走虚拟打印机'),
(0, 'print.pdf.dir',       'D:/hms-print', 1, 'D:/hms-print', 1, 'print', '虚拟打印目录（PDF 落地）', '未配置打印机时，PDF 按「单据-体检号-时间.pdf」存到该目录')
ON DUPLICATE KEY UPDATE param_name = VALUES(param_name), default_value = VALUES(default_value), remark = VALUES(remark);

-- ------------------------------------------------------------
-- 14. 初始数据：体检类型字典四类 + 扩展项（幂等）
-- ------------------------------------------------------------
INSERT INTO sys_dict (institution_id, dict_code, dict_name, remark) VALUES
(0, 'exam_type', '体检类型', '健康体检、职业病、健康证、学生体检；登记/套餐/团体合同/报告模板均关联')
ON DUPLICATE KEY UPDATE dict_name = VALUES(dict_name);

INSERT INTO sys_dict_item (dict_id, item_code, item_name, item_value, ext_json, sort_no)
SELECT d.id, x.item_code, x.item_name, x.item_value, x.ext_json, x.sort_no
FROM sys_dict d JOIN (
  SELECT 'HEALTH'   AS item_code, '健康体检'   AS item_name, '1' AS item_value, NULL AS ext_json, 1 AS sort_no UNION ALL
  SELECT 'OCCUP',  '职业病体检', '2', JSON_OBJECT('hazardFactors', JSON_ARRAY('粉尘','噪声','化学毒物','放射线'), 'certificateMark', 0), 2 UNION ALL
  SELECT 'CERT',   '健康证体检', '3', JSON_OBJECT('hazardFactors', JSON_ARRAY(), 'certificateMark', 1, 'validMonths', 12), 3 UNION ALL
  SELECT 'STUDENT','学生体检',   '4', NULL, 4
) x ON d.dict_code = 'exam_type' AND d.institution_id = 0
WHERE NOT EXISTS (SELECT 1 FROM sys_dict_item i WHERE i.dict_id = d.id AND i.item_code = x.item_code);

-- ------------------------------------------------------------
-- 15. 初始数据：报告模板按体检类型联动（幂等）
-- ------------------------------------------------------------
INSERT INTO report_template_ref (exam_type, template_id, template_version) VALUES
('HEALTH','TPL-HEALTH','v1.0'), ('OCCUP','TPL-OCCUP','v1.0'),
('CERT','TPL-CERT','v1.0'), ('STUDENT','TPL-STUDENT','v1.0')
ON DUPLICATE KEY UPDATE template_version = VALUES(template_version);

-- ------------------------------------------------------------
-- 16. 初始数据：知识库维护三页演示数据（幂等）
-- ------------------------------------------------------------
INSERT INTO kb_exam_item (id, institution_id, campus_id, item_code, item_name, exam_type, share_scope, price) VALUES
(9001, 1000000000000000001, NULL, 'ITEM-001', '血常规', 'HEALTH', 2, 25.00),
(9002, 1000000000000000001, NULL, 'ITEM-002', '肝功能五项', 'HEALTH', 2, 60.00),
(9003, 1000000000000000001, NULL, 'ITEM-003', '胸部DR', 'OCCUP', 1, 90.00),
(9004, 1000000000000000001, NULL, 'ITEM-004', '纯音测听', 'OCCUP', 1, 45.00),
(9005, 1000000000000000001, NULL, 'ITEM-005', '内科查体', 'CERT', 2, 20.00)
ON DUPLICATE KEY UPDATE item_name = VALUES(item_name);

INSERT INTO kb_combo_item (id, institution_id, campus_id, combo_code, combo_name, item_codes, share_scope) VALUES
(9101, 1000000000000000001, NULL, 'COMBO-001', '基础检验组合', JSON_ARRAY('ITEM-001','ITEM-002'), 2),
(9102, 1000000000000000001, NULL, 'COMBO-002', '职业危害筛查组合', JSON_ARRAY('ITEM-003','ITEM-004'), 1)
ON DUPLICATE KEY UPDATE combo_name = VALUES(combo_name);

INSERT INTO kb_package (id, institution_id, campus_id, package_code, package_name, exam_type, combo_codes, share_scope, price) VALUES
(9201, 1000000000000000001, NULL, 'PKG-001', '入职体检套餐', 'HEALTH', JSON_ARRAY('COMBO-001'), 2, 280.00),
(9202, 1000000000000000001, NULL, 'PKG-002', '职业健康检查套餐', 'OCCUP', JSON_ARRAY('COMBO-002'), 1, 460.00),
(9203, 1000000000000000001, NULL, 'PKG-003', '健康证办理套餐', 'CERT', JSON_ARRAY(), 2, 120.00)
ON DUPLICATE KEY UPDATE package_name = VALUES(package_name);

-- ------------------------------------------------------------
-- 17. 初始数据：团体合同演示数据（幂等）
-- ------------------------------------------------------------
INSERT INTO grp_contract (id, institution_id, company_id, contract_no, contract_name, start_date, end_date, status, exam_type) VALUES
(9301, 1000000000000000001, 1000000000000000101, 'HT-2026-001', '2026年度员工健康体检合同', '2026-01-01', '2026-12-31', 1, 'HEALTH'),
(9302, 1000000000000000001, 1000000000000000101, 'HT-2026-002', '2026年度职业健康检查合同', '2026-03-01', '2026-09-30', 1, 'OCCUP'),
(9303, 1000000000000000001, 1000000000000000102, 'HT-2025-018', '2025年度学生体检合同', '2025-09-01', '2025-12-31', 3, 'STUDENT')
ON DUPLICATE KEY UPDATE contract_name = VALUES(contract_name);

INSERT INTO grp_contract_package (id, contract_id, package_id, package_name, exam_type, price, share_scope) VALUES
(9401, 9301, 9201, '入职体检套餐', 'HEALTH', 280.00, 2),
(9402, 9301, 9203, '健康证办理套餐', 'CERT', 120.00, 2),
(9403, 9302, 9202, '职业健康检查套餐', 'OCCUP', 460.00, 1)
ON DUPLICATE KEY UPDATE package_name = VALUES(package_name);

-- ------------------------------------------------------------
-- 18. 初始数据：列筛选禁用配置（操作列、序号列默认禁用）
-- ------------------------------------------------------------
INSERT INTO sys_table_filter (institution_id, page_code, column_prop, filter_disabled) VALUES
(0, '*', 'selection', 1), (0, '*', 'index', 1), (0, '*', 'actions', 1)
ON DUPLICATE KEY UPDATE filter_disabled = 1;

-- ------------------------------------------------------------
-- 19. 更名：注释与菜单文案（V1.0 中「企业客户」统一改为「团体客户」）
--     表名 ent_company 与接口路径 /enterprise/* 保留兼容，仅注释与文案更名
-- ------------------------------------------------------------
ALTER TABLE ent_company COMMENT = '团体客户（原企业客户，V2.0 更名，表名保留兼容）';
UPDATE sys_menu SET menu_name = '团体客户' WHERE menu_code = 'ent:employee' AND menu_name = '企业员工';
UPDATE sys_menu SET menu_name = '团体员工数据导出' WHERE menu_code = 'ent:employee:export' AND menu_name = '员工数据导出';

-- 新增 V2.0 菜单项（父菜单「知识库维护」与二级三页等）
INSERT INTO sys_menu (id, parent_id, menu_code, menu_name, menu_type, sort_no, icon) VALUES
(21, 0,  'grp:contract',      '团体合同',   1, 9,  'Tickets'),
(22, 21, 'grp:contract:list', '合同列表',   2, 1,  'Document'),
(23, 0,  'exam:settle',       '登记结算',   1, 10, 'Money'),
(24, 23, 'exam:settle:save',  '结算与作废', 2, 1,  'Wallet'),
(25, 0,  'kb:maintain',       '知识库维护', 1, 11, 'Collection'),
(26, 25, 'kb:item',           '体检项目',   2, 1,  'FirstAidKit'),
(27, 25, 'kb:combo',          '组合项目',   2, 2,  'Grid'),
(28, 25, 'kb:package',        '套餐维护',   2, 3,  'Box'),
(29, 0,  'sys:examtype',      '体检类型',   1, 12, 'CollectionTag'),
(30, 0,  'sys:operlog',       '操作日志',   1, 13, 'Tickets'),
(31, 0,  'exam:onsite',       '现场登记',   1, 14, 'EditPen')
ON DUPLICATE KEY UPDATE menu_name = VALUES(menu_name), icon = VALUES(icon);

SET FOREIGN_KEY_CHECKS = 1;
-- ============================================================
-- V2.0 增量升级脚本结束
-- ============================================================

-- ============================================================
-- 14. 组合项目快照编码归一（2026-12-22）
--   现象：部分登记通道把 pe_combo.id（如 33）写进 pe_order_item.source_id，
--         而组合明细表 pe_combo_item.combo_code 只认标准编码（ZH000033），
--         导致「组合项目下扫不出体检项目」「科室体检右栏无项目」。
--   处理：按「id 命中 + 组合名称一致」双重校验回写成标准编码，再清掉按数字编码
--         物化出来的空壳工作项（仅当尚无录入结果时），下次进入科室体检会自动重建。
-- ============================================================
UPDATE pe_order_item oi
  JOIN pe_combo pc ON pc.id = CAST(oi.source_id AS UNSIGNED) AND pc.combo_name = oi.name_snapshot
   SET oi.source_id = pc.combo_code
 WHERE oi.item_type = '2' AND oi.source_id REGEXP '^[0-9]+$';

DELETE di FROM pe_dept_combo_item di
  JOIN pe_dept_combo dc ON dc.id = di.combo_id
 WHERE dc.combo_code REGEXP '^[0-9]+$' AND IFNULL(dc.done_count, 0) = 0
   AND (di.result_value IS NULL OR TRIM(di.result_value) = '');

DELETE FROM pe_dept_combo
 WHERE combo_code REGEXP '^[0-9]+$' AND IFNULL(done_count, 0) = 0;


-- ------------------------------------------------------------
-- 15. 组合项目快照「小项乱/重复/缺失」治理（2026-12-22）
--     背景：科室体检页曾出现「同一组合里 5 条同名『其他』」「组合下只有 6 项、模板 9 项」
--     根因：① 物化 SQL 用 item_name 直接 LEFT JOIN pe_exam_item，主数据存在 203 组同名
--              项目（如「其他」5 条），一行快照被放大成多行；
--           ② pe_order_item_sub 在登记时只下传了部分小项；
--           ③ 按名称匹配导致编码错位（甲胎蛋白 492/493 都写成 492）。
--     程序侧已改为「一条模板项 = 一条快照行，按 item_code 判重」，以下为历史数据清理，
--     可重复执行（先备份、只删同名同序号重复行、只补模板里缺失的编码）。
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS pe_dept_combo_item_bak_20261222 AS SELECT * FROM pe_dept_combo_item;

-- 15.1 删除同名同序号重复行：保留「编码属于该组合模板」→「已有结果」→「id 最小」的一条
DELETE FROM pe_dept_combo_item WHERE id IN (
  SELECT id FROM (
    SELECT id, ROW_NUMBER() OVER (
      PARTITION BY combo_id, sort_no, item_name
      ORDER BY in_tpl DESC, has_val DESC, id) AS rn
    FROM (
      SELECT dci.id, dci.combo_id, dci.sort_no, dci.item_name,
        (SELECT COUNT(*) FROM pe_combo_item ci JOIN pe_dept_combo dc ON dc.combo_code = ci.combo_code
          WHERE dc.id = dci.combo_id AND ci.item_code = dci.item_code) AS in_tpl,
        CASE WHEN IFNULL(TRIM(dci.result_value), '') = '' THEN 0 ELSE 1 END AS has_val
      FROM pe_dept_combo_item dci) a) b
 WHERE rn > 1;

-- 15.2 按名称回填错位编码：同一组合里同名多条时按 sort_no 顺序对齐模板里的同名编码
UPDATE pe_dept_combo_item d JOIN (
  SELECT s.id, t.item_code FROM (
    SELECT dci.id, dc.combo_code, dci.item_name,
           ROW_NUMBER() OVER (PARTITION BY dci.combo_id, dci.item_name ORDER BY dci.sort_no, dci.id) rn
    FROM pe_dept_combo_item dci JOIN pe_dept_combo dc ON dc.id = dci.combo_id) s
  JOIN (
    SELECT ci.combo_code, i.item_name, ci.item_code,
           ROW_NUMBER() OVER (PARTITION BY ci.combo_code, i.item_name ORDER BY ci.sort_no) rn
    FROM pe_combo_item ci JOIN pe_exam_item i ON i.item_code = ci.item_code) t
    ON t.combo_code = s.combo_code AND t.item_name = s.item_name AND t.rn = s.rn) x
  ON x.id = d.id
   SET d.item_code = x.item_code
 WHERE IFNULL(d.item_code, '') <> x.item_code;

-- 15.3 用组合模板补齐缺失小项（按 item_code 判重，sort_no 与快照同为 10/20/… 量级）
INSERT INTO pe_dept_combo_item (combo_id, visit_no, dept_name, item_code, item_name, unit, ref_range, templates, sort_no)
SELECT dc.id, dc.visit_no, dc.dept_name, ci.item_code, i.item_name, i.unit, i.ref_range,
       CONCAT(IFNULL(i.default_result, ''), '|正常范围'), ci.sort_no * 10
  FROM pe_dept_combo dc
  JOIN pe_combo_item ci ON ci.combo_code = dc.combo_code
  LEFT JOIN pe_exam_item i ON i.item_code = ci.item_code
 WHERE NOT EXISTS (SELECT 1 FROM pe_dept_combo_item d WHERE d.combo_id = dc.id AND d.item_code = ci.item_code);

-- 15.4 回写组合项数与已录数
UPDATE pe_dept_combo dc
  JOIN (SELECT combo_id, COUNT(*) AS c,
               SUM(CASE WHEN IFNULL(TRIM(result_value), '') = '' THEN 0 ELSE 1 END) AS d
          FROM pe_dept_combo_item GROUP BY combo_id) x ON x.combo_id = dc.id
   SET dc.item_count = x.c, dc.done_count = x.d;

-- 15.5 主数据遗留：pe_exam_item 仍有 203 组同名不同编码的体检项目（如「其他」5 条），
--      程序已按「模板内编码 > 同科室 > 编码最小」唯一择优，主数据重命名需业务确认后单独处理。

-- 16. 表格列设置（按操作人员记忆显示列与列顺序）
CREATE TABLE IF NOT EXISTS sys_table_column_pref (
  id bigint NOT NULL AUTO_INCREMENT,
  institution_id bigint NOT NULL DEFAULT '0',
  user_id bigint NOT NULL,
  page_code varchar(128) NOT NULL COMMENT '表格存储键（前端 ProTable storageKey）',
  columns_json json DEFAULT NULL COMMENT '列设置：{visible:{prop:bool}, order:[prop]}',
  updated_at datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_user_page (institution_id, user_id, page_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='表格列设置（按操作人员记忆，V6 新增）';
