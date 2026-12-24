package com.hms.admin.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.MultiFormatWriter;
import com.hms.admin.service.report.YuzhongReportPdfRenderer;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.client.j2se.MatrixToImageWriter;
import com.itextpdf.io.font.PdfEncodings;
import com.itextpdf.io.image.ImageDataFactory;
import com.itextpdf.kernel.colors.ColorConstants;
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
                case "CHECK_SHEET": return renderCheckSheet(body, "检查单");
                case "ELECTRONIC_REQUEST": return renderCheckSheet(body, "电子申请单");
                case "PERSONAL_REPORT": return renderPersonalReport(body);
                case "PERSONAL_REPORT_YZ": return renderPersonalReportYuzhong(body);
                case "GROUP_REPORT": return renderGroupReport(body);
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
            case "导检单": return "GUIDE";
            case "条码单": return "BARCODE";
            case "检查单": return "CHECK_SHEET";
            case "个人报告": return "PERSONAL_REPORT";
            case "团体报告": return "GROUP_REPORT";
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
                            + "FROM sys_slip_template WHERE template_type=?", type);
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
        try {
            TemplateSnapshot snap = template(type);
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
        return v == null ? "" : String.valueOf(v).trim();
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
