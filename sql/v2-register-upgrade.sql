-- =============================================================================
-- 现场登记（到检登记 + 现场登记合并）增量 DDL
--
-- 幂等：CREATE TABLE IF NOT EXISTS，可重复导入。
-- 完整登记字段以 ext_json 存放（人员登记表单字段整理.md 的全部 31 项），
-- 高频检索字段独立成列；档案号按证件号码复用，体检号带院区标识前缀。
-- =============================================================================

CREATE TABLE IF NOT EXISTS visit_register (
  id            BIGINT       NOT NULL                 COMMENT '主键（19 位雪花 ID）',
  visit_no      VARCHAR(32)  NOT NULL                 COMMENT '体检号（院区标识前缀 + 日期 + 序列）',
  reg_type      VARCHAR(16)  NOT NULL DEFAULT 'PERSON' COMMENT '登记类型：PERSON 个人登记 / GROUP 单位人员登记',
  exam_type     VARCHAR(32)  DEFAULT NULL             COMMENT '体检类型编码',
  id_type       VARCHAR(32)  DEFAULT NULL             COMMENT '证件类型',
  id_card       VARCHAR(64)  DEFAULT NULL             COMMENT '证件号码',
  name          VARCHAR(64)  DEFAULT NULL             COMMENT '姓名',
  gender        VARCHAR(8)   DEFAULT NULL             COMMENT '性别',
  birthday      VARCHAR(16)  DEFAULT NULL             COMMENT '出生日期',
  phone         VARCHAR(32)  DEFAULT NULL             COMMENT '联系电话',
  campus_id     VARCHAR(8)   NOT NULL DEFAULT '0'     COMMENT '院区标识',
  archive_no    VARCHAR(64)  DEFAULT NULL             COMMENT '档案号（同证件号复用）',
  company_id    VARCHAR(64)  DEFAULT NULL             COMMENT '工作单位 / 团体客户',
  package_id    VARCHAR(64)  DEFAULT NULL             COMMENT '体检套餐',
  template_id   VARCHAR(64)  DEFAULT NULL             COMMENT '报告模板',
  ext_json      TEXT                                 COMMENT '完整登记字段 JSON（基本信息/单位信息/其他登记信息）',
  created_by    VARCHAR(64)  DEFAULT NULL             COMMENT '登记人',
  created_at    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '登记时间',
  is_deleted    TINYINT      NOT NULL DEFAULT 0       COMMENT '软删除标记',
  PRIMARY KEY (id),
  UNIQUE KEY uk_visit_register_no (visit_no),
  KEY idx_visit_register_card (id_card),
  KEY idx_visit_register_created (created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='现场登记（到检登记与现场登记合并）';
