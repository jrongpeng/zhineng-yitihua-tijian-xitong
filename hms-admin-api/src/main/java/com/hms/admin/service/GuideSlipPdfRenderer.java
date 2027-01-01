package com.hms.admin.service;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.MultiFormatWriter;
import com.google.zxing.client.j2se.MatrixToImageWriter;
import com.itextpdf.io.font.PdfEncodings;
import com.itextpdf.io.image.ImageDataFactory;
import com.itextpdf.kernel.colors.Color;
import com.itextpdf.kernel.colors.DeviceRgb;
import com.itextpdf.kernel.font.PdfFont;
import com.itextpdf.kernel.font.PdfFontFactory;
import com.itextpdf.kernel.geom.PageSize;
import com.itextpdf.kernel.pdf.PdfDocument;
import com.itextpdf.kernel.pdf.PdfPage;
import com.itextpdf.kernel.pdf.PdfWriter;
import com.itextpdf.kernel.pdf.canvas.PdfCanvas;
import com.itextpdf.layout.Document;
import com.itextpdf.layout.borders.Border;
import com.itextpdf.layout.borders.DashedBorder;
import com.itextpdf.layout.borders.SolidBorder;
import com.itextpdf.layout.element.Cell;
import com.itextpdf.layout.element.Image;
import com.itextpdf.layout.element.Paragraph;
import com.itextpdf.layout.element.Table;
import com.itextpdf.layout.properties.TextAlignment;
import com.itextpdf.layout.properties.UnitValue;
import com.itextpdf.layout.properties.VerticalAlignment;

import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 导检单五套版式的 iText 渲染器（A4 竖版 210×297mm）。
 *
 * <p>版式来源：设计稿《A4 体检导检单 · 5 版打印稿》——标准表格 / 分区勾选 / 时段行程 /
 * 双栏紧凑 / 卡片清单。抬头（体检中心名称、英文名）与页脚（地址、咨询电话）全部由
 * {@link GuidePrintCenter} 从系统参数读取，模板中不再出现硬编码的机构信息。</p>
 *
 * <p>数据取 {@code body.person}、{@code body.combos}（或 items / rows）：
 * itemName、deptName、place、status、note、itemCode 兼容常见别名。</p>
 */
public class GuideSlipPdfRenderer {

    private static final Color PRIMARY = new DeviceRgb(0x00, 0xAA, 0x90);
    private static final Color DARK_GREEN = new DeviceRgb(0x0D, 0x7D, 0x6F);
    private static final Color ZONE_BLUE = new DeviceRgb(0x58, 0xB2, 0xDC);
    private static final Color ZONE_GREEN = new DeviceRgb(0x00, 0xAA, 0x90);
    private static final Color ZONE_PURPLE = new DeviceRgb(0xB4, 0x81, 0xBB);
    private static final Color TEXT = new DeviceRgb(0x1F, 0x1F, 0x1F);
    private static final Color MUTED = new DeviceRgb(0x66, 0x66, 0x66);
    private static final Color LINE = new DeviceRgb(0xBB, 0xBB, 0xBB);
    private static final Color LIGHT = new DeviceRgb(0xF6, 0xF6, 0xF6);
    private static final Color TIP_BG = new DeviceRgb(0xF1, 0xFA, 0xF7);
    private static final Color TIP_LINE = new DeviceRgb(0xBF, 0xE3, 0xDC);

    private static final String[] FONT_CANDIDATES = {
            "C:/Windows/Fonts/simhei.ttf",
            "C:/Windows/Fonts/msyh.ttc",
            "C:/Windows/Fonts/simsun.ttc",
            "/usr/share/fonts/truetype/wqy/wqy-zenhei.ttc",
            "/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc"
    };
    private static volatile byte[] fontBytes;

    /** 楼层识别：一楼 / 1F / 3层 等。 */
    private static final java.util.regex.Pattern FLOOR =
            java.util.regex.Pattern.compile("([一二三四五六七八九十0-9]{1,2}\\s*[楼Ff层])");

    private final GuidePrintCenter center;
    private PdfFont font;

    public GuideSlipPdfRenderer(GuidePrintCenter center) {
        this.center = center == null ? GuidePrintCenter.from(null) : center;
    }

