-- P1-1 启动自举：只做 CREATE TABLE IF NOT EXISTS（补列由 ensureColumn 完成）
CREATE TABLE IF NOT EXISTS sys_message_channel (
  id BIGINT NOT NULL AUTO_INCREMENT,
  institution_id BIGINT NULL DEFAULT 0,
  channel_code VARCHAR(16) NOT NULL,
  channel_name VARCHAR(32) NULL,
  provider VARCHAR(32) NULL DEFAULT 'NONE',
  provider_name VARCHAR(64) NULL,
  endpoint VARCHAR(255) NULL,
  access_key VARCHAR(128) NULL,
  access_secret VARCHAR(255) NULL,
  sign_name VARCHAR(64) NULL,
  template_id VARCHAR(64) NULL,
  daily_limit INT NULL DEFAULT 0,
  ready TINYINT NULL DEFAULT 0,
  status TINYINT NULL DEFAULT 1,
  remark VARCHAR(255) NULL,
  created_at DATETIME NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_channel_code (channel_code, institution_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='消息通道配置';

CREATE TABLE IF NOT EXISTS sys_message_blacklist (
  id BIGINT NOT NULL AUTO_INCREMENT,
  institution_id BIGINT NULL DEFAULT 0,
  channel_code VARCHAR(16) NULL,
  receiver VARCHAR(128) NOT NULL,
  reason VARCHAR(255) NULL,
  expire_at DATETIME NULL,
  status TINYINT NULL DEFAULT 1,
  created_by VARCHAR(64) NULL,
  created_at DATETIME NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  KEY idx_black_receiver (receiver, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='消息接收黑名单';
