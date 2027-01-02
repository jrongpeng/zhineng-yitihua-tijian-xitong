-- =====================================================================
-- N3 设备维保与校准：工单 + 停机登记
-- 幂等脚本：可重复执行
-- =====================================================================

CREATE TABLE IF NOT EXISTS pe_device_workorder (
  order_id     BIGINT       NOT NULL AUTO_INCREMENT,
  order_no     VARCHAR(32)  NOT NULL COMMENT '工单号 WO-yyyyMMdd-####',
  device_id    BIGINT       NOT NULL,
  device_code  VARCHAR(32)  DEFAULT NULL,
  device_name  VARCHAR(120) DEFAULT NULL,
  dept_name    VARCHAR(60)  DEFAULT NULL,
  order_type   VARCHAR(16)  NOT NULL DEFAULT 'CALIBRATE' COMMENT 'CALIBRATE 校准 / MAINTAIN 维保 / REPAIR 维修',
  plan_date    DATE         DEFAULT NULL COMMENT '计划执行日期',
  status       VARCHAR(16)  NOT NULL DEFAULT 'OPEN' COMMENT 'OPEN 待办 / DONE 已完成 / CANCELLED 已取消',
  priority     VARCHAR(8)   NOT NULL DEFAULT 'NORMAL' COMMENT 'NORMAL / URGENT（已逾期）',
  assignee     VARCHAR(40)  DEFAULT NULL COMMENT '责任工程师',
  record_id    BIGINT       DEFAULT NULL COMMENT '完成后关联 pe_device_record',
  done_date    DATE         DEFAULT NULL,
  result       VARCHAR(20)  DEFAULT NULL COMMENT '合格 / 不合格',
  cost         DECIMAL(10,2) DEFAULT NULL,
  remark       VARCHAR(500) DEFAULT NULL,
  create_time  DATETIME     DEFAULT CURRENT_TIMESTAMP,
  update_time  DATETIME     DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (order_id),
  UNIQUE KEY uk_order_no (order_no),
  UNIQUE KEY uk_order_plan (device_id, order_type, plan_date),
  KEY idx_order_status (status, plan_date)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='设备校准/维保工单';

CREATE TABLE IF NOT EXISTS pe_device_downtime (
  downtime_id   BIGINT       NOT NULL AUTO_INCREMENT,
  device_id     BIGINT       NOT NULL,
  device_code   VARCHAR(32)  DEFAULT NULL,
  device_name   VARCHAR(120) DEFAULT NULL,
  dept_name     VARCHAR(60)  DEFAULT NULL,
  start_time    DATETIME     NOT NULL,
  end_time      DATETIME     DEFAULT NULL,
  hours         DECIMAL(8,2) DEFAULT NULL COMMENT '停机时长（小时），结束后回填',
  reason        VARCHAR(255) DEFAULT NULL,
  prev_status   TINYINT      DEFAULT NULL COMMENT '登记停机前的设备状态（结束时按此恢复，避免把维修中误改回在用）',
  affected_items VARCHAR(500) DEFAULT NULL COMMENT '受影响项目（逗号分隔）',
  impact        VARCHAR(500) DEFAULT NULL COMMENT '对排期/报告的影响说明',
  operator      VARCHAR(40)  DEFAULT NULL,
  create_time   DATETIME     DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (downtime_id),
  KEY idx_dt_device (device_id, start_time),
  KEY idx_dt_open (end_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='设备停机登记';
