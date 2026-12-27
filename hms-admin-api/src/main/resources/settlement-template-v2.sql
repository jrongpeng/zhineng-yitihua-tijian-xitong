-- =============================================================================
-- 体检结算单 V2 模板入报表模板表（sys_slip_template）
--
-- 背景：结算单第二版（无框线信息带 + 明细表 + 右对齐合计/大写 + 支付卡片 + 开票信息）
--       的版式不再写死在 PdfTemplateService 里，改由 sys_slip_template 中
--       template_type='SETTLEMENT' 的行驱动；表里没有该行时，代码里保留同版式的
--       内置默认（defaultSettleSpec）兜底。
--
-- 版式参数说明（fields_json，全部可选，缺省取内置默认）：
--   style            版式标识，V2 为当前结算单版式
--   title/subtitle   标题与副标（用全角空格排版，避免字体问题）
--   orgName          抬头院名；留空则读系统参数里的医院名称
--   fontSize         明细正文字号（6~24）
--   showOrg/showSubtitle/showTime/showBarcode/showInvoice/showPayCard/showFooter/showAmountWords
--                    各区块显示开关
--   colors           accent 主色 / soft 浅底 / line 分隔线 / muted 次要文字 / ink 正文，均为 6 位 hex
--   info             信息带字段：key 取值 visitNo/name/sexAge/date/unit/pkg/payer/cashier/contractName...
--   columns          明细列：key 取值 index/itemName/deptName/unitPrice/discount/amount，w 为百分比宽度，align 为 center/left/right
--   labels           合计区与支付卡片的文字（origin/discount/reduce/receivable/cash/change/payer/cashier/words/footer）
--
-- 修改方式：直接改本表该行（或调 /admin/v2/slip/template/save，templateType=SETTLEMENT），
--           保存后打印即生效（服务端会清掉模板快照）。
-- =============================================================================

CREATE TABLE IF NOT EXISTS sys_slip_template (
    id                 BIGINT       NOT NULL COMMENT '主键',
    template_type      VARCHAR(24)  NOT NULL COMMENT 'GUIDE / BARCODE / SETTLEMENT',
    template_name      VARCHAR(64)  NOT NULL COMMENT '模板名称',
    page_width         DECIMAL(6,2) NOT NULL DEFAULT 210.00 COMMENT '纸张宽 mm',
    page_height        DECIMAL(6,2) NOT NULL DEFAULT 297.00 COMMENT '纸张高 mm',
    page_orientation   VARCHAR(16)  NOT NULL DEFAULT 'portrait' COMMENT 'portrait / landscape',
    title              VARCHAR(64)  NOT NULL DEFAULT '' COMMENT '单据标题',
    font_size          INT          NOT NULL DEFAULT 9 COMMENT '正文字号 pt',
    fields_json        LONGTEXT     NULL COMMENT '版式/字段布局 JSON',
    barcode_style      VARCHAR(24)  NOT NULL DEFAULT 'CODE128' COMMENT '条码类型',
    barcode_height     INT          NOT NULL DEFAULT 34 COMMENT '条码高度 px',
    barcode_show_text  TINYINT      NOT NULL DEFAULT 0 COMMENT '条码下方是否打印文字：1 是 0 否',
    is_default         TINYINT      NOT NULL DEFAULT 1 COMMENT '是否默认模板',
    created_at         DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at         DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_slip_template_type (template_type)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='单据打印模板（导检单 / 条码单 / 体检结算单）';

INSERT INTO sys_slip_template
  (id, template_type, template_name, page_width, page_height, page_orientation,
   title, font_size, fields_json, barcode_style, barcode_height, barcode_show_text, is_default)
VALUES
  (3, 'SETTLEMENT', '标准体检结算单（V2）', 210.00, 297.00, 'portrait',
   '体 检 结 算 单', 9,
   '{"style":"V2","title":"体 检 结 算 单","subtitle":"SETTLEMENT","orgName":"","fontSize":9,'
   '"showOrg":true,"showSubtitle":true,"showTime":true,"showBarcode":true,"showInvoice":true,'
   '"showPayCard":true,"showFooter":true,"showAmountWords":true,'
   '"colors":{"accent":"0d7c85","soft":"f4f7f6","line":"d6dedb","muted":"707c78","ink":"1c2623"},'
   '"info":[{"key":"visitNo","label":"体检号"},{"key":"name","label":"姓　名"},'
   '{"key":"sexAge","label":"性别/年龄"},{"key":"date","label":"登记日期"},'
   '{"key":"unit","label":"单　位"},{"key":"pkg","label":"套　餐"}],'
   '"columns":[{"key":"index","label":"序号","w":7,"align":"center"},'
   '{"key":"itemName","label":"项目名称","w":38,"align":"left"},'
   '{"key":"deptName","label":"科室","w":19,"align":"left"},'
   '{"key":"unitPrice","label":"单价","w":12,"align":"right"},'
   '{"key":"discount","label":"折扣","w":8,"align":"center"},'
   '{"key":"amount","label":"金额","w":16,"align":"right"}],'
   '"labels":{"origin":"项目合计（原价）","discount":"套餐 / 折扣优惠","reduce":"减免",'
   '"receivable":"应　收","cash":"实收金额","change":"找　零","payer":"支付方式",'
   '"cashier":"收费员","words":"金额大写：","footer":"第 1 页 · 共 1 页"}}',
   'CODE128', 34, 0, 1)
ON DUPLICATE KEY UPDATE
  template_name = VALUES(template_name),
  page_width = VALUES(page_width),
  page_height = VALUES(page_height),
  page_orientation = VALUES(page_orientation),
  title = VALUES(title),
  font_size = VALUES(font_size),
  fields_json = VALUES(fields_json),
  barcode_style = VALUES(barcode_style),
  barcode_height = VALUES(barcode_height),
  barcode_show_text = VALUES(barcode_show_text);
