-- ============================================================
-- V6 总检诊台增量升级（依据《总检界面提示词.md》）
--   1) general_check_lock       总检编辑锁（进入诊台加锁，防并发）
--   2) general_positive         阳性发现（异常指标：启停/置顶/结节上报/AI补充）
--   3) diagnosis_catalog        诊断库（编码/名称/建议/星级/互斥组）
--   4) general_check_diagnosis  已选诊断（顺序/星级/上报/同步/隐藏/来源）
--   5) general_check_record     总检记录（结论/状态/回退原因/提交模式）
-- 全部采用 information_schema + PREPARE 动态 DDL，重复导入幂等。
-- ============================================================

-- 1. 总检编辑锁
CREATE TABLE IF NOT EXISTS general_check_lock (
  id          BIGINT      NOT NULL COMMENT '雪花ID',
  visit_no    VARCHAR(64) NOT NULL COMMENT '体检号',
  lock_owner  VARCHAR(64) NOT NULL COMMENT '持锁人',
  owner_name  VARCHAR(64) DEFAULT NULL COMMENT '持锁人姓名',
  locked_at   DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
  expires_at  DATETIME    DEFAULT NULL COMMENT '锁过期时间',
  PRIMARY KEY (id),
  UNIQUE KEY uk_gcl_visit (visit_no),
  KEY idx_gcl_expire (expires_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='总检编辑锁（V6）';

-- 2. 阳性发现
CREATE TABLE IF NOT EXISTS general_positive (
  id          BIGINT      NOT NULL COMMENT '雪花ID',
  visit_no    VARCHAR(64) NOT NULL COMMENT '体检号',
  group_name  VARCHAR(128) NOT NULL COMMENT '所属组合项目分组，如【血细胞分析】',
  item_code   VARCHAR(64)  DEFAULT NULL COMMENT '指标编码',
  item_name   VARCHAR(128) NOT NULL COMMENT '指标名称',
  raw_text    VARCHAR(128) DEFAULT NULL COMMENT '结果数值',
  arrow       VARCHAR(8)   DEFAULT NULL COMMENT '高低箭头 ↑/↓',
  ref_range   VARCHAR(64)  DEFAULT NULL COMMENT '参考范围',
  unit        VARCHAR(32)  DEFAULT NULL COMMENT '单位',
  ai_note     VARCHAR(512) DEFAULT NULL COMMENT 'AI补充解释',
  enabled     TINYINT      NOT NULL DEFAULT 1 COMMENT '启用1/停用0',
  top_flag    TINYINT      NOT NULL DEFAULT 0 COMMENT '置顶标记',
  nodule_flag TINYINT      NOT NULL DEFAULT 0 COMMENT '结节上报标记',
  report_show TINYINT      NOT NULL DEFAULT 1 COMMENT '是否在报告显示',
  sort_no     INT          NOT NULL DEFAULT 0,
  created_at  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  KEY idx_gp_visit (visit_no, sort_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='总检阳性发现（V6）';

-- 3. 诊断库
CREATE TABLE IF NOT EXISTS diagnosis_catalog (
  id          BIGINT      NOT NULL COMMENT '雪花ID',
  diag_code   VARCHAR(64) NOT NULL COMMENT '诊断编码',
  diag_name   VARCHAR(128) NOT NULL COMMENT '诊断名称',
  suggestion  VARCHAR(512) DEFAULT NULL COMMENT '临床意义/建议',
  dept_name   VARCHAR(64)  DEFAULT NULL COMMENT '所属科室',
  star        INT          NOT NULL DEFAULT 0 COMMENT '星级0-5',
  exclusion_group VARCHAR(64) DEFAULT NULL COMMENT '互斥组编码',
  status      TINYINT      NOT NULL DEFAULT 1 COMMENT '启用1/停用0',
  campus_name VARCHAR(64)  DEFAULT NULL COMMENT '适用院区',
  created_at  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_dc_code (diag_code),
  KEY idx_dc_excl (exclusion_group)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='总检诊断库（V6）';

-- 4. 已选诊断
CREATE TABLE IF NOT EXISTS general_check_diagnosis (
  id          BIGINT      NOT NULL COMMENT '雪花ID',
  visit_no    VARCHAR(64) NOT NULL COMMENT '体检号',
  diag_code   VARCHAR(64) NOT NULL COMMENT '诊断编码',
  diag_name   VARCHAR(128) NOT NULL COMMENT '诊断名称',
  suggestion  VARCHAR(512) DEFAULT NULL COMMENT '临床意义/建议',
  dept_name   VARCHAR(64)  DEFAULT NULL,
  star        INT          NOT NULL DEFAULT 0,
  sort_no     INT          NOT NULL DEFAULT 0 COMMENT '报告顺序',
  report_flag TINYINT      NOT NULL DEFAULT 1 COMMENT '显示1/隐藏0',
  top_flag    TINYINT      NOT NULL DEFAULT 0 COMMENT '置顶',
  bottom_flag TINYINT      NOT NULL DEFAULT 0 COMMENT '置底',
  report_up   TINYINT      NOT NULL DEFAULT 0 COMMENT '上报',
  sync_flag   TINYINT      NOT NULL DEFAULT 0 COMMENT '同步',
  source      VARCHAR(32)  DEFAULT '诊断库' COMMENT '来源：诊断库/AI补充/手工',
  merged_from VARCHAR(256) DEFAULT NULL COMMENT '合并来源编码串',
  created_at  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_gcd_visit_diag (visit_no, diag_code),
  KEY idx_gcd_visit (visit_no, sort_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='总检已选诊断（V6）';

-- 5. 总检记录（每体检号一条，状态 10暂存 / 20已提交待总审 / 30提交并审核 / 40撤销 / 50重新总检）
CREATE TABLE IF NOT EXISTS general_check_record (
  id            BIGINT      NOT NULL COMMENT '雪花ID',
  visit_no      VARCHAR(64) NOT NULL COMMENT '体检号',
  conclusion    TEXT        COMMENT '总检综合结论',
  general_status INT        NOT NULL DEFAULT 10 COMMENT '10暂存 20待总审 30提交并审核 40撤销 50重新总检',
  ai_added      TINYINT     NOT NULL DEFAULT 0 COMMENT '是否已将AI诊断加入诊断库',
  revoke_reason VARCHAR(512) DEFAULT NULL COMMENT '撤销总检原因',
  audit_reason  VARCHAR(512) DEFAULT NULL COMMENT '撤销审核原因',
  auto_update   TINYINT     NOT NULL DEFAULT 0 COMMENT '自动更新诊断',
  doctor        VARCHAR(64) DEFAULT NULL COMMENT '总检医生',
  doctor_name   VARCHAR(64) DEFAULT NULL,
  campus_name   VARCHAR(64) DEFAULT NULL,
  submitted_at  DATETIME    DEFAULT NULL,
  created_at    DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at    DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_gcr_visit (visit_no),
  KEY idx_gcr_status (general_status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='总检记录（V6）';

-- 防御性补列：若历史库已有同名表但缺列，则补齐（幂等）
SET @db := DATABASE();
-- general_positive 增量列
DROP PROCEDURE IF EXISTS hms_v6_add_col;
DELIMITER //
CREATE PROCEDURE hms_v6_add_col(IN p_table VARCHAR(64), IN p_col VARCHAR(64), IN p_def TEXT)
BEGIN
  IF NOT EXISTS (SELECT 1 FROM information_schema.COLUMNS
                 WHERE TABLE_SCHEMA=@db AND TABLE_NAME=p_table AND COLUMN_NAME=p_col) THEN
    SET @sql = CONCAT('ALTER TABLE `', p_table, '` ADD COLUMN `', p_col, '` ', p_def);
    PREPARE st FROM @sql; EXECUTE st; DEALLOCATE PREPARE st;
  END IF;
END//
DELIMITER ;
CALL hms_v6_add_col('general_positive','ai_note',"VARCHAR(512) DEFAULT NULL COMMENT 'AI补充解释'");
CALL hms_v6_add_col('general_positive','nodule_flag',"TINYINT NOT NULL DEFAULT 0 COMMENT '结节上报'");
CALL hms_v6_add_col('general_check_diagnosis','sync_flag',"TINYINT NOT NULL DEFAULT 0 COMMENT '同步'");
CALL hms_v6_add_col('general_check_record','auto_update',"TINYINT NOT NULL DEFAULT 0 COMMENT '自动更新诊断'");
DROP PROCEDURE IF EXISTS hms_v6_add_col;

-- 初始化诊断库（幂等：仅当空表时插入）
INSERT INTO diagnosis_catalog
  (id, diag_code, diag_name, suggestion, dept_name, star, exclusion_group, status, campus_name)
SELECT 6000000000000000001, 'D001', '血常规异常', '建议复查血常规，必要时血液科就诊', '检验科', 2, NULL, 1, NULL
WHERE NOT EXISTS (SELECT 1 FROM diagnosis_catalog WHERE diag_code='D001');
INSERT INTO diagnosis_catalog
  (id, diag_code, diag_name, suggestion, dept_name, star, exclusion_group, status, campus_name)
SELECT 6000000000000000002, 'D002', '肝功能异常', '建议低脂饮食、复查肝功能，戒酒', '检验科', 3, NULL, 1, NULL
WHERE NOT EXISTS (SELECT 1 FROM diagnosis_catalog WHERE diag_code='D002');
INSERT INTO diagnosis_catalog
  (id, diag_code, diag_name, suggestion, dept_name, star, exclusion_group, status, campus_name)
SELECT 6000000000000000003, 'D003', '甲状腺结节', '建议甲状腺超声随访，专科评估', '影像科', 4, 'EG_NODULE', 1, NULL
WHERE NOT EXISTS (SELECT 1 FROM diagnosis_catalog WHERE diag_code='D003');
INSERT INTO diagnosis_catalog
  (id, diag_code, diag_name, suggestion, dept_name, star, exclusion_group, status, campus_name)
SELECT 6000000000000000004, 'D004', '甲状腺肿', '建议内分泌科就诊，甲功检查', '内科', 3, 'EG_NODULE', 1, NULL
WHERE NOT EXISTS (SELECT 1 FROM diagnosis_catalog WHERE diag_code='D004');
INSERT INTO diagnosis_catalog
  (id, diag_code, diag_name, suggestion, dept_name, star, exclusion_group, status, campus_name)
SELECT 6000000000000000005, 'D005', '心电图异常', '建议心内科复查心电图及动态心电', '心电室', 3, NULL, 1, NULL
WHERE NOT EXISTS (SELECT 1 FROM diagnosis_catalog WHERE diag_code='D005');
INSERT INTO diagnosis_catalog
  (id, diag_code, diag_name, suggestion, dept_name, star, exclusion_group, status, campus_name)
SELECT 6000000000000000006, 'D006', '胸部DR所见异常', '建议呼吸科就诊，必要时胸部CT', '影像科', 4, NULL, 1, NULL
WHERE NOT EXISTS (SELECT 1 FROM diagnosis_catalog WHERE diag_code='D006');
