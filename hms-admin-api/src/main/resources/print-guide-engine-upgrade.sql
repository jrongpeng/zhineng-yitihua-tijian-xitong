-- ------------------------------------------------------------
-- 导检单打印方式（System Param: print.guide.engine）
--   JIMU  积木报表（JimuReport 在线设计稿直接输出）
--   ITEXT 后端 iText PDF 模板生成 PDF 后打印
--   HTML  前端本地单据模板（slipTemplate）+ 隐藏 iframe 直出
--   登记管理 / 现场登记的导检单「打印」「预览」均按该参数选择出单通道，改完即时生效。
--   幂等脚本，可重复执行。
-- ------------------------------------------------------------
INSERT INTO sys_param (institution_id, param_key, param_value, param_type, default_value, overridable, group_code, param_name, remark)
VALUES (0, 'print.guide.engine', 'JIMU', 5, 'JIMU', 1, 'print', '导检单打印方式',
        'JIMU 积木报表 / ITEXT iText PDF 模板 / HTML 前端本地模板；打印与预览导检单时按该参数选择出单通道')
ON DUPLICATE KEY UPDATE
  param_value   = VALUES(param_value),
  param_type    = VALUES(param_type),
  default_value = VALUES(default_value),
  overridable   = VALUES(overridable),
  group_code    = VALUES(group_code),
  param_name    = VALUES(param_name),
  remark        = VALUES(remark),
  updated_at    = NOW();