    /** 按版式输出 PDF 字节。 */
    public byte[] render(GuideSlipLayout layout, Map<String, Object> body) throws Exception {
        Map<String, Object> person = person(body);
        List<Item> items = items(body);
        ByteArrayOutputStream out = new ByteArrayOutputStream(96 * 1024);
        try (PdfWriter writer = new PdfWriter(out);
             PdfDocument pdf = new PdfDocument(writer);
             Document doc = new Document(pdf, PageSize.A4)) {
            font = createFont();
            doc.setMargins(30, 34, 92, 34);
            installFooter(pdf, person);

            header(doc, layout.getTitle());
            metaBar(doc, person);
            infoGrid(doc, person);
            tipBox(doc, layout);

            switch (layout) {
                case ZONE -> zoneBody(doc, items);
                case TIMELINE -> timelineBody(doc, items);
                case COMPACT -> compactBody(doc, person, items);
                case CARD -> cardBody(doc, items);
                default -> standardBody(doc, items);
            }

            if (layout == GuideSlipLayout.STD || layout == GuideSlipLayout.TIMELINE || layout == GuideSlipLayout.CARD
                    || layout == GuideSlipLayout.ZONE) {
                stampRow(doc);
            }
        } finally {
            font = null;
        }
        return out.toByteArray();
    }

    // ==================== 版式 1：标准表格 ====================

    private void standardBody(Document doc, List<Item> items) {
        sectionTitle(doc, "检查项目（同科室合并一栏，请按顺序逐项完成）");
        Table t = new Table(UnitValue.createPercentArray(new float[]{7, 50, 19, 8, 16})).useAllAvailableWidth();
        for (String h : new String[]{"序号", "检查项目", "科室", "完成", "医师签名"}) t.addHeaderCell(headCell(h));
        // 同一科室的项目合并到一行（项目名用英文逗号分隔）；科室缺失的项目各自成行，避免被并进同一个「—」格
        Map<String, List<Item>> groups = groupByDept(items);
        int i = 0;
        for (Map.Entry<String, List<Item>> e : groups.entrySet()) {
            StringBuilder names = new StringBuilder();
            for (Item it : e.getValue()) {
                if (names.length() > 0) names.append(", ");
                names.append(it.name);
            }
            t.addCell(bodyCell(two(++i), TextAlignment.CENTER, 8.5f, false));
            t.addCell(bodyCell(names.toString(), TextAlignment.LEFT, 8.5f, false));
            t.addCell(bodyCell(deptCellOf(e.getValue().get(0)), TextAlignment.LEFT, 8f, false));
            t.addCell(bodyCell("□", TextAlignment.CENTER, 9f, false));
            t.addCell(bodyCell("", TextAlignment.LEFT, 8.5f, false));
        }
        if (items.isEmpty()) t.addCell(emptyRow(5));
        doc.add(t);
        doc.add(p("本次共 " + groups.size() + " 个科室 / " + items.size() + " 项，请按序号依次完成。", 8, MUTED, TextAlignment.LEFT));
    }

    /**
     * 同科室合并：科室名 → 该科室的项目（保持导检单排序的首现顺序）。
     *
     * <p>科室（位置）都取不到的 项目用每项唯一的 key，保证它们各自单独成行，
     * 不会被合并成一个「检查科室」大格。</p>
     */
    private Map<String, List<Item>> groupByDept(List<Item> items) {
        Map<String, List<Item>> map = new LinkedHashMap<>();
        int seq = 0;
        for (Item it : items) {
            String dept = deptCellOf(it);
            String key = "—".equals(dept) ? "§" + (++seq) : dept;
            map.computeIfAbsent(key, k -> new ArrayList<>()).add(it);
        }
        return map;
    }

    /** 科室列取值：有真实科室用科室，缺失时用位置，都没有留「—」。 */
    private String deptCellOf(Item it) {
        String dept = it.dept == null ? "" : it.dept.trim();
        if (!dept.isEmpty() && !"检查科室".equals(dept) && !"未分科室".equals(dept)) return dept;
        String place = it.place == null ? "" : it.place.trim();
        if (!place.isEmpty() && !"检查科室".equals(place)) return place;
        return "—";
    }

    // ==================== 版式 2：分区勾选 ====================

