-- ============================================================
-- P1-3 排队叫号与导检（分诊队列 / 检查室窗口 / 叫号流水）
-- 与 resources/queue-upgrade.sql 内容一致；本文件供手工执行对齐
-- ============================================================

CREATE TABLE IF NOT EXISTS pe_queue_room (
  id             BIGINT       NOT NULL AUTO_INCREMENT,
  institution_id BIGINT       NOT NULL DEFAULT 0,
  dept_code      VARCHAR(20)  NOT NULL,
  dept_name      VARCHAR(50)  NOT NULL DEFAULT '',
  room_no        VARCHAR(20)  NOT NULL,
  room_name      VARCHAR(64)  NULL,
  status_flag    TINYINT      NOT NULL DEFAULT 1,
  sort_no        INT          NOT NULL DEFAULT 10,
  remark         VARCHAR(255) NULL,
  created_at     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_qroom (dept_code, room_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='检查室/叫号窗口';

CREATE TABLE IF NOT EXISTS pe_queue_ticket (
  id             BIGINT       NOT NULL AUTO_INCREMENT,
  institution_id BIGINT       NOT NULL DEFAULT 0,
  queue_date     DATE         NOT NULL,
  dept_code      VARCHAR(20)  NOT NULL,
  dept_name      VARCHAR(50)  NOT NULL DEFAULT '',
  ticket_no      VARCHAR(16)  NOT NULL,
  seq_no         INT          NOT NULL DEFAULT 0,
  pe_no          VARCHAR(20)  NULL,
  person_name    VARCHAR(50)  NOT NULL DEFAULT '',
  sex_name       VARCHAR(8)   NULL,
  age            INT          NULL,
  phone          VARCHAR(32)  NULL,
  unit_name      VARCHAR(200) NULL,
  priority       TINYINT      NOT NULL DEFAULT 0,
  priority_reason VARCHAR(100) NULL,
  source         VARCHAR(16)  NOT NULL DEFAULT 'ONSITE',
  status         TINYINT      NOT NULL DEFAULT 1,
  room_no        VARCHAR(20)  NULL,
  call_count     INT          NOT NULL DEFAULT 0,
  issued_at      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  first_call_at  DATETIME     NULL,
  last_call_at   DATETIME     NULL,
  start_at       DATETIME     NULL,
  finish_at      DATETIME     NULL,
  wait_seconds   INT          NULL,
  serve_seconds  INT          NULL,
  operator       VARCHAR(64)  NULL,
  remark         VARCHAR(255) NULL,
  created_at     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_qticket (queue_date, dept_code, ticket_no),
  KEY idx_qt_queue (queue_date, dept_code, status, priority, seq_no),
  KEY idx_qt_pe (pe_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='分诊排队票（取号-呼号-检查中-完成/过号）';

CREATE TABLE IF NOT EXISTS pe_queue_log (
  id          BIGINT       NOT NULL AUTO_INCREMENT,
  ticket_id   BIGINT       NOT NULL,
  queue_date  DATE         NOT NULL,
  dept_code   VARCHAR(20)  NOT NULL,
  ticket_no   VARCHAR(16)  NULL,
  pe_no       VARCHAR(20)  NULL,
  action      VARCHAR(16)  NOT NULL,
  from_status TINYINT      NULL,
  to_status   TINYINT      NULL,
  room_no     VARCHAR(20)  NULL,
  detail      VARCHAR(500) NULL,
  operator    VARCHAR(64)  NULL,
  created_at  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  KEY idx_ql_ticket (ticket_id),
  KEY idx_ql_date (queue_date, dept_code, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='叫号流水（ISSUE/CALL/START/FINISH/SKIP/RECALL/CANCEL）';
