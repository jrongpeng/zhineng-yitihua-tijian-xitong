package com.hms.admin.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hms.common.core.BizCode;
import com.hms.common.core.R;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 套打模板中心（主数据管理 → 套打模板）。
 *
 * <p>把系统里 8 类套打单据的模板统一到一处维护：导检单、条码单、检查单、结算单、
 * 个人图文报告、单位团体报告、职业体检个人报告、职业体检团体报告。
 * 同一类单据允许存在多套模板，其中一套为默认（打印时未指定模板名即用默认）。</p>
 *
 * <p>落库表 sys_slip_template（由 sql/slip-template-center.sql 幂等补齐
 * sort_no / remark / is_deleted / printer_name 列并去掉 template_type 唯一约束）。</p>
 */
@RestController
@RequestMapping("/admin/v2/slip-template")
@Tag(name = "套打模板中心", description = "8 类套打单据模板的查询、新增、修改、删除、复制与默认模板设置")
public class SlipTemplateCenterController {

    private static final org.slf4j.Logger LOGGER = org.slf4j.LoggerFactory.getLogger(SlipTemplateCenterController.class);

    private static final ObjectMapper JSON = new ObjectMapper();

    /** 8 类套打单据；designer=true 表示可在「单据设计」里拖拽布局字段。 */
    private static final String[][] TYPES = {
            {"GUIDE", "导检单", "健康体检导检单（A4 竖版 / 自定义纸张）", "1", "210", "297", "portrait"},
            {"BARCODE", "条码单", "标本条码单（小票横版 / 条码样式）", "1", "80", "50", "landscape"},
            {"CHECK_SHEET", "检查单", "科室检查单 / 电子申请单", "0", "210", "297", "portrait"},
            {"SETTLEMENT", "结算单", "单位合同结算单", "0", "210", "297", "portrait"},
            {"PERSONAL_REPORT", "个人图文报告", "个人健康体检图文报告", "0", "210", "297", "portrait"},
            {"GROUP_REPORT", "单位团体报告", "单位团体健康体检报告", "0", "210", "297", "portrait"},
            {"OCC_PERSONAL_REPORT", "职业体检个人报告", "职业病体检个人报告（GBZ 188）", "0", "210", "297", "portrait"},
            {"OCC_GROUP_REPORT", "职业体检团体报告", "职业病体检单位团体报告", "0", "210", "297", "portrait"}
    };

    private final JdbcTemplate jdbc;
    private final com.hms.admin.service.PdfTemplateService pdfTemplateService;

    public SlipTemplateCenterController(JdbcTemplate jdbc, com.hms.admin.service.PdfTemplateService pdfTemplateService) {
        this.jdbc = jdbc;
        this.pdfTemplateService = pdfTemplateService;
    }