    private void zoneBody(Document doc, List<Item> items) {
        Map<String, List<Item>> zones = new LinkedHashMap<>();
        for (Item it : items) zones.computeIfAbsent(it.zone(), k -> new ArrayList<>()).add(it);
        int idx = 0;
        for (Map.Entry<String, List<Item>> e : zones.entrySet()) {
            Color c = switch (idx % 3) { case 1 -> ZONE_GREEN; case 2 -> ZONE_PURPLE; default -> ZONE_BLUE; };
            // 单格整条色块；项数并入标题，避免双格拼接产生白色竖缝
            Paragraph barLine = new Paragraph(e.getKey() + "（共 " + e.getValue().size() + " 项）")
                    .setMargin(0).setFont(font).setFontSize(9.5f)
                    .setFontColor(new DeviceRgb(0xFF, 0xFF, 0xFF)).setBold();
            Table bar = new Table(1).useAllAvailableWidth();
            bar.addCell(new Cell().add(barLine).setBackgroundColor(c).setBorder(new SolidBorder(c, 0.8f))
                    .setPadding(4).setPaddingLeft(7).setPaddingRight(7));
            doc.add(bar);

            Table t = new Table(UnitValue.createPercentArray(new float[]{6, 50, 26, 18})).useAllAvailableWidth();
            for (Item it : e.getValue()) {
                String place = it.place.startsWith(e.getKey())
                        ? it.place.substring(e.getKey().length()).trim() : it.place;
                t.addCell(tickCell());
                t.addCell(rowCell(it.name, 8.5f));
                t.addCell(rowCell(place.isEmpty() ? it.dept : place, 8f));
                t.addCell(signCell());
            }
            doc.add(t);
            doc.add(spacer(7));
            idx++;
        }
        if (items.isEmpty()) doc.add(p("暂无组合项目", 9, MUTED, TextAlignment.CENTER));
    }

    // ==================== 版式 3：时段行程 ====================

    private void timelineBody(Document doc, List<Item> items) {
        sectionTitle(doc, "今日检查行程（按时间顺序）");
        Table t = new Table(UnitValue.createPercentArray(new float[]{22, 58, 20})).useAllAvailableWidth();
        t.addHeaderCell(headCell("时段"));
        t.addHeaderCell(headCell("检查项目 / 位置"));
        t.addHeaderCell(headCell("完成"));
        LocalTime start = LocalTime.of(8, 0);
        for (int i = 0; i < items.size(); i++) {
            Item it = items.get(i);
            LocalTime from = start.plusMinutes(20L * i);
            LocalTime to = from.plusMinutes(20);
            String slot = i == items.size() - 1
                    ? from.format(DateTimeFormatter.ofPattern("HH:mm")) + " 起"
                    : from.format(DateTimeFormatter.ofPattern("HH:mm")) + "-" + to.format(DateTimeFormatter.ofPattern("HH:mm"));
            Cell slotCell = new Cell().setBorder(border()).setPadding(5);
            slotCell.add(p(slot, 8.5f, DARK_GREEN, TextAlignment.LEFT, true));
            t.addCell(slotCell);
            Cell body = new Cell().setBorder(border()).setPadding(5);
            body.add(p(it.name, 8.5f, TEXT, TextAlignment.LEFT, true));
            body.add(p(it.place, 7.5f, MUTED, TextAlignment.LEFT));
            t.addCell(body);
            t.addCell(bodyCell("□", TextAlignment.CENTER, 9f, false));
        }
        if (items.isEmpty()) t.addCell(emptyRow(3));
        doc.add(t);
        doc.add(p("按时段参检可减少排队；空腹项目请于 10:00 前完成，迟到请到分诊台顺延。", 8, MUTED, TextAlignment.LEFT));
    }

    // ==================== 版式 4：双栏紧凑 ====================

