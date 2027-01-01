package com.hms.admin.controller;

import com.hms.admin.service.PdfTemplateService;
import com.hms.admin.service.report.PersonalReportDataService;
import com.hms.common.core.R;
import com.hms.admin.service.report.ReportDeliveryKit;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.PostConstruct;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * 电子报告对外交付（P1-2）内部管理端：签发验真链接、二维码、微信/短信推送、团体批量授权、作废与交付日志。
 *
 * <p>对外侧（扫码验真、下载、团体提取）在 {@link PublicReportController}，两者共用
 * {@link ReportDeliveryKit} 的签名与水印算法，保证「签出去」与「验回来」同一口径。</p>
 *
 * <p><b>安全口径</b>：链接只暴露 32 位十六进制随机令牌；库里另存
 * {@code sha256(体检号|报告号|有效期|密钥)} 签名，验真时重算比对，任何字段被改即判签名不符。
 * 有效期默认 7 天、下载次数默认 10 次，超限 / 过期 / 作废一律拒绝并落日志。</p>
 *
 * <p><b>不伪造成功</b>：微信 / 短信推送沿用 P1-1 消息中心的可插拔网关，服务商未接入时
 * 如实返回失败原因并写 {@code push_status=FAIL}，不假装已送达。</p>
 */
@RestController
@RequestMapping("/admin/v2/report-delivery")
@Tag(name = "电子报告交付", description = "验真链接签发、二维码、推送、团体批量授权、作废与交付日志")
public class ReportDeliveryController {

    private static final Logger log = LoggerFactory.getLogger(ReportDeliveryController.class);

    public static final int ST_VALID = 1;
    public static final int ST_EXPIRED = 2;
    public static final int ST_REVOKED = 3;

    /** 签名密钥：与体检号/报告号/有效期一起参与 sha256，防止台账被改后仍能验真通过。 */
    private static final String SECRET = "hms-report-delivery-v1";

    private static final DateTimeFormatter DT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final DateTimeFormatter D8 = DateTimeFormatter.ofPattern("yyyy-MM-dd");

    private final JdbcTemplate jdbc;
    private final PdfTemplateService pdfTemplateService;
    private final PersonalReportDataService personalReportDataService;
    private final MessageCenterController messageCenterController;

    public ReportDeliveryController(JdbcTemplate jdbc,
                                    PdfTemplateService pdfTemplateService,
                                    PersonalReportDataService personalReportDataService,
                                    MessageCenterController messageCenterController) {
        this.jdbc = jdbc;
        this.pdfTemplateService = pdfTemplateService;
        this.personalReportDataService = personalReportDataService;
        this.messageCenterController = messageCenterController;
    }

    // ============================ 自举 ============================

    @PostConstruct
    public void bootstrap() {
        try {
            ClassPathResource res = new ClassPathResource("report-delivery-upgrade.sql");
            String text = new String(res.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            int ok = 0, total = 0;
            for (String st : text.split(";")) {
                String s = st.replaceAll("(?m)^\\s*--.*$", "").trim();
                if (s.isEmpty()) continue;
                total++;
                try { jdbc.execute(s); ok++; } catch (Exception e) { log.warn("[REPORT-DDL] 跳过: {}", e.getMessage()); }
            }
            log.info("[REPORT-DDL] 电子报告交付表就绪，执行 {}/{} 条语句", ok, total);
        } catch (Exception e) {
            log.warn("[REPORT-DDL] 自举失败（可手动执行 sql/report-delivery.sql）: {}", e.getMessage());
        }
    }

    // ============================ KPI ============================

    @Operation(summary = "交付概览")
    @GetMapping("/summary")
    public R<Map<String, Object>> summary() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("valid", num("SELECT COUNT(*) FROM report_delivery WHERE status=1 AND (expire_at IS NULL OR expire_at>NOW())"));
        out.put("todayIssue", num("SELECT COUNT(*) FROM report_delivery WHERE DATE(created_at)=CURDATE()"));
        out.put("downloadTotal", num("SELECT IFNULL(SUM(download_count),0) FROM report_delivery"));
        out.put("expireSoon", num("SELECT COUNT(*) FROM report_delivery WHERE status=1 AND expire_at BETWEEN NOW() AND DATE_ADD(NOW(), INTERVAL 7 DAY)"));
        out.put("expired", num("SELECT COUNT(*) FROM report_delivery WHERE status=1 AND expire_at IS NOT NULL AND expire_at<=NOW()"));
        out.put("revoked", num("SELECT COUNT(*) FROM report_delivery WHERE status=3"));
        out.put("unitBatch", num("SELECT COUNT(DISTINCT batch_no) FROM report_delivery WHERE target_type='UNIT'"));
        out.put("verifyTotal", num("SELECT IFNULL(SUM(verify_count),0) FROM report_delivery"));
        out.put("pushed", num("SELECT COUNT(*) FROM report_delivery WHERE push_status='SENT'"));
        out.put("pushFail", num("SELECT COUNT(*) FROM report_delivery WHERE push_status='FAIL'"));
        // 近 7 天签发趋势，前端直接画柱
        List<Map<String, Object>> trend = new ArrayList<>();
        for (int i = 6; i >= 0; i--) {
            LocalDate d = LocalDate.now().minusDays(i);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("date", d.format(D8).substring(5));
            row.put("issue", num("SELECT COUNT(*) FROM report_delivery WHERE DATE(created_at)=?", java.sql.Date.valueOf(d)));
            row.put("download", num("SELECT COUNT(*) FROM report_delivery_log WHERE action='DOWNLOAD' AND result='OK' AND DATE(created_at)=?",
                    java.sql.Date.valueOf(d)));
            trend.add(row);
        }
        out.put("trend", trend);
        return R.ok(out);
    }

