-- ============================================================
-- S2-P1-4 / S4-S5 预留：电子签名三模式 + C 端三形态 系统参数
-- 幂等：已存在同键则不插入；参数中心（V2.0 参数中心）保存后即时生效
-- ============================================================
INSERT INTO sys_param (id, institution_id, param_key, param_value, param_type, default_value, overridable,
                       group_code, param_name, remark, created_by)
SELECT 7000000000000000001, 1000000000000000001, 'sign.mode', 'RSA', 5, 'RSA', 1,
       'sign', '电子签名/签章模式', 'GM=国密(SM2/SM3) / RSA=SHA-256 / THIRD=第三方签章服务商', 0
WHERE NOT EXISTS (SELECT 1 FROM sys_param WHERE param_key='sign.mode' AND is_deleted=0);

INSERT INTO sys_param (id, institution_id, param_key, param_value, param_type, default_value, overridable,
                       group_code, param_name, remark, created_by)
SELECT 7000000000000000002, 1000000000000000001, 'sign.provider', '', 1, '', 1,
       'sign', '第三方签章服务商', 'sign.mode=THIRD 时生效：服务商名称/接口标识（如 e签宝、法大大）', 0
WHERE NOT EXISTS (SELECT 1 FROM sys_param WHERE param_key='sign.provider' AND is_deleted=0);

INSERT INTO sys_param (id, institution_id, param_key, param_value, param_type, default_value, overridable,
                       group_code, param_name, remark, created_by)
SELECT 7000000000000000003, 1000000000000000001, 'sign.cert.alias', '', 1, '', 1,
       'sign', '签名证书别名', '国密/RSA 自签或 CA 证书在密钥库中的别名；第三方签章可留空', 0
WHERE NOT EXISTS (SELECT 1 FROM sys_param WHERE param_key='sign.cert.alias' AND is_deleted=0);

INSERT INTO sys_param (id, institution_id, param_key, param_value, param_type, default_value, overridable,
                       group_code, param_name, remark, created_by)
SELECT 7000000000000000004, 1000000000000000001, 'c.end.mode', 'MP_H5', 5, 'MP_H5', 1,
       'cend', 'C 端交付形态', 'MINIAPP=微信小程序 / MP_H5=公众号H5 / H5=独立H5（扫码或短信链接）', 0
WHERE NOT EXISTS (SELECT 1 FROM sys_param WHERE param_key='c.end.mode' AND is_deleted=0);

INSERT INTO sys_param (id, institution_id, param_key, param_value, param_type, default_value, overridable,
                       group_code, param_name, remark, created_by)
SELECT 7000000000000000005, 1000000000000000001, 'c.end.appid', '', 1, '', 1,
       'cend', '小程序 AppID', 'c.end.mode=MINIAPP 时必填（需已备案的小程序 AppID）', 0
WHERE NOT EXISTS (SELECT 1 FROM sys_param WHERE param_key='c.end.appid' AND is_deleted=0);

INSERT INTO sys_param (id, institution_id, param_key, param_value, param_type, default_value, overridable,
                       group_code, param_name, remark, created_by)
SELECT 7000000000000000006, 1000000000000000001, 'c.end.base_url', '', 1, '', 1,
       'cend', 'C 端对外地址', '公众号 H5 / 独立 H5 的对外访问域名（短信与报告二维码使用）', 0
WHERE NOT EXISTS (SELECT 1 FROM sys_param WHERE param_key='c.end.base_url' AND is_deleted=0);