    private void compactBody(Document doc, Map<String, Object> person, List<Item> items) {
        sectionTitle(doc, "检查项目清单（共 " + items.size() + " 项）");
        int half = (items.size() + 1) / 2;
        Table t = new Table(UnitValue.createPercentArray(new float[]{7, 33, 10, 7, 33, 10})).useAllAvailableWidth();
        for (int k = 0; k < 2; k++) {
            t.addHeaderCell(headCell("序号"));
            t.addHeaderCell(headCell("检查项目"));
            t.addHeaderCell(headCell("完成"));
        }
        for (int i = 0; i < half; i++) {
            Item left = items.get(i);
            compactRow(t, two(i + 1), left.name);
            if (i + half < items.size()) {
                Item right = items.get(i + half);
                compactRow(t, two(i + half + 1), right.name);
            } else {
                t.addCell(bodyCell("", TextAlignment.CENTER, 8.5f, false));
                t.addCell(bodyCell("", TextAlignment.LEFT, 8.5f, false));
                t.addCell(bodyCell("", TextAlignment.CENTER, 8.5f, false));
            }
        }
        if (items.isEmpty()) t.addCell(emptyRow(6));
        doc.add(t);

        List<String> places = new ArrayList<>();
        for (Item it : items) if (!it.place.isEmpty() && !places.contains(it.place)) places.add(it.place);
        if (!places.isEmpty()) {
            sectionTitle(doc, "科室位置索引");
            int cols = Math.min(3, places.size());
            Table idx = new Table(UnitValue.createPercentArray(equal(cols))).useAllAvailableWidth();
            for (String place : places) idx.addCell(bodyCell(place, TextAlignment.LEFT, 8f, false));
            for (int pad = places.size() % cols; pad != 0 && pad < cols; pad++) {
                idx.addCell(bodyCell("", TextAlignment.LEFT, 8f, false));
            }
            doc.add(idx);
            doc.add(spacer(4));
        }
        doc.add(p("左列 " + two(1) + "-" + two(half) + "、右列依次检查，全部完成后交回导检台领取报告。",
                8, MUTED, TextAlignment.LEFT));
    }

    private void compactRow(Table t, String no, String name) {
        t.addCell(bodyCell(no, TextAlignment.CENTER, 8.5f, false));
        t.addCell(bodyCell(name, TextAlignment.LEFT, 8.5f, false));
        t.addCell(bodyCell("□", TextAlignment.CENTER, 9f, false));
    }

    // ==================== 版式 5：卡片清单 ====================

    private void cardBody(Document doc, List<Item> items) {
        sectionTitle(doc, "检查项目核对卡");
        Table t = new Table(UnitValue.createPercentArray(new float[]{50, 50})).useAllAvailableWidth();
        for (int i = 0; i < items.size(); i += 2) {
            t.addCell(cardCell(two(i + 1), items.get(i)));
            t.addCell(i + 1 < items.size() ? cardCell(two(i + 2), items.get(i + 1)) : blankCard());
        }
        if (items.isEmpty()) t.addCell(emptyRow(2));
        doc.add(t);
        doc.add(p("每完成一项，由医生在卡片右上角勾选并签名；全部 " + items.size() + " 项完成后交回导检台。", 8, MUTED, TextAlignment.LEFT));
    }

    private Cell cardCell(String no, Item it) {
        Cell c = new Cell().setBorder(border()).setPadding(7).setMinHeight(48).setVerticalAlignment(VerticalAlignment.TOP);
        c.add(p(no + "　" + it.name, 9, TEXT, TextAlignment.LEFT, true));
        c.add(p(it.place, 7.5f, MUTED, TextAlignment.LEFT));
        c.add(p("□ 已检　　签名：____________", 8, MUTED, TextAlignment.LEFT));
        return c;
    }

    private Cell blankCard() {
        return new Cell().setBorder(border()).setPadding(7).setMinHeight(48).add(p(" ", 8, MUTED, TextAlignment.LEFT));
    }

    // ==================== 公共区块 ====================

    private void header(Document doc, String title) {
        Table head = new Table(UnitValue.createPercentArray(new float[]{62, 38})).useAllAvailableWidth();
        Cell left = new Cell().setBorder(Border.NO_BORDER)
                .setBorderBottom(new SolidBorder(PRIMARY, 2)).setPadding(0).setPaddingBottom(5);
        left.add(p(center.name(), 13, DARK_GREEN, TextAlignment.LEFT, true));
        // 英文副标题来自系统参数 print.center.nameEn，留空则不输出该行
        String nameEn = center.nameEn() == null ? "" : center.nameEn().trim();
        if (!nameEn.isEmpty()) left.add(p(nameEn, 6.5f, MUTED, TextAlignment.LEFT));
        head.addCell(left);
        Cell right = new Cell().setBorder(Border.NO_BORDER)
                .setBorderBottom(new SolidBorder(PRIMARY, 2)).setPadding(0).setPaddingBottom(5)
                .setVerticalAlignment(VerticalAlignment.BOTTOM);
        right.add(p(title, 19, TEXT, TextAlignment.RIGHT, true));
        head.addCell(right);
        doc.add(head);
    }

