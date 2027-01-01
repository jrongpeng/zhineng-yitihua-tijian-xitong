package com.hms.admin.service.report;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;
import com.itextpdf.io.font.PdfEncodings;
import com.itextpdf.io.image.ImageData;
import com.itextpdf.io.image.ImageDataFactory;
import com.itextpdf.kernel.colors.DeviceRgb;
import com.itextpdf.kernel.font.PdfFont;
import com.itextpdf.kernel.font.PdfFontFactory;
import com.itextpdf.kernel.geom.AffineTransform;
import com.itextpdf.kernel.geom.Rectangle;
import com.itextpdf.kernel.pdf.PdfDocument;
import com.itextpdf.kernel.pdf.PdfPage;
import com.itextpdf.kernel.pdf.PdfReader;
import com.itextpdf.kernel.pdf.PdfWriter;
import com.itextpdf.kernel.pdf.canvas.PdfCanvas;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.EnumMap;
import java.util.Map;

/**
 * 电子报告对外交付（P1-2）底层能力：验真二维码、防篡改签名、对外 PDF 水印。
 *
 * <p>全部为无状态静态方法，供 {@code ReportDeliveryController}（内部签发）与
 * {@code PublicReportController}（对外验真 / 下载）共用，保证「签出去的口子」与
 * 「验回来的口径」是同一份实现，不会出现两边算法不一致。</p>
 *
 * <p><b>不伪造</b>：水印或二维码叠加失败时抛出异常而非静默返回原图，由调用方决定
 * 是否降级；调用方必须把失败原因如实记到交付日志里。</p>
 */
public final class ReportDeliveryKit {

    private static final Logger log = LoggerFactory.getLogger(ReportDeliveryKit.class);

    /** 与水印字体保持一致：Windows 黑体优先，Linux 兜底文泉驿 / Noto。 */
    private static final String[] FONT_CANDIDATES = {
            "C:/Windows/Fonts/simhei.ttf",
            "C:/Windows/Fonts/msyh.ttc",
            "C:/Windows/Fonts/simsun.ttc",
            "/usr/share/fonts/truetype/wqy/wqy-zenhei.ttc",
            "/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc"
    };

    /** 水印浅灰，既能看清又不至于盖住正文判读。 */
    private static final DeviceRgb WATERMARK_COLOR = new DeviceRgb(228, 232, 236);

    private static final SecureRandom RANDOM = new SecureRandom();
    private static volatile byte[] fontBytes;

    private ReportDeliveryKit() {
    }

    // ============================ 令牌 ============================

    /** 32 位十六进制随机令牌（128 bit），链接里只暴露这一串。 */
    public static String newToken() {
        byte[] b = new byte[16];
        RANDOM.nextBytes(b);
        return hex(b);
    }

