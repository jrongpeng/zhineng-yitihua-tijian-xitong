-- N9 经营分析成本模型落地（2027-01-02）
-- 口径：不虚构成本。以「检查项目 × 成本项 × 单位成本」为实算基础，未维护项目回退「科室成本率估算」，
-- 任何毛利都带 costSource（ITEM 实算 / RATE 估算），界面照实标注。

CREATE TABLE IF NOT EXISTS biz_cost_category (
  id          BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
  cat_code    VARCHAR(16)  NOT NULL COMMENT 'LABOR/MATERIAL/DEPRECIATION/RENT/OTHER',
  cat_name    VARCHAR(32)  NOT NULL COMMENT '人力/耗材/设备折旧/场地/其他',
  sort_no     INT          NOT NULL DEFAULT 10,
  status_flag TINYINT      NOT NULL DEFAULT 1 COMMENT '1 启用 0 停用',
  remark      VARCHAR(200) NULL,
  updated_by  VARCHAR(64)  NULL,
  updated_at  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_cost_cat (cat_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='成本项字典';

CREATE TABLE IF NOT EXISTS biz_cost_item (
  id          BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
  item_code   VARCHAR(30)  NOT NULL COMMENT 'pe_exam_item.item_code',
  item_name   VARCHAR(100) NOT NULL COMMENT '冗余项目名，便于列表展示',
  dept_name   VARCHAR(50)  NULL,
  cat_code    VARCHAR(16)  NOT NULL COMMENT 'biz_cost_category.cat_code',
  unit_cost   DECIMAL(10,2) NOT NULL DEFAULT 0 COMMENT '每例单位成本（元）',
  source_flag TINYINT      NOT NULL DEFAULT 1 COMMENT '1 手工维护 9 默认值',
  effective_date DATE      NULL COMMENT '生效日期（只做留痕，不做分段计算）',
  remark      VARCHAR(200) NULL,
  updated_by  VARCHAR(64)  NULL,
  updated_at  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_cost_item (item_code, cat_code),
  KEY idx_cost_item_code (item_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='检查项目单位成本（按成本项拆分）';

CREATE TABLE IF NOT EXISTS biz_contract_intent (
  id            BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
  contract_no   VARCHAR(32)  NOT NULL COMMENT 'grp_contract.contract_no',
  company_id    BIGINT       NULL,
  company_name  VARCHAR(100) NULL,
  intent        VARCHAR(16)  NOT NULL DEFAULT 'PENDING' COMMENT 'RENEW 续签 / DECLINE 不续签 / PENDING 待定',
  expect_amount DECIMAL(12,2) NULL COMMENT '预估续签金额',
  expect_people INT          NULL,
  note          VARCHAR(500) NULL,
  recorded_by   VARCHAR(64)  NULL,
  recorded_at   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_intent_contract (contract_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='单位合同续签意向（手工录入）';

-- 成本项字典初始化（幂等）
INSERT INTO biz_cost_category (cat_code, cat_name, sort_no, status_flag, remark)
VALUES ('LABOR', '人力', 10, 1, '医生/护士/技师工时'),
       ('MATERIAL', '耗材', 20, 1, '试剂、一次性耗材'),
       ('DEPRECIATION', '设备折旧', 30, 1, '设备按次分摊折旧'),
       ('RENT', '场地', 40, 1, '场地与水电按次分摊'),
       ('OTHER', '其他', 90, 1, '外送、维保等其他直接成本')
ON DUPLICATE KEY UPDATE cat_name = VALUES(cat_name), sort_no = VALUES(sort_no);
