-- C 端微信身份绑定（公众号网页授权 / 小程序 code2Session 共用）
-- 幂等：表已存在不重建；参数 c.end.appsecret 已在 SysParamService.DEFS 注册
CREATE TABLE IF NOT EXISTS pe_c_identity (
  id              BIGINT       NOT NULL COMMENT '主键（时间戳*100000+随机）',
  channel         VARCHAR(16)  NOT NULL COMMENT '来源通道：MINIAPP 小程序 / MP_H5 公众号 H5',
  openid          VARCHAR(64)  NOT NULL COMMENT '微信 openid',
  unionid         VARCHAR(64)  DEFAULT '' COMMENT '微信 unionid（多应用打通时用）',
  person_id       BIGINT       DEFAULT NULL COMMENT 'pe_person.person_id',
  pe_no           VARCHAR(32)  NOT NULL COMMENT '体检号',
  phone4          VARCHAR(4)   DEFAULT '' COMMENT '绑定当时校验的手机号后四位',
  bind_count      INT          DEFAULT 1 COMMENT '绑定/换绑次数',
  create_time     DATETIME     DEFAULT CURRENT_TIMESTAMP,
  last_login_time DATETIME     DEFAULT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_channel_openid (channel, openid),
  KEY idx_pe_no (pe_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='C端微信身份与体检号绑定';

INSERT INTO sys_param (id, institution_id, param_key, param_value, param_type, default_value, overridable,
                       group_code, param_name, remark, created_by)
SELECT 7000000000000000007, 1000000000000000001, 'c.end.appsecret', '', 1, '', 1,
       'cend', 'AppSecret', '与 AppID 配对的密钥，仅服务端使用；公众号网页授权与小程序 code2Session 都需要', 0
WHERE NOT EXISTS (SELECT 1 FROM sys_param WHERE param_key='c.end.appsecret' AND is_deleted=0);

INSERT INTO sys_param (id, institution_id, param_key, param_value, param_type, default_value, overridable,
                       group_code, param_name, remark, created_by)
SELECT 7000000000000000008, 1000000000000000001, 'c.end.dev', '0', 5, '0', 1,
       'cend', '微信授权联调通道', '1=允许模拟 openid 跑通绑定链路，仅本地联调；生产必须 0', 0
WHERE NOT EXISTS (SELECT 1 FROM sys_param WHERE param_key='c.end.dev' AND is_deleted=0);
