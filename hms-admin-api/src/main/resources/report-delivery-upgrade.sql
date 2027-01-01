-- ============================================================
-- P1-2 电子报告对外交付：交付台账 + 交付日志（启动自举版，幂等）
-- 与 sql/report-delivery.sql 内容一致，本文件由 ReportDeliveryController 启动时执行
-- ============================================================

CREATE TABLE IF NOT EXISTS report_delivery (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',
  institution_id BIGINT NULL DEFAULT 0 COMMENT '机构ID',
  batch_no VARCHAR(32) NULL COMMENT '批次号：签发时生成，团体批次同一批共用',
  target_type VARCHAR(16) NOT NULL DEFAULT 'PERSON' COMMENT '交付对象：PERSON 个人 / UNIT 团体',
  pe_no VARCHAR(32) NULL COMMENT '体检号',
  report_no VARCHAR(64) NULL COMMENT '报告号',
  person_name VARCHAR(64) NULL COMMENT '受检人姓名',
  phone VARCHAR(32) NULL COMMENT '接收手机号',
  unit_name VARCHAR(200) NULL COMMENT '单位名称（团体交付）',
  delivery_type VARCHAR(16) NOT NULL DEFAULT 'LINK' COMMENT '交付方式：LINK 链接 / UNIT 团体批量',
  token VARCHAR(64) NOT NULL COMMENT '访问令牌（链接参数）',
  token_hash VARCHAR(64) NOT NULL COMMENT '防篡改签名 sha256(peNo|reportNo|expireAt|secret)',
  expire_at DATETIME NULL COMMENT '链接有效期',
  max_download INT NULL DEFAULT 10 COMMENT '最大下载次数',
  download_count INT NULL DEFAULT 0 COMMENT '已下载次数',
  first_download_at DATETIME NULL COMMENT '首次下载时间',
  last_download_at DATETIME NULL COMMENT '最近下载时间',
  status TINYINT NULL DEFAULT 1 COMMENT '状态：1 有效 / 2 已过期 / 3 已作废',
  watermark VARCHAR(120) NULL COMMENT '水印文案（姓名+手机尾号）',
  unit_code VARCHAR(16) NULL COMMENT '团体授权码',
  sms_code VARCHAR(8) NULL COMMENT '团体短信验证码',
  sms_expire DATETIME NULL COMMENT '短信验证码失效时间',
  sms_sent_at DATETIME NULL COMMENT '短信下发时间',
  verify_count INT NULL DEFAULT 0 COMMENT '验真次数',
  last_verify_at DATETIME NULL COMMENT '最近验真时间',
  push_status VARCHAR(16) NULL COMMENT '推送状态：空=未推送 / SENT 已推送 / FAIL 推送失败',
  push_reason VARCHAR(255) NULL COMMENT '推送结果说明',
  remark VARCHAR(255) NULL COMMENT '备注',
  created_by VARCHAR(64) NULL COMMENT '签发人',
  created_at DATETIME NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  updated_at DATETIME NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  PRIMARY KEY (id),
  UNIQUE KEY uk_delivery_token (token),
  KEY idx_delivery_pe_no (pe_no),
  KEY idx_delivery_batch (batch_no),
  KEY idx_delivery_status (status, expire_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='电子报告交付台账';

CREATE TABLE IF NOT EXISTS report_delivery_log (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',
  delivery_id BIGINT NULL COMMENT '交付记录ID',
  batch_no VARCHAR(32) NULL COMMENT '批次号',
  pe_no VARCHAR(32) NULL COMMENT '体检号',
  token VARCHAR(64) NULL COMMENT '令牌',
  action VARCHAR(24) NOT NULL COMMENT '动作：ISSUE / VERIFY / VIEW / DOWNLOAD / PUSH / REVOKE / UNIT_ISSUE / UNIT_VERIFY',
  result VARCHAR(16) NULL DEFAULT 'OK' COMMENT '结果：OK / DENY',
  detail VARCHAR(500) NULL COMMENT '说明（拒绝原因、下载文件名等）',
  ip VARCHAR(64) NULL COMMENT '客户端IP',
  user_agent VARCHAR(255) NULL COMMENT 'UA',
  created_at DATETIME NULL DEFAULT CURRENT_TIMESTAMP COMMENT '发生时间',
  PRIMARY KEY (id),
  KEY idx_dlog_delivery (delivery_id),
  KEY idx_dlog_action (action, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='电子报告交付/验真日志';

-- 报告就绪通知模板（短信 + 微信各一条，已存在同 code+通道则跳过）
INSERT INTO sys_message_template (institution_id, template_code, channel, title, content, status, variables, sign_name, remark)
SELECT 0, 'REPORT_READY', 1, '报告就绪通知（短信）',
       '【体检中心】{name}您好，您的体检报告已可在线查看（有效期至{date}）：{url} 报告仅供本人查阅，请勿转发。',
       1, '{name},{date},{url}', '体检中心', 'P1-2 电子报告交付自动创建'
 WHERE NOT EXISTS (SELECT 1 FROM sys_message_template WHERE template_code = 'REPORT_READY' AND channel = 1);

INSERT INTO sys_message_template (institution_id, template_code, channel, title, content, status, variables, sign_name, remark)
SELECT 0, 'REPORT_READY', 2, '报告就绪通知（微信）',
       '{name}您好，您的体检报告已可在线查看，有效期至{date}。查看：{url}（仅供本人查阅）',
       1, '{name},{date},{url}', '体检中心', 'P1-2 电子报告交付自动创建'
 WHERE NOT EXISTS (SELECT 1 FROM sys_message_template WHERE template_code = 'REPORT_READY' AND channel = 2);

INSERT INTO sys_message_template (institution_id, template_code, channel, title, content, status, variables, sign_name, remark)
SELECT 0, 'UNIT_REPORT_VERIFY_CODE', 1, '团体报告提取验证码',
       '【体检中心】{name}您好，您正在提取{unit}的团体体检报告，验证码{code}，{minute}分钟内有效。请勿转发。',
       1, '{name},{unit},{code},{minute}', '体检中心', 'P1-2 团体批量交付验证码'
 WHERE NOT EXISTS (SELECT 1 FROM sys_message_template WHERE template_code = 'UNIT_REPORT_VERIFY_CODE' AND channel = 1);