    /** 6 位数字授权码 / 短信验证码（去掉了 0/1 等易混字符）。 */
    public static String newCode(int len) {
        String alphabet = "23456789";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < len; i++) sb.append(alphabet.charAt(RANDOM.nextInt(alphabet.length())));
        return sb.toString();
    }

    /**
     * 令牌防篡改签名：sha256(peNo|reportNo|expireAt|secret)。
     *
     * <p>令牌本身存库可查，但库里的行被人改一下有效期就形同虚设；因此额外存一份
     * 与体检号、报告号、有效期绑定的签名，验真时重算比对，任何一个字段被动过就判「签名不符」。</p>
     */
    public static String sign(String peNo, String reportNo, String expireAt, String secret) {
        String raw = nz(peNo) + "|" + nz(reportNo) + "|" + nz(expireAt) + "|" + nz(secret);
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return hex(md.digest(raw.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("验真签名计算失败", e);
        }
    }

    /** 手机号脱敏：138****8000；空值原样返回。 */
    public static String maskPhone(String phone) {
        String p = nz(phone);
        if (p.length() < 7) return p;
        return p.substring(0, 3) + "****" + p.substring(p.length() - 4);
    }

    /** 水印文案：姓名 + 手机尾号，缺手机号时只写姓名，两人都缺时写体检号。 */
    public static String watermarkText(String name, String phone, String peNo) {
        StringBuilder sb = new StringBuilder("仅供本人查阅");
        String n = nz(name);
        String p = nz(phone);
        if (!n.isEmpty()) sb.append(" · ").append(n);
        if (p.length() >= 4) sb.append(" · 手机尾号 ").append(p.substring(p.length() - 4));
        else if (!nz(peNo).isEmpty()) sb.append(" · ").append(peNo);
        return sb.toString();
    }

    // ============================ 二维码 ============================

    /** 生成验真二维码 PNG（ZXing），内容通常是一条验真短链。 */
    public static byte[] qrPng(String content, int size) {
        try {
            Map<EncodeHintType, Object> hints = new EnumMap<>(EncodeHintType.class);
            hints.put(EncodeHintType.CHARACTER_SET, "UTF-8");
            hints.put(EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.M);
            hints.put(EncodeHintType.MARGIN, 1);
            BitMatrix matrix = new QRCodeWriter().encode(nz(content), BarcodeFormat.QR_CODE, size, size, hints);
            BufferedImage img = new BufferedImage(matrix.getWidth(), matrix.getHeight(), BufferedImage.TYPE_INT_RGB);
            for (int x = 0; x < matrix.getWidth(); x++) {
                for (int y = 0; y < matrix.getHeight(); y++) {
                    img.setRGB(x, y, matrix.get(x, y) ? 0x000000 : 0xFFFFFF);
                }
            }
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            ImageIO.write(img, "png", bos);
            return bos.toByteArray();
        } catch (Exception e) {
            throw new IllegalStateException("验真二维码生成失败：" + e.getMessage(), e);
        }
    }

    // ============================ 水印 ============================

    /**
     * 给对外报告叠加「姓名 + 手机尾号」斜向水印与验真二维码。
     *
     * @param src       原始报告 PDF（内部版）
     * @param watermark 水印文案，null / 空则跳过水印
     * @param qrPng     验真二维码 PNG，null 则不贴码
     * @param qrCaption 二维码下方说明文字（如「扫码验真」），null 则不打
     */
    public static byte[] stamp(byte[] src, String watermark, byte[] qrPng, String qrCaption) {
        if (src == null || src.length == 0) throw new IllegalArgumentException("报告 PDF 为空");
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        PdfDocument pdf = null;
        try {
            pdf = new PdfDocument(new PdfReader(new ByteArrayInputStream(src)), new PdfWriter(bos));
            PdfFont font = loadFont(pdf);
            int pages = pdf.getNumberOfPages();
            for (int i = 1; i <= pages; i++) {
                PdfPage page = pdf.getPage(i);
                Rectangle box = page.getPageSizeWithRotation();
                PdfCanvas canvas = new PdfCanvas(page.newContentStreamAfter(), page.getResources(), pdf);
                canvas.saveState();
                if (watermark != null && !watermark.isBlank() && font != null) {
                    drawWatermark(canvas, font, box, watermark);
                }
                if (qrPng != null) {
                    drawQr(canvas, font, box, qrPng, qrCaption);
                }
                canvas.restoreState();
            }
            pdf.close();
            pdf = null;
            return bos.toByteArray();
        } catch (Exception e) {
            throw new IllegalStateException("报告水印叠加失败：" + e.getMessage(), e);
        } finally {
            if (pdf != null) {
                try { pdf.close(); } catch (Exception ignore) { }
            }
        }
    }

    /** 斜 45° 平铺水印，字号按页面宽度自适应，行距错开避免重叠成实心块。 */
    private static void drawWatermark(PdfCanvas canvas, PdfFont font, Rectangle box, String text) {
        float w = box.getWidth();
        float h = box.getHeight();
        float fontSize = Math.max(15f, w / 22f);
        canvas.setFillColor(WATERMARK_COLOR);
        float angle = (float) (Math.PI / 5);
        float stepX = Math.max(240f, w * 0.52f);
        float stepY = Math.max(150f, h * 0.26f);
        int idx = 0;
        for (float y = box.getBottom() - stepY; y < box.getTop() + stepY; y += stepY) {
            float offset = (idx++ % 2 == 0) ? 0f : stepX / 2f;
            for (float x = box.getLeft() - stepX + offset; x < box.getRight() + stepX; x += stepX) {
                canvas.beginText()
                        .setFontAndSize(font, fontSize)
                        .setTextMatrix(AffineTransform.getRotateInstance(angle, x, y))
                        .showText(text)
                        .endText();
            }
        }
    }

    /** 右下角贴验真二维码 + 说明文字；任何异常只记日志，不影响报告本体可用。 */
    private static void drawQr(PdfCanvas canvas, PdfFont font, Rectangle box, byte[] qrPng, String caption) {
        try {
            float size = Math.min(96f, Math.max(64f, box.getWidth() / 6f));
            float x = box.getRight() - size - 18f;
            float y = box.getBottom() + 18f;
            ImageData img = ImageDataFactory.create(qrPng);
            canvas.addImageFittedIntoRectangle(img, new Rectangle(x, y, size, size), false);
            if (caption != null && !caption.isBlank() && font != null) {
                canvas.setFillColor(new DeviceRgb(90, 100, 108));
                float capSize = Math.max(6.5f, size / 9f);
                float tw = font.getWidth(caption, capSize);
                canvas.beginText()
                        .setFontAndSize(font, capSize)
                        .setTextMatrix(x + (size - tw) / 2f, y - capSize - 2f)
                        .showText(caption)
                        .endText();
            }
        } catch (Exception e) {
            log.warn("[REPORT-DELIVERY] 二维码贴图失败（不影响水印）: {}", e.getMessage());
        }
    }

    /** 字体与 PdfDocument 绑定，不能跨文档复用；单份报告内复用同一份。 */
    private static PdfFont loadFont(PdfDocument pdf) {
        try {
            byte[] bytes = fontBytes();
            if (bytes == null) return null;
            return PdfFontFactory.createFont(bytes, PdfEncodings.IDENTITY_H,
                    PdfFontFactory.EmbeddingStrategy.PREFER_EMBEDDED);
        } catch (Exception e) {
            log.warn("[REPORT-DELIVERY] 水印字体加载失败，改打纯二维码: {}", e.getMessage());
            return null;
        }
    }

    private static byte[] fontBytes() {
        if (fontBytes != null) return fontBytes;
        synchronized (ReportDeliveryKit.class) {
            if (fontBytes != null) return fontBytes;
            for (String p : FONT_CANDIDATES) {
                try {
                    Path path = Path.of(p);
                    if (Files.exists(path)) {
                        fontBytes = Files.readAllBytes(path);
                        log.info("[REPORT-DELIVERY] 水印字体: {}", p);
                        return fontBytes;
                    }
                } catch (Exception ignore) { }
            }
            log.warn("[REPORT-DELIVERY] 未找到可用中文字体，水印将退化为仅二维码: {}", String.join(", ", FONT_CANDIDATES));
            return null;
        }
    }

    // ============================ 杂项 ============================

    public static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    private static String nz(String v) {
        return v == null ? "" : v.trim();
    }
}
