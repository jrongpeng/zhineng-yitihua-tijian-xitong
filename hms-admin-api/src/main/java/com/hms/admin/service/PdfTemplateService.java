package com.hms.admin.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.MultiFormatWriter;
import com.hms.admin.service.report.YuzhongReportPdfRenderer;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.client.j2se.MatrixToImageWriter;
import com.itextpdf.io.font.PdfEncodings;
import com.itextpdf.io.image.ImageDataFactory;
import com.itextpdf.kernel.colors.Color;
import com.itextpdf.kernel.colors.ColorConstants;
import com.itextpdf.kernel.colors.DeviceRgb;
import com.itextpdf.kernel.font.PdfFont;
import com.itextpdf.kernel.font.PdfFontFactory;
import com.itextpdf.kernel.geom.PageSize;
import com.itextpdf.kernel.pdf.PdfDocument;
import com.itextpdf.kernel.utils.PdfMerger;
import com.itextpdf.kernel.pdf.PdfReader;
import com.itextpdf.kernel.pdf.PdfWriter;
import com.itextpdf.layout.Document;
import com.itextpdf.layout.borders.Border;
import com.itextpdf.layout.borders.SolidBorder;
import com.itextpdf.layout.element.Cell;
import com.itextpdf.layout.element.Image;
import com.itextpdf.layout.element.Paragraph;
import com.itextpdf.layout.element.Table;
import com.itextpdf.layout.properties.TextAlignment;
import com.itextpdf.layout.properties.UnitValue;
import com.itextpdf.layout.properties.VerticalAlignment;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 统一 PDF 模板填充服务。
 *
 * <p>所有套打单据（导检单、条码单、检查单、个人报告、团体报告）均由本服务按模板版式填充，
 * 不再依赖浏览器 HTML 打印。版式使用 iText 绘制，二维码与条码使用 ZXing 生成。</p>
 */
@Service
public class PdfTemplateService {

    private static final Logger LOGGER = LoggerFactory.getLogger(PdfTemplateService.class);
    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    /** 毫米 -> 点（PDF 用户单位），套打坐标统一按毫米录入。 */
    private static final float MM_TO_PT = 72f / 25.4f;
    /** 模板快照最长存活时间：正常情况下由保存接口精确失效，这里只做兜底。 */
    private static final long SNAPSHOT_TTL_MS = 10 * 60 * 1000L;
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String[] FONT_CANDIDATES = {
            "C:/Windows/Fonts/simhei.ttf",
            "C:/Windows/Fonts/msyh.ttc",
            "C:/Windows/Fonts/simsun.ttc",
            "/usr/share/fonts/truetype/wqy/wqy-zenhei.ttc",
            "/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc"
    };

    /** 字体文件只读一次常驻，避免每份单据重复解析 10MB 的 TTF。 */
    private static volatile byte[] fontBytes;
    private static volatile String fontSource;

    /** iText 的 PdfFont 与具体 PdfDocument 绑定，必须按渲染请求隔离，不能跨文档复用。 */
    private final ThreadLocal<PdfFont> threadFont = new ThreadLocal<>();

    private final JdbcTemplate jdbc;

    /** 系统参数中心：导检单版式（print.guide.layout）与体检中心抬头（print.center.*）均从这里读。 */
    private final com.hms.service.v2.SysParamService paramService;

    /** 模板快照缓存：templateType -> 解析后的布局。保存模板时由控制器精确失效。 */
    private final Map<String, TemplateSnapshot> templateCache = new ConcurrentHashMap<>();

    public PdfTemplateService(JdbcTemplate jdbc, com.hms.service.v2.SysParamService paramService) {
        this.jdbc = jdbc;
        this.paramService = paramService;
    }

    /** 启动预热：加载字体、跑一遍导检单与条码单，避免首单承担解析与 JIT 成本。 */
    @PostConstruct
    public void warmup() {
        long start = System.currentTimeMillis();
        try {
            fontBytes();
            Map<String, Object> demo = new LinkedHashMap<>();
            demo.put("visitNo", "WARMUP0001");
            demo.put("name", "预热");
            demo.put("gender", "男");
            demo.put("age", 30);
            demo.put("companyName", "预热单位");
            demo.put("packageName", "预热套餐");
            demo.put("combos", List.of(Map.of("itemName", "血常规", "place", "检验科", "status", "待检")));
            demo.put("items", List.of(Map.of("itemName", "血常规", "tubeName", "紫管")));
            renderGuideDefault(demo);
            renderBarcodeDefault(demo);
            LOGGER.info("[PDF-TPL] 预热完成 {} ms，字体 {}", System.currentTimeMillis() - start, fontSource);
        } catch (Exception e) {
            LOGGER.warn("[PDF-TPL] 预热失败（不影响业务）：{}", e.getMessage());
        } finally {
            threadFont.remove();
        }
    }

    /** 供前端展示的模板类型清单。 */
    public List<Map<String, Object>> types() {
        List<Map<String, Object>> out = new ArrayList<>();
        out.add(type(1, "GUIDE", "导检单", "健康体检导检单"));
        out.add(type(2, "BARCODE", "条码单", "标本条码单"));
        out.add(type(4, "CHECK_SHEET", "检查单", "检查单"));
        out.add(type(5, "PERSONAL_REPORT", "个人报告", "健康体检报告"));
        out.add(type(9, "PERSONAL_REPORT_YZ", "个人报告-榆中版", "健康检查报告"));
        out.add(type(6, "ELECTRONIC_REQUEST", "电子申请单", "电子申请单"));
        out.add(type(8, "GROUP_REPORT", "团体报告", "团体体检报告"));
        return out;
    }

