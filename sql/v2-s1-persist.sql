-- ============================================================
-- 二期 S1 数据可靠性：结算单 / 合同 / 名单落库 DDL
-- 目标库：MySQL 8（hms），可重复执行（幂等：先查 information_schema）
-- 执行：mysql --host=127.0.0.1 --user=hms --password=*** --database=hms < v2-s1-persist.sql
-- ============================================================

-- ---------- 1. 结算单增列（作废原因 / 作废时间 / 生效折扣 / 统筹方式）----------
SET @db := DATABASE();

SET @sql := (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE exam_settlement ADD COLUMN void_reason varchar(255) NULL COMMENT ''作废原因''',
  'SELECT ''skip: exam_settlement.void_reason exists''')
  FROM information_schema.columns
  WHERE table_schema = @db AND table_name = 'exam_settlement' AND column_name = 'void_reason');
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;

SET @sql := (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE exam_settlement ADD COLUMN void_time datetime NULL COMMENT ''作废时间''',
  'SELECT ''skip: exam_settlement.void_time exists''')
  FROM information_schema.columns
  WHERE table_schema = @db AND table_name = 'exam_settlement' AND column_name = 'void_time');
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;

SET @sql := (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE exam_settlement ADD COLUMN effective_discount decimal(5,2) NULL COMMENT ''生效折扣(%)''',
  'SELECT ''skip: exam_settlement.effective_discount exists''')
  FROM information_schema.columns
  WHERE table_schema = @db AND table_name = 'exam_settlement' AND column_name = 'effective_discount');
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;

SET @sql := (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE exam_settlement ADD COLUMN overall_mode tinyint NULL COMMENT ''统筹方式 0个人 1单位 2医保''',
  'SELECT ''skip: exam_settlement.overall_mode exists''')
  FROM information_schema.columns
  WHERE table_schema = @db AND table_name = 'exam_settlement' AND column_name = 'overall_mode');
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;

-- ---------- 2. 团体合同增列（团体客户名称）----------
SET @sql := (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE grp_contract ADD COLUMN company_name varchar(128) NULL COMMENT ''团体客户名称''',
  'SELECT ''skip: grp_contract.company_name exists''')
  FROM information_schema.columns
  WHERE table_schema = @db AND table_name = 'grp_contract' AND column_name = 'company_name');
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;

-- ---------- 3. 合同名单表（新建）----------
CREATE TABLE IF NOT EXISTS grp_contract_roster (
  id                  bigint       NOT NULL COMMENT '名单行 ID',
  contract_id         bigint       NOT NULL COMMENT '合同 ID',
  name                varchar(64)  NOT NULL DEFAULT '' COMMENT '姓名',
  id_card             varchar(32)  NOT NULL DEFAULT '' COMMENT '证件号',
  dept_name           varchar(128) NOT NULL DEFAULT '' COMMENT '部门',
  phone               varchar(32)  NOT NULL DEFAULT '' COMMENT '手机号',
  package_name        varchar(128) NOT NULL DEFAULT '' COMMENT '名单套餐名称',
  match_status        tinyint      NOT NULL DEFAULT 3 COMMENT '1自动匹配 2手工配对 3待配对',
  matched_package_id  varchar(64)  NULL COMMENT '配对到的套餐标识',
  archive_no          varchar(64)  NOT NULL DEFAULT '' COMMENT '档案号 / 复用标记',
  match_user_name     varchar(64)  NULL COMMENT '配对操作人',
  match_time          datetime     NULL COMMENT '配对时间',
  created_at          datetime     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  is_deleted          tinyint      NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  KEY idx_contract (contract_id),
  KEY idx_card (id_card)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='团体合同名单（含套餐配对结果）';

-- ---------- 4. 合同套餐表（历史已存在，此处仅确保字段齐全）----------
CREATE TABLE IF NOT EXISTS grp_contract_package (
  id           bigint        NOT NULL,
  contract_id  bigint        NOT NULL,
  package_id   bigint        NOT NULL,
  package_name varchar(128)  NOT NULL,
  exam_type    varchar(64)   NULL,
  price        decimal(12,2) NULL DEFAULT 0.00,
  share_scope  tinyint       NOT NULL DEFAULT 2 COMMENT '1分院独享 2全院共享',
  campus_id    bigint        NULL,
  created_at   datetime      NOT NULL DEFAULT CURRENT_TIMESTAMP,
  is_deleted   tinyint       NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  KEY idx_contract (contract_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='团体合同套餐';

-- ---------- 5. 校验 ----------
SELECT 'exam_settlement 新列' AS item, COUNT(*) AS n FROM information_schema.columns
  WHERE table_schema = @db AND table_name = 'exam_settlement'
    AND column_name IN ('void_reason','void_time','effective_discount','overall_mode');
SELECT 'grp_contract.company_name' AS item, COUNT(*) AS n FROM information_schema.columns
  WHERE table_schema = @db AND table_name = 'grp_contract' AND column_name = 'company_name';
SELECT 'grp_contract_roster' AS item, COUNT(*) AS n FROM information_schema.tables
  WHERE table_schema = @db AND table_name = 'grp_contract_roster';
