-- 经营分析（P2-6）成本率表留档
-- 说明：库里没有「项目成本 / 耗材成本」字段，毛利一律按「收费额 × 成本率」估算。
-- 成本率由院内维护（页面「成本率」抽屉），首次启动由 BizAnalysisController 写入默认值（source_flag=9）。

CREATE TABLE IF NOT EXISTS biz_cost_rate (
  rate_id     BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
  rate_type   VARCHAR(16)  NOT NULL COMMENT 'DEPT 科室 / CHANNEL 渠道 / DEFAULT 兜底',
  rate_key    VARCHAR(64)  NOT NULL COMMENT '科室名 / 渠道编码 / *',
  rate_value  DECIMAL(6,4) NOT NULL DEFAULT 0 COMMENT '成本率 0~1',
  source_flag TINYINT      NOT NULL DEFAULT 9 COMMENT '1 手工维护 9 默认值',
  remark      VARCHAR(200) NULL,
  updated_by  VARCHAR(64)  NULL,
  updated_at  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (rate_id),
  UNIQUE KEY uk_cost_rate (rate_type, rate_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='经营分析成本率';