    private void metaBar(Document doc, Map<String, Object> person) {
        String visitNo = s(person, "visitNo", "peNo", "examNo");
        String date = s(person, "examDate", "registerDate", "checkinTime", "date");
        if (date.isEmpty()) date = LocalDate.now().toString();
        else if (date.length() > 10) date = date.substring(0, 10);

        Table bar = new Table(UnitValue.createPercentArray(new float[]{78, 22})).useAllAvailableWidth();
        Cell left = new Cell().setBorder(Border.NO_BORDER).setPadding(0).setPaddingTop(6).setPaddingRight(2);
        // 体检号靠右贴近条形码（不再靠左留白），条形码下方不再重复打印体检号
        left.add(p("编号 " + visitNo + "　·　体检日期 " + date, 8, MUTED, TextAlignment.RIGHT));
        bar.addCell(left);

        Cell right = new Cell().setBorder(Border.NO_BORDER).setPadding(0).setPaddingTop(4)
                .setTextAlignment(TextAlignment.RIGHT);
        byte[] code = code128(visitNo.isEmpty() ? "000000" : visitNo, 360, 90);
        if (code != null) {
            Image img = new Image(ImageDataFactory.create(code)).setWidth(100).setHeight(25)
                    .setHorizontalAlignment(com.itextpdf.layout.properties.HorizontalAlignment.RIGHT);
            right.add(img);
        }
        bar.addCell(right);
        doc.add(bar);
        doc.add(spacer(4));
    }

    private void infoGrid(Document doc, Map<String, Object> person) {
        String[][] cells = {
                {"姓名", s(person, "name", "personName")},
                {"性别", s(person, "gender", "sexText", "sex")},
                {"年龄", s(person, "age")},
                {"类型", s(person, "examTypeName", "examType", "physicalTypeName")},
                {"套餐", s(person, "packageName", "comboName")},
                {"联系方式", s(person, "phone", "mobile", "familyPhone")},
                {"证件号", mask(s(person, "idCard", "idCardNo", "certNo"))},
                {"指引牌", s(person, "guideGroup", "groupDesc")}
        };
        Table info = new Table(UnitValue.createPercentArray(new float[]{25, 25, 25, 25})).useAllAvailableWidth();
        for (String[] c : cells) {
            Cell cell = new Cell().setBorder(new SolidBorder(LINE, 0.6f)).setPadding(4);
            cell.add(p(c[0] + "  " + (c[1].isEmpty() ? "-" : c[1]), 8f, TEXT, TextAlignment.LEFT));
            info.addCell(cell);
        }
        doc.add(info);
        doc.add(spacer(5));
    }

    private void tipBox(Document doc, GuideSlipLayout layout) {
        String fallback = switch (layout) {
            case TIMELINE -> "按时段参检可减少排队。空腹项目请 10:00 前完成，禁食 8~12 小时；腹部彩超需憋尿；迟到请到分诊台顺延。";
            case CARD -> "每完成一项，由医生在卡片右上角勾选并签名；全部完成后交回导检台领取报告。";
            case ZONE -> "请按楼层顺序检查；空腹项目 10:00 前完成、禁食 8~12 小时；腹部彩超需憋尿。";
            default -> "空腹项目（抽血、腹部彩超）请于 10:00 前完成，检查前禁食 8~12 小时；腹部彩超需憋尿，检查前 30 分钟饮水约 500ml；全部完成后将本单交回导检台。";
        };
        // 重要提示由系统参数 print.guide.tip 下发，留空才用版式内置默认文案
        String tipText = center.tipOr(fallback);
        Table tip = new Table(1).useAllAvailableWidth();
        Cell c = new Cell().setBorder(new SolidBorder(TIP_LINE, 0.7f)).setBackgroundColor(TIP_BG).setPadding(5);
        c.add(p("重要提示：" + tipText, 7.5f, TEXT, TextAlignment.LEFT));
        tip.addCell(c);
        doc.add(tip);
        doc.add(spacer(5));
    }