    /** 内置版式（iText 渲染器的字段清单）：供「从内置版式载入」生成可编辑的字段布局。 */
    @Operation(summary = "读取该类型的内置版式字段清单")
    @GetMapping("/layout")
    public R<?> layout(@RequestParam String type) {
        if (!TYPE_KEYS.contains(type)) return R.fail(BizCode.PARAM_ERROR, "不支持的模板类型：" + type);
        if ("GUIDE".equals(type) || "BARCODE".equals(type) || "SETTLEMENT".equals(type)) {
            return R.fail(BizCode.PARAM_ERROR, "该类单据的版式走单据设计器，请点列表里的「设计」按钮维护");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("templateType", type);
        out.put("fields", builtinFields(type));
        return R.ok(out);
    }

    /** 模板预览：用一组示例数据按该模板的字段布局渲染 PDF，直接内联给浏览器看。 */
    @Operation(summary = "预览模板出图效果（PDF）")
    @GetMapping("/preview")
    public ResponseEntity<byte[]> preview(@RequestParam String id) {
        long tid;
        try {
            tid = Long.parseLong(String.valueOf(id).trim());
        } catch (Exception e) {
            return ResponseEntity.badRequest().header("X-Error-Message", errText("模板 id 不合法")).build();
        }
        List<Map<String, Object>> rs = rows(
                "SELECT template_type, template_name FROM sys_slip_template WHERE id=? AND IFNULL(is_deleted,0)=0", tid);
        if (rs.isEmpty()) return ResponseEntity.notFound().build();
        String type = s(rs.get(0).get("template_type"));
        try {
            byte[] pdf = pdfTemplateService.renderByTemplateId(tid, sampleBody(type));
            HttpHeaders h = new HttpHeaders();
            h.setContentType(MediaType.APPLICATION_PDF);
            h.setContentLength(pdf.length);
            h.setContentDisposition(ContentDisposition.inline()
                    .filename("preview-" + type.toLowerCase() + ".pdf", StandardCharsets.UTF_8).build());
            h.setCacheControl("no-store, max-age=0");
            return new ResponseEntity<>(pdf, h, HttpStatus.OK);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().header("X-Error-Message", errText(e.getMessage())).build();
        } catch (Exception e) {
            LOGGER.error("[SLIP-TPL] 预览渲染失败 id={} type={}", tid, type, e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .header("X-Error-Message", errText("预览渲染失败：" + e.getMessage())).build();
        }
    }

    /** header 只能放 ASCII，中文错误文案走 URL 编码，前端 decode 后展示。 */
    private static String errText(String msg) {
        if (msg == null) return "";
        String v = msg.replaceAll("[\\r\\n]", " ");
        if (v.length() > 180) v = v.substring(0, 180);
        try {
            return java.net.URLEncoder.encode(v, StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "";
        }
    }

    /** 预览用的示例数据：字段 key 与真实登记口径一致（person 子对象 + 顶层兜底）。 */
    private Map<String, Object> sampleBody(String type) {
        Map<String, Object> person = new LinkedHashMap<>();
        person.put("name", "张三");
        person.put("gender", "男");
        person.put("age", 38);
        person.put("visitNo", "T2026123456");
        person.put("recordNo", "DA2026123456");
        person.put("idCardNo", "3401**********1234");
        person.put("phone", "138****8888");
        person.put("companyName", "示范健康管理有限公司");
        person.put("unitName", "示范健康管理有限公司");
        person.put("deptName", "生产部");
        person.put("packageName", "职工健康体检套餐 A");
        person.put("pkgName", "职工健康体检套餐 A");
        person.put("examDate", "2026-12-29");
        person.put("regDate", "2026-12-29");
        person.put("jobType", "电工作业");
        person.put("hazardFactors", "噪声、粉尘");
        person.put("dept", "内科");
        person.put("doctor", "李医生");
        person.put("status", "在检");

        List<Map<String, Object>> items = new ArrayList<>();
        items.add(sampleItem(1, "血常规", "白细胞 6.2×10⁹/L　红细胞 4.6×10¹²/L", "", "4.0-10.0", "", "检验科"));
        items.add(sampleItem(2, "肝功能", "ALT 22 U/L", "U/L", "9-50", "", "检验科"));
        items.add(sampleItem(3, "心电图", "窦性心律，大致正常", "", "", "", "心电图室"));
        items.add(sampleItem(4, "胸部正位 DR", "双肺纹理清晰，未见实质性病变", "", "", "", "放射科"));
        items.add(sampleItem(5, "内科检查", "血压 126/78 mmHg", "", "90-140/60-90", "", "内科"));

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("type", type);
        body.put("person", person);
        body.put("org", person);
        body.put("title", "示范健康管理有限公司");
        body.put("slipTitle", "健 康 体 检 导 检 单");
        body.put("comboList", "共 5 项：血常规、肝功能、心电图、胸部正位 DR、内科检查");
        body.put("guideMemo", "请按导检单顺序到各科室检查，全部完成后将本单交回前台。");
        body.put("footerNote", "本单仅供体检流程使用，请妥善保管");
        body.put("companyName", "示范健康管理有限公司");
        body.put("unitName", "示范健康管理有限公司");
        body.put("packageName", "职工健康体检套餐 A");
        body.put("examDate", "2026-12-29");
        body.put("people", 126);
        body.put("total", 126);
        body.put("amount", 126 * 480);
        body.put("items", items);
        body.put("details", items);
        body.put("combos", items);
        body.put("guideRows", items);
        body.put("rows", items);

        // 结算单需要金额与收款信息，给一组示例值，预览才看得出实际出单效果
        Map<String, Object> totals = new LinkedHashMap<>();
        totals.put("original", 300.00);
        totals.put("comboPrice", 300.00);
        totals.put("discount", 30.00);
        totals.put("reduce", 0.00);
        totals.put("receivable", 270.00);
        totals.put("received", 270.00);
        totals.put("change", 0.00);
        totals.put("payable", 270.00);
        totals.put("discountRate", "9.0");
        body.put("totals", totals);
        Map<String, Object> pay = new LinkedHashMap<>();
        pay.put("mode", "PAY");
        pay.put("method", "微信支付");
        pay.put("received", 270.00);
        pay.put("change", 0.00);
        pay.put("cashier", "王会计");
        body.put("pay", pay);
        Map<String, Object> invoice = new LinkedHashMap<>();
        invoice.put("no", "FP202612290001");
        invoice.put("title", "示范健康管理有限公司");
        invoice.put("taxNo", "9134************");
        body.put("invoice", invoice);
        body.put("conclusion", "本团体受检 126 人，异常指标以血脂、血压为主，建议加强健康宣教与复查随访。");
        body.put("period", "2026-12-01 至 2026-12-29");
        return body;
    }

    private Map<String, Object> sampleItem(int i, String name, String result, String unit,
                                           String ref, String remark, String dept) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("index", i);
        m.put("itemName", name);
        m.put("name", name);
        m.put("result", result);
        m.put("unit", unit);
        m.put("reference", ref);
        m.put("remark", remark);
        m.put("hint", remark);
        m.put("deptName", dept);
        m.put("dept", dept);
        m.put("conclusion", remark.isEmpty() ? "未见异常" : "建议复查");
        m.put("abnormal", remark.isEmpty() ? 0 : 1);
        m.put("abnormalRate", remark.isEmpty() ? "0%" : "12.5%");
        m.put("status", "已检");
        m.put("price", 60);
        m.put("unitPrice", 60.0);
        m.put("discount", 1.0);
        m.put("billing", true);
        m.put("amount", 60);
        return m;
    }

    private List<Map<String, Object>> builtinFields(String type) {
        List<Map<String, Object>> list = new ArrayList<>();
        String title = switch (type) {
            case "CHECK_SHEET" -> "检 查 单";
            case "PERSONAL_REPORT" -> "健 康 体 检 报 告";
            case "GROUP_REPORT" -> "团 体 体 检 报 告";
            case "OCC_PERSONAL_REPORT" -> "职 业 健 康 检 查 报 告";
            case "OCC_GROUP_REPORT" -> "职 业 健 康 检 查 团 体 报 告";
            default -> "套 打 单 据";
        };
        list.add(field("templateTitle", title, "text", 15, 12, 180, 10, 16, "center", true));
        list.add(field("name", "姓名", "text", 15, 26, 40, 8, 11, "left", false));
        list.add(field("gender", "性别", "text", 58, 26, 24, 8, 11, "left", false));
        list.add(field("age", "年龄", "text", 84, 26, 24, 8, 11, "left", false));
        list.add(field("visitNo", "体检号", "text", 110, 26, 85, 8, 11, "left", false));
        if ("GROUP_REPORT".equals(type) || "OCC_GROUP_REPORT".equals(type)) {
            list.add(field("companyName", "单位名称", "text", 15, 38, 90, 8, 11, "left", false));
            list.add(field("examDate", "体检日期", "text", 110, 38, 40, 8, 11, "left", false));
            list.add(field("people", "体检人数", "text", 152, 38, 43, 8, 11, "left", false));
        } else {
            list.add(field("companyName", "单位", "text", 15, 38, 70, 8, 11, "left", false));
            list.add(field("packageName", "套餐", "text", 88, 38, 52, 8, 11, "left", false));
            list.add(field("examDate", "体检日期", "text", 142, 38, 53, 8, 11, "left", false));
        }
        if ("OCC_PERSONAL_REPORT".equals(type)) {
            list.add(field("jobType", "工种", "text", 15, 50, 50, 8, 11, "left", false));
            list.add(field("hazardFactors", "危害因素", "text", 70, 50, 125, 8, 11, "left", false));
        }
        // 明细表格
        Map<String, Object> table = new LinkedHashMap<>();
        table.put("key", "items");
        table.put("label", "明细");
        table.put("type", "table");
        table.put("x", 15);
        table.put("y", "OCC_PERSONAL_REPORT".equals(type) ? 62 : 50);
        table.put("w", 180);
        table.put("rowsKey", "items");
        table.put("headerHeight", 8);
        table.put("rowHeight", 8);
        table.put("fontSize", 10);
        List<Map<String, Object>> cols = new ArrayList<>();
        if ("GROUP_REPORT".equals(type) || "OCC_GROUP_REPORT".equals(type)) {
            cols.add(col("index", "序号", 8, "center"));
            cols.add(col("deptName", "部门", 34, "left"));
            cols.add(col("people", "体检人数", 18, "center"));
            cols.add(col("abnormal", "异常人数", 18, "center"));
            cols.add(col("abnormalRate", "异常率", 16, "center"));
            cols.add(col("remark", "备注", 30, "left"));
        } else if ("OCC_PERSONAL_REPORT".equals(type)) {
            cols.add(col("index", "序号", 8, "center"));
            cols.add(col("itemName", "检查项目", 38, "left"));
            cols.add(col("result", "检查结果", 40, "left"));
            cols.add(col("reference", "参考范围", 32, "left"));
            cols.add(col("conclusion", "结论", 22, "center"));
            cols.add(col("remark", "备注", 20, "left"));
        } else {
            cols.add(col("index", "序号", 8, "center"));
            cols.add(col("itemName", "项目名称", 40, "left"));
            cols.add(col("result", "结果", 30, "left"));
            cols.add(col("unit", "单位", 16, "center"));
            cols.add(col("reference", "参考范围", 34, "left"));
            cols.add(col("remark", "提示", 22, "center"));
        }
        table.put("columns", cols);
        list.add(table);
        return list;
    }

    private Map<String, Object> field(String key, String label, String type, float x, float y,
                                      float w, float h, float fontSize, String align, boolean bold) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("key", key);
        m.put("label", label);
        m.put("type", type);
        m.put("x", x);
        m.put("y", y);
        m.put("w", w);
        m.put("h", h);
        m.put("fontSize", fontSize);
        m.put("align", align);
        m.put("bold", bold);
        m.put("show", true);
        return m;
    }

    private Map<String, Object> col(String key, String label, float w, String align) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("key", key);
        m.put("label", label);
        m.put("w", w);
        m.put("align", align);
        return m;
    }