    private Map<String, Object> type(int code, String key, String name, String title) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("code", code);
        m.put("key", key);
        m.put("name", name);
        m.put("title", title);
        return m;
    }

    /** 统一渲染入口：type 支持中英文 key 与历史数字编码。 */
    public byte[] render(String type, Map<String, Object> body) throws Exception {
        try {
            String key = normalizeType(type);
            if ("PREVIEW".equals(key)) return renderPreview(body);
            switch (key) {
                case "GUIDE": return renderGuide(body);
                case "BARCODE": return renderBarcode(body);
                case "CHECK_SHEET": {
                    byte[] custom = renderByLayout("CHECK_SHEET", body);
                    return custom != null ? custom : renderCheckSheet(body, "检查单");
                }
                case "ELECTRONIC_REQUEST": return renderCheckSheet(body, "电子申请单");
                case "PERSONAL_REPORT": {
                    byte[] custom = renderByLayout("PERSONAL_REPORT", body);
                    return custom != null ? custom : renderPersonalReport(body);
                }
                case "PERSONAL_REPORT_YZ": return renderPersonalReportYuzhong(body);
                case "GROUP_REPORT": {
                    byte[] custom = renderByLayout("GROUP_REPORT", body);
                    return custom != null ? custom : renderGroupReport(body);
                }
                // 职业体检两类报告没有内置版式，完全按模板中心的字段布局渲染
                case "OCC_PERSONAL_REPORT":
                case "OCC_GROUP_REPORT": {
                    byte[] custom = renderByLayout(key, body);
                    if (custom == null) {
                        throw new IllegalArgumentException("「" + ("OCC_PERSONAL_REPORT".equals(key) ? "职业体检个人报告" : "职业体检团体报告")
                                + "」还没有字段布局：到主数据管理 → 套打模板，点「修改 → 从内置版式载入」生成一版并保存后即可出图");
                    }
                    return custom;
                }
                case "SETTLEMENT": {
                    String style = s(body, "style").toUpperCase(Locale.ROOT);
                    switch (style) {
                        case "V1": return renderSettlement(body);
                        case "V3": return renderSettlement3(body);
                        case "V4": return renderSettlement4(body);
                        case "V5": return renderSettlement5(body);
                        case "V6": return renderSettlement6(body);
                        case "V7": return renderSettlement7(body);
                        default: return renderSettlement2(body);
                    }
                }
                default: throw new IllegalArgumentException("不支持的 PDF 模板类型：" + type);
            }
        } finally {
            threadFont.remove();
        }
    }

    private String normalizeType(String type) {
        String v = String.valueOf(type == null ? "" : type).trim().toUpperCase(Locale.ROOT);
        if (v.isEmpty()) return "GUIDE";
        switch (v) {
            case "1": return "GUIDE";
            case "2": return "BARCODE";
            case "4": return "CHECK_SHEET";
            case "5": return "PERSONAL_REPORT";
            case "9": return "PERSONAL_REPORT_YZ";
            case "PERSONAL_REPORT_YZ": return "PERSONAL_REPORT_YZ";
            case "个人报告-榆中版": return "PERSONAL_REPORT_YZ";
            case "榆中版": return "PERSONAL_REPORT_YZ";
            case "6": return "ELECTRONIC_REQUEST";
            case "7": return "ELECTRONIC_REQUEST";
            case "8": return "GROUP_REPORT";
            case "10": return "SETTLEMENT";
            case "SETTLEMENT": return "SETTLEMENT";
            case "结算单": return "SETTLEMENT";
            case "体检结算单": return "SETTLEMENT";
            case "导检单": return "GUIDE";
            case "条码单": return "BARCODE";
            case "检查单": return "CHECK_SHEET";
            case "个人报告": return "PERSONAL_REPORT";
            case "团体报告": return "GROUP_REPORT";
            case "PERSONAL_REPORT": return "PERSONAL_REPORT";
            case "GROUP_REPORT": return "GROUP_REPORT";
            case "CHECK_SHEET": return "CHECK_SHEET";
            case "OCC_PERSONAL_REPORT": case "职业体检个人报告": case "职业健康检查报告":
                return "OCC_PERSONAL_REPORT";
            case "OCC_GROUP_REPORT": case "职业体检团体报告": case "职业健康检查团体报告":
                return "OCC_GROUP_REPORT";
            case "电子申请单": return "ELECTRONIC_REQUEST";
            default: return v;
        }
    }

    // ==================== 模板 1：导检单 ====================

    /**
     * 导检单：按系统参数 print.guide.layout 选择版式。
     *
     * <p>STD / ZONE / TIMELINE / COMPACT / CARD 走 {@link GuideSlipPdfRenderer} 内置版式；
     * CUSTOM 才回落到「单据设计」页保存的拖拽模板，模板缺失时再用内置默认版式。</p>
     */
    private byte[] renderGuide(Map<String, Object> body) throws Exception {
        // body.layout 可显式指定版式（打印预览 / 设计稿验收用），缺省时按系统参数 print.guide.layout
        Object override = body.get("layout");
        GuideSlipLayout layout = override == null || String.valueOf(override).isBlank()
                ? GuideSlipLayout.of(paramService.get(
                        com.hms.service.v2.SysParamService.DEFAULT_INSTITUTION_ID,
                        com.hms.service.v2.SysParamService.KEY_GUIDE_LAYOUT))
                : GuideSlipLayout.of(String.valueOf(override));
        if (layout != GuideSlipLayout.CUSTOM) {
            return new GuideSlipPdfRenderer(GuidePrintCenter.from(paramService)).render(layout, body);
        }
        byte[] custom = renderByLayout("GUIDE", body);
        return custom != null ? custom : renderGuideDefault(body);
    }

    private byte[] renderGuideDefault(Map<String, Object> body) throws Exception {
        Map<String, Object> p = person(body);
        List<Map<String, Object>> rows = guideRows(body);
        GuidePrintCenter center = GuidePrintCenter.from(paramService);
        ByteArrayOutputStream baos = new ByteArrayOutputStream(64 * 1024);
        try (PdfWriter writer = new PdfWriter(baos);
             PdfDocument pdf = new PdfDocument(writer);
             Document doc = new Document(pdf, PageSize.A4)) {
            doc.setMargins(28, 30, 28, 30);
            doc.add(p(center.name(), 16, TextAlignment.CENTER));
            doc.add(p("健 康 体 检 导 检 单", 15, TextAlignment.CENTER));
            doc.add(spacer(4));

            Table info = new Table(UnitValue.createPercentArray(new float[]{12, 38, 12, 38})).useAllAvailableWidth();
            info.addCell(infoCell("体检号")); info.addCell(infoCell(s(p, "visitNo", "peNo", "examNo")));
            info.addCell(infoCell("姓  名")); info.addCell(infoCell(s(p, "name", "personName")));
            info.addCell(infoCell("性  别")); info.addCell(infoCell(s(p, "gender", "sexText", "sex")));
            info.addCell(infoCell("年  龄")); info.addCell(infoCell(s(p, "age")));
            info.addCell(infoCell("单位/部门")); info.addCell(infoCell(s(p, "companyName", "orgName", "unitName")));
            info.addCell(infoCell("联系电话")); info.addCell(infoCell(s(p, "phone", "mobile")));
            info.addCell(infoCell("登记日期")); info.addCell(infoCell(s(p, "examDate", "registerDate", "date")));
            info.addCell(infoCell("套餐名称")); info.addCell(infoCell(s(p, "packageName", "comboName")));
            doc.add(info);
            doc.add(spacer(8));

            doc.add(p("体 检 须 知", 11, TextAlignment.LEFT));
            String[] notices = {
                    "1. 请于体检当天空腹（禁食 8~12 小时），可少量饮水；降压药请照常服用。",
                    "2. 请先完成采血与腹部彩超，采血后按压针眼 5 分钟，勿揉搓。",
                    "3. 请按本单序号依次到相应科室检查，全部完成后将本单交回前台。",
                    "4. 孕妇及备孕者慎做 X 线、CT 等放射检查，请提前告知医护人员。"
            };
            for (String n : notices) doc.add(p(n, 9, TextAlignment.LEFT));
            doc.add(spacer(6));

            Table table = new Table(UnitValue.createPercentArray(new float[]{7, 30, 28, 12, 23})).useAllAvailableWidth();
            for (String h : new String[]{"序号", "项目名称", "检查科室 / 地点", "状态", "备注"}) table.addHeaderCell(headerCell(h));
            for (int i = 0; i < rows.size(); i++) {
                Map<String, Object> r = rows.get(i);
                table.addCell(bodyCell(String.valueOf(i + 1), TextAlignment.CENTER));
                table.addCell(bodyCell(s(r, "itemName", "comboName", "name")));
                table.addCell(bodyCell(s(r, "place", "deptName", "department", "room")));
                table.addCell(bodyCell(s(r, "status", "execStatus", "statusText")));
                table.addCell(bodyCell(s(r, "remark", "note")));
            }
            if (rows.isEmpty()) {
                table.addCell(bodyCell("", TextAlignment.CENTER));
                table.addCell(bodyCell("暂无组合项目", TextAlignment.CENTER));
                table.addCell(bodyCell("", TextAlignment.CENTER));
                table.addCell(bodyCell("", TextAlignment.CENTER));
                table.addCell(bodyCell("", TextAlignment.CENTER));
            }
            doc.add(table);
            doc.add(p("本次体检项目共 " + rows.size() + " 项，请按顺序依次完成。", 9, TextAlignment.LEFT));
            doc.add(spacer(6));

            Table foot = new Table(UnitValue.createPercentArray(new float[]{22, 48, 30})).useAllAvailableWidth();
            Cell qrCell = new Cell().setBorder(Border.NO_BORDER).setVerticalAlignment(VerticalAlignment.TOP);
            byte[] qr = qrCode("体检号：" + s(p, "visitNo", "peNo", "examNo"), 180, 180);
            if (qr != null) qrCell.add(new Image(ImageDataFactory.create(qr)).setWidth(66).setHeight(66));
            foot.addCell(qrCell);
            Cell tipCell = new Cell().setBorder(Border.NO_BORDER);
            tipCell.add(p("扫码查询电子报告与检查进度", 9, TextAlignment.LEFT));
            tipCell.add(p("报告领取：体检结束后 3~5 个工作日", 9, TextAlignment.LEFT));
            tipCell.add(p("咨询电话：" + center.phone(), 9, TextAlignment.LEFT));
            tipCell.add(p("地    址：" + center.address(), 9, TextAlignment.LEFT));
            foot.addCell(tipCell);
            foot.addCell(new Cell().setBorder(Border.NO_BORDER));
            doc.add(foot);
            doc.add(spacer(2));

            Table sign = new Table(2).useAllAvailableWidth();
            sign.addCell(new Cell().setBorder(Border.NO_BORDER).add(p("打印时间：" + LocalDateTime.now().format(TS), 8, TextAlignment.LEFT)));
            sign.addCell(new Cell().setBorder(Border.NO_BORDER).add(p("本单当日有效，请妥善保管", 8, TextAlignment.RIGHT)));
            doc.add(sign);
        }
        return baos.toByteArray();
    }

    // ==================== 模板 2：条码单 ====================

    private byte[] renderBarcode(Map<String, Object> body) throws Exception {
        byte[] custom = renderByLayout("BARCODE", body);
        return custom != null ? custom : renderBarcodeDefault(body);
    }

    private byte[] renderBarcodeDefault(Map<String, Object> body) throws Exception {
        Map<String, Object> p = person(body);
        List<Map<String, Object>> items = barcodeItems(body);
        GuidePrintCenter center = GuidePrintCenter.from(paramService);
        ByteArrayOutputStream baos = new ByteArrayOutputStream(64 * 1024);
        try (PdfWriter writer = new PdfWriter(baos);
             PdfDocument pdf = new PdfDocument(writer);
             Document doc = new Document(pdf, PageSize.A4)) {
            doc.setMargins(28, 30, 28, 30);
            doc.add(p(center.name(), 16, TextAlignment.CENTER));
            doc.add(p("标 本 条 码 单", 15, TextAlignment.CENTER));
            doc.add(spacer(8));

            Table info = new Table(UnitValue.createPercentArray(new float[]{12, 38, 12, 38})).useAllAvailableWidth();
            info.addCell(infoCell("体检号")); info.addCell(infoCell(s(p, "visitNo", "peNo", "examNo")));
            info.addCell(infoCell("姓  名")); info.addCell(infoCell(s(p, "name", "personName")));
            info.addCell(infoCell("性  别")); info.addCell(infoCell(s(p, "gender", "sexText", "sex")));
            info.addCell(infoCell("年  龄")); info.addCell(infoCell(s(p, "age")));
            info.addCell(infoCell("日  期")); info.addCell(infoCell(s(p, "examDate", "registerDate", "date")));
            info.addCell(infoCell("单  位")); info.addCell(infoCell(s(p, "companyName", "orgName", "unitName")));
            doc.add(info);
            doc.add(spacer(10));

            Table grid = new Table(UnitValue.createPercentArray(new float[]{33.33f, 33.33f, 33.34f})).useAllAvailableWidth();
            String visitNo = s(p, "visitNo", "peNo", "examNo");
            for (int i = 0; i < 15; i++) {
                Table card = new Table(1).useAllAvailableWidth();
                Map<String, Object> item = i < items.size() ? items.get(i) : Collections.emptyMap();
                String itemName = s(item, "itemName", "comboName", "subName", "name");
                String tube = s(item, "tubeName", "specimen", "tube", "color");
                Cell title = new Cell().setBorder(new SolidBorder(ColorConstants.GRAY, 0.5f)).setHeight(18);
                title.add(p(itemName.isEmpty() ? " " : itemName, 9, TextAlignment.LEFT));
                title.add(p(tube.isEmpty() ? " " : tube, 7, TextAlignment.RIGHT));
                card.addCell(title);

                Cell bc = new Cell().setBorder(new SolidBorder(ColorConstants.GRAY, 0.5f)).setHeight(58)
                        .setVerticalAlignment(VerticalAlignment.MIDDLE).setTextAlignment(TextAlignment.CENTER);
                if (!itemName.isEmpty()) {
                    String code = s(item, "barcode", "code", "examNo") ;
                    if (code.isEmpty()) code = visitNo + String.format("%04d", i + 1);
                    byte[] png = code128(code, 320, 86);
                    if (png != null) bc.add(new Image(ImageDataFactory.create(png)).setWidth(140).setHeight(34));
                    bc.add(p(code, 7, TextAlignment.CENTER));
                }
                card.addCell(bc);

                Cell foot = new Cell().setBorder(new SolidBorder(ColorConstants.GRAY, 0.5f)).setHeight(26);
                foot.add(p("检验者：______  采集：______  时间：__:__", 7, TextAlignment.CENTER));
                card.addCell(foot);
                grid.addCell(new Cell().setBorder(Border.NO_BORDER).setPadding(2).add(card));
            }
            doc.add(grid);
            doc.add(spacer(8));

            Table sign = new Table(3).useAllAvailableWidth();
            sign.addCell(new Cell().setBorder(Border.NO_BORDER).add(p("打印时间：" + LocalDateTime.now().format(TS), 8, TextAlignment.LEFT)));
            sign.addCell(new Cell().setBorder(Border.NO_BORDER).add(p("共 " + Math.min(items.size(), 15) + " 管", 8, TextAlignment.CENTER)));
            sign.addCell(new Cell().setBorder(Border.NO_BORDER).add(p("取样前请核对姓名与体检号", 8, TextAlignment.RIGHT)));
            doc.add(sign);
        }
        return baos.toByteArray();
    }

    // ==================== 模板 3/7：检查单 / 电子申请单 ====================

    private byte[] renderCheckSheet(Map<String, Object> body, String title) throws Exception {
        Map<String, Object> p = person(body);
        List<Map<String, Object>> rows = guideRows(body);
        ByteArrayOutputStream baos = new ByteArrayOutputStream(64 * 1024);
        try (PdfWriter writer = new PdfWriter(baos);
             PdfDocument pdf = new PdfDocument(writer);
             Document doc = new Document(pdf, PageSize.A4)) {
            doc.setMargins(30, 30, 30, 30);
            doc.add(p(GuidePrintCenter.from(paramService).name(), 16, TextAlignment.CENTER));
            doc.add(p(title, 15, TextAlignment.CENTER));
            doc.add(spacer(8));
            Table info = new Table(UnitValue.createPercentArray(new float[]{12, 38, 12, 38})).useAllAvailableWidth();
            info.addCell(infoCell("体检号")); info.addCell(infoCell(s(p, "visitNo", "peNo", "examNo")));
            info.addCell(infoCell("姓  名")); info.addCell(infoCell(s(p, "name", "personName")));
            info.addCell(infoCell("性  别")); info.addCell(infoCell(s(p, "gender", "sexText", "sex")));
            info.addCell(infoCell("年  龄")); info.addCell(infoCell(s(p, "age")));
            info.addCell(infoCell("科  室")); info.addCell(infoCell(s(p, "deptName", "department")));
            info.addCell(infoCell("体检日期")); info.addCell(infoCell(s(p, "examDate", "registerDate", "date")));
            info.addCell(infoCell("单位/套餐")); info.addCell(infoCell(s(p, "companyName", "orgName") + " / " + s(p, "packageName"), 3));
            doc.add(info);
            doc.add(spacer(10));

            Table table = new Table(UnitValue.createPercentArray(new float[]{8, 34, 22, 16, 20})).useAllAvailableWidth();
            for (String h : new String[]{"序号", "组合项目", "检查科室", "试管颜色", "价格"}) table.addHeaderCell(headerCell(h));
            for (int i = 0; i < rows.size(); i++) {
                Map<String, Object> r = rows.get(i);
                table.addCell(bodyCell(String.valueOf(i + 1), TextAlignment.CENTER));
                table.addCell(bodyCell(s(r, "comboName", "itemName", "name")));
                table.addCell(bodyCell(s(r, "deptName", "department", "place")));
                table.addCell(bodyCell(s(r, "tubeColor", "color", "tubeName")));
                table.addCell(bodyCell(s(r, "price", "amount")));
            }
            doc.add(table);
            doc.add(spacer(14));
            doc.add(p("检查者签名：____________________     日期：____________________", 10, TextAlignment.RIGHT));
            if ("电子申请单".equals(title)) doc.add(p("申请医师：____________________     审核：____________________", 10, TextAlignment.RIGHT));
        }
        return baos.toByteArray();
    }

    // ==================== 模板 5：个人报告 ====================

    private byte[] renderPersonalReport(Map<String, Object> body) throws Exception {
        Map<String, Object> p = person(body);
        List<Map<String, Object>> results = resultRows(body);
        ByteArrayOutputStream baos = new ByteArrayOutputStream(64 * 1024);
        try (PdfWriter writer = new PdfWriter(baos);
             PdfDocument pdf = new PdfDocument(writer);
             Document doc = new Document(pdf, PageSize.A4)) {
            doc.setMargins(30, 30, 30, 30);
            doc.add(p("健 康 体 检 报 告", 18, TextAlignment.CENTER));
            doc.add(p("Health Examination Report", 9, TextAlignment.CENTER));
            doc.add(spacer(8));
            Table info = new Table(UnitValue.createPercentArray(new float[]{12, 38, 12, 38})).useAllAvailableWidth();
            info.addCell(infoCell("体检号")); info.addCell(infoCell(s(p, "visitNo", "peNo", "examNo")));
            info.addCell(infoCell("姓  名")); info.addCell(infoCell(s(p, "name", "personName")));
            info.addCell(infoCell("性  别")); info.addCell(infoCell(s(p, "gender", "sexText", "sex")));
            info.addCell(infoCell("年  龄")); info.addCell(infoCell(s(p, "age")));
            info.addCell(infoCell("档案号")); info.addCell(infoCell(s(p, "archiveNo", "fileNo")));
            info.addCell(infoCell("体检日期")); info.addCell(infoCell(s(p, "examDate", "registerDate", "date")));
            info.addCell(infoCell("单  位")); info.addCell(infoCell(s(p, "companyName", "orgName"), 3));
            doc.add(info);
            doc.add(spacer(10));

            doc.add(p("一、检查结果", 12, TextAlignment.LEFT));
            Table table = new Table(UnitValue.createPercentArray(new float[]{8, 26, 18, 18, 14, 16})).useAllAvailableWidth();
            for (String h : new String[]{"序号", "项目名称", "检查结果", "参考范围", "单位", "判定"}) table.addHeaderCell(headerCell(h));
            for (int i = 0; i < results.size(); i++) {
                Map<String, Object> r = results.get(i);
                table.addCell(bodyCell(String.valueOf(i + 1), TextAlignment.CENTER));
                table.addCell(bodyCell(s(r, "itemName", "name", "comboName")));
                table.addCell(bodyCell(s(r, "rawText", "result", "value")));
                table.addCell(bodyCell(s(r, "refRange", "reference", "range")));
                table.addCell(bodyCell(s(r, "unit")));
                table.addCell(bodyCell(s(r, "abnormal", "statusText", "提示")));
            }
            doc.add(table);
            doc.add(spacer(12));
            doc.add(p("二、总检结论", 12, TextAlignment.LEFT));
            doc.add(p(s(body, "conclusion", "summary", "diagnosis", "暂无总检结论"), 10, TextAlignment.LEFT));
            doc.add(spacer(12));
            doc.add(p("总检医师：____________________     报告日期：" + LocalDateTime.now().format(TS), 10, TextAlignment.RIGHT));
        }
        return baos.toByteArray();
    }

    // ==================== 模板 9：个人报告（榆中版） ====================

    /**
     * 榆中县第一人民医院版式个人报告：封面 + 基础信息 + 本次体检汇总 + 健康建议 + 检查结果 + 总检结论。
     *
     * <p>抬头与页脚标语走系统参数 print.report.hospital / print.report.slogan，换机构改参数即可复用版式。</p>
     */
    private byte[] renderPersonalReportYuzhong(Map<String, Object> body) throws Exception {
        // 医院名称统一取参数中心已维护的「体检中心名称」print.center.name，按机构生效
        String hospital = paramService.get(com.hms.service.v2.SysParamService.DEFAULT_INSTITUTION_ID,
                com.hms.service.v2.SysParamService.KEY_CENTER_NAME);
        String slogan = paramService.get(com.hms.service.v2.SysParamService.DEFAULT_INSTITUTION_ID,
                com.hms.service.v2.SysParamService.KEY_REPORT_SLOGAN);
        YuzhongReportPdfRenderer renderer = new YuzhongReportPdfRenderer(fontBytes(), hospital, slogan);
        return renderer.render(body instanceof java.util.LinkedHashMap ? body : new LinkedHashMap<>(body));
    }

    // ==================== 模板 6：团体报告 ====================

    private byte[] renderGroupReport(Map<String, Object> body) throws Exception {
        Map<String, Object> org = org(body);
        List<Map<String, Object>> persons = personRows(body);
        ByteArrayOutputStream baos = new ByteArrayOutputStream(64 * 1024);
        try (PdfWriter writer = new PdfWriter(baos);
             PdfDocument pdf = new PdfDocument(writer);
             Document doc = new Document(pdf, PageSize.A4)) {
            doc.setMargins(30, 30, 30, 30);
            doc.add(p("团 体 体 检 报 告", 18, TextAlignment.CENTER));
            doc.add(spacer(8));
            Table info = new Table(UnitValue.createPercentArray(new float[]{14, 36, 14, 36})).useAllAvailableWidth();
            info.addCell(infoCell("受检单位")); info.addCell(infoCell(s(org, "orgName", "unitName", "companyName", "name"), 3));
            info.addCell(infoCell("体检周期")); info.addCell(infoCell(s(body, "period", "dateRange")));
            info.addCell(infoCell("体检人数")); info.addCell(infoCell(String.valueOf(persons.size())));
            info.addCell(infoCell("生成时间")); info.addCell(infoCell(LocalDateTime.now().format(TS)));
            doc.add(info);
            doc.add(spacer(10));

            doc.add(p("一、人员汇总", 12, TextAlignment.LEFT));
            Table table = new Table(UnitValue.createPercentArray(new float[]{7, 12, 10, 8, 22, 16, 12, 13})).useAllAvailableWidth();
            for (String h : new String[]{"序号", "体检号", "姓名", "性别", "套餐名称", "体检日期", "异常数", "状态"}) table.addHeaderCell(headerCell(h));
            for (int i = 0; i < persons.size(); i++) {
                Map<String, Object> r = persons.get(i);
                table.addCell(bodyCell(String.valueOf(i + 1), TextAlignment.CENTER));
                table.addCell(bodyCell(s(r, "visitNo", "peNo", "examNo")));
                table.addCell(bodyCell(s(r, "name", "personName")));
                table.addCell(bodyCell(s(r, "gender", "sexText", "sex")));
                table.addCell(bodyCell(s(r, "packageName", "comboName")));
                table.addCell(bodyCell(s(r, "examDate", "date")));
                table.addCell(bodyCell(s(r, "abnormalCount", "abnormal")));
                table.addCell(bodyCell(s(r, "statusText", "status", "settleStatus")));
            }
            doc.add(table);
            doc.add(spacer(12));
            doc.add(p("二、结论与建议", 12, TextAlignment.LEFT));
            doc.add(p(s(body, "conclusion", "summary", "暂无团体结论"), 10, TextAlignment.LEFT));
            doc.add(spacer(14));
            doc.add(p("报告人：____________________     审核人：____________________", 10, TextAlignment.RIGHT));
        }
        return baos.toByteArray();
    }

    // ==================== 模板 8：体检结算单 ====================

    /**
     * 体检结算单（A4）：与导检单同一条打印通道出纸，不做浏览器预览。
     *
     * <p>amounts 由现场登记传入（项目明细 / 原价 / 优惠 / 减免 / 应收 / 实收 / 找零 / 支付方式），
     * 结算收费分开模式下实收与找零为 0，只显示「收费台收款」。</p>
     */
    private byte[] renderSettlement(Map<String, Object> body) throws Exception {
        Map<String, Object> p = person(body);
        List<Map<String, Object>> rows = itemRows(body);
        Map<String, Object> totals = mapOf(body.get("totals"));
        Map<String, Object> pay = mapOf(body.get("pay"));
        Map<String, Object> invoice = mapOf(body.get("invoice"));
        String visitNo = s(p, "visitNo", "peNo", "examNo");
        boolean paid = "PAY".equalsIgnoreCase(s(pay, "mode"));

        ByteArrayOutputStream baos = new ByteArrayOutputStream(64 * 1024);
        try (PdfWriter writer = new PdfWriter(baos);
             PdfDocument pdf = new PdfDocument(writer);
             Document doc = new Document(pdf, PageSize.A4)) {
            doc.setMargins(30, 30, 30, 30);
            doc.add(p(GuidePrintCenter.from(paramService).name(), 16, TextAlignment.CENTER));
            doc.add(p("体 检 结 算 单", 15, TextAlignment.CENTER));
            doc.add(spacer(4));

            // 抬头行：左侧时间，右侧体检号条码（只出条码图，不带条码下方说明文字）
            Table head = new Table(UnitValue.createPercentArray(new float[]{58, 42})).useAllAvailableWidth()
                    .setBorder(Border.NO_BORDER);
            Cell left = new Cell().setBorder(Border.NO_BORDER)
                    .add(p(LocalDateTime.now().format(TS), 9, TextAlignment.LEFT));
            head.addCell(left);
            Cell right = new Cell().setBorder(Border.NO_BORDER).setTextAlignment(TextAlignment.RIGHT);
            byte[] png = visitNo.isEmpty() ? null : code128(visitNo, 320, 78);
            if (png != null) right.add(new Image(ImageDataFactory.create(png)).setWidth(150).setHeight(36));
            head.addCell(right);
            doc.add(head);
            doc.add(spacer(6));

            Table info = new Table(UnitValue.createPercentArray(new float[]{12, 38, 12, 38})).useAllAvailableWidth();
            info.addCell(infoCell("体检号")); info.addCell(infoCell(visitNo));
            info.addCell(infoCell("登记日期")); info.addCell(infoCell(s(p, "registerDate", "examDate", "date")));
            info.addCell(infoCell("姓  名")); info.addCell(infoCell(s(p, "name", "personName")));
            info.addCell(infoCell("性别/年龄")); info.addCell(infoCell((s(p, "gender", "sexText", "sex")
                    + (s(p, "age").isEmpty() ? "" : " / " + s(p, "age"))).trim()));
            info.addCell(infoCell("单  位")); info.addCell(infoCell(s(p, "companyName", "orgName", "unitName")));
            info.addCell(infoCell("套  餐")); info.addCell(infoCell(s(p, "packageName", "comboName")));
            doc.add(info);
            doc.add(spacer(8));

            Table table = new Table(UnitValue.createPercentArray(new float[]{7, 37, 18, 13, 10, 15})).useAllAvailableWidth();
            for (String h : new String[]{"序号", "项目名称", "科室", "单价", "折扣", "应收"}) table.addHeaderCell(headerCell(h));
            for (int i = 0; i < rows.size(); i++) {
                Map<String, Object> r = rows.get(i);
                double price = d(r.get("unitPrice"));
                double disc = d(r.get("discount"));
                if (disc <= 0) disc = 1;
                boolean billing = !"false".equalsIgnoreCase(String.valueOf(r.get("billing")));
                table.addCell(bodyCell(String.valueOf(i + 1), TextAlignment.CENTER));
                table.addCell(bodyCell(s(r, "itemName", "name")));
                table.addCell(bodyCell(s(r, "deptName", "place")));
                table.addCell(bodyCell(money(price), TextAlignment.RIGHT));
                table.addCell(bodyCell(String.format(Locale.ROOT, "%.1f", disc * 10), TextAlignment.CENTER));
                table.addCell(bodyCell(billing ? money(price * disc) : "含", TextAlignment.RIGHT));
            }
            if (rows.isEmpty()) {
                table.addCell(bodyCell("本期无收费项目", TextAlignment.CENTER, 6));
            }
            doc.add(table);
            doc.add(spacer(6));

            // 合计
            Table sum = new Table(UnitValue.createPercentArray(new float[]{70, 30})).useAllAvailableWidth()
                    .setBorder(Border.NO_BORDER);
            Cell labels = new Cell().setBorder(Border.NO_BORDER)
                    .add(p("项目合计（原价）", 9, TextAlignment.RIGHT))
                    .add(p("套餐 / 折扣优惠", 9, TextAlignment.RIGHT))
                    .add(p("减免", 9, TextAlignment.RIGHT))
                    .add(p("应  收", 11, TextAlignment.RIGHT));
            Cell values = new Cell().setBorder(Border.NO_BORDER)
                    .add(p(money(d(totals.get("origin"))), 9, TextAlignment.RIGHT))
                    .add(p("-" + money(d(totals.get("discount"))), 9, TextAlignment.RIGHT))
                    .add(p("-" + money(d(totals.get("reduce"))), 9, TextAlignment.RIGHT))
                    .add(p(money(d(totals.get("receivable"))), 11, TextAlignment.RIGHT));
            sum.addCell(labels);
            sum.addCell(values);
            doc.add(sum);
            doc.add(spacer(6));

            // 收付：支付方式按「个人支付 / 单位支付」口径显示，不再显示具体收银方式
            String payer = s(pay, "payerLabel");
            if (payer.isEmpty()) payer = paid ? "个人支付" : "单位支付";
            Table payT = new Table(UnitValue.createPercentArray(new float[]{25, 25, 25, 25})).useAllAvailableWidth();
            if (paid) {
                payT.addCell(bodyCell("实收：" + money(d(pay.get("cash")))));
                payT.addCell(bodyCell("找零：" + money(d(pay.get("change")))));
                payT.addCell(bodyCell("支付方式：" + payer));
                payT.addCell(bodyCell("收费员：" + s(pay, "cashier")));
            } else {
                payT.addCell(bodyCell("支付方式：" + payer + "（收费台收款）", TextAlignment.LEFT, 4));
            }
            doc.add(payT);
            doc.add(spacer(4));
            String remark = s(body, "remark");
            if (!remark.isEmpty()) doc.add(p("收费备注：" + remark, 9, TextAlignment.LEFT));

            // 开票信息（填了才出）
            String invTitle = s(invoice, "title");
            if (!invTitle.isEmpty()) {
                doc.add(spacer(6));
                doc.add(p("开票信息", 10, TextAlignment.LEFT));
                Table inv = new Table(UnitValue.createPercentArray(new float[]{12, 38, 12, 38})).useAllAvailableWidth();
                inv.addCell(infoCell("发票抬头")); inv.addCell(infoCell(invTitle));
                inv.addCell(infoCell("税  号")); inv.addCell(infoCell(s(invoice, "taxNo")));
                inv.addCell(infoCell("电  话")); inv.addCell(infoCell(s(invoice, "tel")));
                inv.addCell(infoCell("邮  箱")); inv.addCell(infoCell(s(invoice, "email")));
                inv.addCell(infoCell("地  址")); inv.addCell(infoCell(s(invoice, "addr"), 3));
                inv.addCell(infoCell("开户银行")); inv.addCell(infoCell(s(invoice, "bank")));
                inv.addCell(infoCell("银行账号")); inv.addCell(infoCell(s(invoice, "acct")));
                doc.add(inv);
            }

            doc.add(spacer(18));
            doc.add(p("收费员：____________________        受检人签字：____________________        日期：____________________",
                    10, TextAlignment.RIGHT));
        }
        return baos.toByteArray();
    }

    // ==================== 模板 8-2：体检结算单（第二版版式） ====================

    /**
     * 体检结算单 V2：无框线信息带 + 明细表 + 合计/大写金额 + 支付卡片。
     *
     * <p>与 V1 的差别：去掉满幅表格线，改成「抬头带 + 6 项信息带 + 明细表 + 右对齐合计 + 支付卡片 + 签字行」，
     * 应收金额与人民币大写放在合计区右侧，方便柜台核对。数据口径与 V1 完全一致。</p>
     */
    private byte[] renderSettlement2(Map<String, Object> body) throws Exception {
        Map<String, Object> p = person(body);
        List<Map<String, Object>> rows = itemRows(body);
        Map<String, Object> totals = mapOf(body.get("totals"));
        Map<String, Object> pay = mapOf(body.get("pay"));
        Map<String, Object> invoice = mapOf(body.get("invoice"));
        String visitNo = s(p, "visitNo", "peNo", "examNo");
        boolean paid = "PAY".equalsIgnoreCase(s(pay, "mode"));
        String payer = s(pay, "payerLabel");
        if (payer.isEmpty()) payer = paid ? "个人支付" : "单位支付";
        double receivable = d(totals.get("receivable"));

        // 版式来自 sys_slip_template 中 SETTLEMENT 行（报表模板表），表里没有行时用内置默认
        SettleSpec spec = settlementSpec();
        DeviceRgb accent = spec.accent();
        DeviceRgb soft = spec.soft();
        DeviceRgb line = spec.line();
        DeviceRgb muted = spec.muted();
        DeviceRgb ink = spec.ink();
        Map<String, String> L = spec.labels;

        ByteArrayOutputStream baos = new ByteArrayOutputStream(64 * 1024);
        try (PdfWriter writer = new PdfWriter(baos);
             PdfDocument pdf = new PdfDocument(writer);
             Document doc = new Document(pdf, PageSize.A4)) {
            doc.setMargins(24, 34, 20, 34);

            // ① 抬头带：院名 + 标题 + 副标/时间，右侧体检号条码
            Table head = new Table(UnitValue.createPercentArray(new float[]{64, 36})).useAllAvailableWidth()
                    .setBorder(Border.NO_BORDER);
            Cell hl = new Cell().setBorder(Border.NO_BORDER).setPaddingBottom(2);
            if (spec.showOrg) {
                String orgName = spec.orgName.isEmpty() ? GuidePrintCenter.from(paramService).name() : spec.orgName;
                hl.add(p(orgName, 14, TextAlignment.LEFT).setBold().setFontColor(ink));
            }
            hl.add(p(spec.title, 17, TextAlignment.LEFT).setBold().setFontColor(accent).setMarginTop(2));
            String sub = spec.subtitle;
            if (spec.showTime) sub = (sub.isEmpty() ? "" : sub + "  ·  ") + LocalDateTime.now().format(TS);
            if (!sub.isEmpty()) hl.add(p(sub, 8, TextAlignment.LEFT).setFontColor(muted));
            head.addCell(hl);
            Cell hr = new Cell().setBorder(Border.NO_BORDER).setTextAlignment(TextAlignment.RIGHT)
                    .setVerticalAlignment(VerticalAlignment.TOP);
            byte[] png = (!spec.showBarcode || visitNo.isEmpty()) ? null : code128(visitNo, 320, 76);
            if (png != null) hr.add(new Image(ImageDataFactory.create(png)).setWidth(142).setHeight(spec.barcodeHeight));
            head.addCell(hr);
            doc.add(head);
            doc.add(rule(accent, 1.4f));

            // ② 信息带：字段、顺序、标签全部来自模板
            Table info = new Table(UnitValue.createPercentArray(new float[]{11, 22, 11, 22, 12, 22}))
                    .useAllAvailableWidth().setMarginTop(6);
            int col = 0;
            for (Map<String, Object> f : spec.info) {
                String key = str(f.get("key"), "");
                if (key.isEmpty()) continue;
                // 单位跟日期同排、套餐独占一排，长文本不折行
                int span = "pkg".equals(key) ? 5 : "unit".equals(key) ? 3 : 1;
                if (col + 1 + span > 6) {
                    for (int i = col; i < 6; i++) info.addCell(new Cell().setBorder(Border.NO_BORDER));
                    col = 0;
                }
                kv(info, str(f.get("label"), ""), settleInfoValue(key, p, pay, payer), muted, ink, span);
                col += 1 + span;
            }
            if (col > 0 && col < 6) {
                for (int i = col; i < 6; i++) info.addCell(new Cell().setBorder(Border.NO_BORDER));
            }
            doc.add(info);
            doc.add(spacer(8));

            // ③ 明细表：列定义（key/标签/列宽/对齐）来自模板
            int colCount = Math.max(1, spec.columns.size());
            float[] widths = new float[colCount];
            for (int i = 0; i < colCount; i++) {
                widths[i] = num(spec.columns.get(i).get("w"), 100f / colCount);
            }
            Table table = new Table(UnitValue.createPercentArray(widths)).useAllAvailableWidth();
            for (Map<String, Object> c : spec.columns) {
                table.addHeaderCell(new Cell().add(p(str(c.get("label"), ""), 8.5f, TextAlignment.CENTER).setFontColor(muted))
                        .setBackgroundColor(soft).setBorder(Border.NO_BORDER)
                        .setBorderBottom(new SolidBorder(accent, 0.9f)).setPadding(4)
                        .setVerticalAlignment(VerticalAlignment.MIDDLE));
            }
            for (int i = 0; i < rows.size(); i++) {
                Map<String, Object> r = rows.get(i);
                double disc = rowDisc(r);
                for (Map<String, Object> c : spec.columns) {
                    String key = str(c.get("key"), "");
                    DeviceRgb color = ink;
                    if ("deptName".equals(key)) color = muted;
                    if ("discount".equals(key)) color = disc < 1 ? accent : muted;
                    cell(table, settleCellValue(r, key, i), alignOf(str(c.get("align"), "left")), line, color,
                            "itemName".equals(key) ? spec.fontSize : spec.fontSize - 0.5f);
                }
            }
            if (rows.isEmpty()) {
                table.addCell(new Cell(1, colCount).add(p("本次无收费项目", 9, TextAlignment.CENTER).setFontColor(muted))
                        .setBorder(Border.NO_BORDER).setPadding(12));
            }
            doc.add(table);
            doc.add(spacer(8));

            // ④ 合计区：右对齐金额 + 大写
            Table sumWrap = new Table(UnitValue.createPercentArray(new float[]{52, 48})).useAllAvailableWidth()
                    .setBorder(Border.NO_BORDER);
            Cell leftBlank = new Cell().setBorder(Border.NO_BORDER);
            if (spec.showAmountWords) {
                leftBlank.add(p(L.getOrDefault("words", "金额大写：") + upperAmount(receivable), 9, TextAlignment.LEFT).setFontColor(muted));
            }
            sumWrap.addCell(leftBlank);

            Cell right = new Cell().setBorder(Border.NO_BORDER).setPadding(0);
            Table sum = new Table(UnitValue.createPercentArray(new float[]{55, 45})).useAllAvailableWidth().setBorder(Border.NO_BORDER);
            sumLine(sum, L.getOrDefault("origin", "项目合计（原价）"), money(d(totals.get("origin"))), muted, ink, 8.5f);
            if (d(totals.get("discount")) > 0) {
                sumLine(sum, L.getOrDefault("discount", "套餐 / 折扣优惠"), "-" + money(d(totals.get("discount"))), muted, ink, 8.5f);
            }
            if (d(totals.get("reduce")) > 0) {
                sumLine(sum, L.getOrDefault("reduce", "减免"), "-" + money(d(totals.get("reduce"))), muted, ink, 8.5f);
            }
            sumLine(sum, L.getOrDefault("receivable", "应　收"), money(receivable), muted, accent, 15f);
            right.add(sum);
            sumWrap.addCell(right);
            doc.add(sumWrap);
            doc.add(spacer(10));

            // ⑤ 支付卡片
            if (spec.showPayCard) {
                Table card = new Table(UnitValue.createPercentArray(new float[]{25, 25, 25, 25})).useAllAvailableWidth();
                payCard(card, L.getOrDefault("cash", "实收金额"), paid ? money(d(pay.get("cash"))) : "—", soft, ink, muted);
                payCard(card, L.getOrDefault("change", "找　零"), paid ? money(d(pay.get("change"))) : "—", soft, ink, muted);
                payCard(card, L.getOrDefault("payer", "支付方式"), paid ? payer : payer + "（收费台收款）", soft, accent, muted);
                payCard(card, L.getOrDefault("cashier", "收费员"), s(pay, "cashier"), soft, ink, muted);
                doc.add(card);
                doc.add(spacer(6));
            }

            String remark = s(body, "remark");
            if (!remark.isEmpty()) doc.add(p("备注：" + remark, 9, TextAlignment.LEFT).setFontColor(muted));

            // ⑥ 开票信息（填了才出）
            String invTitle = s(invoice, "title");
            if (spec.showInvoice && !invTitle.isEmpty()) {
                doc.add(spacer(6));
                doc.add(p("开 票 信 息", 8.5f, TextAlignment.LEFT).setFontColor(muted));
                Table inv = new Table(UnitValue.createPercentArray(new float[]{11, 39, 11, 39}))
                        .useAllAvailableWidth().setMarginTop(2);
                kvOpt(inv, "发票抬头", invTitle, muted, ink);
                kvOpt(inv, "税　号", s(invoice, "taxNo"), muted, ink);
                kvOpt(inv, "电　话", s(invoice, "tel"), muted, ink);
                kvOpt(inv, "邮　箱", s(invoice, "email"), muted, ink);
                kvOpt(inv, "开户银行", s(invoice, "bank"), muted, ink);
                kvOpt(inv, "银行账号", s(invoice, "acct"), muted, ink);
                doc.add(inv);
            }

            // ⑦ 页脚（签字行按用户要求去掉，只留一条细线与页码）
            if (spec.showFooter) {
                doc.add(spacer(12));
                doc.add(rule(line, 0.7f));
                doc.add(p(L.getOrDefault("footer", "第 1 页 · 共 1 页"), 7.5f, TextAlignment.CENTER).setFontColor(muted));
            }
        }
        return baos.toByteArray();
    }

    // ==================== 结算单模板：读数 sys_slip_template(SETTLEMENT) ====================

    /** 结算单版式定义；默认值即现网第二版版式，可被报表模板表里的 SETTLEMENT 行整体覆盖。 */
    private static final class SettleSpec {
        String title = "体 检 结 算 单";
        String subtitle = "SETTLEMENT";
        String orgName = "";
        int fontSize = 9;
        boolean showOrg = true;
        boolean showSubtitle = true;
        boolean showTime = true;
        boolean showBarcode = true;
        boolean showInvoice = true;
        boolean showPayCard = true;
        boolean showFooter = true;
        boolean showAmountWords = true;
        float barcodeHeight = 34f;
        String accentHex = "0d7c85";
        String softHex = "f4f7f6";
        String lineHex = "d6dedb";
        String mutedHex = "707c78";
        String inkHex = "1c2623";
        List<Map<String, Object>> info = new ArrayList<>();
        List<Map<String, Object>> columns = new ArrayList<>();
        Map<String, String> labels = new LinkedHashMap<>();

        DeviceRgb accent() { return rgb(accentHex, new DeviceRgb(13, 124, 133)); }
        DeviceRgb soft() { return rgb(softHex, new DeviceRgb(244, 247, 246)); }
        DeviceRgb line() { return rgb(lineHex, new DeviceRgb(214, 222, 219)); }
        DeviceRgb muted() { return rgb(mutedHex, new DeviceRgb(112, 124, 120)); }
        DeviceRgb ink() { return rgb(inkHex, new DeviceRgb(28, 38, 35)); }
    }

    private static volatile SettleSpec settleSpecCache;
    private static volatile long settleSpecAt;

    private static DeviceRgb rgb(String hex, DeviceRgb fallback) {
        if (hex == null) return fallback;
        String v = hex.trim().replace("#", "");
        if (v.length() != 6) return fallback;
        try {
            return new DeviceRgb(Integer.parseInt(v.substring(0, 2), 16),
                    Integer.parseInt(v.substring(2, 4), 16),
                    Integer.parseInt(v.substring(4, 6), 16));
        } catch (Exception e) {
            return fallback;
        }
    }

    /** 内置默认版式（等同第二版），表里没有模板行时使用。 */
    private SettleSpec defaultSettleSpec() {
        SettleSpec s = new SettleSpec();
        s.info.add(infoItem("visitNo", "体检号"));
        s.info.add(infoItem("name", "姓　名"));
        s.info.add(infoItem("sexAge", "性别/年龄"));
        s.info.add(infoItem("date", "登记日期"));
        s.info.add(infoItem("unit", "单　位"));
        s.info.add(infoItem("pkg", "套　餐"));
        s.columns.add(colDef("index", "序号", 7, "center"));
        s.columns.add(colDef("itemName", "项目名称", 38, "left"));
        s.columns.add(colDef("deptName", "科室", 19, "left"));
        s.columns.add(colDef("unitPrice", "单价", 12, "right"));
        s.columns.add(colDef("discount", "折扣", 8, "center"));
        s.columns.add(colDef("amount", "金额", 16, "right"));
        s.labels.put("origin", "项目合计（原价）");
        s.labels.put("discount", "套餐 / 折扣优惠");
        s.labels.put("reduce", "减免");
        s.labels.put("receivable", "应　收");
        s.labels.put("cash", "实收金额");
        s.labels.put("change", "找　零");
        s.labels.put("payer", "支付方式");
        s.labels.put("cashier", "收费员");
        s.labels.put("words", "金额大写：");
        s.labels.put("footer", "第 1 页 · 共 1 页");
        return s;
    }

    private Map<String, Object> infoItem(String key, String label) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("key", key);
        m.put("label", label);
        return m;
    }

    private Map<String, Object> colDef(String key, String label, float w, String align) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("key", key);
        m.put("label", label);
        m.put("w", w);
        m.put("align", align);
        return m;
    }

    /** 读报表模板表里的结算单模板（10 分钟快照，保存模板后走 invalidateTemplate 立即生效）。 */
    private SettleSpec settlementSpec() {
        SettleSpec cached = settleSpecCache;
        if (cached != null && System.currentTimeMillis() - settleSpecAt < SNAPSHOT_TTL_MS) return cached;
        SettleSpec spec = defaultSettleSpec();
        if (jdbc != null) {
            try {
                List<Map<String, Object>> rs = jdbc.queryForList(
                        "SELECT title,font_size,barcode_height,barcode_show_text,fields_json "
                                + "FROM sys_slip_template WHERE template_type='SETTLEMENT' AND IFNULL(is_deleted,0)=0"
                                + " ORDER BY is_default DESC, sort_no ASC, id ASC LIMIT 1");
                if (!rs.isEmpty()) applySettleSpec(spec, rs.get(0));
            } catch (Exception e) {
                LOGGER.debug("[PDF-TPL] 读取结算单模板失败，用内置版式：{}", e.getMessage());
            }
        }
        settleSpecCache = spec;
        settleSpecAt = System.currentTimeMillis();
        return spec;
    }

    /** 把报表模板行（含 fields_json）叠加到默认版式上。 */
    @SuppressWarnings("unchecked")
    private void applySettleSpec(SettleSpec spec, Map<String, Object> row) {
        String title = str(row.get("title"), "");
        if (!title.isEmpty()) spec.title = title;
        int fs = (int) num(row.get("font_size"), spec.fontSize);
        if (fs >= 6 && fs <= 24) spec.fontSize = fs;
        float bh = num(row.get("barcode_height"), spec.barcodeHeight);
        if (bh > 0) spec.barcodeHeight = bh;
        spec.showBarcode = num(row.get("barcode_show_text"), 0) >= 0 && true; // 条码始终出，文字不再打印
        String json = str(row.get("fields_json"), "");
        if (json.isEmpty()) return;
        try {
            Object root = JSON.readValue(json, Object.class);
            if (!(root instanceof Map)) return;
            Map<String, Object> m = (Map<String, Object>) root;
            String v;
            if ((v = str(m.get("title"), "")).length() > 0) spec.title = v;
            if ((v = str(m.get("subtitle"), "")).length() > 0) spec.subtitle = v;
            if ((v = str(m.get("orgName"), "")).length() > 0) spec.orgName = v;
            spec.fontSize = (int) num(m.get("fontSize"), spec.fontSize);
            spec.showOrg = boolOr(m.get("showOrg"), spec.showOrg);
            spec.showSubtitle = boolOr(m.get("showSubtitle"), spec.showSubtitle);
            spec.showTime = boolOr(m.get("showTime"), spec.showTime);
            spec.showBarcode = boolOr(m.get("showBarcode"), spec.showBarcode);
            spec.showInvoice = boolOr(m.get("showInvoice"), spec.showInvoice);
            spec.showPayCard = boolOr(m.get("showPayCard"), spec.showPayCard);
            spec.showFooter = boolOr(m.get("showFooter"), spec.showFooter);
            spec.showAmountWords = boolOr(m.get("showAmountWords"), spec.showAmountWords);
            Map<String, Object> colors = m.get("colors") instanceof Map ? (Map<String, Object>) m.get("colors") : null;
            if (colors != null) {
                if ((v = str(colors.get("accent"), "")).length() > 0) spec.accentHex = v;
                if ((v = str(colors.get("soft"), "")).length() > 0) spec.softHex = v;
                if ((v = str(colors.get("line"), "")).length() > 0) spec.lineHex = v;
                if ((v = str(colors.get("muted"), "")).length() > 0) spec.mutedHex = v;
                if ((v = str(colors.get("ink"), "")).length() > 0) spec.inkHex = v;
            }
            List<Map<String, Object>> info = maps(m.get("info"));
            if (!info.isEmpty()) {
                List<Map<String, Object>> next = new ArrayList<>();
                for (Map<String, Object> f : info) {
                    if (str(f.get("key"), "").isEmpty()) continue;
                    next.add(infoItem(str(f.get("key"), ""), str(f.get("label"), str(f.get("key"), ""))));
                }
                if (!next.isEmpty()) spec.info = next;
            }
            List<Map<String, Object>> cols = maps(m.get("columns"));
            if (!cols.isEmpty()) {
                List<Map<String, Object>> next = new ArrayList<>();
                for (Map<String, Object> c : cols) {
                    if (str(c.get("key"), "").isEmpty()) continue;
                    if (!boolOr(c.get("show"), true)) continue;
                    next.add(colDef(str(c.get("key"), ""), str(c.get("label"), ""),
                            num(c.get("w"), 100f / Math.max(1, cols.size())), str(c.get("align"), "left")));
                }
                if (!next.isEmpty()) spec.columns = next;
            }
            Map<String, Object> labels = m.get("labels") instanceof Map ? (Map<String, Object>) m.get("labels") : null;
            if (labels != null) {
                for (Map.Entry<String, Object> e : labels.entrySet()) {
                    String lv = str(e.getValue(), "");
                    if (!lv.isEmpty()) spec.labels.put(e.getKey(), lv);
                }
            }
        } catch (Exception e) {
            LOGGER.warn("[PDF-TPL] 结算单模板 fields_json 解析失败，用内置版式：{}", e.getMessage());
        }
    }

    private static boolean boolOr(Object v, boolean def) {
        if (v == null) return def;
        if (v instanceof Boolean b) return b;
        String t = String.valueOf(v).trim();
        if (t.isEmpty()) return def;
        return "1".equals(t) || "true".equalsIgnoreCase(t) || "y".equalsIgnoreCase(t) || "yes".equalsIgnoreCase(t);
    }

    /** 信息带取值：key 与模板里配置的一致。 */
    private String settleInfoValue(String key, Map<String, Object> p, Map<String, Object> pay, String payer) {
        switch (key) {
            case "visitNo": return s(p, "visitNo", "peNo", "examNo");
            case "name": return s(p, "name", "personName");
            case "sexAge":
                return (s(p, "gender", "sexText", "sex") + (s(p, "age").isEmpty() ? "" : " / " + s(p, "age"))).trim();
            case "gender": return s(p, "gender", "sexText", "sex");
            case "age": return s(p, "age");
            case "date": return s(p, "registerDate", "examDate", "date");
            case "unit": return s(p, "companyName", "orgName", "unitName");
            case "pkg": return s(p, "packageName", "comboName");
            case "payer": return payer;
            case "cashier": return s(pay, "cashier");
            case "contractName": return s(p, "contractName");
            default: return s(p, key);
        }
    }

    /** 明细列取值：index/unitPrice/discount/amount 走内置算法，其余直接取行字段。 */
    private String settleCellValue(Map<String, Object> r, String key, int index) {
        switch (key) {
            case "index": return String.valueOf(index + 1);
            case "itemName": return s(r, "itemName", "comboName", "name");
            case "deptName": return s(r, "deptName", "place", "department");
            case "unitPrice": return money(d(r.get("unitPrice")));
            case "discount": return discText(rowDisc(r));
            case "amount": return rowAmount(r);
            default: return s(r, key);
        }
    }

    /** 无框线标准信息格：左灰标签 + 右深色取值。 */
    private void kv(Table t, String label, String value, DeviceRgb labelColor, DeviceRgb valueColor) {
        kv(t, label, value, labelColor, valueColor, 1);
    }

    /** 同 {@link #kv}，取值可横向跨列（长文本单位名、套餐名用）。 */
    private void kv(Table t, String label, String value, DeviceRgb labelColor, DeviceRgb valueColor, int span) {
        t.addCell(new Cell().add(p(label, 8, TextAlignment.LEFT).setFontColor(labelColor))
                .setBorder(Border.NO_BORDER).setPadding(4).setVerticalAlignment(VerticalAlignment.BOTTOM));
        t.addCell(new Cell(1, span)
                .add(p(value == null || value.isEmpty() ? "—" : value, 9.5f, TextAlignment.LEFT).setFontColor(valueColor))
                .setBorder(Border.NO_BORDER).setBorderBottom(new SolidBorder(new DeviceRgb(226, 232, 229), 0.6f))
                .setPadding(4).setVerticalAlignment(VerticalAlignment.BOTTOM));
    }

    /** 只在有值时才出的信息格：开票信息这类可选区块用，避免空行把单据挤到第二页。 */
    private void kvOpt(Table t, String label, String value, DeviceRgb labelColor, DeviceRgb valueColor) {
        if (value == null || value.isEmpty()) return;
        kv(t, label, value, labelColor, valueColor, 1);
    }

    /** 明细行：只留底部分隔线。 */
    private void cell(Table t, String text, TextAlignment align, DeviceRgb lineColor, DeviceRgb color, float size) {
        t.addCell(new Cell().add(p(text == null ? "" : text, size, align).setFontColor(color))
                .setBorder(Border.NO_BORDER).setBorderBottom(new SolidBorder(lineColor, 0.35f)).setPadding(3.6f));
    }

    /** 合计一行：左标签右金额。 */
    private void sumLine(Table t, String label, String value, DeviceRgb labelColor, DeviceRgb valueColor, float size) {
        t.addCell(new Cell().add(p(label, 8.5f, TextAlignment.RIGHT).setFontColor(labelColor))
                .setBorder(Border.NO_BORDER).setPadding(1.8f));
        t.addCell(new Cell().add(p(value, size, TextAlignment.RIGHT).setFontColor(valueColor))
                .setBorder(Border.NO_BORDER).setPadding(1.8f));
    }

    /** 支付卡片的一格：上灰标签、下取值。 */
    private void payCard(Table t, String label, String value, DeviceRgb bg, DeviceRgb valueColor, DeviceRgb labelColor) {
        Cell c = new Cell().setBackgroundColor(bg).setBorder(Border.NO_BORDER).setPadding(8);
        c.add(p(label, 8, TextAlignment.LEFT).setFontColor(labelColor));
        c.add(p(value == null || value.isEmpty() ? "—" : value, 11.5f, TextAlignment.LEFT).setFontColor(valueColor));
        t.addCell(c);
    }

    /** 一条贯穿横线。 */
    private Paragraph rule(DeviceRgb color, float width) {
        return new Paragraph("").setMargin(0).setMarginTop(2)
                .setBorderBottom(new SolidBorder(color, width));
    }

    private static final String[] CN_NUM = {"零", "壹", "贰", "叁", "肆", "伍", "陆", "柒", "捌", "玖"};
    private static final String[] CN_UNIT = {"", "拾", "佰", "仟"};
    private static final String[] CN_SEC = {"", "万", "亿"};

    /** 人民币大写：用于结算单合计区，便于柜台核对。 */
    private String upperAmount(double amount) {
        long fen = Math.round(Math.abs(amount) * 100);
        long yuan = fen / 100;
        int jiao = (int) ((fen / 10) % 10);
        int f = (int) (fen % 10);
        StringBuilder sb = new StringBuilder();
        if (yuan == 0) {
            sb.append("零");
        } else {
            int sec = 0;
            while (yuan > 0) {
                int part = (int) (yuan % 10000);
                if (part > 0) sb.insert(0, upper4(part) + CN_SEC[Math.min(sec, 2)]);
                else if (sb.length() > 0 && sb.charAt(0) != '零') sb.insert(0, "零");
                yuan /= 10000;
                sec++;
            }
        }
        sb.append("元");
        if (jiao == 0 && f == 0) sb.append("整");
        else {
            if (jiao > 0) sb.append(CN_NUM[jiao]).append("角");
            else if (f > 0) sb.append("零");
            if (f > 0) sb.append(CN_NUM[f]).append("分");
        }
        return (amount < 0 ? "负" : "") + sb;
    }

    private String upper4(int n) {
        StringBuilder r = new StringBuilder();
        boolean zero = false;
        int[] ds = {n / 1000, (n / 100) % 10, (n / 10) % 10, n % 10};
        for (int i = 0; i < 4; i++) {
            if (ds[i] == 0) {
                if (r.length() > 0) zero = true;
            } else {
                if (zero) { r.append("零"); zero = false; }
                r.append(CN_NUM[ds[i]]).append(CN_UNIT[3 - i]);
            }
        }
        return r.toString();
    }

    // ==================== 结算单备选版式（V3 ~ V7） ====================

    /** 结算单取数模型：五个备选版式共用，字段口径与 V1/V2 完全一致。 */
    private static final class SettleModel {
        List<Map<String, Object>> rows = new ArrayList<>();
        String visitNo = "", name = "", sexAge = "", date = "", unit = "", pkg = "", remark = "";
        String payer = "", cashier = "", invTitle = "", taxNo = "", tel = "", email = "", bank = "", acct = "";
        boolean paid;
        double origin, discount, reduce, receivable, cash, change;
    }

    private SettleModel settleOf(Map<String, Object> body) {
        SettleModel m = new SettleModel();
        Map<String, Object> p = person(body);
        Map<String, Object> totals = mapOf(body.get("totals"));
        Map<String, Object> pay = mapOf(body.get("pay"));
        Map<String, Object> invoice = mapOf(body.get("invoice"));
        m.rows = itemRows(body);
        m.visitNo = s(p, "visitNo", "peNo", "examNo");
        m.name = s(p, "name", "personName");
        String sex = s(p, "gender", "sexText", "sex");
        String age = s(p, "age");
        m.sexAge = (sex + (age.isEmpty() ? "" : " / " + age)).trim();
        m.date = s(p, "registerDate", "examDate", "date");
        m.unit = s(p, "companyName", "orgName", "unitName");
        m.pkg = s(p, "packageName", "comboName");
        m.remark = s(body, "remark");
        m.paid = "PAY".equalsIgnoreCase(s(pay, "mode"));
        m.payer = s(pay, "payerLabel");
        if (m.payer.isEmpty()) m.payer = m.paid ? "个人支付" : "单位支付";
        m.cashier = s(pay, "cashier");
        m.invTitle = s(invoice, "title");
        m.taxNo = s(invoice, "taxNo");
        m.tel = s(invoice, "tel");
        m.email = s(invoice, "email");
        m.bank = s(invoice, "bank");
        m.acct = s(invoice, "acct");
        m.origin = d(totals.get("origin"));
        m.discount = d(totals.get("discount"));
        m.reduce = d(totals.get("reduce"));
        m.receivable = d(totals.get("receivable"));
        m.cash = d(pay.get("cash"));
        m.change = d(pay.get("change"));
        return m;
    }

    /** 通用格子：背景可空、边框宽度 0 表示无框。 */
    private Cell bx(String text, float size, TextAlignment align, Color bg, Color color,
                    float pad, float bw, DeviceRgb borderColor) {
        Cell c = new Cell().add(p(text == null ? "" : text, size, align).setFontColor(color))
                .setPadding(pad).setVerticalAlignment(VerticalAlignment.MIDDLE)
                .setBorder(bw <= 0 ? Border.NO_BORDER : new SolidBorder(borderColor, bw));
        if (bg != null) c.setBackgroundColor(bg);
        return c;
    }

    /** 跨列格子：iText 只能通过构造函数指定跨列数。 */
    private Cell span(String text, float size, TextAlignment align, Color bg, Color color,
                      float pad, int colspan, float bw, DeviceRgb borderColor) {
        Cell c = new Cell(1, colspan).add(p(text == null ? "" : text, size, align).setFontColor(color))
                .setPadding(pad).setVerticalAlignment(VerticalAlignment.MIDDLE)
                .setBorder(bw <= 0 ? Border.NO_BORDER : new SolidBorder(borderColor, bw));
        if (bg != null) c.setBackgroundColor(bg);
        return c;
    }

    /** 加粗格子。 */
    private Cell bxBold(String text, float size, TextAlignment align, Color bg, Color color,
                        float pad, float bw, DeviceRgb borderColor) {
        Cell c = new Cell().add(p(text == null ? "" : text, size, align).setBold().setFontColor(color))
                .setPadding(pad).setVerticalAlignment(VerticalAlignment.MIDDLE)
                .setBorder(bw <= 0 ? Border.NO_BORDER : new SolidBorder(borderColor, bw));
        if (bg != null) c.setBackgroundColor(bg);
        return c;
    }

    /** 表单标签格。 */
    private Cell fLabel(String text, Color bg, Color color, float bw, DeviceRgb borderColor) {
        return bx(text, 8, TextAlignment.CENTER, bg, color, 3.5f, bw, borderColor);
    }

    /** 表单取值格。 */
    private Cell fValue(String text, Color color, float bw, DeviceRgb borderColor) {
        return bx(text == null || text.isEmpty() ? "—" : text, 9, TextAlignment.LEFT, null, color, 3.5f, bw, borderColor);
    }

    /** 优惠/减免金额：0 显示 —，避免满纸 -0.00。 */
    private String minus(double v) {
        return v > 0.001 ? "-" + money(v) : "—";
    }

    /** 明细行取值格式化：折扣 1 显示 —，否则 9.0折。 */
    private String discText(double disc) {
        return disc >= 1 ? "—" : String.format(Locale.ROOT, "%.1f折", disc * 10);
    }

    /** 明细行金额：billing=false 表示含在套餐里不出金额。 */
    private String rowAmount(Map<String, Object> r) {
        double price = d(r.get("unitPrice"));
        double disc = d(r.get("discount"));
        if (disc <= 0) disc = 1;
        boolean billing = !"false".equalsIgnoreCase(String.valueOf(r.get("billing")));
        return billing ? money(price * disc) : "含";
    }

    private double rowDisc(Map<String, Object> r) {
        double disc = d(r.get("discount"));
        return disc <= 0 ? 1 : disc;
    }

    // ---------- 版式三：商务双框凭证 ----------
    private byte[] renderSettlement3(Map<String, Object> body) throws Exception {
        SettleModel m = settleOf(body);
        DeviceRgb ink = new DeviceRgb(30, 36, 34);
        DeviceRgb muted = new DeviceRgb(118, 126, 123);
        DeviceRgb teal = new DeviceRgb(13, 124, 133);
        DeviceRgb line = new DeviceRgb(186, 196, 192);
        DeviceRgb soft = new DeviceRgb(238, 242, 240);
        DeviceRgb accentBg = new DeviceRgb(230, 244, 243);
        ByteArrayOutputStream baos = new ByteArrayOutputStream(64 * 1024);
        try (PdfWriter writer = new PdfWriter(baos);
             PdfDocument pdf = new PdfDocument(writer);
             Document doc = new Document(pdf, PageSize.A4)) {
            doc.setMargins(34, 40, 30, 40);
            doc.add(rule(ink, 2.4f));
            doc.add(spacer(6));
            doc.add(p("体 检 结 算 单", 20, TextAlignment.CENTER).setBold().setFontColor(ink));
            doc.add(p("SETTLEMENT  RECEIPT", 8, TextAlignment.CENTER).setFontColor(muted));
            doc.add(spacer(5));
            doc.add(rule(ink, 0.9f));
            doc.add(spacer(10));

            Table info = new Table(UnitValue.createPercentArray(new float[]{11, 22, 11, 22, 12, 22})).useAllAvailableWidth();
            info.addCell(fLabel("体检号", soft, muted, 0.5f, line)); info.addCell(fValue(m.visitNo, ink, 0.5f, line));
            info.addCell(fLabel("姓　名", soft, muted, 0.5f, line)); info.addCell(fValue(m.name, ink, 0.5f, line));
            info.addCell(fLabel("性别/年龄", soft, muted, 0.5f, line)); info.addCell(fValue(m.sexAge, ink, 0.5f, line));
            info.addCell(fLabel("登记日期", soft, muted, 0.5f, line)); info.addCell(fValue(m.date, ink, 0.5f, line));
            info.addCell(fLabel("单　位", soft, muted, 0.5f, line));
            info.addCell(bx(m.unit.isEmpty() ? "—" : m.unit, 9, TextAlignment.LEFT, null, ink, 3.5f, 0.5f, line));
            info.addCell(fLabel("套　餐", soft, muted, 0.5f, line));
            info.addCell(bx(m.pkg.isEmpty() ? "—" : m.pkg, 9, TextAlignment.LEFT, null, ink, 3.5f, 0.5f, line));
            doc.add(info);
            doc.add(spacer(10));

            Table t = new Table(UnitValue.createPercentArray(new float[]{7, 38, 19, 12, 8, 16})).useAllAvailableWidth();
            for (String h : new String[]{"序号", "项目名称", "科室", "单价", "折扣", "金额"}) {
                t.addCell(bx(h, 8.5f, TextAlignment.CENTER, soft, ink, 4, 0.5f, line));
            }
            for (int i = 0; i < m.rows.size(); i++) {
                Map<String, Object> r = m.rows.get(i);
                double disc = rowDisc(r);
                t.addCell(bx(String.valueOf(i + 1), 8, TextAlignment.CENTER, null, ink, 3.6f, 0.4f, line));
                t.addCell(bx(s(r, "itemName", "name"), 9, TextAlignment.LEFT, null, ink, 3.6f, 0.4f, line));
                t.addCell(bx(s(r, "deptName", "place"), 8.5f, TextAlignment.LEFT, null, muted, 3.6f, 0.4f, line));
                t.addCell(bx(money(d(r.get("unitPrice"))), 8.5f, TextAlignment.RIGHT, null, ink, 3.6f, 0.4f, line));
                t.addCell(bx(discText(disc), 8.5f, TextAlignment.CENTER, null, disc >= 1 ? muted : teal, 3.6f, 0.4f, line));
                t.addCell(bx(rowAmount(r), 8.5f, TextAlignment.RIGHT, null, ink, 3.6f, 0.4f, line));
            }
            doc.add(t);
            doc.add(spacer(6));

            Table sum = new Table(UnitValue.createPercentArray(new float[]{34, 22, 22, 22})).useAllAvailableWidth();
            sum.addCell(bx("原价合计 " + money(m.origin), 9, TextAlignment.LEFT, null, muted, 4, 0.5f, line));
            sum.addCell(bx("优惠 " + minus(m.discount), 9, TextAlignment.CENTER, null, muted, 4, 0.5f, line));
            sum.addCell(bx("减免 " + minus(m.reduce), 9, TextAlignment.CENTER, null, muted, 4, 0.5f, line));
            sum.addCell(bxBold("应　收 " + money(m.receivable), 14, TextAlignment.CENTER, accentBg, teal, 4, 0.5f, line));
            doc.add(sum);
            doc.add(p("金额大写：" + upperAmount(m.receivable), 8.5f, TextAlignment.LEFT).setFontColor(muted).setMarginTop(4));
            doc.add(spacer(10));

            Table payBox = new Table(UnitValue.createPercentArray(new float[]{25, 25, 25, 25})).useAllAvailableWidth();
            payBox.addCell(bx("实收 " + (m.paid ? money(m.cash) : "—"), 9, TextAlignment.LEFT, soft, ink, 4, 0.5f, line));
            payBox.addCell(bx("找零 " + (m.paid ? money(m.change) : "—"), 9, TextAlignment.LEFT, soft, ink, 4, 0.5f, line));
            payBox.addCell(bx("支付方式 " + m.payer, 9, TextAlignment.LEFT, soft, teal, 4, 0.5f, line));
            payBox.addCell(bx("收费员 " + (m.cashier.isEmpty() ? "—" : m.cashier), 9, TextAlignment.LEFT, soft, ink, 4, 0.5f, line));
            doc.add(payBox);

            if (!m.invTitle.isEmpty()) {
                doc.add(spacer(8));
                Table inv = new Table(UnitValue.createPercentArray(new float[]{11, 39, 11, 39})).useAllAvailableWidth();
                inv.addCell(fLabel("开票抬头", soft, muted, 0.5f, line)); inv.addCell(fValue(m.invTitle, ink, 0.5f, line));
                inv.addCell(fLabel("税　号", soft, muted, 0.5f, line)); inv.addCell(fValue(m.taxNo, ink, 0.5f, line));
                if (!m.tel.isEmpty() || !m.email.isEmpty()) {
                    inv.addCell(fLabel("联系方式", soft, muted, 0.5f, line));
                    inv.addCell(bx((m.tel + " " + m.email).trim(), 9, TextAlignment.LEFT, null, ink, 3.5f, 0.5f, line));
                }
                doc.add(inv);
            }
        }
        return baos.toByteArray();
    }

    // ---------- 版式四：票据联单（深色抬头 + 米色底） ----------
    private byte[] renderSettlement4(Map<String, Object> body) throws Exception {
        SettleModel m = settleOf(body);
        DeviceRgb deep = new DeviceRgb(24, 52, 56);
        DeviceRgb paper = new DeviceRgb(249, 246, 239);
        DeviceRgb ink = new DeviceRgb(30, 36, 34);
        DeviceRgb muted = new DeviceRgb(120, 128, 124);
        DeviceRgb gold = new DeviceRgb(240, 226, 190);
        DeviceRgb line = new DeviceRgb(214, 208, 194);
        ByteArrayOutputStream baos = new ByteArrayOutputStream(64 * 1024);
        try (PdfWriter writer = new PdfWriter(baos);
             PdfDocument pdf = new PdfDocument(writer);
             Document doc = new Document(pdf, PageSize.A4)) {
            doc.setMargins(28, 32, 26, 32);
            Table hd = new Table(UnitValue.createPercentArray(new float[]{70, 30})).useAllAvailableWidth();
            Cell h1 = new Cell().setBackgroundColor(deep).setBorder(Border.NO_BORDER).setPadding(11);
            h1.add(p(GuidePrintCenter.from(paramService).name(), 11, TextAlignment.LEFT).setFontColor(new DeviceRgb(205, 214, 209)));
            h1.add(p("体 检 收 费 票 据", 18, TextAlignment.LEFT).setBold().setFontColor(gold));
            hd.addCell(h1);
            Cell h2 = new Cell().setBackgroundColor(deep).setBorder(Border.NO_BORDER).setPadding(11)
                    .setTextAlignment(TextAlignment.RIGHT).setVerticalAlignment(VerticalAlignment.MIDDLE);
            h2.add(p("票　号", 8, TextAlignment.RIGHT).setFontColor(new DeviceRgb(180, 194, 189)));
            h2.add(p(m.visitNo, 9.5f, TextAlignment.RIGHT).setFontColor(ColorConstants.WHITE));
            hd.addCell(h2);
            doc.add(hd);

            Table info = new Table(UnitValue.createPercentArray(new float[]{50, 50})).useAllAvailableWidth();
            Cell li = new Cell().setBackgroundColor(paper).setBorder(Border.NO_BORDER).setPadding(9);
            li.add(p("受检人　" + m.name + "　" + m.sexAge, 10, TextAlignment.LEFT).setFontColor(ink));
            li.add(p("单　位　" + (m.unit.isEmpty() ? "个人" : m.unit), 8.5f, TextAlignment.LEFT).setFontColor(muted));
            li.add(p("套　餐　" + (m.pkg.isEmpty() ? "—" : m.pkg), 8.5f, TextAlignment.LEFT).setFontColor(muted));
            info.addCell(li);
            Cell ri = new Cell().setBackgroundColor(paper).setBorder(Border.NO_BORDER).setPadding(9);
            ri.add(p("登记日期　" + m.date, 8.5f, TextAlignment.LEFT).setFontColor(muted));
            ri.add(p("收费时间　" + LocalDateTime.now().format(TS), 8.5f, TextAlignment.LEFT).setFontColor(muted));
            ri.add(p("收费员　" + (m.cashier.isEmpty() ? "—" : m.cashier), 8.5f, TextAlignment.LEFT).setFontColor(muted));
            info.addCell(ri);
            doc.add(info);
            doc.add(spacer(10));

            Table t = new Table(UnitValue.createPercentArray(new float[]{7, 40, 18, 12, 8, 15})).useAllAvailableWidth();
            for (String hh : new String[]{"序号", "项目名称", "科室", "单价", "折扣", "金额"}) {
                t.addCell(bx(hh, 8.5f, TextAlignment.CENTER, deep, ColorConstants.WHITE, 4, 0, line));
            }
            for (int i = 0; i < m.rows.size(); i++) {
                Map<String, Object> r = m.rows.get(i);
                double disc = rowDisc(r);
                DeviceRgb bg = i % 2 == 0 ? null : paper;
                t.addCell(bx(String.valueOf(i + 1), 8, TextAlignment.CENTER, bg, ink, 3.6f, 0, line));
                t.addCell(bx(s(r, "itemName", "name"), 9, TextAlignment.LEFT, bg, ink, 3.6f, 0, line));
                t.addCell(bx(s(r, "deptName", "place"), 8.5f, TextAlignment.LEFT, bg, muted, 3.6f, 0, line));
                t.addCell(bx(money(d(r.get("unitPrice"))), 8.5f, TextAlignment.RIGHT, bg, ink, 3.6f, 0, line));
                t.addCell(bx(discText(disc), 8.5f, TextAlignment.CENTER, bg, muted, 3.6f, 0, line));
                t.addCell(bx(rowAmount(r), 8.5f, TextAlignment.RIGHT, bg, ink, 3.6f, 0, line));
            }
            t.addCell(span("合计（应收）", 9, TextAlignment.RIGHT, deep, ColorConstants.WHITE, 5, 5, 0, line));
            t.addCell(bxBold(money(m.receivable), 12, TextAlignment.RIGHT, deep, gold, 5, 0, line));
            doc.add(t);
            doc.add(p("金额大写：" + upperAmount(m.receivable) + "　　原价 " + money(m.origin) + "　优惠 " + minus(m.discount) + "　减免 " + minus(m.reduce), 8.5f, TextAlignment.LEFT).setFontColor(muted).setMarginTop(4));
            doc.add(spacer(8));

            Table payRow = new Table(UnitValue.createPercentArray(new float[]{50, 50})).useAllAvailableWidth();
            Cell pl = new Cell().setBackgroundColor(paper).setBorder(Border.NO_BORDER).setPadding(8);
            pl.add(p("支付方式　" + m.payer, 10, TextAlignment.LEFT).setFontColor(ink));
            pl.add(p("实收 " + (m.paid ? money(m.cash) : "—") + "　　找零 " + (m.paid ? money(m.change) : "—"), 8.5f, TextAlignment.LEFT).setFontColor(muted));
            payRow.addCell(pl);
            Cell pr = new Cell().setBackgroundColor(paper).setBorder(Border.NO_BORDER).setPadding(8);
            pr.add(p(m.invTitle.isEmpty() ? "开票　未开具" : "开票　" + m.invTitle, 8.5f, TextAlignment.LEFT).setFontColor(muted));
            if (!m.taxNo.isEmpty()) pr.add(p("税号　" + m.taxNo, 8.5f, TextAlignment.LEFT).setFontColor(muted));
            payRow.addCell(pr);
            doc.add(payRow);
            if (!m.remark.isEmpty()) doc.add(p("备注：" + m.remark, 8.5f, TextAlignment.LEFT).setFontColor(muted).setMarginTop(5));
        }
        return baos.toByteArray();
    }

    // ---------- 版式五：极简黑白 ----------
    private byte[] renderSettlement5(Map<String, Object> body) throws Exception {
        SettleModel m = settleOf(body);
        DeviceRgb ink = new DeviceRgb(20, 22, 21);
        DeviceRgb muted = new DeviceRgb(130, 136, 133);
        DeviceRgb hair = new DeviceRgb(224, 228, 226);
        ByteArrayOutputStream baos = new ByteArrayOutputStream(64 * 1024);
        try (PdfWriter writer = new PdfWriter(baos);
             PdfDocument pdf = new PdfDocument(writer);
             Document doc = new Document(pdf, PageSize.A4)) {
            doc.setMargins(52, 58, 44, 58);
            Table top = new Table(UnitValue.createPercentArray(new float[]{72, 28})).useAllAvailableWidth().setBorder(Border.NO_BORDER);
            Cell lt = new Cell().setBorder(Border.NO_BORDER);
            lt.add(p("体检结算单", 26, TextAlignment.LEFT).setBold().setFontColor(ink));
            lt.add(p("SETTLEMENT", 8, TextAlignment.LEFT).setFontColor(muted));
            top.addCell(lt);
            Cell rt = new Cell().setBorder(Border.NO_BORDER).setTextAlignment(TextAlignment.RIGHT).setVerticalAlignment(VerticalAlignment.TOP);
            byte[] png = m.visitNo.isEmpty() ? null : code128(m.visitNo, 320, 76);
            if (png != null) rt.add(new Image(ImageDataFactory.create(png)).setWidth(120).setHeight(29));
            top.addCell(rt);
            doc.add(top);
            doc.add(spacer(16));

            doc.add(p(m.name + "　　" + m.sexAge, 12, TextAlignment.LEFT).setBold().setFontColor(ink));
            doc.add(p((m.unit.isEmpty() ? "个人" : m.unit), 9, TextAlignment.LEFT).setFontColor(muted));
            doc.add(p(m.visitNo + "　·　" + m.date + "　·　" + (m.pkg.isEmpty() ? "—" : m.pkg), 8.5f, TextAlignment.LEFT).setFontColor(muted));
            doc.add(spacer(12));
            doc.add(rule(ink, 1.2f));
            doc.add(spacer(6));

            Table t = new Table(UnitValue.createPercentArray(new float[]{80, 20})).useAllAvailableWidth().setBorder(Border.NO_BORDER);
            for (Map<String, Object> r : m.rows) {
                double disc = rowDisc(r);
                String nm = s(r, "itemName", "name");
                if (disc < 1) nm = nm + "　" + discText(disc);
                t.addCell(bx(nm, 9.5f, TextAlignment.LEFT, null, ink, 3, 0, hair));
                t.addCell(bx(rowAmount(r), 9.5f, TextAlignment.RIGHT, null, ink, 3, 0, hair));
            }
            doc.add(t);
            doc.add(spacer(4));
            doc.add(rule(hair, 0.6f));
            doc.add(spacer(8));

            Table sum = new Table(UnitValue.createPercentArray(new float[]{55, 45})).useAllAvailableWidth().setBorder(Border.NO_BORDER);
            Cell sl = new Cell().setBorder(Border.NO_BORDER);
            sl.add(p("金额大写　" + upperAmount(m.receivable), 8, TextAlignment.LEFT).setFontColor(muted));
            sum.addCell(sl);
            Cell sr = new Cell().setBorder(Border.NO_BORDER);
            sr.add(p("原价 " + money(m.origin) + " · 优惠 " + minus(m.discount) + " · 减免 " + minus(m.reduce), 8, TextAlignment.RIGHT).setFontColor(muted));
            sr.add(p("应收金额", 8, TextAlignment.RIGHT).setFontColor(muted));
            sr.add(p(money(m.receivable), 26, TextAlignment.RIGHT).setBold().setFontColor(ink));
            sum.addCell(sr);
            doc.add(sum);
            doc.add(spacer(14));

            doc.add(p(m.payer + "　·　实收 " + (m.paid ? money(m.cash) : "—") + "　·　找零 " + (m.paid ? money(m.change) : "—")
                    + "　·　收费员 " + (m.cashier.isEmpty() ? "—" : m.cashier), 9.5f, TextAlignment.LEFT).setFontColor(ink));
            if (!m.invTitle.isEmpty()) {
                doc.add(p("开票　" + m.invTitle + (m.taxNo.isEmpty() ? "" : "　税号 " + m.taxNo), 8.5f, TextAlignment.LEFT).setFontColor(muted));
            }
            if (!m.remark.isEmpty()) doc.add(p("备注　" + m.remark, 8.5f, TextAlignment.LEFT).setFontColor(muted));
        }
        return baos.toByteArray();
    }

    // ---------- 版式六：色块卡片 ----------
    private byte[] renderSettlement6(Map<String, Object> body) throws Exception {
        SettleModel m = settleOf(body);
        DeviceRgb teal = new DeviceRgb(13, 124, 133);
        DeviceRgb tealDeep = new DeviceRgb(9, 96, 103);
        DeviceRgb ink = new DeviceRgb(26, 34, 32);
        DeviceRgb muted = new DeviceRgb(120, 128, 125);
        DeviceRgb soft = new DeviceRgb(241, 246, 245);
        DeviceRgb hair = new DeviceRgb(220, 228, 225);
        ByteArrayOutputStream baos = new ByteArrayOutputStream(64 * 1024);
        try (PdfWriter writer = new PdfWriter(baos);
             PdfDocument pdf = new PdfDocument(writer);
             Document doc = new Document(pdf, PageSize.A4)) {
            doc.setMargins(26, 30, 24, 30);

            Table hd = new Table(UnitValue.createPercentArray(new float[]{68, 32})).useAllAvailableWidth();
            Cell hl = new Cell().setBackgroundColor(tealDeep).setBorder(Border.NO_BORDER).setPadding(12);
            hl.add(p(GuidePrintCenter.from(paramService).name(), 10, TextAlignment.LEFT).setFontColor(new DeviceRgb(198, 224, 221)));
            hl.add(p("体 检 结 算 单", 19, TextAlignment.LEFT).setBold().setFontColor(ColorConstants.WHITE));
            hl.add(p(LocalDateTime.now().format(TS), 7.5f, TextAlignment.LEFT).setFontColor(new DeviceRgb(170, 205, 201)));
            hd.addCell(hl);
            Cell hr = new Cell().setBackgroundColor(ColorConstants.WHITE).setBorder(Border.NO_BORDER).setPadding(10)
                    .setTextAlignment(TextAlignment.RIGHT).setVerticalAlignment(VerticalAlignment.MIDDLE);
            byte[] png = m.visitNo.isEmpty() ? null : code128(m.visitNo, 320, 76);
            if (png != null) hr.add(new Image(ImageDataFactory.create(png)).setWidth(140).setHeight(33));
            hd.addCell(hr);
            doc.add(hd);
            doc.add(spacer(10));

            Table cards = new Table(UnitValue.createPercentArray(new float[]{54, 46})).useAllAvailableWidth();
            Cell c1 = new Cell().setBackgroundColor(soft).setBorder(Border.NO_BORDER).setPadding(11);
            c1.add(p("受 检 人", 7.5f, TextAlignment.LEFT).setFontColor(teal));
            c1.add(p(m.name + "　" + m.sexAge, 14, TextAlignment.LEFT).setBold().setFontColor(ink));
            c1.add(p((m.unit.isEmpty() ? "个人" : m.unit), 8.5f, TextAlignment.LEFT).setFontColor(muted));
            c1.add(p("体检号 " + m.visitNo + "　　登记 " + m.date, 8, TextAlignment.LEFT).setFontColor(muted));
            cards.addCell(c1);
            Cell c2 = new Cell().setBackgroundColor(soft).setBorder(Border.NO_BORDER).setPadding(11);
            c2.add(p("本 次 收 费", 7.5f, TextAlignment.LEFT).setFontColor(teal));
            c2.add(p(money(m.receivable), 18, TextAlignment.LEFT).setBold().setFontColor(ink));
            c2.add(p(m.payer + "　实收 " + (m.paid ? money(m.cash) : "—") + "　找零 " + (m.paid ? money(m.change) : "—"), 8.5f, TextAlignment.LEFT).setFontColor(muted));
            c2.add(p("原价 " + money(m.origin) + "　优惠 " + minus(m.discount) + "　减免 " + minus(m.reduce), 8, TextAlignment.LEFT).setFontColor(muted));
            cards.addCell(c2);
            doc.add(cards);
            doc.add(spacer(12));

            Table t = new Table(UnitValue.createPercentArray(new float[]{7, 40, 18, 12, 8, 15})).useAllAvailableWidth().setBorder(Border.NO_BORDER);
            for (String hh : new String[]{"序号", "项目名称", "科室", "单价", "折扣", "金额"}) {
                t.addCell(bx(hh, 8, TextAlignment.CENTER, null, teal, 4, 0, hair));
            }
            for (int i = 0; i < m.rows.size(); i++) {
                Map<String, Object> r = m.rows.get(i);
                double disc = rowDisc(r);
                DeviceRgb bg = i % 2 == 0 ? soft : null;
                t.addCell(bx(String.valueOf(i + 1), 8, TextAlignment.CENTER, bg, muted, 3.6f, 0, hair));
                t.addCell(bx(s(r, "itemName", "name"), 9, TextAlignment.LEFT, bg, ink, 3.6f, 0, hair));
                t.addCell(bx(s(r, "deptName", "place"), 8.5f, TextAlignment.LEFT, bg, muted, 3.6f, 0, hair));
                t.addCell(bx(money(d(r.get("unitPrice"))), 8.5f, TextAlignment.RIGHT, bg, ink, 3.6f, 0, hair));
                t.addCell(bx(discText(disc), 8.5f, TextAlignment.CENTER, bg, disc >= 1 ? muted : teal, 3.6f, 0, hair));
                t.addCell(bx(rowAmount(r), 8.5f, TextAlignment.RIGHT, bg, ink, 3.6f, 0, hair));
            }
            doc.add(t);
            doc.add(spacer(8));
            doc.add(p("金额大写　" + upperAmount(m.receivable), 8, TextAlignment.LEFT).setFontColor(muted));
            doc.add(p("套　餐　" + (m.pkg.isEmpty() ? "—" : m.pkg) + "　　收费员　" + (m.cashier.isEmpty() ? "—" : m.cashier)
                    + "　　备注　" + (m.remark.isEmpty() ? "—" : m.remark), 8, TextAlignment.LEFT).setFontColor(muted));
            if (!m.invTitle.isEmpty()) {
                doc.add(p("开　票　" + m.invTitle + (m.taxNo.isEmpty() ? "" : "　税号 " + m.taxNo), 8, TextAlignment.LEFT).setFontColor(muted));
            }
        }
        return baos.toByteArray();
    }

    // ---------- 版式七：收费专用票据（红色抬头 + 全框线） ----------
    private byte[] renderSettlement7(Map<String, Object> body) throws Exception {
        SettleModel m = settleOf(body);
        DeviceRgb red = new DeviceRgb(178, 58, 52);
        DeviceRgb ink = new DeviceRgb(28, 30, 29);
        DeviceRgb muted = new DeviceRgb(118, 124, 121);
        DeviceRgb line = new DeviceRgb(196, 196, 192);
        DeviceRgb soft = new DeviceRgb(247, 244, 240);
        ByteArrayOutputStream baos = new ByteArrayOutputStream(64 * 1024);
        try (PdfWriter writer = new PdfWriter(baos);
             PdfDocument pdf = new PdfDocument(writer);
             Document doc = new Document(pdf, PageSize.A4)) {
            doc.setMargins(30, 36, 28, 36);
            Table hd = new Table(UnitValue.createPercentArray(new float[]{66, 34})).useAllAvailableWidth().setBorder(Border.NO_BORDER);
            Cell hl = new Cell().setBorder(Border.NO_BORDER);
            hl.add(p(GuidePrintCenter.from(paramService).name(), 10, TextAlignment.LEFT).setFontColor(muted));
            hl.add(p("体 检 收 费 专 用 票 据", 18, TextAlignment.LEFT).setBold().setFontColor(red));
            hd.addCell(hl);
            Cell hr = new Cell().setBorder(Border.NO_BORDER).setTextAlignment(TextAlignment.RIGHT).setVerticalAlignment(VerticalAlignment.BOTTOM);
            hr.add(p("票　号", 8, TextAlignment.RIGHT).setFontColor(muted));
            hr.add(p(m.visitNo, 9.5f, TextAlignment.RIGHT).setFontColor(ink));
            hd.addCell(hr);
            doc.add(hd);
            doc.add(rule(red, 1.8f));
            doc.add(rule(red, 0.6f));
            doc.add(spacer(8));

            Table info = new Table(UnitValue.createPercentArray(new float[]{11, 22, 11, 22, 12, 22})).useAllAvailableWidth();
            info.addCell(fLabel("体检号", soft, muted, 0.5f, line)); info.addCell(fValue(m.visitNo, ink, 0.5f, line));
            info.addCell(fLabel("姓　名", soft, muted, 0.5f, line)); info.addCell(fValue(m.name, ink, 0.5f, line));
            info.addCell(fLabel("性别/年龄", soft, muted, 0.5f, line)); info.addCell(fValue(m.sexAge, ink, 0.5f, line));
            info.addCell(fLabel("付款单位", soft, muted, 0.5f, line));
            info.addCell(span(m.unit.isEmpty() ? "个人" : m.unit, 9, TextAlignment.LEFT, null, ink, 3.5f, 5, 0.5f, line));
            info.addCell(fLabel("套　餐", soft, muted, 0.5f, line));
            info.addCell(span(m.pkg.isEmpty() ? "—" : m.pkg, 9, TextAlignment.LEFT, null, ink, 3.5f, 5, 0.5f, line));
            info.addCell(fLabel("收款日期", soft, muted, 0.5f, line)); info.addCell(fValue(m.date, ink, 0.5f, line));
            info.addCell(fLabel("收费员", soft, muted, 0.5f, line)); info.addCell(fValue(m.cashier, ink, 0.5f, line));
            info.addCell(fLabel("支付方式", soft, muted, 0.5f, line)); info.addCell(fValue(m.payer, ink, 0.5f, line));
            doc.add(info);
            doc.add(spacer(10));

            Table t = new Table(UnitValue.createPercentArray(new float[]{7, 38, 19, 12, 8, 16})).useAllAvailableWidth();
            for (String hh : new String[]{"序号", "项目名称", "科室", "单价", "折扣", "金额"}) {
                t.addCell(bx(hh, 8.5f, TextAlignment.CENTER, soft, ink, 4, 0.5f, line));
            }
            for (int i = 0; i < m.rows.size(); i++) {
                Map<String, Object> r = m.rows.get(i);
                double disc = rowDisc(r);
                t.addCell(bx(String.valueOf(i + 1), 8, TextAlignment.CENTER, null, ink, 3.6f, 0.5f, line));
                t.addCell(bx(s(r, "itemName", "name"), 9, TextAlignment.LEFT, null, ink, 3.6f, 0.5f, line));
                t.addCell(bx(s(r, "deptName", "place"), 8.5f, TextAlignment.LEFT, null, muted, 3.6f, 0.5f, line));
                t.addCell(bx(money(d(r.get("unitPrice"))), 8.5f, TextAlignment.RIGHT, null, ink, 3.6f, 0.5f, line));
                t.addCell(bx(discText(disc), 8.5f, TextAlignment.CENTER, null, muted, 3.6f, 0.5f, line));
                t.addCell(bx(rowAmount(r), 8.5f, TextAlignment.RIGHT, null, ink, 3.6f, 0.5f, line));
            }
            doc.add(t);
            doc.add(spacer(6));

            Table sum = new Table(UnitValue.createPercentArray(new float[]{44, 18, 18, 20})).useAllAvailableWidth();
            sum.addCell(bx("原价合计 " + money(m.origin), 9, TextAlignment.LEFT, soft, ink, 4, 0.5f, line));
            sum.addCell(bx("优惠 " + minus(m.discount), 9, TextAlignment.CENTER, null, muted, 4, 0.5f, line));
            sum.addCell(bx("减免 " + minus(m.reduce), 9, TextAlignment.CENTER, null, muted, 4, 0.5f, line));
            sum.addCell(bxBold(money(m.receivable), 14, TextAlignment.RIGHT, null, red, 4, 0.5f, line));
            doc.add(sum);
            Table cap = new Table(UnitValue.createPercentArray(new float[]{1})).useAllAvailableWidth();
            cap.addCell(bx("人民币（大写）　" + upperAmount(m.receivable), 9, TextAlignment.LEFT, soft, ink, 4, 0.5f, line));
            doc.add(cap);
            doc.add(spacer(8));

            Table foot = new Table(UnitValue.createPercentArray(new float[]{50, 50})).useAllAvailableWidth();
            foot.addCell(bx("实收 " + (m.paid ? money(m.cash) : "—") + "　　找零 " + (m.paid ? money(m.change) : "—"), 9, TextAlignment.LEFT, null, ink, 4, 0.5f, line));
            foot.addCell(bx("开票 " + (m.invTitle.isEmpty() ? "未开具" : m.invTitle) + (m.taxNo.isEmpty() ? "" : "（税号 " + m.taxNo + "）"), 9, TextAlignment.LEFT, null, muted, 4, 0.5f, line));
            doc.add(foot);
            if (!m.remark.isEmpty()) doc.add(p("备注：" + m.remark, 8.5f, TextAlignment.LEFT).setFontColor(muted).setMarginTop(5));
        }
        return baos.toByteArray();
    }

    // ==================== 预览合并 ====================

    private byte[] renderPreview(Map<String, Object> body) throws Exception {
        List<Object> persons = asList(body.get("persons"));
        List<String> types = new ArrayList<>();
        for (Object t : asList(body.get("types"))) types.add(String.valueOf(t));
        if (persons.isEmpty() || types.isEmpty()) throw new IllegalArgumentException("预览参数不足");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (PdfWriter writer = new PdfWriter(out); PdfDocument merged = new PdfDocument(writer)) {
            PdfMerger merger = new PdfMerger(merged);
            for (Object po : persons) {
                if (!(po instanceof Map)) continue;
                @SuppressWarnings("unchecked") Map<String, Object> person = (Map<String, Object>) po;
                for (String t : types) {
                    Map<String, Object> payload = new LinkedHashMap<>(person);
                    byte[] part = render(normalizeType(t), payload);
                    try (PdfDocument src = new PdfDocument(new PdfReader(new ByteArrayInputStream(part)))) {
                        merger.merge(src, 1, src.getNumberOfPages());
                    }
                }
            }
        }
        return out.toByteArray();
    }

    // ==================== 数据化模板：读 sys_slip_template.fields_json 渲染 ====================

    /**
     * 模板快照。fields_json 只在发布/首次访问时解析一次，之后常驻内存，
     * 渲染过程不再碰 JSON 解析和数据库。
     */
    private static final class TemplateSnapshot {
        final Map<String, Object> meta;
        final List<Map<String, Object>> fields;
        final long loadedAt;

        TemplateSnapshot(Map<String, Object> meta, List<Map<String, Object>> fields) {
            this.meta = meta;
            this.fields = fields;
            this.loadedAt = System.currentTimeMillis();
        }
    }

    /** 保存 / 重置模板后调用，下一次打印立刻使用新版式。 */
    public void invalidateTemplate(String type) {
        String key = type == null ? "" : type.trim().toUpperCase(Locale.ROOT);
        switch (key) {
            case "1": case "导检单": key = "GUIDE"; break;
            case "2": case "条码单": key = "BARCODE"; break;
            case "SETTLEMENT": case "10": case "结算单": case "体检结算单": case "体检结算单V2":
                key = "SETTLEMENT";
                settleSpecCache = null;
                break;
            default: break;
        }
        templateCache.remove(key);
    }

    private TemplateSnapshot template(String type) {
        TemplateSnapshot snap = templateCache.get(type);
        if (snap != null && System.currentTimeMillis() - snap.loadedAt < SNAPSHOT_TTL_MS) return snap;
        if (jdbc == null) return null;
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT page_width,page_height,page_orientation,title,font_size,fields_json,"
                            + "barcode_style,barcode_height,barcode_show_text "
                            + "FROM sys_slip_template WHERE template_type=? AND IFNULL(is_deleted,0)=0"
                            + " ORDER BY is_default DESC, sort_no ASC, id ASC LIMIT 1", type);
            if (rows.isEmpty()) return null;
            Map<String, Object> meta = rows.get(0);
            List<Map<String, Object>> fields = parseFields(str(meta.get("fields_json"), ""));
            snap = new TemplateSnapshot(meta, fields);
            templateCache.put(type, snap);
            return snap;
        } catch (Exception e) {
            // 表未建、库未就绪时不阻断打印，回退内置版式
            LOGGER.debug("[PDF-TPL] 读取模板 {} 失败，回退内置版式：{}", type, e.getMessage());
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> parseFields(String json) {
        if (json == null || json.isBlank()) return Collections.emptyList();
        try {
            Object root = JSON.readValue(json, Object.class);
            Object list = root;
            if (root instanceof Map) {
                Map<String, Object> m = (Map<String, Object>) root;
                list = m.get("fields");
            }
            List<Map<String, Object>> out = new ArrayList<>();
            if (list instanceof List) {
                for (Object o : (List<Object>) list) {
                    if (o instanceof Map) out.add((Map<String, Object>) o);
                }
            }
            return out;
        } catch (Exception e) {
            LOGGER.warn("[PDF-TPL] fields_json 解析失败，回退内置版式：{}", e.getMessage());
            return Collections.emptyList();
        }
    }

    /** 有可用模板则按模板渲染，返回 null 表示应回退内置版式。 */
    private byte[] renderByLayout(String type, Map<String, Object> body) {
        return renderWithSnapshot(template(type), type, body);
    }

    /**
     * 按模板 id 渲染（模板中心「预览」用）：该模板自己的字段布局优先，
     * 没有字段布局就回退这个类型的内置 iText 版式。
     */
    public byte[] renderByTemplateId(long templateId, Map<String, Object> body) throws Exception {
        if (jdbc == null) throw new IllegalArgumentException("模板库未就绪");
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT template_type,page_width,page_height,page_orientation,title,font_size,fields_json,"
                        + "barcode_style,barcode_height,barcode_show_text "
                        + "FROM sys_slip_template WHERE id=? AND IFNULL(is_deleted,0)=0 LIMIT 1", templateId);
        if (rows.isEmpty()) throw new IllegalArgumentException("模板不存在或已删除：" + templateId);
        Map<String, Object> meta = rows.get(0);
        String type = str(meta.get("template_type"), "GUIDE");
        // PdfFont 与 PdfDocument 绑定：布局渲染与内置版式渲染是两个文档，先把线程里的字体清掉再用
        threadFont.remove();
        try {
            // 导检单的真实版式由系统参数 print.guide.layout（+ 单据设计器）决定，在检管理1 预览/出单走的
            // 就是 render("GUIDE")；模板中心的字段布局只在版式=CUSTOM 时参与，所以这里直接复用打印链路，
            // 保证「套打模板预览」与「在检管理1 导检单」是同一版式、同一份 PDF。
            if ("GUIDE".equals(type)) return render(type, body);
            TemplateSnapshot snap = new TemplateSnapshot(meta, parseFields(str(meta.get("fields_json"), "")));
            byte[] custom = renderWithSnapshot(snap, type, body);
            if (custom != null) return custom;
            threadFont.remove();
            return render(type, body);
        } finally {
            threadFont.remove();
        }
    }

    private byte[] renderWithSnapshot(TemplateSnapshot snap, String type, Map<String, Object> body) {
        try {
            if (snap == null || snap.fields.isEmpty()) return null;

            Map<String, Object> meta = snap.meta;
            float pageW = mm(num(meta.get("page_width"), 210f));
            float pageH = mm(num(meta.get("page_height"), 297f));
            if ("landscape".equalsIgnoreCase(str(meta.get("page_orientation"), "portrait"))) {
                float t = pageW;
                pageW = pageH;
                pageH = t;
            }

            Map<String, Object> tableField = null;
            for (Map<String, Object> f : snap.fields) {
                if ("table".equalsIgnoreCase(str(f.get("type"), "text"))) {
                    tableField = f;
                    break;
                }
            }

            float marginLeft = mm(10);
            float marginRight = mm(10);
            float marginTop = mm(10);
            if (tableField != null) {
                float tx = mm(num(tableField.get("x"), 10));
                float tw = mm(num(tableField.get("w"), 190));
                marginLeft = Math.max(0, tx);
                marginRight = Math.max(0, pageW - tx - tw);
                marginTop = Math.max(0, mm(num(tableField.get("y"), 40)));
            }

            int baseFontSize = (int) num(meta.get("font_size"), 9);
            ByteArrayOutputStream out = new ByteArrayOutputStream(64 * 1024);
            try (PdfWriter writer = new PdfWriter(out);
                 PdfDocument pdf = new PdfDocument(writer);
                 Document doc = new Document(pdf, new PageSize(pageW, pageH))) {
                doc.setMargins(marginTop, marginRight, mm(10), marginLeft);
                for (Map<String, Object> f : snap.fields) {
                    if ("table".equalsIgnoreCase(str(f.get("type"), "text"))) continue;
                    addFixedField(doc, body, f, pageW, pageH, baseFontSize);
                }
                if (tableField != null) doc.add(buildLayoutTable(body, tableField, baseFontSize));
            }
            return out.toByteArray();
        } catch (Exception e) {
            LOGGER.warn("[PDF-TPL] 按模板 {} 渲染失败，回退内置版式：{}", type, e.getMessage(), e);
            return null;
        }
    }

    /** 绝对定位绘制单个字段：text / label / barcode / qrcode。 */
    private void addFixedField(Document doc, Map<String, Object> body, Map<String, Object> f,
                               float pageW, float pageH, int defaultFontSize) throws Exception {
        String type = str(f.get("type"), "text").toLowerCase(Locale.ROOT);
        float x = mm(num(f.get("x"), 10));
        float y = mm(num(f.get("y"), 10));
        float w = mm(num(f.get("w"), 60));
        float h = mm(num(f.get("h"), 8));
        float size = num(f.get("fontSize"), defaultFontSize);
        String value = resolveValue(body, f);
        // 固定定位以左下角为原点，输入按左上角理解
        float bottom = Math.max(0, pageH - y - h);
        switch (type) {
            case "barcode": {
                byte[] png = code128(value, 480, 120);
                if (png != null) {
                    doc.add(new Image(ImageDataFactory.create(png))
                            .setFixedPosition(1, x, bottom).setWidth(w).setHeight(h));
                }
                break;
            }
            case "qrcode": {
                byte[] png = qrCode(value, 240, 240);
                if (png != null) {
                    doc.add(new Image(ImageDataFactory.create(png))
                            .setFixedPosition(1, x, bottom).setWidth(Math.min(w, h)).setHeight(Math.min(w, h)));
                }
                break;
            }
            default: {
                Paragraph p = p(value, size, alignOf(str(f.get("align"), "left")));
                if (bool(f.get("bold"))) p.setBold();
                doc.add(p.setFixedPosition(1, x, bottom, w));
                break;
            }
        }
    }

    /** 明细表格：从 table 字段的 y 位置开始，超出页面自动分页并重复表头。 */
    private Table buildLayoutTable(Map<String, Object> body, Map<String, Object> f, int defaultFontSize) {
        List<Map<String, Object>> cols = maps(f.get("columns"));
        if (cols.isEmpty()) cols = defaultGuideColumns();
        float[] widths = new float[cols.size()];
        for (int i = 0; i < cols.size(); i++) {
            widths[i] = num(cols.get(i).get("w"), 100f / cols.size());
        }
        Table table = new Table(UnitValue.createPercentArray(widths)).useAllAvailableWidth();
        table.setMargin(0);
        table.setSkipFirstHeader(false);

        float size = num(f.get("fontSize"), defaultFontSize);
        float headerHeight = f.get("headerHeight") == null ? 0 : mm(num(f.get("headerHeight"), 8));
        for (Map<String, Object> c : cols) {
            Cell cell = new Cell()
                    .add(p(str(c.get("label"), ""), size, TextAlignment.CENTER))
                    .setBackgroundColor(ColorConstants.LIGHT_GRAY)
                    .setBorder(new SolidBorder(ColorConstants.GRAY, 0.5f))
                    .setPadding(2)
                    .setVerticalAlignment(VerticalAlignment.MIDDLE);
            if (headerHeight > 0) cell.setMinHeight(headerHeight);
            table.addHeaderCell(cell);
        }

        List<Map<String, Object>> rows = maps(body.get(str(f.get("rowsKey"), "combos")));
        if (rows.isEmpty()) rows = guideRows(body);
        float rowHeight = f.get("rowHeight") == null ? 0 : mm(num(f.get("rowHeight"), 7));
        for (int i = 0; i < rows.size(); i++) {
            Map<String, Object> r = rows.get(i);
            for (Map<String, Object> c : cols) {
                String key = str(c.get("key"), "");
                String val = "index".equals(key) ? String.valueOf(i + 1) : cellValue(r, key);
                Cell cell = new Cell()
                        .add(p(val, size, alignOf(str(c.get("align"), "left"))))
                        .setBorder(new SolidBorder(ColorConstants.GRAY, 0.4f))
                        .setPadding(2)
                        .setVerticalAlignment(VerticalAlignment.MIDDLE);
                if (rowHeight > 0) cell.setMinHeight(rowHeight);
                table.addCell(cell);
            }
        }
        return table;
    }

    private String cellValue(Map<String, Object> row, String key) {
        String val = s(row, key);
        if (!val.isEmpty()) return val;
        switch (key) {
            case "itemName": return s(row, "itemName", "comboName", "name");
            case "place": return s(row, "place", "deptName", "department", "room");
            case "status": return s(row, "status", "execStatus", "statusText");
            case "remark": return s(row, "remark", "note");
            default: return "";
        }
    }

    private List<Map<String, Object>> defaultGuideColumns() {
        List<Map<String, Object>> cols = new ArrayList<>();
        cols.add(column("index", "序号", 7, "center"));
        cols.add(column("itemName", "项目名称", 30, "left"));
        cols.add(column("place", "检查科室 / 地点", 28, "left"));
        cols.add(column("status", "状态", 12, "center"));
        cols.add(column("remark", "备注", 23, "left"));
        return cols;
    }

    private Map<String, Object> column(String key, String label, float w, String align) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("key", key);
        m.put("label", label);
        m.put("w", w);
        m.put("align", align);
        return m;
    }

    /** 字段取值顺序：人员信息 -> 单据体 -> 固定值 -> 字段标签。 */
    private String resolveValue(Map<String, Object> body, Map<String, Object> f) {
        String key = str(f.get("key"), "");
        Object v = null;
        if (!key.isEmpty()) {
            Map<String, Object> person = person(body);
            if (person != null) v = person.get(key);
            if (v == null || String.valueOf(v).isBlank()) v = body.get(key);
        }
        if (v == null || String.valueOf(v).isBlank()) v = f.get("value");
        if (v == null || String.valueOf(v).isBlank()) v = f.get("label");
        String text = v == null ? "" : String.valueOf(v).trim();
        // 历史数据里 label 曾被误存成坐标 JSON（{"x":10,...}），打印出来是一堆乱码，这里直接吞掉
        if (text.startsWith("{") || text.startsWith("[")) return "";
        return text;
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> maps(Object value) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (value instanceof List) {
            for (Object o : (List<Object>) value) if (o instanceof Map) out.add((Map<String, Object>) o);
        }
        return out;
    }

    private TextAlignment alignOf(String align) {
        switch (align == null ? "" : align.toLowerCase(Locale.ROOT)) {
            case "center": return TextAlignment.CENTER;
            case "right": return TextAlignment.RIGHT;
            default: return TextAlignment.LEFT;
        }
    }

    private static float mm(float value) {
        return value * MM_TO_PT;
    }

    private static String str(Object v, String def) {
        if (v == null) return def;
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? def : s;
    }

    private static float num(Object v, float def) {
        if (v == null) return def;
        if (v instanceof Number) return ((Number) v).floatValue();
        try {
            return Float.parseFloat(String.valueOf(v).trim());
        } catch (Exception e) {
            return def;
        }
    }

    private static boolean bool(Object v) {
        if (v == null) return false;
        if (v instanceof Boolean) return (Boolean) v;
        String s = String.valueOf(v).trim();
        return "1".equals(s) || "true".equalsIgnoreCase(s) || "yes".equalsIgnoreCase(s);
    }

    // ==================== 数据与绘制工具 ====================

    private Map<String, Object> person(Map<String, Object> body) {
        Object p = body.get("person");
        if (p instanceof Map) {
            @SuppressWarnings("unchecked") Map<String, Object> m = (Map<String, Object>) p;
            return m;
        }
        return body;
    }

    private Map<String, Object> org(Map<String, Object> body) {
        Object p = body.get("org");
        if (p instanceof Map) {
            @SuppressWarnings("unchecked") Map<String, Object> m = (Map<String, Object>) p;
            return m;
        }
        return person(body);
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> guideRows(Map<String, Object> body) {
        Object rows = firstNonNull(body.get("combos"), body.get("items"), body.get("rows"), body.get("details"));
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object o : asList(rows)) {
            if (o instanceof Map) out.add((Map<String, Object>) o);
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> barcodeItems(Map<String, Object> body) {
        Object rows = firstNonNull(body.get("items"), body.get("combos"), body.get("rows"), body.get("details"));
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object o : asList(rows)) {
            if (o instanceof Map) out.add((Map<String, Object>) o);
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> resultRows(Map<String, Object> body) {
        Object rows = firstNonNull(body.get("results"), body.get("items"), body.get("rows"));
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object o : asList(rows)) {
            if (o instanceof Map) out.add((Map<String, Object>) o);
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> personRows(Map<String, Object> body) {
        Object rows = firstNonNull(body.get("persons"), body.get("rows"), body.get("items"));
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object o : asList(rows)) {
            if (o instanceof Map) out.add((Map<String, Object>) o);
        }
        return out;
    }

    private Object firstNonNull(Object... values) {
        for (Object v : values) if (v != null) return v;
        return Collections.emptyList();
    }

    private List<Object> asList(Object value) {
        if (value == null) return Collections.emptyList();
        if (value instanceof List) return new ArrayList<>((List<Object>) value);
        return Collections.singletonList(value);
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> itemRows(Map<String, Object> body) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object o : asList(body.get("items"))) {
            if (o instanceof Map) out.add((Map<String, Object>) o);
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> mapOf(Object value) {
        return value instanceof Map ? (Map<String, Object>) value : new LinkedHashMap<>();
    }

    /** 金额容错：Number 直接用，字符串按 BigDecimal 解析，非法值按 0。 */
    private double d(Object o) {
        if (o == null) return 0d;
        if (o instanceof Number n) return n.doubleValue();
        try {
            return new java.math.BigDecimal(String.valueOf(o).trim()).doubleValue();
        } catch (Exception e) {
            return 0d;
        }
    }

    private String money(double v) {
        return String.format(Locale.ROOT, "%.2f", v);
    }

    private String s(Map<String, Object> m, String... keys) {
        if (m == null) return "";
        for (String k : keys) {
            Object v = m.get(k);
            if (v != null && String.valueOf(v).trim().length() > 0) return String.valueOf(v).trim();
        }
        return "";
    }

    /** 字体文件读一次常驻内存，后续每份单据只做 FontProgram 缓存命中后的轻量组装。 */
    private byte[] fontBytes() {
        byte[] cached = fontBytes;
        if (cached != null) return cached;
        synchronized (PdfTemplateService.class) {
            if (fontBytes != null) return fontBytes;
            for (String path : FONT_CANDIDATES) {
                try {
                    if (Files.exists(Path.of(path))) {
                        fontBytes = Files.readAllBytes(Path.of(path));
                        fontSource = path;
                        return fontBytes;
                    }
                } catch (Exception ignore) { /* 尝试下一个字体 */ }
            }
        }
        return null;
    }

    private PdfFont font() {
        PdfFont current = threadFont.get();
        if (current != null) return current;
        PdfFont created = null;
        byte[] bytes = fontBytes();
        if (bytes != null) {
            try {
                // cached=true：iText 复用 FontProgram，避免重复解析字体文件
                created = PdfFontFactory.createFont(bytes, PdfEncodings.IDENTITY_H,
                        PdfFontFactory.EmbeddingStrategy.PREFER_EMBEDDED, true);
            } catch (Exception ignore) { /* 落到标准字体 */ }
        }
        if (created == null) {
            try {
                created = PdfFontFactory.createFont("STSong-Light", "UniGB-UCS2-H");
            } catch (Exception e) {
                try { created = PdfFontFactory.createFont(); } catch (Exception ignore) { created = null; }
            }
        }
        threadFont.set(created);
        return created;
    }

    private Paragraph p(String text, float size, TextAlignment align) {
        Paragraph p = new Paragraph(text == null ? "" : text).setFontSize(size).setTextAlignment(align).setMargin(0).setMarginBottom(2);
        PdfFont f = font();
        if (f != null) p.setFont(f);
        return p;
    }

    /** 固定间距，避免用空行导致版式漂移和意外分页。 */
    private Paragraph spacer(float points) {
        return new Paragraph("").setMargin(0).setMarginBottom(Math.max(0, points));
    }

    private Cell headerCell(String text) {
        Cell c = new Cell().add(p(text, 8.5f, TextAlignment.CENTER)).setBorder(new SolidBorder(ColorConstants.GRAY, 0.5f))
                .setBackgroundColor(ColorConstants.LIGHT_GRAY).setPadding(3).setVerticalAlignment(VerticalAlignment.MIDDLE);
        return c;
    }

    private Cell bodyCell(String text, TextAlignment align) {
        return new Cell().add(p(text, 8f, align)).setBorder(new SolidBorder(ColorConstants.GRAY, 0.4f))
                .setPadding(2.5f).setVerticalAlignment(VerticalAlignment.MIDDLE);
    }

    private Cell bodyCell(String text) { return bodyCell(text, TextAlignment.LEFT); }

    private Cell bodyCell(String text, TextAlignment align, int colspan) {
        return new Cell(1, colspan).add(p(text, 8f, align)).setBorder(new SolidBorder(ColorConstants.GRAY, 0.4f))
                .setPadding(2.5f).setVerticalAlignment(VerticalAlignment.MIDDLE);
    }

    private Cell infoCell(String text) { return infoCell(text, 1); }

    private Cell infoCell(String text, int colspan) {
        Cell c = new Cell(1, colspan).add(p(text.isEmpty() ? " " : text, 9, TextAlignment.LEFT))
                .setBorder(new SolidBorder(ColorConstants.GRAY, 0.5f)).setPadding(4)
                .setVerticalAlignment(VerticalAlignment.MIDDLE);
        return c;
    }

    private byte[] qrCode(String text, int w, int h) {
        try {
            BitMatrix matrix = new MultiFormatWriter().encode(text, BarcodeFormat.QR_CODE, w, h);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            MatrixToImageWriter.writeToStream(matrix, "PNG", out);
            return out.toByteArray();
        } catch (Exception e) { return null; }
    }

    private byte[] code128(String text, int w, int h) {
        try {
            BitMatrix matrix = new MultiFormatWriter().encode(text, BarcodeFormat.CODE_128, w, h);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            MatrixToImageWriter.writeToStream(matrix, "PNG", out);
            return out.toByteArray();
        } catch (Exception e) { return null; }
    }
}
