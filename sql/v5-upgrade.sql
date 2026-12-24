-- ============================================================
-- V5 增量升级：两层关系 + 三处双表格
--   1) kb_combo_item_rel  组合项目 -> 体检项目 子项关系（含排序）
--   2) kb_package_combo_rel 套餐 -> 组合项目 绑定关系（含排序）
--   3) visit_combo_item   订单 -> 组合项目 临时选择（含来源标记、参与结算）
-- 全部采用 information_schema + PREPARE 动态 DDL，重复导入幂等。
-- ============================================================

-- 1. 组合项目子项关系表
CREATE TABLE IF NOT EXISTS kb_combo_item_rel (
  id          BIGINT      NOT NULL COMMENT '雪花ID',
  combo_code  VARCHAR(64) NOT NULL COMMENT '组合项目编码',
  item_code   VARCHAR(64) NOT NULL COMMENT '体检项目编码',
  item_name   VARCHAR(128) DEFAULT NULL,
  sort_no     INT         NOT NULL DEFAULT 0 COMMENT '子项排序',
  created_at  DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_combo_item (combo_code, item_code),
  KEY idx_combo (combo_code, sort_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='组合项目-体检项目子项关系（V5）';

-- 2. 套餐-组合项目绑定关系表
CREATE TABLE IF NOT EXISTS kb_package_combo_rel (
  id          BIGINT      NOT NULL COMMENT '雪花ID',
  package_code VARCHAR(64) NOT NULL COMMENT '套餐编码',
  combo_code  VARCHAR(64) NOT NULL COMMENT '组合项目编码',
  combo_name  VARCHAR(128) DEFAULT NULL,
  sort_no     INT         NOT NULL DEFAULT 0 COMMENT '绑定排序',
  created_at  DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_package_combo (package_code, combo_code),
  KEY idx_package (package_code, sort_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='套餐-组合项目绑定关系（V5）';

-- 3. 订单-组合项目临时选择表
CREATE TABLE IF NOT EXISTS visit_combo_item (
  id          BIGINT      NOT NULL COMMENT '雪花ID',
  visit_no    VARCHAR(64) NOT NULL COMMENT '体检号',
  combo_code  VARCHAR(64) NOT NULL COMMENT '组合项目编码',
  combo_name  VARCHAR(128) DEFAULT NULL,
  price       DECIMAL(12,2) NOT NULL DEFAULT 0.00,
  source      VARCHAR(24) NOT NULL DEFAULT 'PACKAGE' COMMENT 'PACKAGE套餐带入 / MANUAL手动追加',
  join_discount TINYINT   NOT NULL DEFAULT 1 COMMENT '是否参与结算折扣',
  sort_no     INT         NOT NULL DEFAULT 0,
  operator_id VARCHAR(64) DEFAULT NULL COMMENT '操作人ID',
  created_at  DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_visit_combo (visit_no, combo_code),
  KEY idx_visit (visit_no, sort_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='订单-组合项目临时选择（V5，仅本次订单生效）';