    private void stampRow(Document doc) {
        Table t = new Table(2).useAllAvailableWidth();
        for (String label : new String[]{"分诊台审核（章）", "总检处审核（章）"}) {
            Cell c = new Cell().setBorder(new DashedBorder(LINE, 0.7f)).setMinHeight(38)
                    .setVerticalAlignment(VerticalAlignment.MIDDLE).setTextAlignment(TextAlignment.CENTER).setPadding(6);
            c.add(p(label + "　日期：　月　日", 8, MUTED, TextAlignment.CENTER));
            t.addCell(c);
        }
        doc.add(t);
        doc.add(spacer(6));
    }

    /** 页脚固定贴页底：机构电话 / 地址、说明、二维码，以及底部装订线。 */
    private void installFooter(PdfDocument pdf, Map<String, Object> person) {
        // 二维码优先用参数 print.guide.qrcode 上传的图片，未配置时按体检号自动生成
        byte[] qrParam = qrImageBytes();
        final byte[] qr = qrParam != null
                ? qrParam
                : qrCode("体检号：" + s(person, "visitNo", "peNo", "examNo"), 240, 240);
        PdfFont f = font;
        pdf.addEventHandler(com.itextpdf.kernel.events.PdfDocumentEvent.END_PAGE, event -> {
            PdfPage page = ((com.itextpdf.kernel.events.PdfDocumentEvent) event).getPage();
            float w = page.getPageSize().getWidth();
            float lx = 34f, rx = w - 34f;
            PdfCanvas cv = new PdfCanvas(page.newContentStreamAfter(), page.getResources(), pdf);
            cv.saveState();
            cv.setStrokeColor(LINE).setLineWidth(0.6f);
            cv.moveTo(lx, 92f).lineTo(rx, 92f).stroke();
            canvasText(cv, f, "咨询电话 " + center.phone() + " · 地址：" + center.address(), lx, 79f, 7.5f);
            canvasText(cv, f, "本单仅限本人使用，涂改无效；报告约 3~5 个工作日出具。", lx, 68f, 7.5f);
            if (qr != null) {
                // 等比缩放进 44×44 的方框，避免上传图片被横向拉伸
                var data = ImageDataFactory.create(qr);
                float box = 44f;
                float scale = Math.min(box / data.getWidth(), box / data.getHeight());
                float qw = data.getWidth() * scale, qh = data.getHeight() * scale;
                cv.addImageFittedIntoRectangle(data,
                        new com.itextpdf.kernel.geom.Rectangle(rx - 44 + (box - qw) / 2, 36 + (box - qh) / 2, qw, qh), false);
                canvasText(cv, f, "扫码查报告", rx - 44, 30f, 6.5f);
            }
            cv.setLineDash(3f, 3f);
            cv.moveTo(lx, 20f).lineTo(rx, 20f).stroke();
            cv.setLineDash(new float[]{}, 0f);
            cv.restoreState();
            cv.release();
        });
    }

    private void canvasText(PdfCanvas cv, PdfFont f, String text, float x, float y, float size) {
        if (f == null || text == null || text.isEmpty()) return;
        cv.beginText().setFontAndSize(f, size).setColor(MUTED, true)
                .moveText(x, y).showText(text).endText();
    }

    private void sectionTitle(Document doc, String text) {
        Table bar = new Table(1).useAllAvailableWidth();
        Cell c = new Cell().setBorder(Border.NO_BORDER).setBorderLeft(new SolidBorder(PRIMARY, 2.4f))
                .setPadding(2).setPaddingLeft(5);
        c.add(p(text, 9.5f, TEXT, TextAlignment.LEFT, true));
        bar.addCell(c);
        doc.add(bar);
    }

    // ==================== 单元格与文本 ====================

    private Border border() {
        return new SolidBorder(new DeviceRgb(0xD8, 0xD8, 0xD8), 0.5f);
    }

    private Cell headCell(String text) {
        return new Cell().add(p(text, 8, new DeviceRgb(0x55, 0x55, 0x55), TextAlignment.CENTER, true))
                .setBackgroundColor(LIGHT).setBorder(border()).setPadding(4)
                .setVerticalAlignment(VerticalAlignment.MIDDLE);
    }