    private List<Map<String, Object>> rows(String sql, Object... args) {
        try { return jdbc.queryForList(sql, args); } catch (Exception e) { return new ArrayList<>(); }
    }
    private static String s(Object o) { return o == null ? "" : String.valueOf(o).trim(); }
    private static int i(Object o, int d) {
        if (o == null) return d;
        try { return (int) Double.parseDouble(String.valueOf(o)); } catch (Exception e) { return d; }
    }
    private static BigDecimal dec(Object o, double d) {
        if (o == null) return BigDecimal.valueOf(d);
        try { return new BigDecimal(String.valueOf(o)); } catch (Exception e) { return BigDecimal.valueOf(d); }
    }

    /** 类型清单（含该类型已有模板数量与默认模板名称）。 */
    @Operation(summary = "套打单据类型清单")
    @GetMapping("/types")
    public R<?> types() {
        List<Map<String, Object>> counts = rows("SELECT template_type, COUNT(*) n,"
                + " MAX(CASE WHEN is_default=1 THEN template_name ELSE NULL END) defName"
                + " FROM sys_slip_template WHERE IFNULL(is_deleted,0)=0 GROUP BY template_type");
        Map<String, Map<String, Object>> stat = new LinkedHashMap<>();
        for (Map<String, Object> r : counts) stat.put(s(r.get("template_type")), r);
        List<Map<String, Object>> out = new ArrayList<>();
        for (String[] t : TYPES) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("key", t[0]);
            m.put("name", t[1]);
            m.put("desc", t[2]);
            m.put("designer", "1".equals(t[3]));
            m.put("pageWidth", Double.parseDouble(t[4]));
            m.put("pageHeight", Double.parseDouble(t[5]));
            m.put("pageOrientation", t[6]);
            Map<String, Object> c = stat.get(t[0]);
            m.put("count", c == null ? 0 : i(c.get("n"), 0));
            m.put("defaultName", c == null ? "" : s(c.get("defName")));
            out.add(m);
        }
        return R.ok(Map.of("list", out));
    }

    /** 模板列表：可按类型与关键词过滤。 */
    @Operation(summary = "套打模板列表")
    @GetMapping("/list")
    public R<?> list(@RequestParam(defaultValue = "") String type,
                     @RequestParam(defaultValue = "") String keyword) {
        StringBuilder sql = new StringBuilder("SELECT id, template_type AS templateType,"
                + " template_name AS templateName, page_width AS pageWidth, page_height AS pageHeight,"
                + " page_orientation AS pageOrientation, title, font_size AS fontSize,"
                + " barcode_style AS barcodeStyle, barcode_height AS barcodeHeight,"
                + " barcode_show_text AS barcodeShowText, is_default AS isDefault,"
                + " sort_no AS sortNo, remark, printer_name AS printerName,"
                + " DATE_FORMAT(updated_at,'%Y-%m-%d %H:%i') AS updatedAt"
                + " FROM sys_slip_template WHERE IFNULL(is_deleted,0)=0");
        List<Object> args = new ArrayList<>();
        if (!type.isBlank()) { sql.append(" AND template_type=?"); args.add(type); }
        if (!keyword.isBlank()) {
            sql.append(" AND (template_name LIKE ? OR IFNULL(title,'') LIKE ? OR IFNULL(remark,'') LIKE ?)");
            String like = "%" + keyword.trim() + "%";
            args.add(like); args.add(like); args.add(like);
        }
        sql.append(" ORDER BY FIELD(template_type," + fieldOrder() + "), is_default DESC, sort_no ASC, id ASC");
        List<Map<String, Object>> list = rows(sql.toString(), args.toArray());
        // 设计器字段布局单列返回，避免列表接口把十几 KB 的 JSON 全塞进来
        return R.ok(Map.of("list", list));
    }

    private String fieldOrder() {
        StringBuilder sb = new StringBuilder();
        for (String[] t : TYPES) { if (sb.length() > 0) sb.append(","); sb.append("'").append(t[0]).append("'"); }
        return sb.toString();
    }

    /** 单条模板详情（含字段布局 fieldsJson，供设计器回填）。 */
    @Operation(summary = "读取单个模板")
    @GetMapping("/get")
    public R<?> get(@RequestParam String id) {
        List<Map<String, Object>> rs = rows("SELECT * FROM sys_slip_template WHERE id=? AND IFNULL(is_deleted,0)=0", id);
        if (rs.isEmpty()) return R.fail(BizCode.PARAM_NOT_FOUND, "模板不存在：" + id);
        Map<String, Object> r = rs.get(0);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", r.get("id"));
        out.put("templateType", s(r.get("template_type")));
        out.put("templateName", s(r.get("template_name")));
        out.put("pageWidth", r.get("page_width"));
        out.put("pageHeight", r.get("page_height"));
        out.put("pageOrientation", s(r.get("page_orientation")));
        out.put("title", s(r.get("title")));
        out.put("fontSize", r.get("font_size"));
        out.put("barcodeStyle", s(r.get("barcode_style")));
        out.put("barcodeHeight", r.get("barcode_height"));
        out.put("barcodeShowText", r.get("barcode_show_text"));
        out.put("isDefault", r.get("is_default"));
        out.put("sortNo", r.get("sort_no"));
        out.put("remark", s(r.get("remark")));
        out.put("printerName", s(r.get("printer_name")));
        out.put("fieldsJson", s(r.get("fields_json")));
        return R.ok(out);
    }

    /** 新增 / 修改模板。fieldsJson 传字段布局（渲染用），不传则保留原布局。 */
    @Operation(summary = "保存套打模板（新增或修改）")
    @PostMapping("/save")
    @Transactional(rollbackFor = Exception.class)
    public R<?> save(@RequestBody Map<String, Object> body) {
        String id = s(body.get("id"));
        String type = s(body.get("templateType"));
        String name = s(body.get("templateName"));
        if (type.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "请选择模板所属单据类型");
        if (!TYPE_KEYS.contains(type)) return R.fail(BizCode.PARAM_ERROR, "不支持的模板类型：" + type);
        if (name.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "请填写模板名称");

        String fieldsJson = null;
        Object rawFields = body.get("fieldsJson");
        if (rawFields != null) {
            String text = rawFields instanceof String ? String.valueOf(rawFields).trim() : "";
            if (rawFields instanceof String) {
                if (text.isEmpty()) fieldsJson = "[]";
                else {
                    try { JSON.readValue(text, Object.class); fieldsJson = text; }
                    catch (Exception e) { return R.fail(BizCode.PARAM_ERROR, "模板字段布局不是合法 JSON"); }
                }
            } else {
                try { fieldsJson = JSON.writeValueAsString(rawFields); }
                catch (Exception e) { return R.fail(BizCode.PARAM_ERROR, "模板字段布局无法序列化"); }
            }
        }

        BigDecimal w = dec(body.get("pageWidth"), 210);
        BigDecimal h = dec(body.get("pageHeight"), 297);
        if (w.doubleValue() <= 0 || h.doubleValue() <= 0) return R.fail(BizCode.PARAM_ERROR, "纸张尺寸必须大于 0");

        String orientation = s(body.get("pageOrientation"));
        if (!List.of("portrait", "landscape").contains(orientation)) orientation = "portrait";
        String title = s(body.get("title"));
        int fontSize = i(body.get("fontSize"), 12);
        String barcodeStyle = s(body.get("barcodeStyle"));
        if (barcodeStyle.isEmpty()) barcodeStyle = "CODE128";
        int barcodeHeight = i(body.get("barcodeHeight"), 0);
        int showText = i(body.get("barcodeShowText"), 0);
        int sortNo = i(body.get("sortNo"), 10);
        String remark = s(body.get("remark"));
        String printer = s(body.get("printerName"));
        boolean setDefault = i(body.get("isDefault"), 0) == 1;

        // 同类型下模板名称不可重复
        List<Map<String, Object>> dup = rows("SELECT id FROM sys_slip_template"
                + " WHERE template_type=? AND template_name=? AND IFNULL(is_deleted,0)=0 AND id<>?",
                type, name, id.isEmpty() ? -1L : Long.parseLong(id));
        if (!dup.isEmpty()) return R.fail(BizCode.CONFLICT, "该类型下已有同名模板：" + name);

        if (id.isEmpty() || "0".equals(id)) {
            boolean first = rows("SELECT id FROM sys_slip_template WHERE template_type=? AND IFNULL(is_deleted,0)=0", type).isEmpty();
            jdbc.update("INSERT INTO sys_slip_template (template_type, template_name, page_width, page_height,"
                            + " page_orientation, title, font_size, fields_json, barcode_style, barcode_height,"
                            + " barcode_show_text, is_default, sort_no, remark, printer_name)"
                            + " VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    type, name, w, h, orientation, title.isEmpty() ? null : title, fontSize,
                    fieldsJson == null ? "[]" : fieldsJson,
                    barcodeStyle, barcodeHeight, showText, (setDefault || first) ? 1 : 0, sortNo,
                    remark.isEmpty() ? null : remark, printer.isEmpty() ? null : printer);
            Long newId = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
            if (setDefault) clearOtherDefault(type, String.valueOf(newId));
            pdfTemplateService.invalidateTemplate(type);
            return R.ok(Map.of("id", String.valueOf(newId), "templateType", type, "templateName", name,
                    "isDefault", setDefault ? 1 : 0));
        }

        long tid = Long.parseLong(id);
        List<Map<String, Object>> old = rows("SELECT template_type, fields_json FROM sys_slip_template WHERE id=?", tid);
        if (old.isEmpty()) return R.fail(BizCode.PARAM_NOT_FOUND, "模板不存在：" + id);
        jdbc.update("UPDATE sys_slip_template SET template_type=?, template_name=?, page_width=?, page_height=?,"
                        + " page_orientation=?, title=?, font_size=?, barcode_style=?, barcode_height=?,"
                        + " barcode_show_text=?, sort_no=?, remark=?, printer_name=?,"
                        + " fields_json=COALESCE(?, fields_json) WHERE id=?",
                type, name, w, h, orientation, title.isEmpty() ? null : title, fontSize,
                barcodeStyle, barcodeHeight, showText, sortNo,
                remark.isEmpty() ? null : remark, printer.isEmpty() ? null : printer,
                fieldsJson, tid);
        if (setDefault) {
            clearOtherDefault(type, id);
            jdbc.update("UPDATE sys_slip_template SET is_default=1 WHERE id=?", tid);
        } else {
            // 默认模板不允许被取消，否则该类单据打印时无模板可依
            List<Map<String, Object>> def = rows("SELECT id FROM sys_slip_template WHERE template_type=?"
                    + " AND IFNULL(is_deleted,0)=0 AND is_default=1", type);
            if (def.isEmpty()) jdbc.update("UPDATE sys_slip_template SET is_default=1 WHERE id=?", tid);
        }
        pdfTemplateService.invalidateTemplate(type);
        return R.ok(Map.of("id", id, "templateType", type, "templateName", name));
    }

    private void clearOtherDefault(String type, String keepId) {
        jdbc.update("UPDATE sys_slip_template SET is_default=0 WHERE template_type=? AND id<>? AND IFNULL(is_deleted,0)=0",
                type, Long.parseLong(keepId));
    }

    /** 删除模板（逻辑删）。默认模板被删时，自动把该类型剩余的第一套设为默认。 */
    @Operation(summary = "删除套打模板")
    @PostMapping("/delete")
    @Transactional(rollbackFor = Exception.class)
    public R<?> delete(@RequestBody Map<String, Object> body) {
        String id = s(body.get("id"));
        if (id.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "缺少模板ID");
        List<Map<String, Object>> old = rows("SELECT template_type, template_name, is_default"
                + " FROM sys_slip_template WHERE id=? AND IFNULL(is_deleted,0)=0", id);
        if (old.isEmpty()) return R.fail(BizCode.PARAM_NOT_FOUND, "模板不存在：" + id);
        String type = s(old.get(0).get("template_type"));
        int wasDefault = i(old.get(0).get("is_default"), 0);
        jdbc.update("UPDATE sys_slip_template SET is_deleted=1, is_default=0 WHERE id=?", id);
        if (wasDefault == 1) {
            List<Map<String, Object>> rest = rows("SELECT id FROM sys_slip_template WHERE template_type=?"
                    + " AND IFNULL(is_deleted,0)=0 ORDER BY sort_no ASC, id ASC LIMIT 1", type);
            if (!rest.isEmpty()) jdbc.update("UPDATE sys_slip_template SET is_default=1 WHERE id=?", rest.get(0).get("id"));
        }
        return R.ok(Map.of("id", id, "templateType", type));
    }

    /** 设为默认模板。 */
    @Operation(summary = "设为默认模板")
    @PostMapping("/set-default")
    @Transactional(rollbackFor = Exception.class)
    public R<?> setDefault(@RequestBody Map<String, Object> body) {
        String id = s(body.get("id"));
        if (id.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "缺少模板ID");
        List<Map<String, Object>> old = rows("SELECT template_type FROM sys_slip_template WHERE id=? AND IFNULL(is_deleted,0)=0", id);
        if (old.isEmpty()) return R.fail(BizCode.PARAM_NOT_FOUND, "模板不存在：" + id);
        String type = s(old.get(0).get("template_type"));
        clearOtherDefault(type, id);
        jdbc.update("UPDATE sys_slip_template SET is_default=1 WHERE id=?", id);
        return R.ok(Map.of("id", id, "templateType", type));
    }

    /** 复制模板（连同字段布局一起复制，名称追加「副本」）。 */
    @Operation(summary = "复制套打模板")
    @PostMapping("/copy")
    @Transactional(rollbackFor = Exception.class)
    public R<?> copy(@RequestBody Map<String, Object> body) {
        String id = s(body.get("id"));
        if (id.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "缺少模板ID");
        List<Map<String, Object>> rs = rows("SELECT * FROM sys_slip_template WHERE id=? AND IFNULL(is_deleted,0)=0", id);
        if (rs.isEmpty()) return R.fail(BizCode.PARAM_NOT_FOUND, "模板不存在：" + id);
        Map<String, Object> r = rs.get(0);
        String type = s(r.get("template_type"));
        String name = s(r.get("template_name")) + " 副本";
        int n = 2;
        while (!rows("SELECT id FROM sys_slip_template WHERE template_type=? AND template_name=? AND IFNULL(is_deleted,0)=0", type, name).isEmpty()) {
            name = s(r.get("template_name")) + " 副本" + n++;
        }
        jdbc.update("INSERT INTO sys_slip_template (template_type, template_name, page_width, page_height,"
                        + " page_orientation, title, font_size, fields_json, barcode_style, barcode_height,"
                        + " barcode_show_text, is_default, sort_no, remark, printer_name)"
                        + " VALUES (?,?,?,?,?,?,?,?,?,?,?,0,?,?,?)",
                type, name, r.get("page_width"), r.get("page_height"), r.get("page_orientation"),
                r.get("title"), r.get("font_size"), s(r.get("fields_json")), r.get("barcode_style"),
                r.get("barcode_height"), r.get("barcode_show_text"),
                i(r.get("sort_no"), 10) + 1, r.get("remark"), r.get("printer_name"));
        Long newId = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
        return R.ok(Map.of("id", String.valueOf(newId), "templateType", type, "templateName", name));
    }

    private static final List<String> TYPE_KEYS = List.of(
            "GUIDE", "BARCODE", "CHECK_SHEET", "SETTLEMENT",
            "PERSONAL_REPORT", "GROUP_REPORT", "OCC_PERSONAL_REPORT", "OCC_GROUP_REPORT");
}
