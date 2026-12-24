package com.hms.admin.service.report;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.MultiFormatWriter;
import com.google.zxing.client.j2se.MatrixToImageWriter;
import com.google.zxing.common.BitMatrix;
import com.itextpdf.io.font.PdfEncodings;
import com.itextpdf.io.image.ImageDataFactory;
import com.itextpdf.kernel.colors.Color;
import com.itextpdf.kernel.colors.ColorConstants;
import com.itextpdf.kernel.colors.DeviceRgb;
import com.itextpdf.kernel.events.Event;
import com.itextpdf.kernel.events.IEventHandler;
import com.itextpdf.kernel.events.PdfDocumentEvent;
import com.itextpdf.kernel.font.PdfFont;
import com.itextpdf.kernel.font.PdfFontFactory;
import com.itextpdf.kernel.geom.PageSize;
import com.itextpdf.kernel.pdf.PdfDocument;
import com.itextpdf.kernel.pdf.PdfPage;
import com.itextpdf.kernel.pdf.PdfReader;
import com.itextpdf.kernel.pdf.PdfWriter;
import com.itextpdf.kernel.pdf.canvas.PdfCanvas;
import com.itextpdf.layout.Document;
import com.itextpdf.layout.borders.Border;
import com.itextpdf.layout.borders.SolidBorder;
import com.itextpdf.layout.element.AreaBreak;
import com.itextpdf.layout.element.Cell;
import com.itextpdf.layout.element.Div;
import com.itextpdf.layout.element.Image;
import com.itextpdf.layout.element.Paragraph;
import com.itextpdf.layout.element.Table;
import com.itextpdf.layout.properties.HorizontalAlignment;
import com.itextpdf.layout.properties.TextAlignment;
import com.itextpdf.layout.properties.UnitValue;
import com.itextpdf.layout.properties.VerticalAlignment;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 榆中县第一人民医院版「健康检查报告」iText 版式。
 *
 * <p>版式来源：客户现有报告 PDF（14 页，封面 + 基础信息 + 本次体检汇总 + 健康建议 + 检查结果 + 页脚）。</p>
 *
 * <p>版式要素：</p>
 * <ul>
 *   <li>封面：院徽方块 + 医院名称 + “健康检查报告”，条码为体检号，下方带下划线的体检信息；</li>
 *   <li>正文页：页眉院名与青色分隔线，页脚青色条「美好人生 健康相伴」+ 体检号 / 姓名 / 体检日期 / 第 X 页 共 Y 页；</li>
 *   <li>检查结果：按科室分节，检验类四列（项目 / 结果 / 参考值 / 计量单位），非检验类四列双栏（项目 / 结果 ×2）；异常行浅粉底色；</li>
 *   <li>每节带小结、检查日期、医生；末节后输出总检结论与总检医生签字行。</li>
 * </ul>
 *
 * <p>数据全部来自 body，不在渲染器里读库，便于同一版式复用到预览、打印与批量导出。</p>
 */
public class YuzhongReportPdfRenderer {

    private static final Color TEAL = new DeviceRgb(0x2E, 0x9E, 0x96);
    private static final Color TEAL_LIGHT = new DeviceRgb(0xBF, 0xE3, 0xE3);
    private static final Color ROW_ABNORMAL = new DeviceRgb(0xF9, 0xC9, 0xC9);
    private static final Color LINE = new DeviceRgb(0xD8, 0xD8, 0xD8);
    private static final Color GRAY_TEXT = new DeviceRgb(0x59, 0x59, 0x59);
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd");

    private static final float LEFT = 56;
    private static final float RIGHT = 56;
    private static final float TOP = 70;
    private static final float BOTTOM = 64;

    /** 字体按「每份 PDF」创建：iText 的 PdfFont 与具体 PDF 文档绑定，跨文档复用会报 indirect object 属于其它文档。 */
    private PdfFont font;
    private final byte[] fontBytes;
    private final String hospital;
    private final String slogan;

    public YuzhongReportPdfRenderer(byte[] fontBytes, String hospital, String slogan) {
        this.fontBytes = fontBytes;
        this.hospital = blank(hospital) ? "健康体检中心" : hospital.trim();
        this.slogan = blank(slogan) ? "美好人生 健康相伴" : slogan.trim();
    }

