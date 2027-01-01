-- 职业病处理意见（主数据）
-- 对应旧系统「职业病处理意见」列表：建议编码 + 建议内容，新增 / 编辑 / 删除，可按内容 / 拼音简码 / 编码检索
CREATE TABLE IF NOT EXISTS pe_occ_advice (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',
  advice_code VARCHAR(32) NOT NULL COMMENT '建议编码，JY+6位序号',
  content VARCHAR(1000) NOT NULL COMMENT '建议内容',
  pinyin_code VARCHAR(120) DEFAULT NULL COMMENT '拼音简码（按内容自动生成，供检索）',
  status_flag CHAR(1) NOT NULL DEFAULT '1' COMMENT '状态 1启用 0停用',
  sort_no INT NOT NULL DEFAULT 0 COMMENT '排序号',
  is_deleted TINYINT NOT NULL DEFAULT 0 COMMENT '逻辑删除 1已删除',
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  PRIMARY KEY (id),
  UNIQUE KEY uk_occ_advice_code (advice_code),
  KEY idx_occ_advice_deleted (is_deleted, sort_no, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='职业病处理意见主数据';
