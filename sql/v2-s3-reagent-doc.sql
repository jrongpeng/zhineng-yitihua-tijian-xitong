-- =============================================================
-- S3 / N2 试剂出入库单据化 + 批号-体检号追溯
-- 与既有 pe_reagent / pe_reagent_batch / pe_reagent_flow 配合：
--   入库单确认 → 建/加批号 + 写 IN 流水
--   出库单确认 → 校验并扣批号 + 写 OUT 流水
--   盘点单确认 → 按实盘调平批号 + 写 ADJUST 流水
--   使用登记   → batch_id 关联体检号，支持按批号反查受影响体检
-- =============================================================

CREATE TABLE IF NOT EXISTS pe_reagent_in_order (
  order_id      BIGINT       NOT NULL AUTO_INCREMENT,
  order_no      VARCHAR(32)  NOT NULL COMMENT 'RK-yyyyMMdd-####',
  in_type       VARCHAR(16)  NOT NULL DEFAULT 'PURCHASE' COMMENT 'PURCHASE 采购入库 / RETURN 退货入库 / DONATE 赠送',
  supplier      VARCHAR(120) NULL,
  invoice_no    VARCHAR(60)  NULL COMMENT '随货单 / 发票号',
  total_qty     DECIMAL(12,2) NOT NULL DEFAULT 0,
  total_amount  DECIMAL(12,2) NOT NULL DEFAULT 0,
  status        VARCHAR(12)  NOT NULL DEFAULT 'DRAFT' COMMENT 'DRAFT 草稿 / CONFIRMED 已入库 / CANCELLED 已作废',
  operator      VARCHAR(40)  NULL,
  confirm_by    VARCHAR(40)  NULL,
  confirm_time  DATETIME     NULL,
  remark        VARCHAR(255) NULL,
  create_time   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_time   DATETIME     NULL ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (order_id),
  UNIQUE KEY uk_in_no (order_no),
  KEY idx_in_status (status, create_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='试剂入库单';

CREATE TABLE IF NOT EXISTS pe_reagent_in_item (
  item_id         BIGINT       NOT NULL AUTO_INCREMENT,
  order_id        BIGINT       NOT NULL,
  reagent_id      BIGINT       NOT NULL,
  reagent_code    VARCHAR(32)  NULL,
  reagent_name    VARCHAR(120) NULL,
  batch_id        BIGINT       NULL COMMENT '确认入库时写入/新建的批号主键',
  batch_no        VARCHAR(60)  NOT NULL,
  production_date DATE         NULL,
  expire_date     DATE         NOT NULL,
  qty             DECIMAL(12,2) NOT NULL DEFAULT 0,
  unit_price      DECIMAL(12,2) NOT NULL DEFAULT 0,
  amount          DECIMAL(12,2) NOT NULL DEFAULT 0,
  remark          VARCHAR(255) NULL,
  PRIMARY KEY (item_id),
  KEY idx_in_item_order (order_id),
  KEY idx_in_item_batch (batch_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='试剂入库单明细';

CREATE TABLE IF NOT EXISTS pe_reagent_out_order (
  order_id     BIGINT       NOT NULL AUTO_INCREMENT,
  order_no     VARCHAR(32)  NOT NULL COMMENT 'CK-yyyyMMdd-####',
  out_type     VARCHAR(16)  NOT NULL DEFAULT 'USE' COMMENT 'USE 科室领用 / SCRAP 报废 / RETURN 退库',
  dept_name    VARCHAR(60)  NULL COMMENT '领用/报废科室',
  purpose      VARCHAR(120) NULL COMMENT '用途说明，如 生化日检',
  total_qty    DECIMAL(12,2) NOT NULL DEFAULT 0,
  status       VARCHAR(12)  NOT NULL DEFAULT 'DRAFT' COMMENT 'DRAFT / CONFIRMED / CANCELLED',
  operator     VARCHAR(40)  NULL,
  confirm_by   VARCHAR(40)  NULL,
  confirm_time DATETIME     NULL,
  remark       VARCHAR(255) NULL,
  create_time  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_time  DATETIME     NULL ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (order_id),
  UNIQUE KEY uk_out_no (order_no),
  KEY idx_out_status (status, create_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='试剂出库单';

CREATE TABLE IF NOT EXISTS pe_reagent_out_item (
  item_id      BIGINT       NOT NULL AUTO_INCREMENT,
  order_id     BIGINT       NOT NULL,
  reagent_id   BIGINT       NOT NULL,
  reagent_code VARCHAR(32)  NULL,
  reagent_name VARCHAR(120) NULL,
  batch_id     BIGINT       NOT NULL,
  batch_no     VARCHAR(60)  NULL,
  expire_date  DATE         NULL,
  book_qty     DECIMAL(12,2) NOT NULL DEFAULT 0 COMMENT '出库时批号账面库存快照',
  qty          DECIMAL(12,2) NOT NULL DEFAULT 0,
  remark       VARCHAR(255) NULL,
  PRIMARY KEY (item_id),
  KEY idx_out_item_order (order_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='试剂出库单明细';

CREATE TABLE IF NOT EXISTS pe_reagent_take_order (
  order_id     BIGINT       NOT NULL AUTO_INCREMENT,
  order_no     VARCHAR(32)  NOT NULL COMMENT 'PD-yyyyMMdd-####',
  take_date    DATE         NOT NULL,
  dept_name    VARCHAR(60)  NULL,
  diff_count   INT          NOT NULL DEFAULT 0 COMMENT '差异行数',
  status       VARCHAR(12)  NOT NULL DEFAULT 'DRAFT' COMMENT 'DRAFT / CONFIRMED / CANCELLED',
  operator     VARCHAR(40)  NULL,
  confirm_by   VARCHAR(40)  NULL,
  confirm_time DATETIME     NULL,
  remark       VARCHAR(255) NULL,
  create_time  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_time  DATETIME     NULL ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (order_id),
  UNIQUE KEY uk_take_no (order_no),
  KEY idx_take_status (status, take_date)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='试剂盘点单';

CREATE TABLE IF NOT EXISTS pe_reagent_take_item (
  item_id      BIGINT       NOT NULL AUTO_INCREMENT,
  order_id     BIGINT       NOT NULL,
  reagent_id   BIGINT       NOT NULL,
  reagent_code VARCHAR(32)  NULL,
  reagent_name VARCHAR(120) NULL,
  batch_id     BIGINT       NOT NULL,
  batch_no     VARCHAR(60)  NULL,
  book_qty     DECIMAL(12,2) NOT NULL DEFAULT 0,
  real_qty     DECIMAL(12,2) NOT NULL DEFAULT 0,
  diff_qty     DECIMAL(12,2) NOT NULL DEFAULT 0,
  remark       VARCHAR(255) NULL,
  PRIMARY KEY (item_id),
  KEY idx_take_item_order (order_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='试剂盘点单明细';

CREATE TABLE IF NOT EXISTS pe_reagent_usage (
  usage_id     BIGINT       NOT NULL AUTO_INCREMENT,
  batch_id     BIGINT       NOT NULL,
  batch_no     VARCHAR(60)  NULL,
  reagent_id   BIGINT       NOT NULL,
  reagent_name VARCHAR(120) NULL,
  pe_no        VARCHAR(32)  NOT NULL COMMENT '体检号',
  item_code    VARCHAR(32)  NULL COMMENT '体检项目编码',
  item_name    VARCHAR(100) NULL,
  qty          DECIMAL(12,2) NOT NULL DEFAULT 0,
  use_time     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  device_code  VARCHAR(32)  NULL,
  operator     VARCHAR(40)  NULL,
  remark       VARCHAR(255) NULL,
  create_time  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (usage_id),
  KEY idx_usage_batch (batch_id),
  KEY idx_usage_pe (pe_no),
  UNIQUE KEY uk_usage (batch_id, pe_no, item_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='试剂批号-体检号使用记录（召回追溯）';
