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
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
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
    private final com.hms.admin.service.sign.SignService signService;
    private final com.hms.admin.service.PdfTemplateService pdfTemplateService;
    private final com.hms.admin.service.report.PersonalReportDataService personalReportDataService;
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;

    public IntegrationController(SysParamService paramService,
                                 com.hms.admin.service.sign.SignService signService,
                                 com.hms.admin.service.PdfTemplateService pdfTemplateService,
                                 com.hms.admin.service.report.PersonalReportDataService personalReportDataService,
                                 org.springframework.jdbc.core.JdbcTemplate jdbc) {
        this.paramService = paramService;
        this.signService = signService;
        this.pdfTemplateService = pdfTemplateService;
        this.personalReportDataService = personalReportDataService;
        this.jdbc = jdbc;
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
                // RSA 走 iText 数字签名：自签证书由 SignService 首次使用时自动生成，能生成即视为就绪
                Map<String, Object> ci = signService.certInfo();
                boolean certReady = Boolean.TRUE.equals(ci.get("ready"));
                if (!certReady) {
                    missing.add("可用的签名证书（" + String.valueOf(ci.getOrDefault("message", "密钥库不可用")) + "）");
                    note = "未能读取或生成签名证书，报告暂不附数字签名；请检查密钥库目录（默认 <工作目录>/_sign）是否可写。";
                } else {
                    boolean self = Boolean.TRUE.equals(ci.get("selfSigned"));
                    if (self) {
                        note = "已使用自签证书（RSA-2048 / SHA-256）可直接对报告 PDF 签名；自签仅适合内部测试，正式对外请替换为 CA 签发证书。";
                    } else {
                        note = "已使用 CA 签发证书（RSA / SHA-256）对报告 PDF 签名。";
                    }
                }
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

    /** 证书信息：密钥库路径、别名、主体、有效期、是否自签、是否就绪。 */
    @GetMapping("/sign/cert")
    @Operation(summary = "签名证书信息")
    public R<Map<String, Object>> signCert() {
        Map<String, Object> info = signService.certInfo();
        info.put("mode", signService.mode());
        return R.ok(info);
    }

    /** 生成带数字签名的报告 PDF（按 sign.mode 决定是否可签）。 */
    @GetMapping("/sign/report")
    @Operation(summary = "生成已签名报告 PDF")
    public ResponseEntity<byte[]> signReport(@RequestParam String no,
                                             @RequestParam(defaultValue = "true") boolean inline) {
        byte[] pdf;
        try {
            pdf = buildReportPdf(no);
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .header("X-Error-Message", "未找到体检号：" + no).build();
        }
        Map<String, Object> r = signService.signPdf(pdf);
        if (!Boolean.TRUE.equals(r.get("ok"))) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .header("X-Error-Message", String.valueOf(r.get("message"))).build();
        }
        byte[] signed = (byte[]) r.get("pdf");
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_PDF);
        headers.setContentLength(signed.length);
        String fileName = "体检报告_" + no + "_已签名.pdf";
        headers.setContentDisposition((inline ? ContentDisposition.inline() : ContentDisposition.attachment())
                .filename(fileName, java.nio.charset.StandardCharsets.UTF_8).build());
        headers.add("X-Content-Type-Options", "nosniff");
        return new ResponseEntity<>(signed, headers, HttpStatus.OK);
    }

    /** 验签：对同一体检号生成并验签，返回签名域、算法、签署者与完整性。 */
    @GetMapping("/sign/verify")
    @Operation(summary = "报告签名校验")
    public R<Map<String, Object>> signVerify(@RequestParam String no,
                                             @RequestParam(defaultValue = "false") boolean unsigned) {
        byte[] pdf;
        try {
            pdf = buildReportPdf(no);
        } catch (Exception e) {
            return R.fail("40400", "未找到体检号：" + no);
        }
        if (unsigned) return R.ok(signService.verify(pdf));
        Map<String, Object> signedRes = signService.signPdf(pdf);
        if (!Boolean.TRUE.equals(signedRes.get("ok"))) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("ok", false);
            out.put("message", String.valueOf(signedRes.get("message")));
            return R.ok(out);
        }
        return R.ok(signService.verify((byte[]) signedRes.get("pdf")));
    }

    /** 组装报告 PDF 字节（与报告发放页同一套版式与数据）。 */
    private byte[] buildReportPdf(String no) throws Exception {
        List<Map<String, Object>> ps = jdbc.queryForList("SELECT pe_no AS no, name, "
                + "CASE sex_flag WHEN '2' THEN '女' ELSE '男' END AS sex, age, "
                + "IFNULL(work_unit,'') AS unit, DATE_FORMAT(exam_date,'%Y-%m-%d') AS examDate "
                + "FROM pe_person WHERE pe_no=? AND IFNULL(is_deleted,0)=0 ORDER BY person_id DESC LIMIT 1", no);
        if (ps.isEmpty()) throw new IllegalStateException("no person: " + no);
        Map<String, Object> p = ps.get(0);
        Map<String, Object> body;
        try {
            body = personalReportDataService.build(no);
        } catch (Exception e) {
            body = new LinkedHashMap<>();
        }
        body.put("type", "PERSONAL_REPORT_YZ");
        if (nz((String) body.get("visitNo")).isEmpty()) body.put("visitNo", nz((String) p.get("no")));
        if (nz((String) body.get("name")).isEmpty()) body.put("name", nz((String) p.get("name")));
        if (nz((String) body.get("sexText")).isEmpty()) body.put("sexText", nz((String) p.get("sex")));
        if (nz((String) body.get("examDate")).isEmpty()) body.put("examDate", nz((String) p.get("examDate")));
        return pdfTemplateService.render("个人报告-榆中版", body);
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
