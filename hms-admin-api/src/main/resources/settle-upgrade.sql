-- 结算 / 收费模式（settle.charge.mode）配套表：开票信息
-- SEPARATE 结算收费分开：登记收费界面只做结算 + 开票，收费由收费台单独写 pe_payment
CREATE TABLE IF NOT EXISTS pe_invoice_info (
  id            BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
  visit_no      VARCHAR(32)  NOT NULL COMMENT '体检号（一个体检号一张开票信息，重存覆盖）',
  order_id      BIGINT       NULL COMMENT '订单ID（可为空）',
  invoice_type  VARCHAR(16)  NOT NULL DEFAULT '个人' COMMENT '个人 / 单位',
  title         VARCHAR(128) NULL COMMENT '发票抬头',
  tax_no        VARCHAR(64)  NULL COMMENT '税号',
  tel           VARCHAR(32)  NULL COMMENT '联系电话',
  addr          VARCHAR(255) NULL COMMENT '发票地址',
  bank          VARCHAR(128) NULL COMMENT '开户银行',
  acct          VARCHAR(64)  NULL COMMENT '银行账号',
  email         VARCHAR(128) NULL COMMENT '邮箱地址',
  amount        DECIMAL(12,2) NOT NULL DEFAULT 0.00 COMMENT '开票金额',
  remark        VARCHAR(255) NULL COMMENT '备注',
  creator       VARCHAR(64)  NULL COMMENT '操作人',
  created_at    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_invoice_visit (visit_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='开票信息（结算收费分开模式的发票登记）';