    private Cell bodyCell(String text, TextAlignment align, float size, boolean bold) {
        return new Cell().add(p(text, size, TEXT, align, bold)).setBorder(border()).setPadding(4)
                .setMinHeight(20).setVerticalAlignment(VerticalAlignment.MIDDLE);
    }

    private Cell tickCell() {
        return new Cell().add(p("□", 9, TEXT, TextAlignment.CENTER)).setBorder(border()).setPadding(4)
                .setMinHeight(20).setVerticalAlignment(VerticalAlignment.MIDDLE);
    }

    private Cell rowCell(String text, float size) {
        return new Cell().add(p(text, size, TEXT, TextAlignment.LEFT)).setBorder(border()).setPadding(4)
                .setMinHeight(20).setVerticalAlignment(VerticalAlignment.MIDDLE);
    }

    private Cell signCell() {
        return new Cell().add(p("________", 8, MUTED, TextAlignment.CENTER)).setBorder(border()).setPadding(4)
                .setMinHeight(20).setVerticalAlignment(VerticalAlignment.MIDDLE);
    }

    private Cell emptyRow(int colspan) {
        return new Cell(1, colspan).add(p("暂无组合项目", 8.5f, MUTED, TextAlignment.CENTER))
                .setBorder(border()).setPadding(8);
    }

    private Paragraph p(String text, float size, Color color, TextAlignment align) {
        return p(text, size, color, align, false);
    }

    private Paragraph p(String text, float size, Color color, TextAlignment align, boolean bold) {
        Paragraph p = new Paragraph(text == null ? "" : text).setFontSize(size).setFontColor(color)
                .setTextAlignment(align).setMargin(0).setMarginBottom(1.5f);
        if (font != null) p.setFont(font);
        if (bold) p.setBold();
        return p;
    }

    private Paragraph p(String text, float size, int rgb, TextAlignment align) {
        return p(text, size, new DeviceRgb((rgb >> 16) & 0xFF, (rgb >> 8) & 0xFF, rgb & 0xFF), align);
    }

    private Paragraph p(String text, float size, int rgb, TextAlignment align, boolean bold) {
        return p(text, size, new DeviceRgb((rgb >> 16) & 0xFF, (rgb >> 8) & 0xFF, rgb & 0xFF), align, bold);
    }

    private Paragraph spacer(float height) {
        return new Paragraph("").setMargin(0).setMarginBottom(height);
    }

    private float[] equal(int cols) {
        float[] w = new float[cols];
        for (int i = 0; i < cols; i++) w[i] = 100f / cols;
        return w;
    }

    private String two(int n) {
        return n < 10 ? "0" + n : String.valueOf(n);
    }

    private String mask(String idCard) {
        if (idCard == null || idCard.isEmpty()) return "";
        if (idCard.length() < 8) return idCard;
        return idCard.substring(0, 4) + "**********" + idCard.substring(idCard.length() - 4);
    }

    // ==================== 数据 ====================

    @SuppressWarnings("unchecked")
    private Map<String, Object> person(Map<String, Object> body) {
        Object p = body.get("person");
        return p instanceof Map ? (Map<String, Object>) p : body;
    }

    @SuppressWarnings("unchecked")
    private List<Item> items(Map<String, Object> body) {
        // 明细（items）里带每个项目的科室/位置，优先用它；只有当调用方只给组合清单时才回落到 combos / rows
        Object rows = body.get("items");
        if (rows == null) rows = body.get("combos");
        if (rows == null) rows = body.get("rows");
        List<Item> out = new ArrayList<>();
        if (rows instanceof List<?> list) {
            for (Object o : list) {
                if (!(o instanceof Map)) continue;
                Map<String, Object> m = (Map<String, Object>) o;
                String name = s(m, "itemName", "comboName", "name", "subName");
                String place = s(m, "place", "location", "room", "position");
                String dept = s(m, "deptName", "dept", "department", "examDept");
                if (dept.isEmpty()) dept = deptOf(place);
                if (place.isEmpty()) place = dept;
                out.add(new Item(name.isEmpty() ? "—" : name, dept, place, s(m, "note", "remark")));
            }
        }
        return out;
    }

