-- ------------------------------------------------------------
-- 真实打印出纸目的地（System Param）
--   print.printer.name  出纸打印机名称：
--       ''        虚拟打印机：后端把 PDF 落到 print.pdf.dir，前端提示完整路径
--       'DEFAULT' 系统默认打印机
--       其他      本机打印机名称（忽略大小写、支持模糊包含匹配）
--   print.pdf.dir       虚拟打印目录，默认 D:/hms-print
--   幂等脚本，可重复执行。
-- ------------------------------------------------------------
INSERT INTO sys_param (institution_id, param_key, param_value, param_type, default_value, overridable, group_code, param_name, remark)
VALUES (0, 'print.printer.name', '', 1, '', 1, 'print', '出纸打印机名称',
        '填写本机打印机名称即真实送该打印机出纸（DEFAULT=系统默认打印机）；留空走虚拟打印机，后端把 PDF 存到「虚拟打印目录」并返回文件路径')
ON DUPLICATE KEY UPDATE
  param_type    = VALUES(param_type),
  default_value = VALUES(default_value),
  overridable   = VALUES(overridable),
  group_code    = VALUES(group_code),
  param_name    = VALUES(param_name),
  remark        = VALUES(remark),
  updated_at    = NOW();

INSERT INTO sys_param (institution_id, param_key, param_value, param_type, default_value, overridable, group_code, param_name, remark)
VALUES (0, 'print.pdf.dir', 'D:/hms-print', 1, 'D:/hms-print', 1, 'print', '虚拟打印目录（PDF 落地）',
        '未配置打印机时，导检单/条码单/检查单/申请单的 PDF 按「单据-体检号-时间戳.pdf」存到该目录，打印提示中显示完整路径')
ON DUPLICATE KEY UPDATE
  param_type    = VALUES(param_type),
  default_value = VALUES(default_value),
  overridable   = VALUES(overridable),
  group_code    = VALUES(group_code),
  param_name    = VALUES(param_name),
  remark        = VALUES(remark),
  updated_at    = NOW();
