package com.hms.admin.controller;

import com.hms.admin.service.PdfTemplateService;
import com.hms.admin.service.report.PersonalReportDataService;
import com.hms.admin.service.report.ReportDeliveryKit;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 电子报告对外侧（P1-2）：扫码验真页、报告下载、团体批量提取。
 *
 * <p>这些接口挂在 {@code /open/report/**}，面向受检人手机浏览器，不需要登录态，
 * 因此每个入口都按「令牌 + 签名 + 有效期 + 下载次数」四重校验，任何一项不过就返回
 * 一行人话说明并落 {@code report_delivery_log}，绝不静默放行。</p>
 *
 * <p>下载出去的每一份 PDF 都叠「姓名 + 手机尾号」水印与验真二维码，防止截图外传后无法追溯。
 * 团体提取需要「授权码（线下告知经办人）+ 短信验证码（发到经办人手机）」两码合一。</p>
 */
@RestController
@RequestMapping("/open/report")
@Tag(name = "电子报告对外", description = "扫码验真、报告下载、团体批量提取（免登录，令牌校验）")
public class PublicReportController {

    private static final Logger log = LoggerFactory.getLogger(PublicReportController.class);

    private static final String SECRET = "hms-report-delivery-v1";
    private static final DateTimeFormatter DT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final JdbcTemplate jdbc;
    private final PdfTemplateService pdfTemplateService;
    private final PersonalReportDataService personalReportDataService;

    public PublicReportController(JdbcTemplate jdbc,
                                  PdfTemplateService pdfTemplateService,
                                  PersonalReportDataService personalReportDataService) {
        this.jdbc = jdbc;
        this.pdfTemplateService = pdfTemplateService;
        this.personalReportDataService = personalReportDataService;
    }

    // ============================ 单份验真 ============================

    @Operation(summary = "扫码验真页")
    @GetMapping(value = "/v/{token}", produces = MediaType.TEXT_HTML_VALUE + ";charset=UTF-8")
    public ResponseEntity<String> verifyPage(@PathVariable String token, HttpServletRequest request) {
        Check c = check(token);
        if (!c.ok) {
            denyPage(token, c.reason, request);
            return html(resultPage("报告验真", errorBlock(c.reason)), c.httpStatus);
        }
        Map<String, Object> rec = c.rec;
        jdbc.update("UPDATE report_delivery SET verify_count=IFNULL(verify_count,0)+1, last_verify_at=NOW() WHERE id=?",
                rec.get("id"));
        writeLog(rec, "VERIFY", "OK", "扫码验真通过", request);

        String name = str(rec.get("person_name"));
        StringBuilder sb = new StringBuilder();
        sb.append("<div class='card ok'>")
                .append("<div class='badge ok'>验真通过</div>")
                .append("<div class='row'><span>受检人</span><b>").append(esc(maskName(name))).append("</b></div>")
                .append("<div class='row'><span>体检号</span><b>").append(esc(str(rec.get("pe_no")))).append("</b></div>");
        if (!str(rec.get("report_no")).isEmpty()) {
            sb.append("<div class='row'><span>报告编号</span><b>").append(esc(str(rec.get("report_no")))).append("</b></div>");
        }
        sb.append("<div class='row'><span>签发时间</span><b>").append(esc(dt(rec.get("created_at")))).append("</b></div>")
                .append("<div class='row'><span>有效期至</span><b>").append(esc(dt(rec.get("expire_at")))).append("</b></div>")
                .append("<div class='row'><span>剩余下载</span><b>")
                .append(Math.max(0, intOf(rec.get("max_download"), 10) - intOf(rec.get("download_count"), 0)))
                .append(" 次</b></div></div>");

        sb.append("<div class='card'>")
                .append("<div class='tip'>本页说明该报告由本体检中心签发且链接仍在有效期内；")
                .append("报告内容以加密下载件为准，文件带「").append(esc(str(rec.get("watermark"))))
                .append("」水印，可据此追溯外传来源。</div>")
                .append("<a class='btn' href='/open/report/d/").append(esc(token)).append("'>下载报告 PDF</a>")
                .append("<a class='btn ghost' href='/open/report/q/").append(esc(token)).append("'>查看验真二维码</a>")
                .append("</div>");
        return html(resultPage("报告验真", sb.toString()), HttpStatus.OK);
    }

    @Operation(summary = "下载报告 PDF（带水印）")
    @GetMapping("/d/{token}")
    public ResponseEntity<byte[]> download(@PathVariable String token, HttpServletRequest request) {
        Check c = check(token);
        if (!c.ok) {
            denyPage(token, c.reason, request);
            return plainHtml(c.httpStatus, c.reason);
        }
        Map<String, Object> rec = c.rec;
        String no = str(rec.get("pe_no"));
        byte[] pdf;
        try {
            pdf = renderPdf(no, str(rec.get("watermark")), token);
        } catch (Exception e) {
            log.warn("[REPORT-DOWNLOAD] 生成失败 {}: {}", no, e.getMessage());
            writeLog(rec, "DOWNLOAD", "DENY", "报告生成失败：" + e.getMessage(), request);
            return plainHtml(HttpStatus.INTERNAL_SERVER_ERROR, "报告生成失败，请稍后重试或联系体检中心");
        }
        jdbc.update("UPDATE report_delivery SET download_count=IFNULL(download_count,0)+1,"
                + " first_download_at=IFNULL(first_download_at,NOW()), last_download_at=NOW() WHERE id=?", rec.get("id"));
        writeLog(rec, "DOWNLOAD", "OK", "下载报告 PDF（第 " + (intOf(rec.get("download_count"), 0) + 1) + " 次）", request);
        return pdfResponse(pdf, "体检报告_" + str(rec.get("person_name")) + "_" + no + ".pdf");
    }

    @Operation(summary = "验真二维码图片")
    @GetMapping("/q/{token}")
    public ResponseEntity<byte[]> qr(@PathVariable String token, HttpServletRequest request) {
        Check c = check(token);
        if (!c.ok) return ResponseEntity.status(HttpStatus.GONE).build();
        String url = baseUrl(request) + "/open/report/v/" + token;
        return ResponseEntity.ok().contentType(MediaType.IMAGE_PNG)
                .header("Cache-Control", "no-store").body(ReportDeliveryKit.qrPng(url, 320));
    }

    // ============================ 团体提取 ============================

    @Operation(summary = "团体报告提取页")
    @GetMapping(value = "/u/{batchNo}", produces = MediaType.TEXT_HTML_VALUE + ";charset=UTF-8")
    public ResponseEntity<String> unitPage(@PathVariable String batchNo) {
        Map<String, Object> rec = unitBatch(batchNo);
        if (rec == null) return html(resultPage("团体报告提取", errorBlock("批次不存在或已失效")), HttpStatus.NOT_FOUND);
        String state = unitState(rec);
        if (!state.isEmpty()) return html(resultPage("团体报告提取", errorBlock(state)), HttpStatus.GONE);
        String form = "<div class='card'>"
                + "<div class='row'><span>单位</span><b>" + esc(str(rec.get("unit_name"))) + "</b></div>"
                + "<div class='row'><span>有效期至</span><b>" + esc(dt(rec.get("expire_at"))) + "</b></div>"
                + "</div>"
                + "<form class='card' method='post' action='/open/report/u/" + esc(batchNo) + "'>"
                + "<div class='tip'>请输入体检中心提供的授权码，以及发送到经办人手机的验证码。</div>"
                + "<label>授权码</label><input name='unitCode' maxlength='8' autocomplete='off' required>"
                + "<label>短信验证码</label><input name='smsCode' maxlength='8' autocomplete='off' required>"
                + "<button class='btn' type='submit'>提取报告</button>"
                + "</form>";
        return html(resultPage("团体报告提取", form), HttpStatus.OK);
    }

    @Operation(summary = "团体提取校验（提交验证码）")
    @PostMapping(value = "/u/{batchNo}", produces = MediaType.TEXT_HTML_VALUE + ";charset=UTF-8")
    public ResponseEntity<String> unitVerify(@PathVariable String batchNo,
                                             @RequestParam(defaultValue = "") String unitCode,
                                             @RequestParam(defaultValue = "") String smsCode,
                                             HttpServletRequest request) {
        Map<String, Object> rec = unitBatch(batchNo);
        if (rec == null) return html(resultPage("团体报告提取", errorBlock("批次不存在或已失效")), HttpStatus.NOT_FOUND);
        String state = unitState(rec);
        if (!state.isEmpty()) return html(resultPage("团体报告提取", errorBlock(state)), HttpStatus.GONE);

        String expectCode = str(rec.get("unit_code"));
        String expectSms = str(rec.get("sms_code"));
        if (!expectCode.equalsIgnoreCase(unitCode.trim())) {
            writeLog(rec, "UNIT_VERIFY", "DENY", "授权码错误", request);
            return html(resultPage("团体报告提取", errorBlock("授权码不正确，请核对体检中心提供的授权码")), HttpStatus.FORBIDDEN);
        }
        Timestamp smsExpire = ts(rec.get("sms_expire"));
        if (smsExpire == null || smsExpire.before(Timestamp.valueOf(LocalDateTime.now()))) {
            writeLog(rec, "UNIT_VERIFY", "DENY", "短信验证码为空或已过期", request);
            return html(resultPage("团体报告提取", errorBlock("短信验证码已过期，请让体检中心重新下发")), HttpStatus.FORBIDDEN);
        }
        if (!expectSms.equals(smsCode.trim())) {
            writeLog(rec, "UNIT_VERIFY", "DENY", "短信验证码错误", request);
            return html(resultPage("团体报告提取", errorBlock("验证码不正确")), HttpStatus.FORBIDDEN);
        }

        String unitName = str(rec.get("unit_name"));
        List<Map<String, Object>> persons = jdbc.queryForList(
                "SELECT p.pe_no AS peNo, p.name, IFNULL(p.phone,'') AS phone,"
                        + " DATE_FORMAT(p.exam_date,'%Y-%m-%d') AS examDate"
                        + " FROM pe_person p WHERE IFNULL(p.is_deleted,0)=0 AND p.work_unit=?"
                        + " ORDER BY p.person_id DESC LIMIT 300", unitName);
        jdbc.update("UPDATE report_delivery SET verify_count=IFNULL(verify_count,0)+1, last_verify_at=NOW() WHERE id=?",
                rec.get("id"));
        writeLog(rec, "UNIT_VERIFY", "OK", "团体提取校验通过，单位 " + unitName + " 共 " + persons.size() + " 人", request);

        StringBuilder sb = new StringBuilder();
        sb.append("<div class='card ok'><div class='badge ok'>校验通过</div>")
                .append("<div class='row'><span>单位</span><b>").append(esc(unitName)).append("</b></div>")
                .append("<div class='row'><span>可提取</span><b>").append(persons.size()).append(" 份</b></div></div>");
        String allKey = unitKey(batchNo, "ALL", expectCode, expectSms);
        sb.append("<div class='card'><a class='btn' href='/open/report/uz/").append(esc(batchNo))
                .append("?k=").append(esc(allKey)).append("'>打包下载全部（ZIP）</a>")
                .append("<div class='tip'>单份与打包下载都会在文件上叠加「姓名 + 手机尾号」水印。</div></div>");
        sb.append("<div class='card'><table><tr><th>姓名</th><th>体检号</th><th>体检日期</th><th></th></tr>");
        for (Map<String, Object> p : persons) {
            String no = str(p.get("peNo"));
            String k = unitKey(batchNo, no, expectCode, expectSms);
            sb.append("<tr><td>").append(esc(str(p.get("name")))).append("</td><td>")
                    .append(esc(no)).append("</td><td>")
                    .append(esc(str(p.get("examDate")))).append("</td><td>")
                    .append("<a class='link' href='/open/report/ud/").append(esc(batchNo)).append("/")
                    .append(esc(no)).append("?k=").append(esc(k)).append("'>下载</a></td></tr>");
        }
        sb.append("</table></div>");
        return html(resultPage("团体报告提取", sb.toString()), HttpStatus.OK);
    }

    @Operation(summary = "团体单份下载")
    @GetMapping("/ud/{batchNo}/{peNo}")
    public ResponseEntity<byte[]> unitDownloadOne(@PathVariable String batchNo, @PathVariable String peNo,
                                                  @RequestParam(defaultValue = "") String k,
                                                  HttpServletRequest request) {
        Map<String, Object> rec = unitBatch(batchNo);
        if (rec == null) return plainHtml(HttpStatus.NOT_FOUND, "批次不存在或已失效");
        String state = unitState(rec);
        if (!state.isEmpty()) return plainHtml(HttpStatus.GONE, state);
        String expect = unitKey(batchNo, peNo, str(rec.get("unit_code")), str(rec.get("sms_code")));
        if (!expect.equals(k)) {
            writeLog(rec, "DOWNLOAD", "DENY", "团体单份下载签名不符：" + peNo, request);
            return plainHtml(HttpStatus.FORBIDDEN, "下载凭证无效，请重新校验验证码");
        }
        try {
            List<Map<String, Object>> rs = jdbc.queryForList("SELECT p.name, IFNULL(p.phone,'') AS phone FROM pe_person p"
                    + " WHERE p.pe_no=? AND IFNULL(p.is_deleted,0)=0 ORDER BY p.person_id DESC LIMIT 1", peNo);
            String name = rs.isEmpty() ? "" : str(rs.get(0).get("name"));
            String phone = rs.isEmpty() ? "" : str(rs.get(0).get("phone"));
            byte[] pdf = renderPdf(peNo, ReportDeliveryKit.watermarkText(name, phone, peNo), null);
            jdbc.update("UPDATE report_delivery SET download_count=IFNULL(download_count,0)+1,"
                    + " last_download_at=NOW() WHERE id=?", rec.get("id"));
            writeLog(rec, "DOWNLOAD", "OK", "团体单份下载：" + name + " / " + peNo, request);
            return pdfResponse(pdf, "体检报告_" + name + "_" + peNo + ".pdf");
        } catch (Exception e) {
            log.warn("[REPORT-DOWNLOAD] 团体单份生成失败 {}: {}", peNo, e.getMessage());
            writeLog(rec, "DOWNLOAD", "DENY", "生成失败：" + e.getMessage(), request);
            return plainHtml(HttpStatus.INTERNAL_SERVER_ERROR, "报告生成失败，请稍后重试");
        }
    }

    @Operation(summary = "团体打包下载 ZIP")
    @GetMapping("/uz/{batchNo}")
    public ResponseEntity<byte[]> unitDownloadZip(@PathVariable String batchNo,
                                                  @RequestParam(defaultValue = "") String k,
                                                  HttpServletRequest request) {
        Map<String, Object> rec = unitBatch(batchNo);
        if (rec == null) return plainHtml(HttpStatus.NOT_FOUND, "批次不存在或已失效");
        String state = unitState(rec);
        if (!state.isEmpty()) return plainHtml(HttpStatus.GONE, state);
        String expect = unitKey(batchNo, "ALL", str(rec.get("unit_code")), str(rec.get("sms_code")));
        if (!expect.equals(k)) {
            writeLog(rec, "DOWNLOAD", "DENY", "团体打包下载签名不符", request);
            return plainHtml(HttpStatus.FORBIDDEN, "下载凭证无效，请重新校验验证码");
        }
        String unitName = str(rec.get("unit_name"));
        List<Map<String, Object>> persons = jdbc.queryForList(
                "SELECT p.pe_no AS peNo, p.name, IFNULL(p.phone,'') AS phone FROM pe_person p"
                        + " WHERE IFNULL(p.is_deleted,0)=0 AND p.work_unit=? ORDER BY p.person_id DESC LIMIT 100", unitName);
        if (persons.isEmpty()) return plainHtml(HttpStatus.NOT_FOUND, "该单位暂无可交付报告");
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            ZipOutputStream zip = new ZipOutputStream(bos, StandardCharsets.UTF_8);
            int ok = 0, fail = 0;
            Set<String> used = new HashSet<>();
            for (Map<String, Object> p : persons) {
                String no = str(p.get("peNo"));
                String name = str(p.get("name"));
                try {
                    byte[] pdf = renderPdf(no, ReportDeliveryKit.watermarkText(name, str(p.get("phone")), no), null);
                    String entryName = "体检报告_" + (name.isEmpty() ? no : name) + "_" + no + ".pdf";
                    if (!used.add(entryName)) entryName = "体检报告_" + no + "_" + used.size() + ".pdf";
                    zip.putNextEntry(new ZipEntry(entryName));
                    zip.write(pdf);
                    zip.closeEntry();
                    ok++;
                } catch (Exception e) {
                    fail++;
                    log.warn("[REPORT-DOWNLOAD] 打包跳过 {}: {}", no, e.getMessage());
                }
            }
            zip.finish();
            zip.close();
            jdbc.update("UPDATE report_delivery SET download_count=IFNULL(download_count,0)+1,"
                    + " last_download_at=NOW() WHERE id=?", rec.get("id"));
            writeLog(rec, "DOWNLOAD", "OK", "团体打包下载：成功 " + ok + " 份，失败 " + fail + " 份", request);
            String fileName = "体检报告_" + (unitName.isEmpty() ? batchNo : unitName) + "_" + ok + "份.zip";
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.parseMediaType("application/zip"));
            headers.setContentLength(bos.size());
            headers.setContentDisposition(ContentDisposition.attachment()
                    .filename(fileName, StandardCharsets.UTF_8).build());
            headers.add("Cache-Control", "no-store");
            return new ResponseEntity<>(bos.toByteArray(), headers, HttpStatus.OK);
        } catch (Exception e) {
            log.warn("[REPORT-DOWNLOAD] 打包失败 {}: {}", batchNo, e.getMessage());
            return plainHtml(HttpStatus.INTERNAL_SERVER_ERROR, "打包失败，请稍后重试或单份下载");
        }
    }

    // ============================ 校验与渲染 ============================

    private static final class Check {
        boolean ok;
        String reason;
        Map<String, Object> rec;
        HttpStatus httpStatus = HttpStatus.GONE;
    }

    /** 单份令牌校验：存在性 → 作废 → 有效期 → 签名 → 下载次数。 */
    private Check check(String token) {
        Check c = new Check();
        List<Map<String, Object>> rs = jdbc.queryForList("SELECT * FROM report_delivery WHERE token=? LIMIT 1", token);
        if (rs.isEmpty()) {
            c.reason = "链接不存在，可能已被撤回或输错";
            c.httpStatus = HttpStatus.NOT_FOUND;
            return c;
        }
        Map<String, Object> rec = rs.get(0);
        c.rec = rec;
        if (intOf(rec.get("status"), 1) == 3) { c.reason = "该报告链接已被体检中心作废"; return c; }
        Timestamp expire = ts(rec.get("expire_at"));
        if (expire != null && expire.before(Timestamp.valueOf(LocalDateTime.now()))) {
            c.reason = "链接已过期（有效期至 " + dt(rec.get("expire_at")) + "），请联系体检中心重新获取";
            return c;
        }
        String expect = ReportDeliveryKit.sign(str(rec.get("pe_no")), str(rec.get("report_no")),
                dt(rec.get("expire_at")), SECRET);
        if (!expect.equals(str(rec.get("token_hash")))) {
            c.reason = "签名校验不通过，该链接信息已被篡改，已拒绝访问";
            c.httpStatus = HttpStatus.FORBIDDEN;
            return c;
        }
        if (intOf(rec.get("download_count"), 0) >= intOf(rec.get("max_download"), 10)) {
            c.reason = "下载次数已用尽（上限 " + intOf(rec.get("max_download"), 10) + " 次），请联系体检中心";
            c.httpStatus = HttpStatus.FORBIDDEN;
            return c;
        }
        c.ok = true;
        return c;
    }

    private Map<String, Object> unitBatch(String batchNo) {
        List<Map<String, Object>> rs = jdbc.queryForList(
                "SELECT * FROM report_delivery WHERE batch_no=? AND target_type='UNIT' ORDER BY id DESC LIMIT 1", batchNo);
        return rs.isEmpty() ? null : rs.get(0);
    }

    /** 团体批次整体状态：作废 / 过期 返回人话，正常返回空串。 */
    private String unitState(Map<String, Object> rec) {
        if (intOf(rec.get("status"), 1) == 3) return "该批次已被体检中心作废";
        Timestamp expire = ts(rec.get("expire_at"));
        if (expire != null && expire.before(Timestamp.valueOf(LocalDateTime.now()))) {
            return "批次已过期（有效期至 " + dt(rec.get("expire_at")) + "），请联系体检中心重新生成";
        }
        return "";
    }

    private String unitKey(String batchNo, String peNo, String unitCode, String smsCode) {
        return ReportDeliveryKit.sign(batchNo, peNo, unitCode, smsCode).substring(0, 32);
    }

    /** 渲染对外报告：内部版 PDF + 水印 +（可选）验真二维码。 */
    private byte[] renderPdf(String no, String watermark, String token) throws Exception {
        Map<String, Object> body;
        try {
            body = personalReportDataService.build(no);
        } catch (Exception e) {
            log.warn("[REPORT-DOWNLOAD] 报告数据装配失败 {}，退回基础信息: {}", no, e.getMessage());
            body = new HashMap<>();
        }
        List<Map<String, Object>> ps = jdbc.queryForList("SELECT p.pe_no, p.name,"
                + " CASE p.sex_flag WHEN '2' THEN '女' ELSE '男' END AS sex, p.age, IFNULL(p.work_unit,'') AS unit,"
                + " DATE_FORMAT(p.exam_date,'%Y-%m-%d') AS examDate FROM pe_person p"
                + " WHERE p.pe_no=? AND IFNULL(p.is_deleted,0)=0 ORDER BY p.person_id DESC LIMIT 1", no);
        Map<String, Object> p = ps.isEmpty() ? new HashMap<>() : ps.get(0);
        body.putIfAbsent("type", "PERSONAL_REPORT_YZ");
        if (str(body.get("visitNo")).isEmpty()) body.put("visitNo", no);
        if (str(body.get("name")).isEmpty()) body.put("name", str(p.get("name")));
        if (str(body.get("sexText")).isEmpty()) body.put("sexText", str(p.get("sex")));
        if (str(body.get("age")).isEmpty()) body.put("age", str(p.get("age")));
        if (str(body.get("examDate")).isEmpty()) body.put("examDate", str(p.get("examDate")));
        if (str(body.get("companyName")).isEmpty()) body.put("companyName", str(p.get("unit")));
        byte[] pdf = pdfTemplateService.render("个人报告-榆中版", body);
        byte[] qr = token == null ? null : ReportDeliveryKit.qrPng(baseUrl(null) + "/open/report/v/" + token, 240);
        return ReportDeliveryKit.stamp(pdf, watermark, qr, qr == null ? null : "扫码验真");
    }

    private ResponseEntity<byte[]> pdfResponse(byte[] pdf, String fileName) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_PDF);
        headers.setContentLength(pdf.length);
        headers.setContentDisposition(ContentDisposition.attachment().filename(fileName, StandardCharsets.UTF_8).build());
        headers.add("X-Content-Type-Options", "nosniff");
        headers.add("Cache-Control", "no-store");
        return new ResponseEntity<>(pdf, headers, HttpStatus.OK);
    }

    private ResponseEntity<byte[]> plainHtml(HttpStatus status, String message) {
        return ResponseEntity.status(status)
                .contentType(MediaType.parseMediaType("text/html;charset=UTF-8"))
                .body(resultPage("无法访问", errorBlock(message)).getBytes(StandardCharsets.UTF_8));
    }

    private void writeLog(Map<String, Object> rec, String action, String result, String detail, HttpServletRequest request) {
        try {
            String ip = "";
            String ua = "";
            if (request != null) {
                String h = request.getHeader("X-Forwarded-For");
                ip = h != null && !h.isBlank() ? h.split(",")[0].trim() : request.getRemoteAddr();
                String u = request.getHeader("User-Agent");
                ua = u == null ? "" : (u.length() > 240 ? u.substring(0, 240) : u);
            }
            jdbc.update("INSERT INTO report_delivery_log (delivery_id, batch_no, pe_no, token, action, result, detail, ip, user_agent)"
                            + " VALUES (?,?,?,?,?,?,?,?,?)",
                    rec.get("id"), str(rec.get("batch_no")), str(rec.get("pe_no")), str(rec.get("token")),
                    action, result, detail != null && detail.length() > 450 ? detail.substring(0, 450) : detail, ip, ua);
        } catch (Exception e) {
            log.warn("[REPORT-DOWNLOAD] 日志写入失败: {}", e.getMessage());
        }
    }

    private void denyPage(String token, String reason, HttpServletRequest request) {
        try {
            List<Map<String, Object>> rs = jdbc.queryForList("SELECT * FROM report_delivery WHERE token=? LIMIT 1", token);
            if (!rs.isEmpty()) {
                jdbc.update("INSERT INTO report_delivery_log (delivery_id, token, action, result, detail, ip)"
                                + " VALUES (?,?,?,?,?,?)",
                        rs.get(0).get("id"), token, "VIEW", "DENY",
                        reason.length() > 450 ? reason.substring(0, 450) : reason,
                        request == null ? "" : request.getRemoteAddr());
            }
        } catch (Exception ignore) { }
    }

    private String baseUrl(HttpServletRequest request) {
        try {
            List<Map<String, Object>> rs = jdbc.queryForList(
                    "SELECT param_value FROM sys_param WHERE param_key='report.delivery.base_url' AND is_deleted=0 LIMIT 1");
            if (!rs.isEmpty() && !str(rs.get(0).get("param_value")).isEmpty()) {
                return str(rs.get(0).get("param_value")).replaceAll("/+$", "");
            }
        } catch (Exception ignore) { }
        if (request == null) return "http://localhost:8079";
        String scheme = request.getScheme();
        int port = request.getServerPort();
        boolean defaultPort = ("http".equals(scheme) && port == 80) || ("https".equals(scheme) && port == 443);
        return scheme + "://" + request.getServerName() + (defaultPort ? "" : ":" + port);
    }

    // ============================ HTML ============================

    private ResponseEntity<String> html(String body, HttpStatus status) {
        return ResponseEntity.status(status)
                .contentType(MediaType.parseMediaType("text/html;charset=UTF-8"))
                .header("X-Content-Type-Options", "nosniff")
                .header("Cache-Control", "no-store")
                .body(body);
    }

    /** 手机优先的极简页面：不引任何外部资源，弱网也能打开。 */
    private String resultPage(String title, String content) {
        return "<!doctype html><html lang='zh-CN'><head><meta charset='utf-8'>"
                + "<meta name='viewport' content='width=device-width,initial-scale=1'>"
                + "<title>" + esc(title) + "</title><style>"
                + ":root{--teal:#0f766e;--line:#e5e7eb;--muted:#6b7280}"
                + "*{box-sizing:border-box}"
                + "body{margin:0 auto;padding:20px 16px 40px;background:#f6f7f8;color:#111827;max-width:640px;"
                + "font:15px/1.65 -apple-system,BlinkMacSystemFont,'Segoe UI',system-ui,sans-serif}"
                + "h1{font-size:17px;margin:6px 0 16px;font-weight:600}"
                + ".card{background:#fff;border:1px solid var(--line);border-radius:12px;padding:16px;margin-bottom:14px}"
                + ".row{display:flex;justify-content:space-between;gap:12px;padding:7px 0;border-bottom:1px dashed #f0f1f3;font-size:14px}"
                + ".row:last-child{border-bottom:none}.row span{color:var(--muted)}.row b{font-weight:600;text-align:right;word-break:break-all}"
                + ".badge{display:inline-block;font-size:12px;padding:2px 10px;border-radius:999px;margin-bottom:10px}"
                + ".badge.ok{background:#e6f5f1;color:#0f766e}"
                + ".card.ok{border-color:#cfe9e3}"
                + ".tip{color:var(--muted);font-size:13px;line-height:1.7;margin:6px 0 12px}"
                + ".err{color:#b91c1c;font-size:14px;line-height:1.8}"
                + ".btn{display:block;text-align:center;background:var(--teal);color:#fff;text-decoration:none;"
                + "padding:12px;border-radius:10px;font-size:15px;font-weight:600;margin-top:10px;border:none;width:100%}"
                + ".btn.ghost{background:#fff;color:var(--teal);border:1px solid var(--teal)}"
                + "label{display:block;font-size:13px;color:var(--muted);margin:12px 0 6px}"
                + "input{width:100%;height:44px;border:1px solid var(--line);border-radius:10px;padding:0 12px;font-size:16px;letter-spacing:2px}"
                + "table{width:100%;border-collapse:collapse;font-size:14px}"
                + "th{text-align:left;color:var(--muted);font-weight:500;font-size:12px;padding:6px 4px;border-bottom:1px solid var(--line)}"
                + "td{padding:9px 4px;border-bottom:1px solid #f4f5f6}"
                + ".link{color:var(--teal);text-decoration:none;font-weight:600}"
                + "footer{color:#9ca3af;font-size:12px;text-align:center;margin-top:22px}"
                + "</style></head><body><h1>" + esc(title) + "</h1>" + content
                + "<footer>体检中心电子报告服务 · 报告仅限本人查阅</footer></body></html>";
    }

    private String errorBlock(String reason) {
        return "<div class='card'><div class='badge' style='background:#fdeaea;color:#b91c1c'>校验未通过</div>"
                + "<div class='err'>" + esc(reason) + "</div></div>";
    }

    private static String maskName(String name) {
        String n = name == null ? "" : name.trim();
        if (n.length() <= 1) return n;
        if (n.length() == 2) return n.charAt(0) + "*";
        return n.charAt(0) + "*".repeat(n.length() - 2) + n.charAt(n.length() - 1);
    }

    /** Timestamp → 统一展示串；已经是字符串的原样返回（DATE_FORMAT 结果）。 */
    private static String dt(Object o) {
        if (o == null) return "";
        if (o instanceof Timestamp ts) return ts.toLocalDateTime().format(DT);
        if (o instanceof LocalDateTime ldt) return ldt.format(DT);
        return String.valueOf(o);
    }

    private static Timestamp ts(Object o) {
        if (o == null) return null;
        if (o instanceof Timestamp ts) return ts;
        if (o instanceof LocalDateTime ldt) return Timestamp.valueOf(ldt);
        try { return Timestamp.valueOf(String.valueOf(o)); } catch (Exception e) { return null; }
    }

    private static String esc(String v) {
        if (v == null) return "";
        return v.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&#39;");
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }

    private static int intOf(Object o, int def) {
        if (o == null) return def;
        try { return Integer.parseInt(String.valueOf(o).trim()); } catch (Exception e) { return def; }
    }
}