    private static PdfFont loadFont(byte[] bytes) throws Exception {
        if (bytes != null && bytes.length > 0) {
            try {
                return PdfFontFactory.createFont(bytes, PdfEncodings.IDENTITY_H,
                        PdfFontFactory.EmbeddingStrategy.PREFER_EMBEDDED, true);
            } catch (Exception ignore) {
                // 落到中文字体
            }
        }
        try {
            return PdfFontFactory.createFont("STSong-Light", "UniGB-UCS2-H");
        } catch (Exception e) {
            return PdfFontFactory.createFont();
        }
    }

    /** 两遍渲染：第一遍量页数，第二遍把「共 Y 页」写进页脚。 */
    public byte[] render(Map<String, Object> body) throws Exception {
        byte[] probe = renderOnce(body, 0);
        int total = pageCount(probe);
        return total <= 1 ? probe : renderOnce(body, total);
    }

    private int pageCount(byte[] pdfBytes) throws Exception {
        try (PdfDocument pdf = new PdfDocument(new PdfReader(new ByteArrayInputStream(pdfBytes)))) {
            return pdf.getNumberOfPages();
        }
    }

    private byte[] renderOnce(Map<String, Object> body, int totalPages) throws Exception {
        this.font = loadFont(fontBytes);
        ByteArrayOutputStream out = new ByteArrayOutputStream(256 * 1024);
        try (PdfWriter writer = new PdfWriter(out);
             PdfDocument pdf = new PdfDocument(writer);
             Document doc = new Document(pdf, PageSize.A4)) {
            doc.setMargins(TOP, RIGHT, BOTTOM, LEFT);
            doc.setFont(font);
            pdf.addEventHandler(PdfDocumentEvent.END_PAGE, new Decorator(body, totalPages));

            cover(doc, body);
            doc.add(new AreaBreak(PageSize.A4));

            basicInfo(doc, body);
            summary(doc, body);
            advice(doc, body);

            // 检查结果不强制另起一页：科室表按 keepTogether 自然下移，避免建议条目少时整页空白
            results(doc, body);
            conclusion(doc, body);
        }
        return out.toByteArray();
    }

    // ==================== 封面 ====================

    private void cover(Document doc, Map<String, Object> body) {
        doc.add(spacer(70));

        Table head = new Table(UnitValue.createPercentArray(new float[]{14, 86})).useAllAvailableWidth();
        Cell mark = new Cell().setBorder(Border.NO_BORDER).setVerticalAlignment(VerticalAlignment.MIDDLE);
        Image emblem = emblem(48);
        if (emblem != null) {
            mark.add(emblem.setHorizontalAlignment(HorizontalAlignment.LEFT));
        } else {
            mark.add(new Paragraph("十").setFont(font).setFontSize(20).setFontColor(TEAL).setMargin(0));
        }
        head.addCell(mark);
        Cell nameCell = new Cell().setBorder(Border.NO_BORDER).setVerticalAlignment(VerticalAlignment.MIDDLE);
        // 医院名称来自参数中心，长度不定：超出可用宽度时自动缩字号，避免顶到页边或换行
        float nameSize = 23f;
        float nameAvail = PageSize.A4.getWidth() - LEFT - RIGHT - 76;
        while (nameSize > 13f && font.getWidth(hospital, nameSize) > nameAvail) nameSize -= 1f;
        nameCell.add(new Paragraph(hospital).setFont(font).setFontSize(nameSize).setFontColor(TEAL)
                .setMargin(0).setMarginLeft(10));
        head.addCell(nameCell);
        doc.add(head);

        doc.add(spacer(66));
        doc.add(p("健 康 检 查 报 告", 31, TextAlignment.CENTER).setFontColor(TEAL).setMarginBottom(58));

        String visitNo = s(body, "visitNo", "peNo", "no");
        byte[] bar = code128(visitNo, 420, 110);
        if (bar != null) {
            doc.add(new Image(ImageDataFactory.create(bar)).setWidth(150).setHeight(40)
                    .setHorizontalAlignment(HorizontalAlignment.CENTER));
            doc.add(p(visitNo, 8, TextAlignment.CENTER).setMarginTop(2).setMarginBottom(34));
        }

        Table fields = new Table(UnitValue.createPercentArray(new float[]{26, 74})).useAllAvailableWidth()
                .setWidth(UnitValue.createPointValue(300)).setHorizontalAlignment(HorizontalAlignment.CENTER);
        coverField(fields, "体检日期：", s(body, "examDate", "registerDate", "date"));
        coverField(fields, "姓    名：", maskName(s(body, "name", "personName")));
        coverField(fields, "工作单位：", s(body, "companyName", "orgName", "unitName"));
        coverField(fields, "性    别：", s(body, "sexText", "gender", "sex"));
        coverField(fields, "年    龄：", s(body, "age"));
        coverField(fields, "体检编号：", visitNo);
        doc.add(fields);
    }

