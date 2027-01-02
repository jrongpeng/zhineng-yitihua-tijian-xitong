-- ============================================================
-- N5 医保结算与目录匹配（表 + 页面先行，接口留 adapter）
-- 2027-01-02
-- 说明：不依赖当地医保接口即可先建结构；上传动作统一走 MedicareAdapter，
--       未配置时返回「医保接口未配置」而不是假装成功。
-- ============================================================

-- 1) 医保目录映射：本地体检项目/耗材 → 医保目录（编码 + 类别 + 自付比例 + 限价）
CREATE TABLE IF NOT EXISTS pe_medicare_catalog (
  id BIGINT NOT NULL AUTO_INCREMENT,
  catalog_type VARCHAR(16) NOT NULL DEFAULT 'ITEM' COMMENT 'ITEM 诊疗项目 / MATERIAL 耗材 / DRUG 药品',
  item_code VARCHAR(64) NOT NULL COMMENT '本地编码（ITEM 对应 pe_exam_item.item_code）',
  item_name VARCHAR(120) NOT NULL COMMENT '本地名称快照',
  yb_code VARCHAR(64) DEFAULT NULL COMMENT '医保目录编码',
  yb_name VARCHAR(160) DEFAULT NULL COMMENT '医保目录名称',
  yb_category VARCHAR(8) DEFAULT '乙' COMMENT '甲 / 乙 / 丙（丙类全额自付）',
  self_ratio DECIMAL(5,2) NOT NULL DEFAULT 0.00 COMMENT '乙类先行自付比例 %',
  limit_price DECIMAL(12,2) DEFAULT NULL COMMENT '医保限价（超出部分自付）',
  status TINYINT NOT NULL DEFAULT 1 COMMENT '1 启用 0 停用',
  remark VARCHAR(255) DEFAULT NULL,
  creator VARCHAR(64) DEFAULT NULL,
  create_time DATETIME DEFAULT CURRENT_TIMESTAMP,
  update_time DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_yb_catalog (catalog_type, item_code),
  KEY idx_yb_code (yb_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='医保目录映射';

-- 2) 医保结算单：与收费结算单一一对应，存医保区段与上传状态
CREATE TABLE IF NOT EXISTS pe_medicare_settle (
  id BIGINT NOT NULL AUTO_INCREMENT,
  settle_no VARCHAR(64) NOT NULL COMMENT 'YB-yyyyMMdd-####',
  settlement_id BIGINT DEFAULT NULL COMMENT '关联 exam_settlement.id',
  settlement_no VARCHAR(64) DEFAULT NULL,
  visit_no VARCHAR(64) NOT NULL,
  pe_no VARCHAR(32) DEFAULT NULL,
  person_name VARCHAR(64) DEFAULT NULL,
  id_card_no VARCHAR(32) DEFAULT NULL,
  insurance_type VARCHAR(16) NOT NULL DEFAULT 'EMPLOYEE' COMMENT 'EMPLOYEE 职工 / RESIDENT 居民 / RETIRE 离休 / OTHER',
  insurance_no VARCHAR(64) DEFAULT NULL COMMENT '医保卡号/电子凭证号',
  total_amount DECIMAL(12,2) NOT NULL DEFAULT 0.00 COMMENT '总金额',
  yb_amount DECIMAL(12,2) NOT NULL DEFAULT 0.00 COMMENT '纳入医保范围金额',
  self_amount DECIMAL(12,2) NOT NULL DEFAULT 0.00 COMMENT '个人自付（乙类先行自付 + 丙类 + 限价超出自付）',
  fund_amount DECIMAL(12,2) NOT NULL DEFAULT 0.00 COMMENT '统筹基金支付',
  account_amount DECIMAL(12,2) NOT NULL DEFAULT 0.00 COMMENT '个人账户支付',
  cash_amount DECIMAL(12,2) NOT NULL DEFAULT 0.00 COMMENT '现金/其他支付',
  fund_ratio DECIMAL(5,2) DEFAULT NULL COMMENT '本次使用的统筹比例 %',
  upload_status TINYINT NOT NULL DEFAULT 0 COMMENT '0 未上传 1 已上传待回执 2 回执成功 3 拒付',
  receipt_no VARCHAR(64) DEFAULT NULL COMMENT '回执号/结算ID',
  upload_time DATETIME DEFAULT NULL,
  adapter_code VARCHAR(32) DEFAULT NULL COMMENT '本次使用的 adapter（NONE/LOCAL/...）',
  error_msg VARCHAR(500) DEFAULT NULL,
  status TINYINT NOT NULL DEFAULT 1 COMMENT '1 正常 2 作废',
  void_reason VARCHAR(255) DEFAULT NULL,
  operator VARCHAR(64) DEFAULT NULL,
  remark VARCHAR(255) DEFAULT NULL,
  create_time DATETIME DEFAULT CURRENT_TIMESTAMP,
  update_time DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_yb_settle_no (settle_no),
  KEY idx_yb_visit (visit_no),
  KEY idx_yb_settlement (settlement_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='医保结算单';

-- 3) 医保结算明细：每行一个项目，存目录匹配与自付/统筹拆分
CREATE TABLE IF NOT EXISTS pe_medicare_settle_item (
  id BIGINT NOT NULL AUTO_INCREMENT,
  settle_id BIGINT NOT NULL,
  item_code VARCHAR(64) DEFAULT NULL,
  item_name VARCHAR(160) NOT NULL,
  yb_code VARCHAR(64) DEFAULT NULL,
  yb_category VARCHAR(8) DEFAULT NULL,
  self_ratio DECIMAL(5,2) DEFAULT 0.00,
  amount DECIMAL(12,2) NOT NULL DEFAULT 0.00 COMMENT '项目金额',
  yb_amount DECIMAL(12,2) NOT NULL DEFAULT 0.00 COMMENT '纳入范围',
  self_amount DECIMAL(12,2) NOT NULL DEFAULT 0.00,
  fund_amount DECIMAL(12,2) NOT NULL DEFAULT 0.00,
  matched TINYINT NOT NULL DEFAULT 0 COMMENT '1 已匹配目录 0 未匹配（全额自付）',
  remark VARCHAR(255) DEFAULT NULL,
  PRIMARY KEY (id),
  KEY idx_yb_item_settle (settle_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='医保结算明细';

-- 4) 拒付台账：医保拒付/扣款的原因与处理
CREATE TABLE IF NOT EXISTS pe_medicare_reject (
  id BIGINT NOT NULL AUTO_INCREMENT,
  settle_id BIGINT DEFAULT NULL,
  settle_no VARCHAR(64) DEFAULT NULL,
  visit_no VARCHAR(64) DEFAULT NULL,
  pe_no VARCHAR(32) DEFAULT NULL,
  reject_code VARCHAR(32) DEFAULT NULL COMMENT '医保拒付码',
  reject_reason VARCHAR(500) NOT NULL,
  reject_amount DECIMAL(12,2) NOT NULL DEFAULT 0.00,
  handle_status TINYINT NOT NULL DEFAULT 0 COMMENT '0 待处理 1 已整改 2 已申诉 3 放弃',
  handler VARCHAR(64) DEFAULT NULL,
  handle_time DATETIME DEFAULT NULL,
  handle_note VARCHAR(500) DEFAULT NULL,
  operator VARCHAR(64) DEFAULT NULL,
  create_time DATETIME DEFAULT CURRENT_TIMESTAMP,
  update_time DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  KEY idx_yb_reject_settle (settle_id),
  KEY idx_yb_reject_status (handle_status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='医保拒付台账';

-- 5) 演示用目录映射（本地项目 → 医保目录）：先给 6 条，便于页面「目录匹配」页签出数
INSERT INTO pe_medicare_catalog (catalog_type, item_code, item_name, yb_code, yb_name, yb_category, self_ratio, limit_price, status, remark, creator)
SELECT 'ITEM', t.item_code, t.item_name, t.yb_code, t.yb_name, t.yb_category, t.self_ratio, t.limit_price, 1, '演示数据（N5 先行）', 'system'
FROM (
  SELECT '001666' AS item_code, '既往史' AS item_name, '310200001' AS yb_code, '病史采集' AS yb_name, '甲' AS yb_category, 0.00 AS self_ratio, 10.00 AS limit_price
  UNION ALL SELECT '001179', '眼科病史', '310300001', '眼科检查', '甲', 0.00, 15.00
  UNION ALL SELECT '001190', '病史', '310400001', '耳鼻喉检查', '乙', 10.00, 20.00
  UNION ALL SELECT '001203', '妇科病史', '311200001', '妇科检查', '乙', 15.00, 25.00
  UNION ALL SELECT '001168', '外科病史', '310100001', '外科检查', '甲', 0.00, 12.00
  UNION ALL SELECT '001154', '内科病史', '310101001', '内科检查', '甲', 0.00, 12.00
) t
WHERE NOT EXISTS (SELECT 1 FROM pe_medicare_catalog c WHERE c.catalog_type='ITEM' AND c.item_code=t.item_code);