    /** 楼层/科室分区名：优先从位置里取楼层（如「一楼 A 区」→「一楼」），其次科室名。 */
    private String deptOf(String place) {
        if (place == null || place.isEmpty()) return "检查科室";
        java.util.regex.Matcher m = FLOOR.matcher(place);
        if (m.find()) return m.group(1);
        int sp = place.indexOf(' ');
        String first = sp > 0 ? place.substring(0, sp) : place;
        return first.isEmpty() ? place : first;
    }

    private String s(Map<String, Object> m, String... keys) {
        if (m == null) return "";
        for (String k : keys) {
            Object v = m.get(k);
            if (v != null && !String.valueOf(v).trim().isEmpty()) return String.valueOf(v).trim();
        }
        return "";
    }

    private record Item(String name, String dept, String place, String note) {
        String zone() {
            String src = place.isEmpty() ? dept : place;
            java.util.regex.Matcher m = FLOOR.matcher(src);
            if (m.find()) return m.group(1);
            if (dept != null && !dept.isEmpty()) return dept;
            return place.isEmpty() ? "检查科室" : place;
        }
    }

    // ==================== 字库与条码 ====================

    private PdfFont createFont() {
        byte[] bytes = fontBytes();
        if (bytes != null) {
            try {
                return PdfFontFactory.createFont(bytes, PdfEncodings.IDENTITY_H,
                        PdfFontFactory.EmbeddingStrategy.PREFER_EMBEDDED, true);
            } catch (Exception ignore) { /* 回落中文字体 */ }
        }
        try {
            return PdfFontFactory.createFont("STSong-Light", "UniGB-UCS2-H");
        } catch (Exception e) {
            try { return PdfFontFactory.createFont(); } catch (Exception ignore) { return null; }
        }
    }

    private byte[] fontBytes() {
        byte[] cached = fontBytes;
        if (cached != null) return cached;
        synchronized (GuideSlipPdfRenderer.class) {
            if (fontBytes != null) return fontBytes;
            for (String path : FONT_CANDIDATES) {
                try {
                    if (Files.exists(Path.of(path))) {
                        fontBytes = Files.readAllBytes(Path.of(path));
                        return fontBytes;
                    }
                } catch (Exception ignore) { /* 尝试下一个字体 */ }
            }
        }
        return null;
    }

    private byte[] qrCode(String text, int w, int h) {
        try {
            return png(new MultiFormatWriter().encode(text, BarcodeFormat.QR_CODE, w, h));
        } catch (Exception e) { return null; }
    }

    /**
     * 参数 print.guide.qrcode 里的二维码图片字节。
     *
     * <p>支持三种写法：参数中心上传后保存的 data:image/...;base64 字符串、服务器上的图片文件路径、
     * http(s) 图片地址。取不到有效图片时返回 null，由调用方回落到「按体检号自动生成」。</p>
     */
    private byte[] qrImageBytes() {
        String v = center.qrcode();
        if (v == null || v.isBlank()) return null;
        try {
            int marker = v.indexOf("base64,");
            if (v.startsWith("data:image") && marker > 0) {
                String b64 = v.substring(marker + "base64,".length()).replaceAll("\\s", "");
                return java.util.Base64.getDecoder().decode(b64);
            }
            if (v.startsWith("http://") || v.startsWith("https://")) {
                java.net.URLConnection conn = java.net.URI.create(v).toURL().openConnection();
                conn.setConnectTimeout(2000);
                conn.setReadTimeout(2000);
                try (java.io.InputStream in = conn.getInputStream()) {
                    return in.readAllBytes();
                }
            }
            java.nio.file.Path path = java.nio.file.Path.of(v);
            if (java.nio.file.Files.exists(path)) return java.nio.file.Files.readAllBytes(path);
        } catch (Exception e) {
            // 图片损坏 / 路径不存在 / 网络不可达：静默回落自动生成二维码
        }
        return null;
    }

    private byte[] code128(String text, int w, int h) {
        try {
            return png(new MultiFormatWriter().encode(text, BarcodeFormat.CODE_128, w, h));
        } catch (Exception e) { return null; }
    }

    private byte[] png(com.google.zxing.common.BitMatrix matrix) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        MatrixToImageWriter.writeToStream(matrix, "PNG", out);
        return out.toByteArray();
    }
}

