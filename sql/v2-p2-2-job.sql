-- ============================================================
-- P2-2 定时任务中心：任务运行日志
-- 2027-01-02
-- ============================================================

CREATE TABLE IF NOT EXISTS sys_job_log (
  id           BIGINT       NOT NULL AUTO_INCREMENT,
  job_code     VARCHAR(32)  NOT NULL COMMENT '任务编码',
  job_name     VARCHAR(64)  NOT NULL COMMENT '任务名称',
  run_type     TINYINT      NOT NULL DEFAULT 1 COMMENT '1 自动调度 / 2 手动触发',
  start_time   DATETIME     NOT NULL,
  end_time     DATETIME     NULL,
  duration_ms  INT          NOT NULL DEFAULT 0,
  status       TINYINT      NOT NULL DEFAULT 1 COMMENT '1 成功 / 2 失败',
  affected     INT          NOT NULL DEFAULT 0 COMMENT '影响行数',
  message      VARCHAR(512) NULL,
  PRIMARY KEY (id),
  KEY idx_job_code (job_code, start_time),
  KEY idx_job_time (start_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='定时任务运行日志';

-- 任务本身由 Java @Scheduled 定义，库表只存运行痕迹，不需要预置数据。
