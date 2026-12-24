-- ------------------------------------------------------------
-- 导检单版式（System Param: print.guide.layout）+ 体检中心抬头（print.center.*）
--   STD      标准表格（默认）
--   ZONE     分区勾选
--   TIMELINE 时段行程（单据标题：体检行程单）
--   COMPACT  双栏紧凑
--   CARD     卡片清单（单据标题：体检核对单）
--   CUSTOM   单据设计页拖拽保存的自定义稿
--
--   iText 与 HTML 两个通道共用同一套版式编码，抬头 / 页脚全部读 print.center.*；
--   积木报表通道由报表设计器自行排版，可通过 GuideSlipMainDataSet 的
--   center_name / center_name_en / center_addr / center_tel 字段绑定参数化抬头。
--
--   注意：参数按机构（institution_id）分开存。0 为全局缺省机构，
--   1000000000000000001 为本系统当前启用机构，两处都要写，才能保证
--   「引导单版式 / 中心名称」在参数中心与本机业务页同时生效。
--   新增院区时复制下方 INSERT 并替换 institution_id 即可。
--   幂等脚本，可重复执行（不覆盖已设置的值）。
-- ------------------------------------------------------------
INSERT INTO sys_param (institution_id, param_key, param_value, param_type, default_value, overridable, group_code, param_name, remark)
VALUES
(0, 'print.guide.layout', 'STD', 5, 'STD', 1, 'print', '导检单版式',
 'STD 标准表格 / ZONE 分区勾选 / TIMELINE 时段行程 / COMPACT 双栏紧凑 / CARD 卡片清单 / CUSTOM 自定义设计稿'),
(0, 'print.center.name', '阳光健康体检中心', 1, '阳光健康体检中心', 1, 'print', '体检中心名称',
 '导检单、行程单、核对单抬头统一读取该名称'),
(0, 'print.center.nameEn', 'SUNSHINE HEALTH CHECK-UP CENTER', 1, 'SUNSHINE HEALTH CHECK-UP CENTER', 1, 'print', '体检中心英文名',
 '打印在中文名称下方的英文副标题'),
(0, 'print.center.addr', 'XX 市 XX 区 XX 路 88 号', 1, 'XX 市 XX 区 XX 路 88 号', 1, 'print', '体检中心地址',
 '导检单页脚地址栏'),
(0, 'print.center.tel', '400-800-1200', 1, '400-800-1200', 1, 'print', '体检中心咨询电话',
 '导检单页脚咨询电话栏')
ON DUPLICATE KEY UPDATE
  param_name = VALUES(param_name),
  remark     = VALUES(remark),
  updated_at = NOW();

INSERT INTO sys_param (institution_id, param_key, param_value, param_type, default_value, overridable, group_code, param_name, remark)
VALUES
(1000000000000000001, 'print.guide.layout', 'STD', 5, 'STD', 1, 'print', '导检单版式',
 'STD 标准表格 / ZONE 分区勾选 / TIMELINE 时段行程 / COMPACT 双栏紧凑 / CARD 卡片清单 / CUSTOM 自定义设计稿'),
(1000000000000000001, 'print.center.name', '阳光健康体检中心', 1, '阳光健康体检中心', 1, 'print', '体检中心名称',
 '导检单、行程单、核对单抬头统一读取该名称'),
(1000000000000000001, 'print.center.nameEn', 'SUNSHINE HEALTH CHECK-UP CENTER', 1, 'SUNSHINE HEALTH CHECK-UP CENTER', 1, 'print', '体检中心英文名',
 '打印在中文名称下方的英文副标题'),
(1000000000000000001, 'print.center.addr', 'XX 市 XX 区 XX 路 88 号', 1, 'XX 市 XX 区 XX 路 88 号', 1, 'print', '体检中心地址',
 '导检单页脚地址栏'),
(1000000000000000001, 'print.center.tel', '400-800-1200', 1, '400-800-1200', 1, 'print', '体检中心咨询电话',
 '导检单页脚咨询电话栏')
ON DUPLICATE KEY UPDATE
  param_name = VALUES(param_name),
  remark     = VALUES(remark),
  updated_at = NOW();
