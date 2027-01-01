-- P0-2 收费台 / 退费 / 班结对账 / 发票台账
-- 说明：老表（pe_payment、pe_invoice_info）的补字段由 CashierController 启动时按
-- information_schema 判断后增量补，避免每次启动都报「列已存在」。
-- 本文件只放新建表，可重复执行。

-- 收费台班结（一次开班 → 一次关班 = 一条记录，日结/现金对账按它出）
CREATE TABLE IF NOT EXISTS pe_cashier_shift (
  id             BIGINT        NOT NULL AUTO_INCREMENT COMMENT '主键',
  shift_no       VARCHAR(64)   NOT NULL COMMENT '班次号 S+日期-序号',
  cashier        VARCHAR(64)   NOT NULL COMMENT '收银员',
  cashier_id     BIGINT        NULL COMMENT '收银员ID',
  start_at       DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '开班时间',
  end_at         DATETIME      NULL COMMENT '关班时间',
  status         VARCHAR(16)   NOT NULL DEFAULT 'OPEN' COMMENT 'OPEN 进行中 / CLOSED 已关班',
  opening_cash   DECIMAL(12,2) NOT NULL DEFAULT 0.00 COMMENT '备用金（开班现金）',
  cash_in        DECIMAL(12,2) NOT NULL DEFAULT 0.00 COMMENT '本班现金收款',
  cash_out       DECIMAL(12,2) NOT NULL DEFAULT 0.00 COMMENT '本班现金退款',
  cash_should    DECIMAL(12,2) NOT NULL DEFAULT 0.00 COMMENT '应有现金 = 备用金 + 现金收款 - 现金退款',
  cash_actual    DECIMAL(12,2) NULL COMMENT '实盘现金',
  diff_cash      DECIMAL(12,2) NULL COMMENT '长短款（实盘 - 应有）',
  pay_summary    TEXT          NULL COMMENT '本班各渠道汇总（JSON）',
  order_count    INT           NOT NULL DEFAULT 0 COMMENT '本班收款笔数',
  refund_count   INT           NOT NULL DEFAULT 0 COMMENT '本班退款笔数',
  invoice_count  INT           NOT NULL DEFAULT 0 COMMENT '本班开票张数',
  closed_by      VARCHAR(64)   NULL COMMENT '关班经办人',
  remark         VARCHAR(255)  NULL COMMENT '备注 / 长短款说明',
  institution_id BIGINT        NOT NULL DEFAULT 1 COMMENT '机构',
  created_at     DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at     DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_shift_no (shift_no),
  KEY idx_shift_cashier (cashier, status),
  KEY idx_shift_start (start_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='收费台班次（班结日结与现金对账）';

-- 退费申请与执行（申请 → 审批 → 退款三步都留痕，退款金额一律存正数）
CREATE TABLE IF NOT EXISTS pe_refund (
  id             BIGINT        NOT NULL AUTO_INCREMENT COMMENT '主键',
  refund_no      VARCHAR(64)   NOT NULL COMMENT '退费单号 RF+日期+序号',
  visit_no       VARCHAR(64)   NOT NULL COMMENT '体检号',
  order_id       BIGINT        NULL COMMENT '订单ID',
  amount         DECIMAL(12,2) NOT NULL DEFAULT 0.00 COMMENT '退费金额（正数）',
  refund_type    VARCHAR(16)   NOT NULL DEFAULT 'PART' COMMENT 'ALL 全额退 / PART 部分退 / ITEM 按项目退',
  reason         VARCHAR(255)  NULL COMMENT '退费原因',
  item_codes     VARCHAR(1000) NULL COMMENT '退费项目（编码:名称 逗号分隔）',
  status         VARCHAR(16)   NOT NULL DEFAULT 'APPLY' COMMENT 'APPLY 待审批 / APPROVED 已批准 / REJECTED 已驳回 / DONE 已退款',
  apply_user     VARCHAR(64)   NULL COMMENT '申请人',
  apply_at       DATETIME      NULL COMMENT '申请时间',
  approver       VARCHAR(64)   NULL COMMENT '审批人',
  approve_at     DATETIME      NULL COMMENT '审批时间',
  approve_opinion VARCHAR(255) NULL COMMENT '审批意见',
  channel        VARCHAR(32)   NULL COMMENT '退款渠道（原路退回 / 现金 / 转账）',
  trade_no       VARCHAR(64)   NULL COMMENT '退款流水号',
  payer_name     VARCHAR(64)   NULL COMMENT '领款人签字',
  cashier        VARCHAR(64)   NULL COMMENT '执行退款收银员',
  done_at        DATETIME      NULL COMMENT '退款完成时间',
  shift_id       BIGINT        NULL COMMENT '归属班次',
  institution_id BIGINT        NOT NULL DEFAULT 1,
  created_at     DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at     DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  is_deleted     TINYINT       NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_refund_no (refund_no),
  KEY idx_refund_visit (visit_no),
  KEY idx_refund_status (status),
  KEY idx_refund_shift (shift_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='退费申请与执行（含审批留痕）';
