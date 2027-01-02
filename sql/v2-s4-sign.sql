-- =====================================================================
-- 二期 S4 · N4 报告电子签名与验真
-- 三种模式由系统参数 sign.mode 切换：GM 国密(SM2/SM3) / RSA(SHA256withRSA) / THIRD 第三方签章
-- =====================================================================

CREATE TABLE IF NOT EXISTS pe_report_sign (
  id             BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
  sign_no        VARCHAR(32)  NOT NULL COMMENT '签名流水号 SG-yyyyMMdd-0001',
  pe_no          VARCHAR(32)  NOT NULL COMMENT '体检号',
  visit_no       VARCHAR(64)      NULL COMMENT '就诊号',
  report_no      VARCHAR(32)      NULL COMMENT '报告号',
  report_type    VARCHAR(16)  NOT NULL DEFAULT 'GENERAL' COMMENT '报告类型 GENERAL 个人总检 / OCC 职业体检 / GROUP 单位团体',
  sign_mode      VARCHAR(8)   NOT NULL COMMENT '签名模式 GM/RSA/THIRD',
  digest_alg     VARCHAR(8)   NOT NULL COMMENT '摘要算法 SM3/SHA-256',
  content_text   TEXT         NOT NULL COMMENT '被签名的规范化清单（可完整复现验签）',
  content_digest VARCHAR(128) NOT NULL COMMENT '清单摘要（十六进制）',
  signature      TEXT         NOT NULL COMMENT '签名值 Base64',
  key_fp         VARCHAR(64)      NULL COMMENT '签名密钥指纹（公钥摘要前 16 字节）',
  cert_sn        VARCHAR(64)      NULL COMMENT '证书序列号/别名',
  provider       VARCHAR(64)      NULL COMMENT '第三方签章服务商',
  signed_by      VARCHAR(32)      NULL COMMENT '签名人',
  sign_time      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '签名时间',
  verify_count   INT          NOT NULL DEFAULT 0 COMMENT '累计验签次数',
  last_verify_at DATETIME         NULL COMMENT '最近验签时间',
  last_verify_ok TINYINT          NULL COMMENT '最近验签结果 1 通过 / 0 失败',
  status         TINYINT      NOT NULL DEFAULT 1 COMMENT '1 有效 / 0 已作废',
  remark         VARCHAR(255)     NULL COMMENT '作废原因等备注',
  PRIMARY KEY (id),
  UNIQUE KEY uk_sign_no (sign_no),
  KEY idx_pe (pe_no),
  KEY idx_report (report_no),
  KEY idx_time (sign_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='报告电子签名台账';

-- 本地密钥目录（GM/RSA 自签密钥落盘位置）、密钥库密码
INSERT INTO sys_param (param_key, param_name, param_value, group_code, remark)
SELECT 'sign.keydir', '签名密钥目录', 'D:/DownLoad/hms-keys', 'sign', 'GM/RSA 自签密钥对落盘目录，勿放系统盘临时目录'
WHERE NOT EXISTS (SELECT 1 FROM sys_param WHERE param_key = 'sign.keydir');

INSERT INTO sys_param (param_key, param_name, param_value, group_code, remark)
SELECT 'sign.keypass', '密钥库口令', '', 'sign', '预留：接入 PKCS#12 证书库时使用；为空表示使用本地自签密钥'
WHERE NOT EXISTS (SELECT 1 FROM sys_param WHERE param_key = 'sign.keypass');
