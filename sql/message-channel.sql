-- ============================================================
-- P1-1 消息通道落地（2027-01-01）
-- 既有表：sys_message_template（模板）、sys_message_log（发送记录）
-- 新增：sys_message_channel（通道与服务商配置）、sys_message_blacklist（黑名单）
-- 启动时由 MessageCenterController 的 @PostConstruct 幂等执行同等变更
-- （见 hms-admin-api/src/main/resources/message-upgrade.sql + ensureColumn）
-- ============================================================

-- 通道配置：一条 channel_code 一行，SMS / WECHAT / VOICE / SITE
CREATE TABLE IF NOT EXISTS sys_message_channel (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',
  institution_id BIGINT NULL DEFAULT 0,
  channel_code VARCHAR(16) NOT NULL COMMENT 'SMS 短信 / WECHAT 微信 / VOICE 语音 / SITE 站内',
  channel_name VARCHAR(32) NULL COMMENT '通道名称',
  provider VARCHAR(32) NULL DEFAULT 'NONE' COMMENT '服务商 LOCAL/ALIYUN_SMS/TENCENT_SMS/HTTP_GATEWAY/WECHAT_MP/NONE',
  provider_name VARCHAR(64) NULL COMMENT '服务商名称',
  endpoint VARCHAR(255) NULL COMMENT '服务商网关地址（HTTP_GATEWAY 必填）',
  access_key VARCHAR(128) NULL COMMENT 'AK / AppKey',
  access_secret VARCHAR(255) NULL COMMENT 'SK / AppSecret',
  sign_name VARCHAR(64) NULL COMMENT '短信签名 / 公众号名称',
  template_id VARCHAR(64) NULL COMMENT '三方模板ID（微信模板消息、语音模板）',
  daily_limit INT NULL DEFAULT 0 COMMENT '日发送上限，0=不限',
  ready TINYINT NULL DEFAULT 0 COMMENT '1=已接入可发送，0=未接入（发送会如实失败，不伪造）',
  status TINYINT NULL DEFAULT 1 COMMENT '1=启用 0=停用',
  remark VARCHAR(255) NULL,
  created_at DATETIME NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_channel_code (channel_code, institution_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='消息通道配置';

-- 黑名单：receiver 可为手机号 / openid / 体检号持有人电话
CREATE TABLE IF NOT EXISTS sys_message_blacklist (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',
  institution_id BIGINT NULL DEFAULT 0,
  channel_code VARCHAR(16) NULL COMMENT '空=全通道生效',
  receiver VARCHAR(128) NOT NULL COMMENT '手机号 / openId',
  reason VARCHAR(255) NULL COMMENT '拉黑原因（投诉、退订、号码无效等）',
  expire_at DATETIME NULL COMMENT '失效时间，空=永久',
  status TINYINT NULL DEFAULT 1 COMMENT '1=生效 0=解除',
  created_by VARCHAR(64) NULL,
  created_at DATETIME NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  KEY idx_black_receiver (receiver, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='消息接收黑名单';

-- 模板补列：必填变量、签名、三方模板ID
ALTER TABLE sys_message_template
  ADD COLUMN variables VARCHAR(255) NULL COMMENT '必填变量，逗号分隔（留空=按内容自动识别）' AFTER content,
  ADD COLUMN sign_name VARCHAR(64) NULL COMMENT '短信签名 / 公众号名称' AFTER variables,
  ADD COLUMN provider_template_id VARCHAR(64) NULL COMMENT '三方模板ID' AFTER sign_name,
  ADD COLUMN remark VARCHAR(255) NULL COMMENT '备注' AFTER status,
  ADD COLUMN updated_at DATETIME NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间' AFTER remark;

-- 发送记录补列：服务商、变量快照、操作人、计费条数
ALTER TABLE sys_message_log
  ADD COLUMN provider VARCHAR(32) NULL COMMENT '实际使用的服务商' AFTER channel,
  ADD COLUMN variables JSON NULL COMMENT '发送时的变量快照' AFTER content_snapshot,
  ADD COLUMN send_by VARCHAR(64) NULL COMMENT '发送人' AFTER variables,
  ADD COLUMN bill_count INT NULL DEFAULT 1 COMMENT '计费条数（长短信按 70 字/条拆分）' AFTER send_by,
  ADD COLUMN updated_at DATETIME NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间' AFTER created_at;
