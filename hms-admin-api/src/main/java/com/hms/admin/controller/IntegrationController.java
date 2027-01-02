package com.hms.admin.controller;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import com.hms.common.core.R;
import com.hms.service.v2.SysParamService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.*;

import javax.imageio.ImageIO;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 接入中心：电子签名 / 签章三模式与 C 端三形态的状态与自检。
 *
 * <p>参数来自参数中心（sys_param）：{@code sign.mode} / {@code sign.provider} /
 * {@code sign.cert.alias} 与 {@code c.end.mode} / {@code c.end.appid} / {@code c.end.base_url}。
 * 本接口只做「当前配置能否真正启用」的判断与缺项提示，不伪造签章能力：
 * 未配置证书 / 服务商时明确返回 not ready。</p>
 */
@RestController
@RequestMapping("/admin/v2/integration")
@Tag(name = "接入中心", description = "电子签名/签章模式与 C 端交付形态的配置状态、缺项自检、入口二维码")
public class IntegrationController {

    private static final Logger log = LoggerFactory.getLogger(IntegrationController.class);

    private final SysParamService paramService;

    public IntegrationController(SysParamService paramService) {
        this.paramService = paramService;
    }

    /** 签名模式状态：模式、服务商、证书别名、是否就绪、缺项与说明。 */
    @GetMapping("/sign/status")
    @Operation(summary = "签名/签章模式状态")
    public R<Map<String, Object>> signStatus() {
        long inst = SysParamService.DEFAULT_INSTITUTION_ID;
        String mode = nz(paramService.get(inst, SysParamService.KEY_SIGN_MODE));
        String provider = nz(paramService.get(inst, SysParamService.KEY_SIGN_PROVIDER));
        String certAlias = nz(paramService.get(inst, SysParamService.KEY_SIGN_CERT_ALIAS));
        List<String> missing = new ArrayList<>();
        String modeText;
        String note;
        switch (mode) {
            case "GM" -> {
                modeText = "国密（SM2/SM3）";
                if (certAlias.isEmpty()) missing.add("sign.cert.alias（国密证书别名）");
                note = "国密签名需在服务端密钥库导入 SM2 证书与私钥；未配置证书时报告按普通 PDF 出单，不附数字签名。";
            }
            case "THIRD" -> {
                modeText = "第三方签章服务商";
                if (provider.isEmpty()) missing.add("sign.provider（服务商名称）");
                note = "第三方签章需服务商提供的接口账号与回调地址；接入前请在服务商侧完成主体认证。";
            }
            default -> {
                modeText = "RSA（SHA-256）";
                if (certAlias.isEmpty()) missing.add("sign.cert.alias（RSA 证书别名）");
                note = "RSA-2048 + SHA-256 自签或 CA 证书，可直接用 iText 的 PDF 数字签名；未配置证书时报告不附签名。";
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("mode", mode);
        out.put("modeText", modeText);
        out.put("provider", provider);
        out.put("certAlias", certAlias);
        out.put("ready", missing.isEmpty());
        out.put("missing", missing);
        out.put("note", note);
        out.put("modes", List.of("GM", "RSA", "THIRD"));
        return R.ok(out);
    }

    /** C 端三形态状态：形态、AppID、对外地址、是否就绪、缺项与入口链接。 */
    @GetMapping("/c/status")
    @Operation(summary = "C 端交付形态状态")
    public R<Map<String, Object>> cStatus() {
        long inst = SysParamService.DEFAULT_INSTITUTION_ID;
        String mode = nz(paramService.get(inst, SysParamService.KEY_CEND_MODE));
        String appid = nz(paramService.get(inst, SysParamService.KEY_CEND_APPID));
        String baseUrl = nz(paramService.get(inst, SysParamService.KEY_CEND_BASE_URL));
        List<String> missing = new ArrayList<>();
        String modeText;
        String note;
        switch (mode) {
            case "MINIAPP" -> {
                modeText = "微信小程序";
                if (appid.isEmpty()) missing.add("c.end.appid（小程序 AppID）");
                note = "小程序需已备案的 AppID 与服务器域名白名单；报告查询页走 wx.login → openid 绑定体检号。";
            }
            case "H5" -> {
                modeText = "独立 H5（扫码/短信链接）";
                if (baseUrl.isEmpty()) missing.add("c.end.base_url（对外地址）");
                note = "独立 H5 无需关注公众号，短信与导检单二维码直接指向该地址，需在网关放行且走 https。";
            }
            default -> {
                modeText = "公众号 H5";
                if (appid.isEmpty()) missing.add("c.end.appid（公众号 AppID）");
                if (baseUrl.isEmpty()) missing.add("c.end.base_url（对外地址）");
                note = "公众号 H5 走网页授权（snsapi_base）绑定体检号，域名需在公众号后台配置为业务域名。";
            }
        }
        String entryUrl = baseUrl.isEmpty() ? "" : stripSlash(baseUrl) + "/c-report.html";
        String reportUrl = baseUrl.isEmpty() ? "" : stripSlash(baseUrl) + "/c-report.html?no=";
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("mode", mode);
        out.put("modeText", modeText);
        out.put("appid", appid);
        out.put("baseUrl", baseUrl);
        out.put("ready", missing.isEmpty());
        out.put("missing", missing);
        out.put("note", note);
        out.put("entryUrl", entryUrl);
        out.put("reportUrl", reportUrl);
        out.put("modes", List.of("MINIAPP", "MP_H5", "H5"));
        return R.ok(out);
    }

    /**
     * C 端入口二维码（base64 PNG，直接给前端 img 用）。
     *
     * @param target entry=入口页；report=报告查询页（需同时传 no）
     * @param no     体检号（target=report 时使用）
     */
    @GetMapping("/c/qrcode")
    @Operation(summary = "C 端入口二维码（base64 PNG）")
    public R<Map<String, Object>> cQrcode(@RequestParam(defaultValue = "entry") String target,
                                          @RequestParam(required = false) String no) {
        long inst = SysParamService.DEFAULT_INSTITUTION_ID;
        String baseUrl = nz(paramService.get(inst, SysParamService.KEY_CEND_BASE_URL));
        if (baseUrl.isEmpty()) return R.fail("40000", "请先在参数中心配置 c.end.base_url（C 端对外地址）");
        String url = "report".equalsIgnoreCase(target)
                ? stripSlash(baseUrl) + "/c-report.html?no=" + nz(no)
                : stripSlash(baseUrl) + "/c-report.html";
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("url", url);
        try {
            out.put("dataUrl", qrDataUrl(url, 260));
        } catch (Exception e) {
            log.warn("[INTEGRATION] 生成 C 端二维码失败: {}", e.getMessage());
            return R.fail("50000", "生成二维码失败：" + e.getMessage());
        }
        return R.ok(out);
    }

    /** 生成二维码 PNG 的 base64 data URL。 */
    private String qrDataUrl(String content, int size) throws Exception {
        Map<EncodeHintType, Object> hints = new LinkedHashMap<>();
        hints.put(EncodeHintType.CHARACTER_SET, "UTF-8");
        hints.put(EncodeHintType.MARGIN, 1);
        BitMatrix matrix = new QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, size, size, hints);
        java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(size, size,
                java.awt.image.BufferedImage.TYPE_INT_RGB);
        for (int x = 0; x < size; x++) {
            for (int y = 0; y < size; y++) {
                img.setRGB(x, y, matrix.get(x, y) ? 0x000000 : 0xFFFFFF);
            }
        }
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        ImageIO.write(img, "png", baos);
        return "data:image/png;base64," + Base64.getEncoder().encodeToString(baos.toByteArray());
    }

    private static String stripSlash(String s) {
        String t = s.trim();
        return t.endsWith("/") ? t.substring(0, t.length() - 1) : t;
    }

    private static String nz(String s) {
        return s == null ? "" : s.trim();
    }
}
