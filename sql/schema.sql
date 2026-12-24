-- ============================================================
-- 体检中心健康管理系统 全量 DDL
-- MySQL 8.0 / utf8mb4 / InnoDB
-- 主键策略：业务表雪花ID(BIGINT)，配置字典类 AUTO_INCREMENT
-- 所有删除逻辑删除，禁止物理删除，禁止外键约束
-- ============================================================

SET NAMES utf8mb4;
SET FOREIGN_KEY_CHECKS = 0;

-- 4.1 机构与院区
CREATE TABLE IF NOT EXISTS org_institution (
  id BIGINT NOT NULL COMMENT '机构ID',
  inst_code VARCHAR(32) NOT NULL COMMENT '机构编码',
  inst_name VARCHAR(128) NOT NULL COMMENT '机构名称',
  inst_type TINYINT NOT NULL COMMENT '1公立医院 2私立医院 3独立体检中心',
  contact_phone VARCHAR(32) DEFAULT NULL,
  address VARCHAR(255) DEFAULT NULL,
  sms_provider VARCHAR(32) DEFAULT NULL COMMENT '短信服务商',
  sms_config JSON DEFAULT NULL COMMENT '短信通道配置，加密存储',
  face_verify_enable TINYINT NOT NULL DEFAULT 0 COMMENT '人脸核验总开关',
  alert_switch TINYINT NOT NULL DEFAULT 0 COMMENT '告警总开关 0关 1开',
  miniapp_face_enable TINYINT NOT NULL DEFAULT 0 COMMENT '小程序报告查看是否需人脸核验',
  status TINYINT NOT NULL DEFAULT 1 COMMENT '1启用 0停用',
  created_by BIGINT NOT NULL, created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_by BIGINT, updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  is_deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id), UNIQUE KEY uk_inst_code (inst_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='机构表';

CREATE TABLE IF NOT EXISTS org_campus (
  id BIGINT NOT NULL COMMENT '院区ID',
  institution_id BIGINT NOT NULL,
  campus_code TINYINT NOT NULL COMMENT '院区标识：总院0 东院1 西院2，可配置',
  campus_name VARCHAR(64) NOT NULL,
  is_main TINYINT NOT NULL DEFAULT 0 COMMENT '是否总院 1是',
  archive_root TINYINT NOT NULL DEFAULT 0 COMMENT '是否档案总库 1是，仅总院为1',
  queue_config JSON DEFAULT NULL COMMENT '叫号屏与语音配置',
  status TINYINT NOT NULL DEFAULT 1,
  created_by BIGINT NOT NULL, created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_by BIGINT, updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  is_deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_inst_campus (institution_id, campus_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='院区表';

-- 4.2 用户、角色、权限
CREATE TABLE IF NOT EXISTS sys_user (
  id BIGINT NOT NULL,
  institution_id BIGINT NOT NULL,
  campus_id BIGINT DEFAULT NULL COMMENT '所属院区，可为空表示全院',
  username VARCHAR(64) NOT NULL,
  password VARCHAR(128) NOT NULL COMMENT 'BCrypt',
  real_name VARCHAR(64) NOT NULL,
  phone VARCHAR(32) DEFAULT NULL,
  dept_id BIGINT DEFAULT NULL,
  user_type TINYINT NOT NULL COMMENT '1院内 2企业 3客户',
  face_template_id VARCHAR(128) DEFAULT NULL COMMENT '人脸底库ID，可空',
  login_fail_count INT NOT NULL DEFAULT 0,
  lock_until DATETIME DEFAULT NULL,
  status TINYINT NOT NULL DEFAULT 1,
  created_by BIGINT NOT NULL, created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_by BIGINT, updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  is_deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id), UNIQUE KEY uk_username (institution_id, username)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='系统用户';

CREATE TABLE IF NOT EXISTS sys_role (
  id BIGINT NOT NULL AUTO_INCREMENT,
  institution_id BIGINT NOT NULL,
  role_code VARCHAR(64) NOT NULL COMMENT 'ADMIN/FRONT_DESK/DOCTOR/HEALTH_MANAGER/SERVICE/ENT_ADMIN',
  role_name VARCHAR(64) NOT NULL,
  role_type TINYINT NOT NULL COMMENT '1院内 2企业 3客户',
  status TINYINT NOT NULL DEFAULT 1,
  created_by BIGINT NOT NULL, created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_by BIGINT, updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  is_deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id), UNIQUE KEY uk_role_code (institution_id, role_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='角色';

CREATE TABLE IF NOT EXISTS sys_user_role (
  id BIGINT NOT NULL AUTO_INCREMENT, user_id BIGINT NOT NULL, role_id BIGINT NOT NULL,
  PRIMARY KEY (id), UNIQUE KEY uk_user_role (user_id, role_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='用户角色关联';

CREATE TABLE IF NOT EXISTS sys_menu (
  id BIGINT NOT NULL AUTO_INCREMENT,
  parent_id BIGINT NOT NULL DEFAULT 0,
  menu_code VARCHAR(64) NOT NULL COMMENT '权限标识，如 exam:register:add',
  menu_name VARCHAR(64) NOT NULL,
  menu_type TINYINT NOT NULL COMMENT '1目录 2菜单 3按钮',
  path VARCHAR(128) DEFAULT NULL, component VARCHAR(128) DEFAULT NULL, icon VARCHAR(64) DEFAULT NULL,
  sort_no INT NOT NULL DEFAULT 0,
  PRIMARY KEY (id), UNIQUE KEY uk_menu_code (menu_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='菜单与功能权限';

CREATE TABLE IF NOT EXISTS sys_role_menu (
  id BIGINT NOT NULL AUTO_INCREMENT, role_id BIGINT NOT NULL, menu_id BIGINT NOT NULL,
  PRIMARY KEY (id), UNIQUE KEY uk_role_menu (role_id, menu_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='角色功能权限';

CREATE TABLE IF NOT EXISTS sys_user_data_scope (
  id BIGINT NOT NULL AUTO_INCREMENT,
  user_id BIGINT NOT NULL,
  data_level TINYINT NOT NULL COMMENT '1完整查看 2仅项目结果 3不可查看',
  scope_type TINYINT NOT NULL DEFAULT 1 COMMENT '1全院 2指定院区 3指定科室',
  scope_ids VARCHAR(512) DEFAULT NULL COMMENT '院区或科室ID，逗号分隔',
  start_time DATETIME DEFAULT NULL COMMENT '临时授权开始',
  end_time DATETIME DEFAULT NULL COMMENT '临时授权结束，到期自动失效',
  grant_by BIGINT NOT NULL COMMENT '授权人',
  PRIMARY KEY (id), KEY idx_user (user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='人员数据权限';

-- 4.3 客户档案
CREATE TABLE IF NOT EXISTS cust_archive (
  id BIGINT NOT NULL,
  institution_id BIGINT NOT NULL,
  archive_no VARCHAR(32) NOT NULL COMMENT '档案号，全院唯一，仅总院生成',
  name VARCHAR(64) NOT NULL,
  gender TINYINT NOT NULL COMMENT '1男 2女 0未知',
  birthday DATE DEFAULT NULL,
  id_card_no VARCHAR(64) DEFAULT NULL COMMENT '加密存储，另存哈希用于匹配',
  id_card_hash VARCHAR(64) DEFAULT NULL COMMENT 'SHA-256，用于跨院区匹配',
  phone VARCHAR(32) DEFAULT NULL COMMENT '加密存储',
  phone_hash VARCHAR(64) DEFAULT NULL,
  marital_status TINYINT DEFAULT NULL,
  occupation VARCHAR(64) DEFAULT NULL,
  company_id BIGINT DEFAULT NULL COMMENT '所属企业',
  wx_openid VARCHAR(64) DEFAULT NULL COMMENT '小程序openid',
  wx_unionid VARCHAR(64) DEFAULT NULL,
  merge_status TINYINT NOT NULL DEFAULT 0 COMMENT '0正常 1已合并 2重复待处理',
  merged_to_id BIGINT DEFAULT NULL COMMENT '合并目标档案',
  first_visit_at DATETIME DEFAULT NULL COMMENT '首次体检时间',
  created_by BIGINT NOT NULL, created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_by BIGINT, updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  is_deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_archive_no (archive_no),
  UNIQUE KEY uk_id_card_hash (institution_id, id_card_hash),
  KEY idx_name_phone (name, phone_hash)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='客户档案，全院唯一';

-- 4.4 套餐与项目
CREATE TABLE IF NOT EXISTS exam_item (
  id BIGINT NOT NULL AUTO_INCREMENT,
  institution_id BIGINT NOT NULL,
  item_code VARCHAR(32) NOT NULL COMMENT '项目编码，与LIS/PACS对齐',
  item_name VARCHAR(128) NOT NULL,
  item_type TINYINT NOT NULL COMMENT '1检验 2检查 3影像 4一般检查 5问卷',
  result_type TINYINT NOT NULL COMMENT '1数值 2定性 3文本 4影像所见',
  unit VARCHAR(32) DEFAULT NULL COMMENT '标准单位',
  ref_lower DECIMAL(18,4) DEFAULT NULL COMMENT '参考下限',
  ref_upper DECIMAL(18,4) DEFAULT NULL COMMENT '参考上限',
  ref_text VARCHAR(255) DEFAULT NULL COMMENT '参考范围原文',
  gender_limit TINYINT DEFAULT 0 COMMENT '0不限 1男 2女',
  age_lower INT DEFAULT NULL, age_upper INT DEFAULT NULL,
  specimen_type VARCHAR(32) DEFAULT NULL COMMENT '标本类型',
  dept_id BIGINT DEFAULT NULL COMMENT '执行科室',
  status TINYINT NOT NULL DEFAULT 1,
  created_by BIGINT NOT NULL, created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_by BIGINT, updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  is_deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id), UNIQUE KEY uk_item_code (institution_id, item_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='检项字典';

CREATE TABLE IF NOT EXISTS exam_package (
  id BIGINT NOT NULL,
  institution_id BIGINT NOT NULL,
  package_code VARCHAR(32) NOT NULL,
  package_name VARCHAR(128) NOT NULL,
  gender_limit TINYINT NOT NULL DEFAULT 0,
  price DECIMAL(12,2) NOT NULL,
  original_price DECIMAL(12,2) DEFAULT NULL,
  scope_type TINYINT NOT NULL COMMENT '1分院独享 2全院共享',
  campus_ids VARCHAR(512) DEFAULT NULL COMMENT '分院独享时的院区ID列表',
  suitable_crowd VARCHAR(255) DEFAULT NULL,
  description TEXT DEFAULT NULL,
  status TINYINT NOT NULL DEFAULT 1 COMMENT '0下架 1上架',
  created_by BIGINT NOT NULL, created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_by BIGINT, updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  is_deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id), UNIQUE KEY uk_package_code (institution_id, package_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='体检套餐';

CREATE TABLE IF NOT EXISTS exam_package_item (
  id BIGINT NOT NULL AUTO_INCREMENT,
  package_id BIGINT NOT NULL, item_id BIGINT NOT NULL, sort_no INT NOT NULL DEFAULT 0,
  PRIMARY KEY (id), UNIQUE KEY uk_pkg_item (package_id, item_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='套餐项目';

CREATE TABLE IF NOT EXISTS exam_schedule (
  id BIGINT NOT NULL,
  institution_id BIGINT NOT NULL, campus_id BIGINT NOT NULL,
  schedule_date DATE NOT NULL,
  time_slot VARCHAR(16) NOT NULL COMMENT '08:00-08:30',
  capacity INT NOT NULL COMMENT '号源总数',
  used_count INT NOT NULL DEFAULT 0 COMMENT '已用号源',
  status TINYINT NOT NULL DEFAULT 1 COMMENT '0停诊 1开放',
  PRIMARY KEY (id),
  UNIQUE KEY uk_schedule (campus_id, schedule_date, time_slot)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='排班号源';

-- 4.5 预约与问卷
CREATE TABLE IF NOT EXISTS exam_appointment (
  id BIGINT NOT NULL,
  institution_id BIGINT NOT NULL, campus_id BIGINT NOT NULL,
  appointment_no VARCHAR(32) NOT NULL,
  archive_id BIGINT DEFAULT NULL COMMENT '老客户直接关联',
  name VARCHAR(64) NOT NULL, gender TINYINT NOT NULL, birthday DATE DEFAULT NULL,
  id_card_no VARCHAR(64) DEFAULT NULL, phone VARCHAR(32) NOT NULL,
  package_id BIGINT NOT NULL, package_snapshot JSON NOT NULL COMMENT '下单时套餐与价格快照',
  schedule_id BIGINT NOT NULL, appoint_date DATE NOT NULL, time_slot VARCHAR(16) NOT NULL,
  company_id BIGINT DEFAULT NULL, budget_used DECIMAL(12,2) DEFAULT NULL,
  pay_status TINYINT NOT NULL DEFAULT 0 COMMENT '0待支付 1已支付 2企业额度 3无需支付',
  notice_read TINYINT NOT NULL DEFAULT 0 COMMENT '检前告知是否已读',
  appoint_status TINYINT NOT NULL COMMENT '1待检 2已到检 3已改约 4已取消 5爽约',
  cancel_reason VARCHAR(255) DEFAULT NULL,
  created_by BIGINT NOT NULL, created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_by BIGINT, updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  is_deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id), UNIQUE KEY uk_appointment_no (appointment_no),
  KEY idx_date_campus (appoint_date, campus_id, appoint_status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='预约单';

CREATE TABLE IF NOT EXISTS exam_questionnaire (
  id BIGINT NOT NULL AUTO_INCREMENT,
  institution_id BIGINT NOT NULL, title VARCHAR(128) NOT NULL,
  question_json JSON NOT NULL COMMENT '题目与选项结构',
  rule_json JSON DEFAULT NULL COMMENT '套餐推荐规则',
  version INT NOT NULL DEFAULT 1, status TINYINT NOT NULL DEFAULT 1,
  PRIMARY KEY (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='健康问卷模板';

CREATE TABLE IF NOT EXISTS exam_questionnaire_answer (
  id BIGINT NOT NULL,
  institution_id BIGINT NOT NULL,
  questionnaire_id BIGINT NOT NULL, version INT NOT NULL,
  appointment_id BIGINT DEFAULT NULL, archive_id BIGINT DEFAULT NULL, visit_id BIGINT DEFAULT NULL,
  answer_json JSON NOT NULL COMMENT '作答明细',
  risk_level TINYINT DEFAULT NULL COMMENT '1低 2中 3高',
  recommend_package_ids VARCHAR(512) DEFAULT NULL COMMENT '规则推荐',
  ai_recommend JSON DEFAULT NULL COMMENT 'AI建议，含理由与来源标记',
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id), KEY idx_archive (archive_id), KEY idx_visit (visit_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='问卷作答';

-- 4.6 登记与体检主表
CREATE TABLE IF NOT EXISTS exam_register (
  id BIGINT NOT NULL,
  institution_id BIGINT NOT NULL, campus_id BIGINT NOT NULL,
  archive_id BIGINT NOT NULL, appointment_id BIGINT DEFAULT NULL,
  id_card_no VARCHAR(64) DEFAULT NULL,
  checkin_type TINYINT NOT NULL COMMENT '1前台 2自助机 3小程序',
  checkin_time DATETIME NOT NULL,
  operator_id BIGINT DEFAULT NULL COMMENT '自助机为空',
  device_no VARCHAR(32) DEFAULT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id), KEY idx_archive_time (archive_id, checkin_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='到检登记记录';

CREATE TABLE IF NOT EXISTS exam_visit (
  id BIGINT NOT NULL,
  institution_id BIGINT NOT NULL,
  campus_id BIGINT NOT NULL,
  campus_code TINYINT NOT NULL COMMENT '冗余，参与体检号生成',
  visit_no VARCHAR(32) NOT NULL COMMENT '档案号-院区码-日期-流水，全局唯一',
  archive_id BIGINT NOT NULL,
  appointment_id BIGINT DEFAULT NULL,
  company_id BIGINT DEFAULT NULL,
  package_id BIGINT NOT NULL, package_name VARCHAR(128) NOT NULL COMMENT '快照',
  visit_type TINYINT NOT NULL COMMENT '1个人 2团体 3职业体检',
  visit_status TINYINT NOT NULL COMMENT '见状态机枚举',
  checkin_time DATETIME DEFAULT NULL COMMENT '到检时间',
  finish_time DATETIME DEFAULT NULL COMMENT '检完时间',
  report_time DATETIME DEFAULT NULL COMMENT '报告发布时间',
  chief_doctor_id BIGINT DEFAULT NULL COMMENT '总检医生',
  audit_doctor_id BIGINT DEFAULT NULL COMMENT '总审医生',
  pre_chief_time DATETIME DEFAULT NULL, chief_time DATETIME DEFAULT NULL, audit_time DATETIME DEFAULT NULL,
  positive_level CHAR(1) DEFAULT NULL COMMENT '本次最高阳性等级 A/B/C/D',
  positive_count INT NOT NULL DEFAULT 0,
  give_up_count INT NOT NULL DEFAULT 0 COMMENT '弃检项数',
  remark VARCHAR(512) DEFAULT NULL,
  created_by BIGINT NOT NULL, created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_by BIGINT, updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  is_deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_visit_no (visit_no),
  KEY idx_campus_status (campus_id, visit_status),
  KEY idx_archive (archive_id, created_at),
  KEY idx_positive (positive_level, created_at),
  CONSTRAINT chk_visit_status CHECK (visit_status IN (10,20,30,40,50,60,70,80,90,99)),
  CONSTRAINT chk_visit_positive CHECK (positive_level IS NULL OR positive_level IN ('A','B','C','D'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='体检主表';

CREATE TABLE IF NOT EXISTS exam_order_item (
  id BIGINT NOT NULL,
  institution_id BIGINT NOT NULL, campus_id BIGINT NOT NULL,
  visit_id BIGINT NOT NULL, item_id BIGINT NOT NULL, item_code VARCHAR(32) NOT NULL,
  item_name VARCHAR(128) NOT NULL, dept_id BIGINT DEFAULT NULL,
  barcode_no VARCHAR(32) DEFAULT NULL COMMENT '条码号，与LIS/PACS对齐',
  exec_status TINYINT NOT NULL DEFAULT 0 COMMENT '0待执行 1已采集 2已出结果 3弃检',
  collect_user_id BIGINT DEFAULT NULL, collect_time DATETIME DEFAULT NULL,
  specimen_status TINYINT DEFAULT NULL COMMENT '0未采集 1已采集 2已签收 3不合格',
  give_up_reason VARCHAR(255) DEFAULT NULL,
  queue_no INT DEFAULT NULL COMMENT '叫号序号',
  call_count INT NOT NULL DEFAULT 0 COMMENT '叫号次数',
  called_at DATETIME DEFAULT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_barcode (barcode_no),
  KEY idx_visit (visit_id), KEY idx_dept_status (campus_id, dept_id, exec_status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='检项明细';

-- 4.7 结果与阳性
CREATE TABLE IF NOT EXISTS exam_result (
  id BIGINT NOT NULL,
  institution_id BIGINT NOT NULL, campus_id BIGINT NOT NULL,
  visit_id BIGINT NOT NULL, order_item_id BIGINT NOT NULL,
  item_id BIGINT NOT NULL, item_code VARCHAR(32) NOT NULL, item_name VARCHAR(128) NOT NULL,
  result_type TINYINT NOT NULL COMMENT '1数值 2定性 3文本 4影像所见',
  raw_text VARCHAR(512) DEFAULT NULL COMMENT '原始结果文本，只读不可改写',
  operator_type TINYINT DEFAULT NULL COMMENT '1LT 2LE 3GT 4GE 5EQ 6BETWEEN 7NONE',
  value_decimal DECIMAL(20,6) DEFAULT NULL COMMENT '解析后数值，科学计数法转Decimal',
  value_high DECIMAL(20,6) DEFAULT NULL COMMENT 'BETWEEN时上限',
  value_text VARCHAR(64) DEFAULT NULL COMMENT '标准化定性值：阴性/阳性/弱阳性',
  unit VARCHAR(32) DEFAULT NULL COMMENT '原始单位',
  std_value DECIMAL(20,6) DEFAULT NULL COMMENT '换算为标准单位后的值',
  ref_range VARCHAR(128) DEFAULT NULL COMMENT '参考范围原文',
  abnormal_flag TINYINT NOT NULL DEFAULT 0 COMMENT '0正常 1偏高 2偏低 3阳性 4危急',
  parse_status TINYINT NOT NULL DEFAULT 1 COMMENT '1解析成功 2解析失败 3需人工确认',
  parse_version VARCHAR(16) DEFAULT NULL COMMENT '解析器版本',
  source_type TINYINT NOT NULL COMMENT '1接口 2手工 3补录',
  device_no VARCHAR(32) DEFAULT NULL, performer_id BIGINT DEFAULT NULL,
  result_time DATETIME DEFAULT NULL, report_text TEXT DEFAULT NULL COMMENT '医生所见描述',
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_visit_item (visit_id, item_id),
  KEY idx_item_result (item_code, value_decimal),
  KEY idx_parse (parse_status, item_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='检项结果';

CREATE TABLE IF NOT EXISTS exam_positive (
  id BIGINT NOT NULL,
  institution_id BIGINT NOT NULL, campus_id BIGINT NOT NULL,
  visit_id BIGINT NOT NULL, result_id BIGINT NOT NULL, item_id BIGINT NOT NULL, item_code VARCHAR(32) NOT NULL,
  positive_level CHAR(1) NOT NULL COMMENT 'A/B/C/D',
  judge_rule VARCHAR(255) DEFAULT NULL COMMENT '判定依据说明',
  is_manual TINYINT NOT NULL DEFAULT 0 COMMENT '是否人工调整',
  adjust_user_id BIGINT DEFAULT NULL, adjust_reason VARCHAR(255) DEFAULT NULL,
  alert_status TINYINT NOT NULL DEFAULT 0 COMMENT '0待处理 1已通知 2已闭环',
  close_user_id BIGINT DEFAULT NULL, close_time DATETIME DEFAULT NULL, close_remark VARCHAR(512) DEFAULT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  KEY idx_level_time (positive_level, created_at),
  KEY idx_visit (visit_id),
  CONSTRAINT chk_positive_level CHECK (positive_level IN ('A','B','C','D'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='阳性结果';

CREATE TABLE IF NOT EXISTS exam_alert (
  id BIGINT NOT NULL,
  institution_id BIGINT NOT NULL, campus_id BIGINT NOT NULL,
  positive_id BIGINT NOT NULL, visit_id BIGINT NOT NULL,
  alert_level CHAR(1) NOT NULL,
  alert_channel TINYINT NOT NULL COMMENT '1后台弹窗 2站内 3短信 4小程序 5电话',
  receiver_type TINYINT NOT NULL COMMENT '1医生 2健康管理师 3管理员 4客户',
  receiver_id BIGINT DEFAULT NULL,
  send_status TINYINT NOT NULL DEFAULT 0 COMMENT '0待发 1成功 2失败',
  retry_count INT NOT NULL DEFAULT 0,
  ack_status TINYINT NOT NULL DEFAULT 0 COMMENT '0未确认 1已确认',
  ack_user_id BIGINT DEFAULT NULL, ack_time DATETIME DEFAULT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id), KEY idx_status (send_status, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='告警记录';

-- 8.4 需要的危急值规则表（规格书 8.4 引用）
CREATE TABLE IF NOT EXISTS exam_critical_rule (
  id BIGINT NOT NULL,
  institution_id BIGINT NOT NULL,
  item_code VARCHAR(32) NOT NULL COMMENT '项目编码',
  operator_type TINYINT NOT NULL COMMENT '1LT 2LE 3GT 4GE 5EQ 6BETWEEN',
  value_low DECIMAL(20,6) DEFAULT NULL,
  value_high DECIMAL(20,6) DEFAULT NULL,
  value_text VARCHAR(64) DEFAULT NULL,
  positive_level CHAR(1) NOT NULL COMMENT 'A危急/B高危',
  enabled TINYINT NOT NULL DEFAULT 1,
  created_by BIGINT NOT NULL, created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id), KEY idx_item (item_code, enabled)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='危急值规则';

-- 4.8 知识库
CREATE TABLE IF NOT EXISTS kb_conclusion (
  id BIGINT NOT NULL,
  institution_id BIGINT NOT NULL,
  conclusion_text TEXT NOT NULL COMMENT '结论正文，支持{变量}占位',
  conclusion_short VARCHAR(255) DEFAULT NULL COMMENT '报告摘要用语',
  scope_type TINYINT NOT NULL COMMENT '1私有 2科室共享 3公共',
  owner_doctor_id BIGINT NOT NULL COMMENT '创建医生',
  owner_dept_id BIGINT DEFAULT NULL,
  campus_ids VARCHAR(512) DEFAULT NULL COMMENT '适用院区，公共可为空表示全院',
  disease_tag VARCHAR(128) DEFAULT NULL COMMENT '关联慢病标签',
  status TINYINT NOT NULL COMMENT '1草稿 2待审核 3已发布 4已驳回 5已停用',
  version INT NOT NULL DEFAULT 1,
  hit_count INT NOT NULL DEFAULT 0, adopt_count INT NOT NULL DEFAULT 0,
  audit_user_id BIGINT DEFAULT NULL, audit_time DATETIME DEFAULT NULL, audit_remark VARCHAR(255) DEFAULT NULL,
  is_deleted TINYINT NOT NULL DEFAULT 0,
  delete_user_id BIGINT DEFAULT NULL, delete_reason VARCHAR(255) DEFAULT NULL, deleted_at DATETIME DEFAULT NULL,
  created_by BIGINT NOT NULL, created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_by BIGINT, updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  KEY idx_scope_status (institution_id, scope_type, status),
  KEY idx_owner (owner_doctor_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='总检结论知识库';

CREATE TABLE IF NOT EXISTS kb_conclusion_rule (
  id BIGINT NOT NULL,
  conclusion_id BIGINT NOT NULL,
  item_code VARCHAR(32) NOT NULL,
  condition_type TINYINT NOT NULL COMMENT '1数值区间 2比较符 3定性相等 4文本包含 5组合',
  operator_type TINYINT DEFAULT NULL COMMENT '1LT 2LE 3GT 4GE 5EQ 6BETWEEN',
  value_low DECIMAL(20,6) DEFAULT NULL, value_high DECIMAL(20,6) DEFAULT NULL,
  value_text VARCHAR(64) DEFAULT NULL,
  gender_limit TINYINT DEFAULT 0, age_lower INT DEFAULT NULL, age_upper INT DEFAULT NULL,
  logic_group VARCHAR(32) NOT NULL DEFAULT 'DEFAULT' COMMENT '组合条件分组，同组AND，跨组OR',
  priority INT NOT NULL DEFAULT 100 COMMENT '数值越小优先级越高',
  exclusive_group VARCHAR(32) DEFAULT NULL COMMENT '互斥组，同组只取优先级最高',
  status TINYINT NOT NULL DEFAULT 1,
  PRIMARY KEY (id), KEY idx_item (item_code, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='结论匹配规则';

CREATE TABLE IF NOT EXISTS kb_share (
  id BIGINT NOT NULL AUTO_INCREMENT,
  conclusion_id BIGINT NOT NULL,
  share_type TINYINT NOT NULL COMMENT '1指定医生 2科室',
  target_id BIGINT NOT NULL COMMENT '医生ID或科室ID',
  share_by BIGINT NOT NULL, share_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  expire_time DATETIME DEFAULT NULL,
  status TINYINT NOT NULL DEFAULT 1 COMMENT '0已取消 1生效',
  PRIMARY KEY (id), UNIQUE KEY uk_share (conclusion_id, share_type, target_id), KEY idx_target (target_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='私有结论分享';

CREATE TABLE IF NOT EXISTS kb_invoke_log (
  id BIGINT NOT NULL,
  institution_id BIGINT NOT NULL, visit_id BIGINT NOT NULL, visit_no VARCHAR(32) NOT NULL,
  conclusion_id BIGINT NOT NULL, rule_id BIGINT DEFAULT NULL,
  match_item_codes VARCHAR(512) DEFAULT NULL COMMENT '命中项目编码',
  match_detail JSON DEFAULT NULL COMMENT '命中值与规则快照',
  invoke_result TINYINT NOT NULL COMMENT '1采纳 2修改 3驳回',
  modify_before TEXT DEFAULT NULL, modify_after TEXT DEFAULT NULL,
  modify_reason VARCHAR(255) DEFAULT NULL,
  operator_id BIGINT NOT NULL, invoke_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id), KEY idx_visit (visit_id), KEY idx_conclusion (conclusion_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='知识库调用日志';

CREATE TABLE IF NOT EXISTS kb_audit_log (
  id BIGINT NOT NULL,
  conclusion_id BIGINT NOT NULL, action TINYINT NOT NULL COMMENT '1创建 2提交 3审核通过 4驳回 5修改 6停用 7删除',
  before_snapshot JSON DEFAULT NULL, after_snapshot JSON DEFAULT NULL,
  reason VARCHAR(255) DEFAULT NULL,
  operator_id BIGINT NOT NULL, operate_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id), KEY idx_conclusion (conclusion_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='知识库审核与变更日志';

-- 4.9 报告
CREATE TABLE IF NOT EXISTS exam_conclusion (
  id BIGINT NOT NULL,
  visit_id BIGINT NOT NULL,
  conclusion_type TINYINT NOT NULL COMMENT '1预总检 2总检 3总审',
  conclusion_text TEXT NOT NULL,
  summary_text TEXT DEFAULT NULL,
  advice_text TEXT DEFAULT NULL,
  positive_level CHAR(1) DEFAULT NULL,
  doctor_id BIGINT NOT NULL, version INT NOT NULL DEFAULT 1,
  is_final TINYINT NOT NULL DEFAULT 0,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id), KEY idx_visit (visit_id, conclusion_type)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='报告结论快照';

CREATE TABLE IF NOT EXISTS exam_conclusion_item (
  id BIGINT NOT NULL,
  conclusion_id BIGINT NOT NULL, visit_id BIGINT NOT NULL, item_code VARCHAR(32) NOT NULL,
  item_name VARCHAR(128) NOT NULL, result_text VARCHAR(255) DEFAULT NULL, ref_range VARCHAR(128) DEFAULT NULL,
  abnormal_flag TINYINT DEFAULT 0,
  conclusion_item_text VARCHAR(512) DEFAULT NULL COMMENT '逐项结论',
  kb_conclusion_id BIGINT DEFAULT NULL COMMENT '来源知识库',
  is_modified TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id), KEY idx_conclusion (conclusion_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='逐项结论';

CREATE TABLE IF NOT EXISTS exam_report (
  id BIGINT NOT NULL,
  visit_id BIGINT NOT NULL, visit_no VARCHAR(32) NOT NULL,
  report_no VARCHAR(32) NOT NULL,
  report_type TINYINT NOT NULL COMMENT '1个人 2团体',
  report_status TINYINT NOT NULL COMMENT '1生成中 2已生成 3已发布 4已更正 5作废',
  version INT NOT NULL DEFAULT 1,
  template_id BIGINT DEFAULT NULL,
  publish_time DATETIME DEFAULT NULL, publish_by BIGINT DEFAULT NULL,
  correct_reason VARCHAR(255) DEFAULT NULL, origin_report_id BIGINT DEFAULT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id), UNIQUE KEY uk_report_no (report_no), KEY idx_visit (visit_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='报告';

CREATE TABLE IF NOT EXISTS exam_report_file (
  id BIGINT NOT NULL,
  report_id BIGINT NOT NULL, file_type TINYINT NOT NULL COMMENT '1PDF 2图片 3打印件',
  file_path VARCHAR(512) NOT NULL, file_size BIGINT DEFAULT NULL, file_hash VARCHAR(64) DEFAULT NULL,
  storage_type TINYINT NOT NULL DEFAULT 1 COMMENT '1本地 2对象存储',
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id), KEY idx_report (report_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='报告文件';

-- 4.10 随访与慢病
CREATE TABLE IF NOT EXISTS fu_plan (
  id BIGINT NOT NULL,
  institution_id BIGINT NOT NULL, campus_id BIGINT DEFAULT NULL,
  plan_name VARCHAR(128) NOT NULL,
  plan_type TINYINT NOT NULL COMMENT '1阳性随访 2复查提醒 3慢病随访',
  trigger_rule JSON DEFAULT NULL COMMENT '触发条件，如阳性等级、项目、复查周期',
  interval_days INT DEFAULT NULL, times INT DEFAULT NULL,
  status TINYINT NOT NULL DEFAULT 1,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='随访计划模板';

CREATE TABLE IF NOT EXISTS fu_task (
  id BIGINT NOT NULL,
  institution_id BIGINT NOT NULL, campus_id BIGINT NOT NULL,
  task_type TINYINT NOT NULL COMMENT '1阳性随访 2复查提醒 3慢病随访 4积案处理',
  visit_id BIGINT DEFAULT NULL, positive_id BIGINT DEFAULT NULL, chronic_id BIGINT DEFAULT NULL,
  archive_id BIGINT NOT NULL,
  assign_rule TINYINT NOT NULL COMMENT '1负载均分 2固定分组 3院区归属',
  owner_id BIGINT DEFAULT NULL, group_id BIGINT DEFAULT NULL,
  plan_time DATETIME DEFAULT NULL, due_time DATETIME NOT NULL,
  task_status TINYINT NOT NULL COMMENT '1待处理 2进行中 3已完成 4已逾期 5已关闭',
  overdue_days INT NOT NULL DEFAULT 0, overdue_level TINYINT NOT NULL DEFAULT 0,
  transfer_count INT NOT NULL DEFAULT 0,
  close_result VARCHAR(512) DEFAULT NULL, close_time DATETIME DEFAULT NULL,
  created_by BIGINT NOT NULL, created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  KEY idx_owner_status (owner_id, task_status, due_time),
  KEY idx_due (task_status, due_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='随访工单';

CREATE TABLE IF NOT EXISTS fu_record (
  id BIGINT NOT NULL,
  task_id BIGINT NOT NULL, visit_id BIGINT DEFAULT NULL, archive_id BIGINT NOT NULL,
  contact_type TINYINT NOT NULL COMMENT '1电话 2短信 3小程序 4面访',
  contact_result TINYINT NOT NULL COMMENT '1已联系 2未接通 3拒访 4已就医',
  content VARCHAR(1024) DEFAULT NULL,
  next_time DATETIME DEFAULT NULL COMMENT '下次随访时间',
  operator_id BIGINT NOT NULL, operate_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id), KEY idx_task (task_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='随访记录';

CREATE TABLE IF NOT EXISTS chronic_risk (
  id BIGINT NOT NULL,
  archive_id BIGINT NOT NULL, visit_id BIGINT DEFAULT NULL,
  disease_code VARCHAR(32) NOT NULL COMMENT '高血压/糖尿病/血脂异常/脂肪肝/高尿酸/肥胖/慢性肾病',
  risk_level TINYINT NOT NULL COMMENT '1低 2中 3高',
  risk_score DECIMAL(6,2) DEFAULT NULL,
  risk_factors JSON DEFAULT NULL, assess_time DATETIME NOT NULL,
  PRIMARY KEY (id), KEY idx_archive (archive_id, disease_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='慢病风险评估';

CREATE TABLE IF NOT EXISTS chronic_plan (
  id BIGINT NOT NULL,
  archive_id BIGINT NOT NULL, disease_code VARCHAR(32) NOT NULL,
  risk_id BIGINT DEFAULT NULL,
  intervention_json JSON NOT NULL COMMENT '饮食、运动、监测、随访频次',
  follow_interval_days INT DEFAULT NULL,
  manager_id BIGINT DEFAULT NULL,
  plan_status TINYINT NOT NULL DEFAULT 1 COMMENT '1执行中 2已完成 3已终止',
  start_time DATETIME NOT NULL, end_time DATETIME DEFAULT NULL,
  PRIMARY KEY (id), KEY idx_archive (archive_id, disease_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='慢病干预方案';

CREATE TABLE IF NOT EXISTS chronic_medication (
  id BIGINT NOT NULL AUTO_INCREMENT,
  plan_id BIGINT NOT NULL, archive_id BIGINT NOT NULL,
  drug_name VARCHAR(128) NOT NULL, dosage VARCHAR(64) DEFAULT NULL, frequency VARCHAR(64) DEFAULT NULL,
  start_date DATE DEFAULT NULL, end_date DATE DEFAULT NULL,
  record_by BIGINT NOT NULL, record_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id), KEY idx_plan (plan_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='慢病用药记录';

-- 4.11 企业端
CREATE TABLE IF NOT EXISTS ent_company (
  id BIGINT NOT NULL,
  institution_id BIGINT NOT NULL, company_name VARCHAR(128) NOT NULL,
  credit_code VARCHAR(64) DEFAULT NULL, contact_name VARCHAR(64) DEFAULT NULL, contact_phone VARCHAR(32) DEFAULT NULL,
  contract_start DATE DEFAULT NULL, contract_end DATE DEFAULT NULL,
  status TINYINT NOT NULL DEFAULT 1,
  PRIMARY KEY (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='企业客户';

CREATE TABLE IF NOT EXISTS ent_employee (
  id BIGINT NOT NULL,
  company_id BIGINT NOT NULL, archive_id BIGINT DEFAULT NULL,
  name VARCHAR(64) NOT NULL, id_card_no VARCHAR(64) DEFAULT NULL, phone VARCHAR(32) DEFAULT NULL,
  dept_name VARCHAR(64) DEFAULT NULL, job_no VARCHAR(32) DEFAULT NULL,
  emp_status TINYINT NOT NULL DEFAULT 1 COMMENT '1在职 2离职',
  resign_time DATETIME DEFAULT NULL,
  can_view_report TINYINT NOT NULL DEFAULT 1 COMMENT '员工是否允许企业查看，员工可在小程序关闭',
  import_batch VARCHAR(32) DEFAULT NULL,
  PRIMARY KEY (id), KEY idx_company (company_id, emp_status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='企业员工';

CREATE TABLE IF NOT EXISTS ent_budget (
  id BIGINT NOT NULL,
  company_id BIGINT NOT NULL, budget_year INT NOT NULL,
  total_amount DECIMAL(14,2) NOT NULL, used_amount DECIMAL(14,2) NOT NULL DEFAULT 0,
  package_ids VARCHAR(512) DEFAULT NULL COMMENT '可选套餐范围',
  per_capita_limit DECIMAL(10,2) DEFAULT NULL,
  status TINYINT NOT NULL DEFAULT 1,
  PRIMARY KEY (id), UNIQUE KEY uk_company_year (company_id, budget_year)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='企业预算';

CREATE TABLE IF NOT EXISTS ent_auth (
  id BIGINT NOT NULL AUTO_INCREMENT,
  company_id BIGINT NOT NULL, user_id BIGINT NOT NULL,
  data_scope TINYINT NOT NULL COMMENT '1完整 2仅项目结果 3不可查看',
  need_face TINYINT NOT NULL DEFAULT 1,
  status TINYINT NOT NULL DEFAULT 1,
  PRIMARY KEY (id), UNIQUE KEY uk_company_user (company_id, user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='企业对接人授权';

-- 4.12 审计与消息
CREATE TABLE IF NOT EXISTS sys_audit_log (
  id BIGINT NOT NULL,
  institution_id BIGINT NOT NULL, user_id BIGINT DEFAULT NULL, user_name VARCHAR(64) DEFAULT NULL,
  module VARCHAR(64) NOT NULL, action VARCHAR(64) NOT NULL,
  biz_type VARCHAR(32) DEFAULT NULL, biz_id VARCHAR(64) DEFAULT NULL,
  data_level TINYINT DEFAULT NULL COMMENT '本次访问的数据权限级别',
  request_uri VARCHAR(255) DEFAULT NULL, request_method VARCHAR(16) DEFAULT NULL,
  request_param JSON DEFAULT NULL COMMENT '敏感字段脱敏后记录',
  result_code VARCHAR(32) DEFAULT NULL, ip VARCHAR(64) DEFAULT NULL, user_agent VARCHAR(255) DEFAULT NULL,
  trace_id VARCHAR(64) DEFAULT NULL, cost_ms INT DEFAULT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id), KEY idx_user_time (user_id, created_at), KEY idx_biz (biz_type, biz_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='操作审计日志';

CREATE TABLE IF NOT EXISTS sys_face_verify_log (
  id BIGINT NOT NULL,
  institution_id BIGINT NOT NULL, user_id BIGINT NOT NULL, user_type TINYINT NOT NULL,
  scene TINYINT NOT NULL COMMENT '1数据导出 2企业查看报告 3小程序查看报告 4报告批量下载',
  biz_id VARCHAR(64) DEFAULT NULL COMMENT '业务对象，如体检号、企业ID',
  verify_result TINYINT NOT NULL COMMENT '1通过 0失败',
  verify_mode TINYINT NOT NULL COMMENT '1仅抓拍 2第三方比对',
  third_code VARCHAR(64) DEFAULT NULL COMMENT '第三方返回码',
  image_path VARCHAR(512) DEFAULT NULL COMMENT '抓拍人像存储路径',
  image_hash VARCHAR(64) DEFAULT NULL,
  ip VARCHAR(64) DEFAULT NULL, device_info VARCHAR(255) DEFAULT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id), KEY idx_user_time (user_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='人脸核验与抓拍日志';

CREATE TABLE IF NOT EXISTS sys_message_template (
  id BIGINT NOT NULL AUTO_INCREMENT,
  institution_id BIGINT NOT NULL,
  template_code VARCHAR(64) NOT NULL COMMENT 'ALERT_A / ALERT_B / PRE_EXAM_NOTICE / RECHECK_REMIND',
  channel TINYINT NOT NULL COMMENT '1站内 2短信 3小程序',
  title VARCHAR(128) DEFAULT NULL, content TEXT NOT NULL COMMENT '支持{name}{item}{date}变量',
  status TINYINT NOT NULL DEFAULT 1,
  PRIMARY KEY (id), UNIQUE KEY uk_tpl (institution_id, template_code, channel)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='消息模板';

CREATE TABLE IF NOT EXISTS sys_message_log (
  id BIGINT NOT NULL,
  institution_id BIGINT NOT NULL, template_code VARCHAR(64) NOT NULL,
  channel TINYINT NOT NULL, receiver_type TINYINT NOT NULL, receiver_id BIGINT DEFAULT NULL,
  receiver_addr VARCHAR(128) DEFAULT NULL COMMENT '手机号或openid，脱敏存储',
  biz_type VARCHAR(32) DEFAULT NULL, biz_id VARCHAR(64) DEFAULT NULL,
  content_snapshot TEXT DEFAULT NULL,
  send_status TINYINT NOT NULL COMMENT '0待发 1成功 2失败 3已达最大重试',
  retry_count INT NOT NULL DEFAULT 0,
  next_retry_time DATETIME DEFAULT NULL,
  fail_reason VARCHAR(512) DEFAULT NULL,
  third_msg_id VARCHAR(128) DEFAULT NULL,
  sent_at DATETIME DEFAULT NULL,
  manual_retry_count INT NOT NULL DEFAULT 0 COMMENT '手动重发次数',
  last_retry_by BIGINT DEFAULT NULL COMMENT '最后重发操作人',
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id), KEY idx_status_retry (send_status, next_retry_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='消息发送日志';

-- 10 定时任务开关与日志
CREATE TABLE IF NOT EXISTS sys_job_switch (
  id BIGINT NOT NULL AUTO_INCREMENT,
  job_name VARCHAR(64) NOT NULL,
  enabled TINYINT NOT NULL DEFAULT 1,
  remark VARCHAR(255) DEFAULT NULL,
  PRIMARY KEY (id), UNIQUE KEY uk_job_name (job_name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='定时任务开关';

CREATE TABLE IF NOT EXISTS sys_job_log (
  id BIGINT NOT NULL,
  job_name VARCHAR(64) NOT NULL,
  start_time DATETIME NOT NULL, end_time DATETIME DEFAULT NULL,
  total_count INT NOT NULL DEFAULT 0, success_count INT NOT NULL DEFAULT 0, fail_count INT NOT NULL DEFAULT 0,
  error_summary VARCHAR(1024) DEFAULT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id), KEY idx_job_time (job_name, start_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='定时任务执行日志';

-- 12.3 对外接口报文日志
CREATE TABLE IF NOT EXISTS api_receive_log (
  id BIGINT NOT NULL,
  institution_id BIGINT NOT NULL,
  api_code VARCHAR(64) NOT NULL,
  request_body TEXT DEFAULT NULL,
  response_body TEXT DEFAULT NULL,
  cost_ms INT DEFAULT NULL,
  result TINYINT NOT NULL COMMENT '1成功 0失败',
  trace_id VARCHAR(64) DEFAULT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id), KEY idx_api_time (api_code, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='对外接口报文日志';

-- 12.2 AppKey 密钥配置（支持双密钥轮换）
CREATE TABLE IF NOT EXISTS sys_app_key (
  id BIGINT NOT NULL AUTO_INCREMENT,
  app_key VARCHAR(64) NOT NULL,
  app_secret VARCHAR(255) NOT NULL COMMENT '加密存储',
  app_secret_old VARCHAR(255) DEFAULT NULL COMMENT '旧密钥，保留24小时',
  rotate_at DATETIME DEFAULT NULL,
  ip_whitelist VARCHAR(1024) DEFAULT NULL COMMENT 'IP白名单，支持CIDR，逗号分隔',
  status TINYINT NOT NULL DEFAULT 1,
  PRIMARY KEY (id), UNIQUE KEY uk_app_key (app_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='对外开放接口密钥';

SET FOREIGN_KEY_CHECKS = 1;