    // ============================ 台账 ============================

    @Operation(summary = "交付台账分页")
    @GetMapping("/list")
    public R<Map<String, Object>> list(@RequestParam(defaultValue = "") String keyword,
                                      @RequestParam(defaultValue = "") String status,
                                      @RequestParam(defaultValue = "") String deliveryType,
                                      @RequestParam(defaultValue = "") String targetType,
                                      @RequestParam(defaultValue = "") String start,
                                      @RequestParam(defaultValue = "") String end,
                                      @RequestParam(defaultValue = "1") int page,
                                      @RequestParam(defaultValue = "20") int size) {
        StringBuilder where = new StringBuilder(" WHERE 1=1");
        List<Object> args = new ArrayList<>();
        String kw = keyword.trim();
        if (!kw.isEmpty()) {
            where.append(" AND (pe_no LIKE ? OR person_name LIKE ? OR phone LIKE ? OR unit_name LIKE ? OR batch_no LIKE ?)");
            for (int i = 0; i < 5; i++) args.add("%" + kw + "%");
        }
        if (!status.isEmpty()) {
            if ("2".equals(status)) where.append(" AND status=1 AND expire_at IS NOT NULL AND expire_at<=NOW()");
            else if ("1".equals(status)) where.append(" AND status=1 AND (expire_at IS NULL OR expire_at>NOW())");
            else where.append(" AND status=").append(Integer.parseInt(status));
        }
        if (!deliveryType.isEmpty()) { where.append(" AND delivery_type=?"); args.add(deliveryType); }
        if (!targetType.isEmpty()) { where.append(" AND target_type=?"); args.add(targetType); }
        if (!start.isEmpty()) { where.append(" AND created_at>=?"); args.add(start + " 00:00:00"); }
        if (!end.isEmpty()) { where.append(" AND created_at<=?"); args.add(end + " 23:59:59"); }

        Integer total = jdbc.queryForObject("SELECT COUNT(*) FROM report_delivery" + where, Integer.class, args.toArray());
        int p = Math.max(page, 1), sz = Math.min(Math.max(size, 1), 200);
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(sz);
        pageArgs.add((p - 1) * sz);
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, batch_no AS batchNo, target_type AS targetType, pe_no AS peNo, report_no AS reportNo,"
                        + " person_name AS personName, phone, unit_name AS unitName, delivery_type AS deliveryType,"
                        + " token, CASE WHEN status=3 THEN 3 WHEN expire_at IS NOT NULL AND expire_at<=NOW() THEN 2 ELSE status END AS status,"
                        + " DATE_FORMAT(expire_at,'%Y-%m-%d %H:%i') AS expireAt, max_download AS maxDownload,"
                        + " download_count AS downloadCount, verify_count AS verifyCount,"
                        + " unit_code AS unitCode, push_status AS pushStatus, push_reason AS pushReason, watermark, remark,"
                        + " created_by AS createdBy, DATE_FORMAT(created_at,'%Y-%m-%d %H:%i') AS createdAt,"
                        + " CASE WHEN status=3 THEN '已作废' WHEN expire_at IS NOT NULL AND expire_at<=NOW() THEN '已过期' ELSE '有效' END AS statusText"
                        + " FROM report_delivery" + where + " ORDER BY id DESC LIMIT ? OFFSET ?", pageArgs.toArray());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("list", rows);
        out.put("total", total == null ? 0 : total);
        out.put("page", p);
        out.put("size", sz);
        return R.ok(out);
    }

    @Operation(summary = "交付详情（含时间线）")
    @GetMapping("/detail/{id}")
    public R<Map<String, Object>> detail(@PathVariable long id) {
        Map<String, Object> rec = one("SELECT * FROM report_delivery WHERE id=?", id);
        if (rec == null) return R.fail("40400", "交付记录不存在：" + id);
        Map<String, Object> out = new LinkedHashMap<>(rec);
        out.put("logs", jdbc.queryForList("SELECT action, result, detail, ip, user_agent AS userAgent,"
                + " DATE_FORMAT(created_at,'%Y-%m-%d %H:%i:%s') AS createdAt"
                + " FROM report_delivery_log WHERE delivery_id=? ORDER BY id DESC LIMIT 50", id));
        return R.ok(out);
    }

    @Operation(summary = "交付日志分页")
    @GetMapping("/log/list")
    public R<Map<String, Object>> logList(@RequestParam(defaultValue = "") String keyword,
                                         @RequestParam(defaultValue = "") String action,
                                         @RequestParam(defaultValue = "1") int page,
                                         @RequestParam(defaultValue = "20") int size) {
        StringBuilder where = new StringBuilder(" WHERE 1=1");
        List<Object> args = new ArrayList<>();
        if (!keyword.isBlank()) {
            where.append(" AND (pe_no LIKE ? OR batch_no LIKE ? OR detail LIKE ?)");
            for (int i = 0; i < 3; i++) args.add("%" + keyword.trim() + "%");
        }
        if (!action.isBlank()) { where.append(" AND action=?"); args.add(action); }
        Integer total = jdbc.queryForObject("SELECT COUNT(*) FROM report_delivery_log" + where, Integer.class, args.toArray());
        int p = Math.max(page, 1), sz = Math.min(Math.max(size, 1), 200);
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(sz);
        pageArgs.add((p - 1) * sz);
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, delivery_id AS deliveryId, batch_no AS batchNo, pe_no AS peNo, action, result, detail, ip,"
                        + " DATE_FORMAT(created_at,'%Y-%m-%d %H:%i:%s') AS createdAt"
                        + " FROM report_delivery_log" + where + " ORDER BY id DESC LIMIT ? OFFSET ?", pageArgs.toArray());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("list", rows);
        out.put("total", total == null ? 0 : total);
        return R.ok(out);
    }

    // ============================ 签发 ============================

    /** 签发单份 / 多份验真链接；已存在有效记录且未强制重签时直接复用，避免同一人满屏重复链接。 */
    @Operation(summary = "签发报告验真链接")
    @PostMapping("/issue")
    public R<Map<String, Object>> issue(@RequestBody Map<String, Object> req, HttpServletRequest request) {
        List<String> nos = new ArrayList<>();
        Object raw = req.get("nos");
        if (raw instanceof List<?> l) for (Object o : l) if (o != null) nos.add(String.valueOf(o).trim());
        String single = str(req.get("no"));
        if (!single.isEmpty() && !nos.contains(single)) nos.add(single);
        nos.removeIf(String::isEmpty);
        if (nos.isEmpty()) return R.fail("40000", "请选择要交付的体检号");

        int expireDays = intOf(req.get("expireDays"), 7);
        if (expireDays <= 0 || expireDays > 365) expireDays = 7;
        int maxDownload = intOf(req.get("maxDownload"), 10);
        if (maxDownload <= 0) maxDownload = 10;
        boolean force = bool(req.get("force"));
        String phoneOverride = str(req.get("phone"));
        String remark = str(req.get("remark"));
        String operator = str(req.get("sendBy"));
        String base = baseUrl(request);

        String batchNo = "B" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMddHHmmss"))
                + ReportDeliveryKit.newCode(2);
        List<Map<String, Object>> issued = new ArrayList<>();
        List<String> skipped = new ArrayList<>();

        for (String no : nos) {
            Map<String, Object> person = one("SELECT p.pe_no AS peNo, p.name, IFNULL(p.phone,'') AS phone,"
                    + " IFNULL(p.work_unit,'') AS unit, DATE_FORMAT(IFNULL(p.exam_date, p.register_date),'%Y-%m-%d') AS examDate"
                    + " FROM pe_person p WHERE p.pe_no=? AND IFNULL(p.is_deleted,0)=0 ORDER BY p.person_id DESC LIMIT 1", no);
            if (person == null) { skipped.add(no + "（未找到受检人）"); continue; }
            String phone = phoneOverride.isEmpty() ? str(person.get("phone")) : phoneOverride;
            if (phone.isEmpty()) { skipped.add(no + "（缺手机号，无法对外交付）"); continue; }

            Map<String, Object> exist = one("SELECT * FROM report_delivery WHERE pe_no=? AND status=1"
                    + " AND (expire_at IS NULL OR expire_at>NOW()) AND target_type='PERSON' ORDER BY id DESC LIMIT 1", no);
            if (exist != null && !force) {
                issued.add(view(exist, base, true));
                continue;
            }
            String reportNo = reportNoOf(no);
            LocalDateTime expire = LocalDateTime.now().plusDays(expireDays);
            String expireStr = expire.format(DT);
            String token = ReportDeliveryKit.newToken();
            String hash = ReportDeliveryKit.sign(no, reportNo, expireStr, SECRET);
            String watermark = ReportDeliveryKit.watermarkText(str(person.get("name")), phone, no);

            long id = insertDelivery(batchNo, "PERSON", no, reportNo, str(person.get("name")), phone,
                    str(person.get("unit")), "LINK", token, hash, expire, maxDownload, watermark,
                    null, null, null, remark, operator);
            writeLog(id, batchNo, no, token, "ISSUE", "OK", "签发验真链接，有效期 " + expireDays + " 天，限下载 " + maxDownload + " 次",
                    ip(request), ua(request));
            issued.add(view(one("SELECT * FROM report_delivery WHERE id=?", id), base, false));
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("batchNo", batchNo);
        out.put("issued", issued);
        out.put("skipped", skipped);
        out.put("count", issued.size());
        log.info("[REPORT-DELIVERY] 签发 {} 份，跳过 {} 份，批次 {}", issued.size(), skipped.size(), batchNo);
        return R.ok(out);
    }

    /** 作废：立即失效，扫码即提示已作废。 */
    @Operation(summary = "作废交付链接")
    @PostMapping("/revoke/{id}")
    public R<Map<String, Object>> revoke(@PathVariable long id, @RequestBody(required = false) Map<String, Object> req,
                                        HttpServletRequest request) {
        Map<String, Object> rec = one("SELECT * FROM report_delivery WHERE id=?", id);
        if (rec == null) return R.fail("40400", "交付记录不存在：" + id);
        String reason = req == null ? "" : str(req.get("reason"));
        jdbc.update("UPDATE report_delivery SET status=3, remark=CONCAT(IFNULL(remark,''), ?) WHERE id=?",
                reason.isEmpty() ? "" : " | 作废原因：" + reason, id);
        writeLog(id, str(rec.get("batch_no")), str(rec.get("pe_no")), str(rec.get("token")), "REVOKE", "OK",
                reason.isEmpty() ? "人工作废" : "人工作废：" + reason, ip(request), ua(request));
        return R.ok(Map.of("id", id, "status", ST_REVOKED));
    }

    /** 验真二维码 PNG（内部台账页展示用，内容与对外链接一致）。 */
    @Operation(summary = "验真二维码")
    @GetMapping("/qr/{id}")
    public ResponseEntity<byte[]> qr(@PathVariable long id, HttpServletRequest request,
                                     @RequestParam(defaultValue = "240") int size) {
        Map<String, Object> rec = one("SELECT * FROM report_delivery WHERE id=?", id);
        if (rec == null) return ResponseEntity.notFound().build();
        String url = verifyUrl(rec, baseUrl(request));
        try {
            byte[] png = ReportDeliveryKit.qrPng(url, Math.min(Math.max(size, 120), 600));
            return ResponseEntity.ok().contentType(MediaType.IMAGE_PNG)
                    .header("Cache-Control", "no-store").body(png);
        } catch (Exception e) {
            log.warn("[REPORT-DELIVERY] 二维码生成失败 {}: {}", id, e.getMessage());
            return ResponseEntity.internalServerError().build();
        }
    }

    /** 推送报告就绪通知（短信 / 微信），复用 P1-1 消息中心的模板校验、频次与黑名单口径。 */
    @Operation(summary = "推送报告通知")
    @PostMapping("/push/{id}")
    public R<Map<String, Object>> push(@PathVariable long id, @RequestBody(required = false) Map<String, Object> req,
                                      HttpServletRequest request) {
        Map<String, Object> rec = one("SELECT * FROM report_delivery WHERE id=?", id);
        if (rec == null) return R.fail("40400", "交付记录不存在：" + id);
        int status = intOf(rec.get("status"), 1);
        if (status == ST_REVOKED) return R.fail("40000", "该链接已作废，不能推送");
        int channel = intOf(req == null ? null : req.get("channel"), 1);
        String phone = req == null ? "" : str(req.get("phone"));
        String raw = str(rec.get("phone"));
        String receiver = phone.isEmpty() ? raw : phone;
        if (receiver.isEmpty()) return R.fail("40000", "缺少接收手机号");

        String base = baseUrl(request);
        String url = verifyUrl(rec, base);
        Map<String, String> vars = new LinkedHashMap<>();
        vars.put("name", str(rec.get("person_name")).isEmpty() ? "受检人" : str(rec.get("person_name")));
        vars.put("date", str(rec.get("expire_at")));
        vars.put("url", url);
        vars.put("unit", str(rec.get("unit_name")));

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("templateCode", "REPORT_READY");
        body.put("channel", channel);
        body.put("receiver", receiver);
        body.put("variables", vars);
        body.put("sendBy", req == null ? "" : str(req.get("sendBy")));
        body.put("force", req == null ? Boolean.FALSE : req.get("force"));
        R<Map<String, Object>> r = messageCenterController.send(body);
        boolean ok = false;
        String msg = "";
        if (r != null && r.getData() != null) {
            Object v = r.getData().get("ok");
            ok = v instanceof Boolean b && b;
            msg = str(r.getData().get("message"));
        } else if (r != null) {
            msg = r.getMessage();
        }
        jdbc.update("UPDATE report_delivery SET push_status=?, push_reason=? WHERE id=?", ok ? "SENT" : "FAIL",
                msg.length() > 250 ? msg.substring(0, 250) : msg, id);
        writeLog(id, str(rec.get("batch_no")), str(rec.get("pe_no")), str(rec.get("token")), "PUSH",
                ok ? "OK" : "DENY", (channel == 2 ? "微信" : "短信") + " → " + receiver + "：" + msg, ip(request), ua(request));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", ok);
        out.put("message", msg);
        out.put("channel", channel);
        out.put("receiver", receiver);
        return R.ok(out);
    }

    // ============================ 团体批量 ============================

    /** 单位下可交付的人员清单（有体检号即视为可签发，缺手机号前端置灰）。 */
    @Operation(summary = "团体可交付人员")
    @GetMapping("/unit/persons")
    public R<Map<String, Object>> unitPersons(@RequestParam String unit,
                                             @RequestParam(defaultValue = "") String keyword) {
        if (unit.isBlank()) return R.fail("40000", "请填写单位名称");
        StringBuilder sql = new StringBuilder("SELECT p.pe_no AS peNo, p.name, IFNULL(p.phone,'') AS phone,"
                + " DATE_FORMAT(IFNULL(p.exam_date, p.register_date),'%Y-%m-%d') AS examDate,"
                + " CASE p.sex_flag WHEN '2' THEN '女' ELSE '男' END AS sex, p.age"
                + " FROM pe_person p WHERE IFNULL(p.is_deleted,0)=0 AND p.work_unit=?");
        List<Object> args = new ArrayList<>();
        args.add(unit);
        if (!keyword.isBlank()) {
            sql.append(" AND (p.pe_no LIKE ? OR p.name LIKE ?)");
            args.add("%" + keyword.trim() + "%");
            args.add("%" + keyword.trim() + "%");
        }
        sql.append(" ORDER BY p.person_id DESC LIMIT 500");
        List<Map<String, Object>> rows = jdbc.queryForList(sql.toString(), args.toArray());
        int withPhone = 0;
        for (Map<String, Object> m : rows) if (!str(m.get("phone")).isEmpty()) withPhone++;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("list", rows);
        out.put("total", rows.size());
        out.put("withPhone", withPhone);
        out.put("noPhone", rows.size() - withPhone);
        return R.ok(out);
    }

    /**
     * 生成团体批量提取批次：授权码（线下告知经办人）+ 短信验证码（发到经办人手机）。
     *
     * <p>两者缺一不可，有效期默认 3 天；验证码 10 分钟内有效，过期可重发。</p>
     */
    @Operation(summary = "生成团体批量交付批次")
    @PostMapping("/unit/batch")
    public R<Map<String, Object>> unitBatch(@RequestBody Map<String, Object> req, HttpServletRequest request) {
        String unit = str(req.get("unitName"));
        String phone = str(req.get("phone"));
        if (unit.isEmpty()) return R.fail("40000", "请填写单位名称");
        if (phone.isEmpty()) return R.fail("40000", "请填写经办人手机号（验证码下发目标）");
        Integer persons = jdbc.queryForObject("SELECT COUNT(*) FROM pe_person WHERE IFNULL(is_deleted,0)=0 AND work_unit=?",
                Integer.class, unit);
        if (persons == null || persons == 0) return R.fail("40400", "该单位下没有受检人：" + unit);

        int expireDays = intOf(req.get("expireDays"), 3);
        if (expireDays <= 0 || expireDays > 90) expireDays = 3;
        String operator = str(req.get("sendBy"));
        String remark = str(req.get("remark"));
        boolean sendSms = req.get("sendSms") == null || bool(req.get("sendSms"));

        String batchNo = "U" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMddHHmmss"))
                + ReportDeliveryKit.newCode(2);
        String unitCode = ReportDeliveryKit.newCode(6);
        String smsCode = ReportDeliveryKit.newCode(6);
        LocalDateTime expire = LocalDateTime.now().plusDays(expireDays);
        LocalDateTime smsExpire = LocalDateTime.now().plusMinutes(10);
        String token = ReportDeliveryKit.newToken();
        String hash = ReportDeliveryKit.sign("UNIT", batchNo, expire.format(DT), SECRET);

        long id = insertDelivery(batchNo, "UNIT", null, null, null, phone, unit, "UNIT", token, hash, expire,
                Math.max(persons, 1), ReportDeliveryKit.watermarkText(null, phone, null) + " · " + unit,
                unitCode, smsCode, smsExpire, remark, operator);
        jdbc.update("UPDATE report_delivery SET sms_sent_at=? WHERE id=?", Timestamp.valueOf(LocalDateTime.now()), id);
        writeLog(id, batchNo, null, token, "UNIT_ISSUE", "OK",
                "团体批次签发：单位 " + unit + "，覆盖 " + persons + " 人，有效期至 " + expire.format(DT)
                        + "，授权码 " + unitCode + "，验证码已生成", ip(request), ua(request));

        boolean smsSent = false;
        String smsMsg = "未发送（勾掉了短信下发）";
        if (sendSms) {
            Map<String, String> vars = new LinkedHashMap<>();
            vars.put("name", "经办人");
            vars.put("unit", unit);
            vars.put("code", smsCode);
            vars.put("minute", "10");
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("templateCode", "UNIT_REPORT_VERIFY_CODE");
            body.put("channel", 1);
            body.put("receiver", phone);
            body.put("variables", vars);
            body.put("sendBy", operator);
            // 验证码是操作员显式触发的短时效凭证，必须绕过 60 分钟同模板频次限制，
            // 否则「刚发过报告就发不出验证码」，经办人只能等一小时。
            body.put("force", Boolean.TRUE);
            R<Map<String, Object>> r = messageCenterController.send(body);
            if (r != null && r.getData() != null) {
                smsSent = r.getData().get("ok") instanceof Boolean b && b;
                smsMsg = str(r.getData().get("message"));
            } else if (r != null) {
                smsMsg = r.getMessage();
            }
            writeLog(id, batchNo, null, token, "PUSH", smsSent ? "OK" : "DENY",
                    "团体验证码短信 → " + phone + "：" + smsMsg, ip(request), ua(request));
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", id);
        out.put("batchNo", batchNo);
        out.put("unitName", unit);
        out.put("personCount", persons);
        out.put("unitCode", unitCode);
        out.put("expireAt", expire.format(DT));
        out.put("smsExpireAt", smsExpire.format(DT));
        out.put("smsSent", smsSent);
        out.put("smsMessage", smsMsg);
        out.put("entryUrl", baseUrl(request) + "/open/report/u/" + batchNo);
        return R.ok(out);
    }

    /** 重新下发团体验证码（原验证码作废）。 */
    @Operation(summary = "重发团体验证码")
    @PostMapping("/unit/resend/{id}")
    public R<Map<String, Object>> resendSms(@PathVariable long id, @RequestBody(required = false) Map<String, Object> req,
                                           HttpServletRequest request) {
        Map<String, Object> rec = one("SELECT * FROM report_delivery WHERE id=? AND target_type='UNIT'", id);
        if (rec == null) return R.fail("40400", "团体批次不存在：" + id);
        String phone = req == null ? "" : str(req.get("phone"));
        if (phone.isEmpty()) phone = str(rec.get("phone"));
        if (phone.isEmpty()) return R.fail("40000", "缺少接收手机号");
        String smsCode = ReportDeliveryKit.newCode(6);
        LocalDateTime smsExpire = LocalDateTime.now().plusMinutes(10);
        jdbc.update("UPDATE report_delivery SET sms_code=?, sms_expire=?, sms_sent_at=NOW(), phone=? WHERE id=?",
                smsCode, Timestamp.valueOf(smsExpire), phone, id);

        Map<String, String> vars = new LinkedHashMap<>();
        vars.put("name", "经办人");
        vars.put("unit", str(rec.get("unit_name")));
        vars.put("code", smsCode);
        vars.put("minute", "10");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("templateCode", "UNIT_REPORT_VERIFY_CODE");
        body.put("channel", 1);
        body.put("receiver", phone);
        body.put("variables", vars);
        body.put("sendBy", req == null ? "" : str(req.get("sendBy")));
        body.put("force", Boolean.TRUE);
        R<Map<String, Object>> r = messageCenterController.send(body);
        boolean ok = r != null && r.getData() != null && r.getData().get("ok") instanceof Boolean b && b;
        String msg = r == null ? "" : (r.getData() != null ? str(r.getData().get("message")) : r.getMessage());
        writeLog(id, str(rec.get("batch_no")), null, str(rec.get("token")), "PUSH", ok ? "OK" : "DENY",
                "重发团体验证码 → " + phone + "：" + msg, ip(request), ua(request));
        return R.ok(Map.of("ok", ok, "message", msg, "smsExpireAt", smsExpire.format(DT)));
    }

    // ============================ 内部工具 ============================

    /** 交付记录对外视图：补链接、二维码地址、剩余次数。 */
    private Map<String, Object> view(Map<String, Object> rec, String base, boolean reused) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", rec.get("id"));
        m.put("batchNo", str(rec.get("batch_no")));
        m.put("peNo", str(rec.get("pe_no")));
        m.put("reportNo", str(rec.get("report_no")));
        m.put("personName", str(rec.get("person_name")));
        m.put("phone", str(rec.get("phone")));
        m.put("unitName", str(rec.get("unit_name")));
        m.put("targetType", str(rec.get("target_type")));
        m.put("token", str(rec.get("token")));
        m.put("url", verifyUrl(rec, base));
        m.put("qrUrl", "/admin/v2/report-delivery/qr/" + rec.get("id"));
        m.put("expireAt", dt(rec.get("expire_at")));
        m.put("maxDownload", rec.get("max_download"));
        m.put("downloadCount", rec.get("download_count"));
        m.put("watermark", str(rec.get("watermark")));
        m.put("status", intOf(rec.get("status"), 1));
        m.put("reused", reused);
        return m;
    }

    /** 对外验真链接；团体批次走提取页而不是单人验真页。 */
    public static String verifyUrl(Map<String, Object> rec, String base) {
        String token = rec.get("token") == null ? "" : String.valueOf(rec.get("token"));
        boolean unit = "UNIT".equals(String.valueOf(rec.get("target_type")));
        return base + (unit ? "/open/report/u/" : "/open/report/v/") + token;
    }

    private String baseUrl(HttpServletRequest request) {
        String configured = param("report.delivery.base_url");
        if (!configured.isEmpty()) return configured.replaceAll("/+$", "");
        if (request == null) return "http://localhost:8079";
        String scheme = request.getScheme();
        String host = request.getServerName();
        int port = request.getServerPort();
        boolean defaultPort = ("http".equals(scheme) && port == 80) || ("https".equals(scheme) && port == 443);
        return scheme + "://" + host + (defaultPort ? "" : ":" + port);
    }

    private String param(String key) {
        try {
            List<Map<String, Object>> rs = jdbc.queryForList(
                    "SELECT param_value FROM sys_param WHERE param_key=? LIMIT 1", key);
            return rs.isEmpty() ? "" : str(rs.get(0).get("param_value"));
        } catch (Exception e) {
            return "";
        }
    }

    private String reportNoOf(String peNo) {
        try {
            List<Map<String, Object>> rs = jdbc.queryForList("SELECT report_no FROM exam_report WHERE visit_no=?"
                    + " ORDER BY id DESC LIMIT 1", peNo);
            if (!rs.isEmpty() && rs.get(0).get("report_no") != null) return str(rs.get(0).get("report_no"));
            rs = jdbc.queryForList("SELECT report_no FROM general_report WHERE visit_no=? ORDER BY id DESC LIMIT 1", peNo);
            return rs.isEmpty() ? "" : str(rs.get(0).get("report_no"));
        } catch (Exception e) {
            return "";
        }
    }

    private long insertDelivery(String batchNo, String targetType, String peNo, String reportNo, String name,
                                String phone, String unit, String deliveryType, String token, String hash,
                                LocalDateTime expire, int maxDownload, String watermark, String unitCode,
                                String smsCode, LocalDateTime smsExpire, String remark, String operator) {
        KeyHolder kh = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement(
                    "INSERT INTO report_delivery (institution_id, batch_no, target_type, pe_no, report_no, person_name,"
                            + " phone, unit_name, delivery_type, token, token_hash, expire_at, max_download, watermark,"
                            + " unit_code, sms_code, sms_expire, remark, created_by)"
                            + " VALUES (0,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    Statement.RETURN_GENERATED_KEYS);
            int[] i = {1};
            ps.setString(i[0]++, batchNo);
            ps.setString(i[0]++, targetType);
            ps.setString(i[0]++, peNo);
            ps.setString(i[0]++, reportNo);
            ps.setString(i[0]++, name);
            ps.setString(i[0]++, phone);
            ps.setString(i[0]++, unit);
            ps.setString(i[0]++, deliveryType);
            ps.setString(i[0]++, token);
            ps.setString(i[0]++, hash);
            ps.setTimestamp(i[0]++, Timestamp.valueOf(expire));
            ps.setInt(i[0]++, maxDownload);
            ps.setString(i[0]++, watermark);
            ps.setString(i[0]++, unitCode);
            ps.setString(i[0]++, smsCode);
            if (smsExpire == null) ps.setNull(i[0]++, java.sql.Types.TIMESTAMP);
            else ps.setTimestamp(i[0]++, Timestamp.valueOf(smsExpire));
            ps.setString(i[0]++, remark);
            ps.setString(i[0]++, operator);
            return ps;
        }, kh);
        Number key = kh.getKey();
        return key == null ? 0L : key.longValue();
    }

    private void writeLog(Long deliveryId, String batchNo, String peNo, String token, String action,
                          String result, String detail, String ip, String ua) {
        try {
            jdbc.update("INSERT INTO report_delivery_log (delivery_id, batch_no, pe_no, token, action, result, detail, ip, user_agent)"
                            + " VALUES (?,?,?,?,?,?,?,?,?)",
                    deliveryId, batchNo, peNo, token, action, result,
                    detail != null && detail.length() > 450 ? detail.substring(0, 450) : detail, ip, ua);
        } catch (Exception e) {
            log.warn("[REPORT-DELIVERY] 交付日志写入失败: {}", e.getMessage());
        }
    }

    private String ip(HttpServletRequest req) {
        if (req == null) return "";
        String h = req.getHeader("X-Forwarded-For");
        if (h != null && !h.isBlank()) return h.split(",")[0].trim();
        return req.getRemoteAddr();
    }

    private String ua(HttpServletRequest req) {
        if (req == null) return "";
        String ua = req.getHeader("User-Agent");
        return ua == null ? "" : (ua.length() > 240 ? ua.substring(0, 240) : ua);
    }

    private Map<String, Object> one(String sql, Object... args) {
        List<Map<String, Object>> rs = jdbc.queryForList(sql, args);
        return rs.isEmpty() ? null : rs.get(0);
    }

    private long num(String sql, Object... args) {
        try {
            Number n = jdbc.queryForObject(sql, Number.class, args);
            return n == null ? 0 : n.longValue();
        } catch (Exception e) {
            return 0;
        }
    }

    /** Timestamp → 统一展示串（去掉 ".0" 尾巴），与对外验真页保持同一格式。 */
    private static String dt(Object o) {
        if (o == null) return "";
        if (o instanceof Timestamp ts) return ts.toLocalDateTime().format(DT);
        if (o instanceof LocalDateTime ldt) return ldt.format(DT);
        return String.valueOf(o);
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }

    private static int intOf(Object o, int def) {
        if (o == null) return def;
        try { return Integer.parseInt(String.valueOf(o).trim()); } catch (Exception e) { return def; }
    }

    private static boolean bool(Object o) {
        if (o == null) return false;
        if (o instanceof Boolean b) return b;
        String s = String.valueOf(o).trim();
        return "true".equalsIgnoreCase(s) || "1".equals(s) || "yes".equalsIgnoreCase(s);
    }
}