    /** 院徽：青色圆环 + 红色十字 + 建院年份，用 Java2D 现场画一张透明底 PNG，避免依赖外部图片资源。 */
    private Image emblem(float size) {
        try {
            int s = 240;
            java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(s, s,
                    java.awt.image.BufferedImage.TYPE_INT_ARGB);
            java.awt.Graphics2D g = img.createGraphics();
            g.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(java.awt.RenderingHints.KEY_TEXT_ANTIALIASING,
                    java.awt.RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setColor(new java.awt.Color(0x2E, 0x9E, 0x96));
            g.setStroke(new java.awt.BasicStroke(10f));
            g.drawOval(14, 14, s - 28, s - 28);
            g.setStroke(new java.awt.BasicStroke(2f));
            g.drawOval(34, 34, s - 68, s - 68);
            g.setColor(new java.awt.Color(0xD5, 0x3B, 0x3B));
            g.fillRoundRect(s / 2 - 12, 62, 24, 80, 6, 6);
            g.fillRoundRect(s / 2 - 40, 90, 80, 24, 6, 6);
            g.setColor(new java.awt.Color(0x2E, 0x9E, 0x96));
            g.setFont(new java.awt.Font("Serif", java.awt.Font.BOLD, 26));
            String year = "1945";
            int w = g.getFontMetrics().stringWidth(year);
            g.drawString(year, (s - w) / 2, 178);
            g.dispose();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            javax.imageio.ImageIO.write(img, "png", out);
            return new Image(ImageDataFactory.create(out.toByteArray())).setWidth(size).setHeight(size);
        } catch (Exception ignore) {
            return null;
        }
    }

    private void coverField(Table table, String label, String value) {
        Cell l = new Cell().setBorder(Border.NO_BORDER).setPaddingTop(6).setPaddingBottom(6);
        l.add(new Paragraph(label).setFont(font).setFontSize(10.5f).setMargin(0));
        table.addCell(l);
        Cell v = new Cell().setBorder(Border.NO_BORDER)
                .setBorderBottom(new SolidBorder(ColorConstants.DARK_GRAY, 0.8f))
                .setPaddingTop(6).setPaddingBottom(4);
        v.add(new Paragraph(blank(value) ? " " : value).setFont(font).setFontSize(10.5f).setMargin(0));
        table.addCell(v);
    }

    /** 封面按客户样张做姓名脱敏：两字保留首字，其余用 * 代替。 */
    private String maskName(String name) {
        if (blank(name)) return "";
        String n = name.trim();
        if (n.length() <= 1) return n;
        return n.substring(0, 1) + "*".repeat(n.length() - 1);
    }

    // ==================== 一、基础信息 ====================

    private void basicInfo(Document doc, Map<String, Object> body) {
        doc.add(section("一、基础信息"));
        Table t = new Table(UnitValue.createPercentArray(new float[]{11, 34, 13, 27, 15})).useAllAvailableWidth();
        infoLabel(t, "姓    名：");
        infoValue(t, s(body, "name", "personName"));
        infoLabel(t, "性    别：");
        infoValue(t, s(body, "sexText", "gender", "sex"));
        t.addCell(photoCell(body));

        infoLabel(t, "年    龄：");
        infoValue(t, blank(s(body, "age")) ? "" : s(body, "age") + " 岁");
        infoLabel(t, "联系电话：");
        infoValue(t, s(body, "phone", "mobile"));

        infoLabel(t, "证件号：");
        infoValue(t, s(body, "idCardNo", "idCard", "idno"));
        infoLabel(t, "体检编号：");
        infoValue(t, s(body, "visitNo", "peNo", "no"));

        infoLabel(t, "家庭住址：");
        Cell addr = new Cell(1, 4).setBorder(Border.NO_BORDER)
                .setBorderBottom(new SolidBorder(ColorConstants.GRAY, 0.6f))
                .setPaddingTop(6).setPaddingBottom(4);
        addr.add(new Paragraph(s(body, "address", "homeAddress", "residenceAddress")).setFont(font)
                .setFontSize(9.5f).setMargin(0));
        t.addCell(addr);

        infoLabel(t, "工作单位：");
        Cell unit = new Cell(1, 4).setBorder(Border.NO_BORDER)
                .setBorderBottom(new SolidBorder(ColorConstants.GRAY, 0.6f))
                .setPaddingTop(6).setPaddingBottom(4);
        unit.add(new Paragraph(s(body, "companyName", "orgName", "unitName")).setFont(font)
                .setFontSize(9.5f).setMargin(0));
        t.addCell(unit);

        doc.add(t);
        doc.add(spacer(10));
    }

    private void infoLabel(Table t, String text) {
        t.addCell(new Cell().add(new Paragraph(text).setFont(font).setFontSize(9.5f).setMargin(0))
                .setBorder(Border.NO_BORDER).setPaddingTop(6).setPaddingBottom(4));
    }

    private void infoValue(Table t, String value) {
        t.addCell(infoValueCell(value));
    }

    private Cell infoValueCell(String value) {
        return new Cell().add(new Paragraph(blank(value) ? " " : value).setFont(font).setFontSize(9.5f).setMargin(0))
                .setBorder(Border.NO_BORDER)
                .setBorderBottom(new SolidBorder(ColorConstants.GRAY, 0.6f))
                .setPaddingTop(6).setPaddingBottom(4);
    }

    private Cell photoCell(Map<String, Object> body) {
        Cell c = new Cell(3, 1).setBorder(new SolidBorder(LINE, 0.6f))
                .setVerticalAlignment(VerticalAlignment.MIDDLE);
        Image img = photo(body);
        if (img != null) {
            c.add(img.setWidth(82).setHorizontalAlignment(HorizontalAlignment.CENTER));
        } else {
            c.add(new Paragraph("照\n片").setFont(font).setFontSize(9).setFontColor(GRAY_TEXT)
                    .setTextAlignment(TextAlignment.CENTER).setMargin(0));
        }
        return c;
    }

    private Image photo(Map<String, Object> body) {
        try {
            String raw = s(body, "photo", "sitePhoto", "idcardPhoto");
            if (blank(raw)) return null;
            if (raw.startsWith("http://") || raw.startsWith("https://")) {
                return new Image(ImageDataFactory.create(raw)).setAutoScale(true);
            }
            String base64 = raw.startsWith("data:") ? raw.substring(raw.indexOf(',') + 1) : raw;
            byte[] bytes = Base64.getDecoder().decode(base64.replaceAll("\\s", ""));
            return new Image(ImageDataFactory.create(bytes)).setAutoScale(true);
        } catch (Exception ignore) {
            return null;
        }
    }

    // ==================== 二、本次体检汇总 ====================

    private void summary(Document doc, Map<String, Object> body) {
        doc.add(section("二、本次体检汇总"));
        List<Map<String, Object>> rows = maps(body.get("summary"));
        if (rows.isEmpty()) {
            doc.add(p("本次体检项目均未见异常。", 10, TextAlignment.LEFT));
            doc.add(spacer(8));
            return;
        }
        for (Map<String, Object> row : rows) {
            doc.add(p(s(row, "title", "name"), 10.5f, TextAlignment.LEFT).setMarginTop(5));
            doc.add(p("    " + s(row, "text", "summary"), 9.5f, TextAlignment.LEFT)
                    .setFontColor(GRAY_TEXT).setMultipliedLeading(1.35f));
        }
        doc.add(spacer(10));
    }

    // ==================== 三、健康建议 ====================

    private void advice(Document doc, Map<String, Object> body) {
        doc.add(section("三、健康建议"));
        List<Map<String, Object>> rows = maps(body.get("advice"));
        if (rows.isEmpty()) {
            doc.add(p("未发现需要特别提示的异常，请保持规律作息与均衡饮食。", 10, TextAlignment.LEFT));
            doc.add(spacer(8));
            return;
        }
        int i = 1;
        for (Map<String, Object> row : rows) {
            String title = s(row, "title", "diagName", "name");
            doc.add(p(i + "【" + title + "】", 10.5f, TextAlignment.LEFT).setMarginTop(6));
            doc.add(p(s(row, "text", "suggestion", "advice"), 9.5f, TextAlignment.JUSTIFIED)
                    .setMultipliedLeading(1.4f));
            i++;
        }
        doc.add(spacer(12));
        doc.add(p("总检医生（签字）：____________________", 10, TextAlignment.RIGHT).setMarginTop(6));
    }

    // ==================== 四、检查结果 ====================

    private void results(Document doc, Map<String, Object> body) {
        doc.add(section("四、检查结果"));
        List<Map<String, Object>> sections = maps(body.get("sections"));
        if (sections.isEmpty()) {
            doc.add(p("本次体检暂无科室检查结果记录。", 10, TextAlignment.LEFT));
            return;
        }
        for (Map<String, Object> sec : sections) {
            String title = s(sec, "title", "comboName", "deptName");
            List<Map<String, Object>> rows = maps(sec.get("rows"));
            boolean lab = Boolean.TRUE.equals(sec.get("lab")) || "lab".equalsIgnoreCase(s(sec, "type"));

            Div block = new Div();
            block.add(p(title, 10.5f, TextAlignment.LEFT).setMarginTop(10).setMarginBottom(4));

            Table t = lab
                    ? new Table(UnitValue.createPercentArray(new float[]{34, 24, 24, 18})).useAllAvailableWidth()
                    : new Table(UnitValue.createPercentArray(new float[]{30, 20, 30, 20})).useAllAvailableWidth();

            if (lab) {
                for (String h : new String[]{"项目", "结果", "参考值", "计量单位"}) t.addHeaderCell(th(h, TextAlignment.LEFT));
                for (Map<String, Object> r : rows) {
                    boolean abn = abnormal(r);
                    t.addCell(td(s(r, "itemName", "name"), abn, TextAlignment.LEFT));
                    t.addCell(td(withFlag(r), abn, TextAlignment.LEFT));
                    t.addCell(td(s(r, "refRange", "reference", "ref"), abn, TextAlignment.LEFT));
                    t.addCell(td(s(r, "unit"), abn, TextAlignment.LEFT));
                }
            } else {
                for (String h : new String[]{"项目", "结果", "项目", "结果"}) t.addHeaderCell(th(h, TextAlignment.LEFT));
                // 双栏按「先左列再右列」排布：行数奇数时同类项目（如收缩压/舒张压）也能落在同一行
                int half = (rows.size() + 1) / 2;
                for (int i = 0; i < half; i++) {
                    Map<String, Object> left = rows.get(i);
                    Map<String, Object> right = i + half < rows.size() ? rows.get(i + half) : null;
                    // 任一侧异常整行标粉，与客户样张「异常行整行底色」一致
                    boolean rowAbn = abnormal(left) || (right != null && abnormal(right));
                    t.addCell(td(s(left, "itemName", "name"), rowAbn, TextAlignment.LEFT));
                    t.addCell(td(withFlag(left), rowAbn, TextAlignment.LEFT));
                    t.addCell(td(right == null ? "" : s(right, "itemName", "name"), rowAbn, TextAlignment.LEFT));
                    t.addCell(td(right == null ? "" : withFlag(right), rowAbn, TextAlignment.LEFT));
                }
            }
            if (rows.isEmpty()) {
                t.addCell(td("暂无结果", false, TextAlignment.LEFT));
                t.addCell(td("", false, TextAlignment.LEFT));
                t.addCell(td("", false, TextAlignment.LEFT));
                t.addCell(td("", false, TextAlignment.LEFT));
            }
            block.add(t);

            Table foot = new Table(UnitValue.createPercentArray(new float[]{56, 26, 18})).useAllAvailableWidth()
                    .setMarginTop(2);
            String brief = s(sec, "summary", "conclusion");
            foot.addCell(new Cell().setBorder(Border.NO_BORDER).setPaddingTop(3)
                    .add(new Paragraph("小结：" + (blank(brief) ? "未见异常" : brief)).setFont(font)
                            .setFontSize(9).setMultipliedLeading(1.3f).setMargin(0)));
            foot.addCell(new Cell().setBorder(Border.NO_BORDER).setPaddingTop(3)
                    .add(new Paragraph("检查日期：" + s(sec, "date", "examDate")).setFont(font)
                            .setFontSize(9).setMargin(0)));
            foot.addCell(new Cell().setBorder(Border.NO_BORDER).setPaddingTop(3)
                    .add(new Paragraph("医生：" + s(sec, "doctor", "operator")).setFont(font)
                            .setFontSize(9).setMargin(0)));
            block.add(foot);

            if (rows.size() <= 10) block.setKeepTogether(true);
            doc.add(block);
        }
    }

    private boolean abnormal(Map<String, Object> row) {
        String flag = s(row, "abnormal", "positiveFlag", "flag");
        if (!blank(flag)) return !"正常".equals(flag);
        String pf = s(row, "positiveFlag");
        return !blank(pf) && !"正常".equals(pf);
    }

    private String withFlag(Map<String, Object> row) {
        String value = s(row, "rawText", "result", "value");
        String unit = s(row, "unit");
        String flag = s(row, "abnormal");
        if (!blank(unit) && !value.contains(unit)) value = value + " " + unit;
        if (!abnormal(row)) return value;
        if (value.contains("↑") || value.contains("↓")) return value;
        // 影像/描述类长文本不加箭头，只对数值型结果标升高
        if (value.length() > 12 || value.contains("。") || value.contains("，")) return value;
        return value + "↑";
    }

    private Cell th(String text, TextAlignment align) {
        return new Cell().add(new Paragraph(text).setFont(font).setFontSize(9)
                        .setTextAlignment(align).setMargin(0))
                .setBackgroundColor(TEAL_LIGHT)
                .setBorder(Border.NO_BORDER)
                .setBorderBottom(new SolidBorder(TEAL, 0.6f))
                .setPadding(3).setVerticalAlignment(VerticalAlignment.MIDDLE);
    }

    private Cell td(String text, boolean highlight, TextAlignment align) {
        Cell c = new Cell().add(new Paragraph(text == null ? "" : text).setFont(font).setFontSize(8.5f)
                        .setTextAlignment(align).setMargin(0))
                .setBorder(Border.NO_BORDER)
                .setBorderBottom(new SolidBorder(LINE, 0.5f))
                .setPadding(3).setVerticalAlignment(VerticalAlignment.MIDDLE);
        if (highlight) c.setBackgroundColor(ROW_ABNORMAL);
        return c;
    }

    // ==================== 五、总检结论 ====================

    private void conclusion(Document doc, Map<String, Object> body) {
        doc.add(section("五、总检结论"));
        String text = s(body, "conclusion", "summary");
        if (blank(text)) text = "本次体检未记录总检结论。";
        for (String line : text.split("\\r?\\n")) {
            if (line.isBlank()) continue;
            doc.add(p(line, 10, TextAlignment.LEFT).setMultipliedLeading(1.5f));
        }
        doc.add(spacer(10));
        Table sign = new Table(UnitValue.createPercentArray(new float[]{50, 50})).useAllAvailableWidth();
        sign.addCell(new Cell().setBorder(Border.NO_BORDER)
                .add(new Paragraph("总检医生（签字）：" + s(body, "doctor", "doctorName")).setFont(font)
                        .setFontSize(9.5f).setMargin(0)));
        sign.addCell(new Cell().setBorder(Border.NO_BORDER)
                .add(new Paragraph("报告日期：" + s(body, "reportDate", "examDate")).setFont(font)
                        .setFontSize(9.5f).setTextAlignment(TextAlignment.RIGHT).setMargin(0)));
        doc.add(sign);
    }

    // ==================== 页眉 / 页脚 ====================

    private final class Decorator implements IEventHandler {
        private final Map<String, Object> body;
        private final int totalPages;

        private Decorator(Map<String, Object> body, int totalPages) {
            this.body = body;
            this.totalPages = totalPages;
        }

        @Override
        public void handleEvent(Event event) {
            PdfDocumentEvent docEvent = (PdfDocumentEvent) event;
            PdfDocument pdf = docEvent.getDocument();
            PdfPage page = docEvent.getPage();
            int pageNo = pdf.getPageNumber(page);
            if (pageNo <= 1) return;

            float width = page.getPageSize().getWidth();
            PdfCanvas canvas = new PdfCanvas(page.newContentStreamAfter(), page.getResources(), pdf);

            // 页眉：院徽 + 院名 + 青色分隔线
            canvas.setFillColor(TEAL).circle(LEFT + 7, 800, 7).fill();
            canvas.setFillColor(ColorConstants.WHITE).rectangle(LEFT + 5.4f, 799.4f, 3.2f, 1.2f).fill();
            canvas.rectangle(LEFT + 6.4f, 798.4f, 1.2f, 3.2f).fill();
            canvas.setFillColor(TEAL).beginText().setFontAndSize(font, 10)
                    .moveText(LEFT + 18, 796).showText(hospital).endText();
            canvas.setStrokeColor(TEAL).setLineWidth(1.1f)
                    .moveTo(LEFT, 786).lineTo(width - RIGHT, 786).stroke();

            // 页脚：青色条 + 标语 + 人员信息 + 页码（三段按可用宽度排布，避免互相压字）
            canvas.setFillColor(TEAL).rectangle(LEFT, 26, width - LEFT - RIGHT, 19).fill();
            float sloganSize = 8.5f;
            float sloganWidth = font.getWidth(slogan, sloganSize);
            canvas.setFillColor(ColorConstants.WHITE).beginText().setFontAndSize(font, sloganSize)
                    .moveText(LEFT + 6, 32).showText(slogan).endText();

            String pageText = totalPages > 1
                    ? "第 " + (pageNo - 1) + " 页，共 " + (totalPages - 1) + " 页"
                    : "第 " + (pageNo - 1) + " 页";
            float pageWidth = font.getWidth(pageText, 8.5f);
            float pageX = width - RIGHT - pageWidth - 6;
            canvas.setFillColor(ColorConstants.WHITE).beginText().setFontAndSize(font, 8.5f)
                    .moveText(pageX, 32).showText(pageText).endText();

            String mid = "体检号：" + s(body, "visitNo", "peNo", "no")
                    + "    姓名：" + s(body, "name", "personName")
                    + "    体检日期：" + s(body, "examDate", "date");
            float midSize = 7.5f;
            float midWidth = font.getWidth(mid, midSize);
            float midX = LEFT + 6 + sloganWidth + 14;
            float midLimit = pageX - 10 - midWidth;
            if (midX > midLimit) midX = Math.max(LEFT + 6, midLimit);
            canvas.setFillColor(ColorConstants.WHITE).beginText().setFontAndSize(font, midSize)
                    .moveText(midX, 32.5f).showText(mid).endText();

            canvas.release();
        }
    }

    // ==================== 小工具 ====================

    private Paragraph section(String title) {
        return new Paragraph(title).setFont(font).setFontSize(14.5f).setFontColor(TEAL)
                .setMargin(0).setMarginTop(10).setMarginBottom(6)
                .setBorderBottom(new SolidBorder(TEAL, 1f)).setPaddingBottom(4);
    }

    private Paragraph p(String text, float size, TextAlignment align) {
        return new Paragraph(text == null ? "" : text).setFont(font).setFontSize(size)
                .setTextAlignment(align).setMargin(0).setMarginBottom(2);
    }

    private Paragraph spacer(float points) {
        return new Paragraph("").setMargin(0).setMarginBottom(Math.max(0, points));
    }

    private List<Map<String, Object>> maps(Object value) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (value instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> m) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    m.forEach((k, v) -> row.put(String.valueOf(k), v));
                    out.add(row);
                }
            }
        }
        return out;
    }

    private String s(Map<String, Object> m, String... keys) {
        if (m == null) return "";
        for (String k : keys) {
            Object v = m.get(k);
            if (v != null && !String.valueOf(v).trim().isEmpty()) return String.valueOf(v).trim();
        }
        return "";
    }

    private static boolean blank(String v) {
        return v == null || v.trim().isEmpty();
    }

    private byte[] code128(String text, int w, int h) {
        if (blank(text)) return null;
        try {
            BitMatrix matrix = new MultiFormatWriter().encode(text, BarcodeFormat.CODE_128, w, h);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            MatrixToImageWriter.writeToStream(matrix, "PNG", out);
            return out.toByteArray();
        } catch (Exception e) {
            return null;
        }
    }

    /** 无结论时的兜底报告日期。 */
    public static String today() {
        return LocalDate.now().format(DATE);
    }
}

