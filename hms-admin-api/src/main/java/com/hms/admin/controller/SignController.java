package com.hms.admin.controller;

import com.hms.common.core.R;
import com.hms.service.v2.SysParamService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.*;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * N4 报告电子签名与验真。
 *
 * <p>体检报告出机构门之后最常见的纠纷是「这份报告是不是你们出的、有没有被改过」。
 * 纸质红章解决不了电子版（拍照、转发、PS），所以这一版给每份总检报告落一条签名台账：</p>
 *
 * <ul>
 *   <li><b>签什么</b>：把报告的关键事实（体检号、报告号、报告状态、异常项数、诊断数、版本号、
 *       结论摘要）按固定顺序拼成一段规范化清单，对清单本身签名 —— 任何一项被改，验签必失败；</li>
 *   <li><b>怎么签</b>：系统参数 {@code sign.mode} 三选一。{@code GM} 走国密 SM2 + SM3（政务、
 *       公立医院招标常要求）；{@code RSA} 走 RSA-2048 + SHA-256（默认，部署成本最低）；
 *       {@code THIRD} 走第三方签章服务商（未配置服务商时明确报「未接入」，不假装成功）；</li>
 *   <li><b>怎么验</b>：输入报告号或体检号，系统<b>重新从库里取值</b>重算清单摘要，与签名时的摘要比对，
 *       再用公钥验签名。两步都过才算真。这样「改了库里的结论」也能被查出来，不止验证签名值本身。</li>
 * </ul>
 *
 * <p>密钥首次签名时自动生成到 {@code sign.keydir}，私钥文件权限收紧（POSIX 上 600），
 * 私钥内容不出现在任何接口返回里 —— {@code /keyinfo} 只回公钥指纹。</p>
 */
@RestController
@RequestMapping("/admin/v2/sign")
@Tag(name = "报告电子签名", description = "国密/RSA/第三方签章三模式，报告清单签名与重新取值验真")
public class SignController {

    private static final Logger log = LoggerFactory.getLogger(SignController.class);

    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd");
    private static final DateTimeFormatter MINUTE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private static final String MODE_GM = "GM";
    private static final String MODE_RSA = "RSA";
    private static final String MODE_THIRD = "THIRD";

    /** 清单版本头，将来清单字段有增减时靠它区分，老签名仍能按老版本复现。 */
    private static final String ENVELOPE = "HMS-SIGN-V1";

    static {
        if (Security.getProvider(BouncyCastleProvider.PROVIDER_NAME) == null) {
            Security.addProvider(new BouncyCastleProvider());
        }
    }

    private final JdbcTemplate jdbc;
    private final SysParamService params;

    public SignController(JdbcTemplate jdbc, SysParamService params) {
        this.jdbc = jdbc;
        this.params = params;
    }

    // ------------------------------------------------------------------ 概览

    @GetMapping("/summary")
    @Operation(summary = "签名概览：模式、密钥状态、已签/已作废、验签通过率")
    public R<Map<String, Object>> summary() {
        Map<String, Object> m = new LinkedHashMap<>();
        String mode = currentMode();
        m.put("mode", mode);
        m.put("modeText", modeText(mode));
        m.put("ready", readiness(mode).get("ready"));
        m.put("readyText", readiness(mode).get("message"));
        m.put("provider", params.get(SysParamService.DEFAULT_INSTITUTION_ID, SysParamService.KEY_SIGN_PROVIDER));
        m.put("certAlias", params.get(SysParamService.DEFAULT_INSTITUTION_ID, SysParamService.KEY_SIGN_CERT_ALIAS));
        m.put("keydir", keydir());

        Long total = one("SELECT COUNT(*) FROM pe_report_sign", Long.class);
        Long valid = one("SELECT COUNT(*) FROM pe_report_sign WHERE status = 1", Long.class);
        Long revoked = one("SELECT COUNT(*) FROM pe_report_sign WHERE status = 0", Long.class);
        Long today = one("SELECT COUNT(*) FROM pe_report_sign WHERE DATE(sign_time) = CURDATE()", Long.class);
        Long verifyCnt = one("SELECT IFNULL(SUM(verify_count),0) FROM pe_report_sign", Long.class);
        Long verifyFail = one("SELECT COUNT(*) FROM pe_report_sign WHERE last_verify_ok = 0", Long.class);
        Long reportAll = one("SELECT COUNT(*) FROM general_report", Long.class);
        Long signedReport = one("SELECT COUNT(DISTINCT report_no) FROM pe_report_sign WHERE status = 1 AND report_no IS NOT NULL", Long.class);

        m.put("signTotal", total == null ? 0 : total);
        m.put("signValid", valid == null ? 0 : valid);
        m.put("signRevoked", revoked == null ? 0 : revoked);
        m.put("signToday", today == null ? 0 : today);
        m.put("verifyCount", verifyCnt == null ? 0 : verifyCnt);
        m.put("verifyFailCount", verifyFail == null ? 0 : verifyFail);
        m.put("reportTotal", reportAll == null ? 0 : reportAll);
        m.put("reportSigned", signedReport == null ? 0 : signedReport);
        m.put("reportUnsigned", (reportAll == null ? 0 : reportAll) - (signedReport == null ? 0 : signedReport));

        List<Map<String, Object>> byMode = jdbc.queryForList(
                "SELECT sign_mode AS signMode, COUNT(*) AS cnt FROM pe_report_sign GROUP BY sign_mode ORDER BY cnt DESC");
        m.put("byMode", byMode);

        List<Map<String, Object>> recent = jdbc.queryForList(
                "SELECT sign_no AS signNo, pe_no AS peNo, report_no AS reportNo, sign_mode AS signMode,"
                        + " signed_by AS signedBy, DATE_FORMAT(sign_time,'%Y-%m-%d %H:%i') AS signTime,"
                        + " last_verify_ok AS lastVerifyOk"
                        + " FROM pe_report_sign ORDER BY id DESC LIMIT 5");
        m.put("recent", recent);
        return R.ok(m);
    }

    @GetMapping("/keyinfo")
    @Operation(summary = "当前模式下的密钥信息（只回公钥指纹，私钥不出站）")
    public R<Map<String, Object>> keyinfo() {
        String mode = currentMode();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("mode", mode);
        m.put("modeText", modeText(mode));
        m.put("keydir", keydir());
        m.put("readiness", readiness(mode));
        if (MODE_THIRD.equals(mode)) {
            return R.ok(m);
        }
        try {
            KeyPair kp = loadOrCreateKeyPair(mode);
            Path priv = keyFile(mode, "private");
            m.put("alg", MODE_GM.equals(mode) ? "SM2 (sm2p256v1)" : "RSA-2048");
            m.put("digestAlg", digestAlg(mode));
            m.put("fingerprint", fingerprint(kp.getPublic()));
            m.put("privateFile", priv.toString());
            m.put("privateExists", Files.exists(priv));
            m.put("createdAt", Files.exists(priv)
                    ? LocalDateTime.ofInstant(Files.getLastModifiedTime(priv).toInstant(),
                    java.time.ZoneId.systemDefault()).format(MINUTE) : null);
        } catch (Exception e) {
            log.warn("读取签名密钥失败", e);
            m.put("error", e.getMessage());
        }
        return R.ok(m);
    }

    @PostMapping("/keygen")
    @Operation(summary = "重新生成密钥对（会作废旧签名，慎用）")
    public R<Map<String, Object>> keygen(@RequestBody(required = false) Map<String, Object> body) {
        String mode = currentMode();
        if (MODE_THIRD.equals(mode)) {
            return R.fail("SIGN_THIRD", "当前是第三方签章模式，密钥由服务商托管，本地不生成密钥");
        }
        boolean force = body != null && Boolean.TRUE.equals(body.get("force"));
        try {
            if (!force && Files.exists(keyFile(mode, "private"))) {
                return R.fail("SIGN_KEY_EXISTS", "密钥已存在，如需强制重建请传 force=true（重建后旧签名的验签将失败）");
            }
            KeyPair kp = createKeyPair(mode);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("mode", mode);
            m.put("fingerprint", fingerprint(kp.getPublic()));
            m.put("alg", MODE_GM.equals(mode) ? "SM2 (sm2p256v1)" : "RSA-2048");
            m.put("keydir", keydir());
            return R.ok(m);
        } catch (Exception e) {
            log.error("生成密钥失败", e);
            return R.fail("SIGN_KEYGEN_FAIL", "生成密钥失败：" + e.getMessage());
        }
    }

    // ------------------------------------------------------------------ 待签报告

    @GetMapping("/pending")
    @Operation(summary = "可签名的报告列表（已签的标记出来）")
    public R<Map<String, Object>> pending(@RequestParam(required = false) String keyword,
                                          @RequestParam(defaultValue = "1") int page,
                                          @RequestParam(defaultValue = "20") int size) {
        StringBuilder w = new StringBuilder(" WHERE 1=1 ");
        List<Object> args = new ArrayList<>();
        if (keyword != null && !keyword.isBlank()) {
            w.append(" AND (g.report_no LIKE ? OR g.visit_no LIKE ? OR p.name LIKE ? OR p.pe_no LIKE ?) ");
            String like = "%" + keyword.trim() + "%";
            args.add(like);
            args.add(like);
            args.add(like);
            args.add(like);
        }
        String base = " FROM general_report g"
                + " LEFT JOIN pe_person p ON p.pe_no = g.visit_no ";
        Long total = jdbc.queryForObject("SELECT COUNT(*) " + base + w, Long.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add((page - 1) * size);
        pageArgs.add(size);
        List<Map<String, Object>> list = jdbc.queryForList(
                "SELECT g.report_no AS reportNo, g.visit_no AS visitNo,"
                        + " IFNULL(p.name,'') AS peName, g.report_status AS reportStatus,"
                        + " g.abnormal_count AS abnormalCount, g.diag_count AS diagCount, g.version AS version,"
                        + " DATE_FORMAT(g.updated_at,'%Y-%m-%d %H:%i') AS updatedAt,"
                        + " (SELECT COUNT(*) FROM pe_report_sign s WHERE s.report_no = g.report_no AND s.status = 1) AS signedCount,"
                        + " (SELECT s2.sign_no FROM pe_report_sign s2 WHERE s2.report_no = g.report_no AND s2.status = 1 ORDER BY s2.id DESC LIMIT 1) AS signNo"
                        + base + w + " ORDER BY g.id DESC LIMIT ?, ?", pageArgs.toArray());
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("list", list);
        m.put("total", total == null ? 0 : total);
        return R.ok(m);
    }

    // ------------------------------------------------------------------ 签名

    @PostMapping("/sign")
    @Transactional
    @Operation(summary = "对一份总检报告签名")
    public R<Map<String, Object>> sign(@RequestBody Map<String, Object> body,
                                       @RequestAttribute(value = "loginName", required = false) String loginName) {
        String reportNo = str(body.get("reportNo"));
        String visitNo = str(body.get("visitNo"));
        String peNo = str(body.get("peNo"));
        String reportType = str(body.get("reportType"));
        if (reportType == null || reportType.isBlank()) {
            reportType = "GENERAL";
        }
        if ((reportNo == null || reportNo.isBlank()) && (visitNo == null || visitNo.isBlank())
                && (peNo == null || peNo.isBlank())) {
            return R.fail("SIGN_PARAM", "请提供报告号、就诊号或体检号");
        }

        String mode = currentMode();
        Map<String, Object> ready = readiness(mode);
        if (!Boolean.TRUE.equals(ready.get("ready"))) {
            return R.fail("SIGN_NOT_READY", String.valueOf(ready.get("message")));
        }

        Map<String, Object> report;
        try {
            report = loadReport(reportNo, visitNo, peNo);
        } catch (Exception e) {
            log.warn("读取报告失败", e);
            return R.fail("SIGN_REPORT_FAIL", "读取报告失败：" + e.getMessage());
        }
        if (report == null) {
            return R.fail("SIGN_NO_REPORT", "该体检号/报告号还没有总检报告，请先出总检报告再签名");
        }

        Long dup = one("SELECT COUNT(*) FROM pe_report_sign WHERE status = 1 AND report_no = ?",
                Long.class, str(report.get("reportNo")));
        if (dup != null && dup > 0) {
            return R.fail("SIGN_DUP", "该报告已签名且有效，如需重签请先作废旧签名");
        }

        String content = buildContent(report, reportType);
        byte[] contentBytes = content.getBytes(StandardCharsets.UTF_8);
        String digest = digestHex(mode, contentBytes);

        String signature;
        String keyFp;
        try {
            KeyPair kp = loadOrCreateKeyPair(mode);
            keyFp = fingerprint(kp.getPublic());
            signature = Base64.getEncoder().encodeToString(signBytes(mode, kp.getPrivate(), contentBytes));
        } catch (Exception e) {
            log.error("签名失败", e);
            return R.fail("SIGN_FAIL", "签名失败：" + e.getMessage());
        }

        String signNo = nextSignNo();
        String signer = loginName != null && !loginName.isBlank() ? loginName : "admin";
        jdbc.update("INSERT INTO pe_report_sign (sign_no, pe_no, visit_no, report_no, report_type, sign_mode,"
                        + " digest_alg, content_text, content_digest, signature, key_fp, cert_sn, provider, signed_by)"
                        + " VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                signNo, str(report.get("peNo")), str(report.get("visitNo")), str(report.get("reportNo")),
                reportType, mode, digestAlg(mode), content, digest, signature, keyFp,
                params.get(SysParamService.DEFAULT_INSTITUTION_ID, SysParamService.KEY_SIGN_CERT_ALIAS),
                params.get(SysParamService.DEFAULT_INSTITUTION_ID, SysParamService.KEY_SIGN_PROVIDER),
                signer);

        Map<String, Object> m = new LinkedHashMap<>();
        m.put("signNo", signNo);
        m.put("reportNo", report.get("reportNo"));
        m.put("peNo", report.get("peNo"));
        m.put("mode", mode);
        m.put("digestAlg", digestAlg(mode));
        m.put("contentDigest", digest);
        m.put("fingerprint", keyFp);
        m.put("signedBy", signer);
        return R.ok(m);
    }

    // ------------------------------------------------------------------ 验真

    @PostMapping("/verify")
    @Operation(summary = "验真：按签名号或体检号/报告号校验签名与内容是否被改")
    public R<Map<String, Object>> verify(@RequestBody Map<String, Object> body) {
        String signNo = str(body.get("signNo"));
        String reportNo = str(body.get("reportNo"));
        String peNo = str(body.get("peNo"));

        Map<String, Object> rec;
        if (signNo != null && !signNo.isBlank()) {
            List<Map<String, Object>> rs = jdbc.queryForList(
                    "SELECT * FROM pe_report_sign WHERE sign_no = ?", signNo);
            rec = rs.isEmpty() ? null : rs.get(0);
        } else if (reportNo != null && !reportNo.isBlank()) {
            List<Map<String, Object>> rs = jdbc.queryForList(
                    "SELECT * FROM pe_report_sign WHERE report_no = ? ORDER BY id DESC LIMIT 1", reportNo);
            rec = rs.isEmpty() ? null : rs.get(0);
        } else if (peNo != null && !peNo.isBlank()) {
            List<Map<String, Object>> rs = jdbc.queryForList(
                    "SELECT * FROM pe_report_sign WHERE pe_no = ? ORDER BY id DESC LIMIT 1", peNo);
            rec = rs.isEmpty() ? null : rs.get(0);
        } else {
            return R.fail("SIGN_PARAM", "请提供签名号、报告号或体检号");
        }
        if (rec == null) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("valid", false);
            m.put("found", false);
            m.put("reason", "未查到签名记录：这份报告没有在本系统签名");
            return R.ok(m);
        }

        String rid = String.valueOf(rec.get("id"));
        String storedMode = str(rec.get("sign_mode"));
        String storedDigest = str(rec.get("content_digest"));
        String storedSig = str(rec.get("signature"));
        String storedContent = str(rec.get("content_text"));
        boolean revoked = rec.get("status") != null && ((Number) rec.get("status")).intValue() == 0;

        Map<String, Object> m = new LinkedHashMap<>();
        m.put("found", true);
        m.put("signNo", rec.get("sign_no"));
        m.put("mode", storedMode);
        m.put("modeText", modeText(storedMode));
        m.put("digestAlg", rec.get("digest_alg"));
        m.put("reportNo", rec.get("report_no"));
        m.put("peNo", rec.get("pe_no"));
        m.put("reportType", rec.get("report_type"));
        m.put("signedBy", rec.get("signed_by"));
        m.put("signTime", rec.get("sign_time"));
        m.put("fingerprint", rec.get("key_fp"));
        m.put("storedDigest", storedDigest);
        m.put("contentText", storedContent);

        // 1) 用库里的当前值重算清单，比对摘要 —— 抓「报告内容被改」
        String liveDigest = null;
        String currentDigestDiff = null;
        try {
            Map<String, Object> live = loadReport(str(rec.get("report_no")), str(rec.get("visit_no")), str(rec.get("pe_no")));
            if (live == null) {
                currentDigestDiff = "原报告已不存在（可能被删除或换号），无法核对内容";
            } else {
                String liveContent = buildContent(live, str(rec.get("report_type")));
                liveDigest = digestHex(storedMode, liveContent.getBytes(StandardCharsets.UTF_8));
                if (!liveDigest.equals(storedDigest)) {
                    currentDigestDiff = "报告内容与签名时不一致（结论/状态/版本/异常项数被修改过）";
                }
            }
        } catch (Exception e) {
            currentDigestDiff = "重算内容摘要失败：" + e.getMessage();
        }

        // 2) 用公钥验签名 —— 抓「签名值本身被伪造」
        boolean sigOk = false;
        String sigErr = null;
        try {
            KeyPair kp = loadOrCreateKeyPair(storedMode);
            String curFp = fingerprint(kp.getPublic());
            m.put("currentFingerprint", curFp);
            if (rec.get("key_fp") != null && !curFp.equals(str(rec.get("key_fp")))) {
                sigErr = "签名密钥已更换（当前公钥指纹与签名时不同），需用原证书复核";
            } else {
                sigOk = verifyBytes(storedMode, kp.getPublic(),
                        storedContent.getBytes(StandardCharsets.UTF_8),
                        Base64.getDecoder().decode(storedSig));
                if (!sigOk) {
                    sigErr = "签名值校验不通过（签名值与清单不匹配）";
                }
            }
        } catch (Exception e) {
            sigErr = "验签异常：" + e.getMessage();
        }

        boolean valid = sigOk && currentDigestDiff == null && !revoked;
        String reason;
        if (revoked) {
            reason = "该签名已被作废" + (rec.get("remark") == null ? "" : "：" + rec.get("remark"));
        } else if (currentDigestDiff != null) {
            reason = currentDigestDiff;
        } else if (sigErr != null) {
            reason = sigErr;
        } else {
            reason = "签名有效：清单未被修改，签名值与公钥匹配";
        }

        m.put("signatureOk", sigOk);
        m.put("liveDigest", liveDigest);
        m.put("revoked", revoked);
        m.put("valid", valid);
        m.put("reason", reason);

        jdbc.update("UPDATE pe_report_sign SET verify_count = verify_count + 1, last_verify_at = NOW(),"
                + " last_verify_ok = ? WHERE id = ?", valid ? 1 : 0, Long.valueOf(rid));
        return R.ok(m);
    }

    // ------------------------------------------------------------------ 台账

    @GetMapping("/list")
    @Operation(summary = "签名台账")
    public R<Map<String, Object>> list(@RequestParam(required = false) String keyword,
                                       @RequestParam(required = false) String mode,
                                       @RequestParam(defaultValue = "1") int page,
                                       @RequestParam(defaultValue = "20") int size) {
        StringBuilder w = new StringBuilder(" WHERE 1=1 ");
        List<Object> args = new ArrayList<>();
        if (keyword != null && !keyword.isBlank()) {
            w.append(" AND (s.sign_no LIKE ? OR s.pe_no LIKE ? OR s.report_no LIKE ?) ");
            String like = "%" + keyword.trim() + "%";
            args.add(like);
            args.add(like);
            args.add(like);
        }
        if (mode != null && !mode.isBlank()) {
            w.append(" AND s.sign_mode = ? ");
            args.add(mode);
        }
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM pe_report_sign s" + w, Long.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add((page - 1) * size);
        pageArgs.add(size);
        List<Map<String, Object>> list = jdbc.queryForList(
                "SELECT s.id AS id, s.sign_no AS signNo, s.pe_no AS peNo, s.report_no AS reportNo,"
                        + " s.report_type AS reportType, s.sign_mode AS signMode, s.digest_alg AS digestAlg,"
                        + " s.content_digest AS contentDigest, s.key_fp AS keyFp, s.cert_sn AS certSn,"
                        + " s.provider AS provider, s.signed_by AS signedBy,"
                        + " DATE_FORMAT(s.sign_time,'%Y-%m-%d %H:%i') AS signTime,"
                        + " s.verify_count AS verifyCount,"
                        + " DATE_FORMAT(s.last_verify_at,'%Y-%m-%d %H:%i') AS lastVerifyAt,"
                        + " s.last_verify_ok AS lastVerifyOk, s.status AS status, s.remark AS remark"
                        + " FROM pe_report_sign s" + w + " ORDER BY s.id DESC LIMIT ?, ?", pageArgs.toArray());
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("list", list);
        m.put("total", total == null ? 0 : total);
        return R.ok(m);
    }

    @PostMapping("/revoke")
    @Operation(summary = "作废一条签名")
    public R<Void> revoke(@RequestBody Map<String, Object> body) {
        String signNo = str(body.get("signNo"));
        String reason = str(body.get("reason"));
        if (signNo == null || signNo.isBlank()) {
            return R.fail("SIGN_PARAM", "请提供签名号");
        }
        if (reason == null || reason.isBlank()) {
            return R.fail("SIGN_PARAM", "作废必须填写原因");
        }
        int n = jdbc.update("UPDATE pe_report_sign SET status = 0, remark = ? WHERE sign_no = ? AND status = 1",
                reason, signNo);
        if (n == 0) {
            return R.fail("SIGN_REVOKE_FAIL", "未找到有效签名或已作废");
        }
        return R.ok();
    }

    // ------------------------------------------------------------------ 内部

    private String currentMode() {
        String mode = params.get(SysParamService.DEFAULT_INSTITUTION_ID, SysParamService.KEY_SIGN_MODE);
        if (mode == null || mode.isBlank()) {
            mode = SysParamService.DEFAULT_SIGN_MODE;
        }
        mode = mode.trim().toUpperCase(Locale.ROOT);
        return SysParamService.SIGN_MODES.contains(mode) ? mode : SysParamService.DEFAULT_SIGN_MODE;
    }

    private String modeText(String mode) {
        if (MODE_GM.equals(mode)) {
            return "国密 SM2 + SM3";
        }
        if (MODE_THIRD.equals(mode)) {
            return "第三方签章服务商";
        }
        return "RSA-2048 + SHA-256";
    }

    private String digestAlg(String mode) {
        return MODE_GM.equals(mode) ? "SM3" : "SHA-256";
    }

    /** 当前模式是否具备签名条件：THIRD 必须有服务商，其余只需密钥目录可写。 */
    private Map<String, Object> readiness(String mode) {
        Map<String, Object> m = new LinkedHashMap<>();
        if (MODE_THIRD.equals(mode)) {
            String provider = params.get(SysParamService.DEFAULT_INSTITUTION_ID, SysParamService.KEY_SIGN_PROVIDER);
            boolean named = provider != null && !provider.isBlank();
            m.put("ready", false);
            m.put("message", named
                    ? "第三方签章模式（" + provider + "）：服务商接口未对接，暂不能出签名；请提供接口地址与账号后接入"
                    : "第三方签章模式未就绪：请先在系统参数 sign.provider 填写签章服务商，并完成接口对接");
            return m;
        }
        try {
            Path dir = Paths.get(keydir());
            if (!Files.exists(dir)) {
                Files.createDirectories(dir);
            }
            boolean writable = Files.isWritable(dir);
            m.put("ready", writable);
            m.put("message", writable
                    ? modeText(mode) + " 已就绪，密钥目录 " + dir
                    : "密钥目录不可写：" + dir);
        } catch (Exception e) {
            m.put("ready", false);
            m.put("message", "密钥目录不可用：" + e.getMessage());
        }
        return m;
    }

    private String keydir() {
        String dir = params.get(SysParamService.DEFAULT_INSTITUTION_ID, SysParamService.KEY_SIGN_KEYDIR);
        if (dir == null || dir.isBlank()) {
            dir = "D:/DownLoad/hms-keys";
        }
        return dir;
    }

    private Path keyFile(String mode, String kind) {
        String prefix = MODE_GM.equals(mode) ? "sm2" : "rsa";
        return Paths.get(keydir(), prefix + "-" + kind + ".key");
    }

    private KeyPair loadOrCreateKeyPair(String mode) throws Exception {
        if (MODE_THIRD.equals(mode)) {
            throw new IllegalStateException("第三方签章模式不使用本地密钥");
        }
        Path priv = keyFile(mode, "private");
        Path pub = keyFile(mode, "public");
        KeyFactory kf = KeyFactory.getInstance(MODE_GM.equals(mode) ? "EC" : "RSA", "BC");
        if (Files.exists(priv) && Files.exists(pub)) {
            PrivateKey pk = kf.generatePrivate(new PKCS8EncodedKeySpec(
                    Base64.getMimeDecoder().decode(Files.readString(priv, StandardCharsets.US_ASCII))));
            PublicKey pb = kf.generatePublic(new X509EncodedKeySpec(
                    Base64.getMimeDecoder().decode(Files.readString(pub, StandardCharsets.US_ASCII))));
            return new KeyPair(pb, pk);
        }
        return createKeyPair(mode);
    }

    private KeyPair createKeyPair(String mode) throws Exception {
        KeyPair kp = generateKeyPair(mode);
        Path dir = Paths.get(keydir());
        Files.createDirectories(dir);
        Path priv = keyFile(mode, "private");
        Path pub = keyFile(mode, "public");
        Files.writeString(priv, Base64.getMimeEncoder().encodeToString(kp.getPrivate().getEncoded()),
                StandardCharsets.US_ASCII);
        Files.writeString(pub, Base64.getMimeEncoder().encodeToString(kp.getPublic().getEncoded()),
                StandardCharsets.US_ASCII);
        try {
            Files.setPosixFilePermissions(priv, java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
        } catch (UnsupportedOperationException ignore) {
            // Windows 无 POSIX 权限，跳过（生产部署在 Linux 时会生效）
        }
        log.info("生成 {} 签名密钥对：{}", mode, priv);
        return kp;
    }

    private KeyPair generateKeyPair(String mode) throws Exception {
        if (MODE_GM.equals(mode)) {
            KeyPairGenerator kpg = KeyPairGenerator.getInstance("EC", "BC");
            kpg.initialize(new ECGenParameterSpec("sm2p256v1"), new SecureRandom());
            return kpg.generateKeyPair();
        }
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
        kpg.initialize(2048, new SecureRandom());
        return kpg.generateKeyPair();
    }

    private String algorithm(String mode) {
        return MODE_GM.equals(mode) ? "EC" : "RSA";
    }
    private byte[] signBytes(String mode, PrivateKey key, byte[] data) throws Exception {
        Signature sg = MODE_GM.equals(mode)
                ? Signature.getInstance("SM3withSM2", "BC")
                : Signature.getInstance("SHA256withRSA");
        sg.initSign(key);
        sg.update(data);
        return sg.sign();
    }

    private boolean verifyBytes(String mode, PublicKey key, byte[] data, byte[] sig) throws Exception {
        Signature sg = MODE_GM.equals(mode)
                ? Signature.getInstance("SM3withSM2", "BC")
                : Signature.getInstance("SHA256withRSA");
        sg.initVerify(key);
        sg.update(data);
        return sg.verify(sig);
    }

    private String digestHex(String mode, byte[] data) {
        try {
            MessageDigest md = MODE_GM.equals(mode)
                    ? MessageDigest.getInstance("SM3", "BC")
                    : MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(data);
            StringBuilder sb = new StringBuilder(d.length * 2);
            for (byte b : d) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("摘要计算失败：" + e.getMessage(), e);
        }
    }

    private String fingerprint(PublicKey key) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(key.getEncoded());
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 16 && i < d.length; i++) {
                sb.append(String.format("%02x", d[i]));
            }
            return sb.toString();
        } catch (Exception e) {
            return BigInteger.ONE.toString();
        }
    }

    /**
     * 规范化清单：字段顺序与格式固定，靠 ENVELOPE 头做版本区分。
     * 任何一项变动都会改变摘要，这是「内容是否被改」的可验证依据。
     */
    private String buildContent(Map<String, Object> report, String reportType) {
        String conclusion = str(report.get("conclusion"));
        String conclusionDigest;
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest((conclusion == null ? "" : conclusion).getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) {
                sb.append(String.format("%02x", b));
            }
            conclusionDigest = sb.toString();
        } catch (Exception e) {
            conclusionDigest = "-";
        }
        return ENVELOPE + "\n"
                + "peNo=" + nvl(report.get("peNo")) + "\n"
                + "visitNo=" + nvl(report.get("visitNo")) + "\n"
                + "reportNo=" + nvl(report.get("reportNo")) + "\n"
                + "reportType=" + reportType + "\n"
                + "reportStatus=" + nvl(report.get("reportStatus")) + "\n"
                + "abnormalCount=" + nvl(report.get("abnormalCount")) + "\n"
                + "diagCount=" + nvl(report.get("diagCount")) + "\n"
                + "version=" + nvl(report.get("version")) + "\n"
                + "conclusionDigest=" + conclusionDigest;
    }

    private Map<String, Object> loadReport(String reportNo, String visitNo, String peNo) {
        List<Map<String, Object>> rs;
        if (reportNo != null && !reportNo.isBlank()) {
            rs = jdbc.queryForList("SELECT g.report_no AS reportNo, g.visit_no AS visitNo,"
                    + " IFNULL(p.pe_no, g.visit_no) AS peNo, g.report_status AS reportStatus,"
                    + " g.abnormal_count AS abnormalCount, g.diag_count AS diagCount, g.version AS version,"
                    + " g.conclusion AS conclusion"
                    + " FROM general_report g LEFT JOIN pe_person p ON p.pe_no = g.visit_no"
                    + " WHERE g.report_no = ? ORDER BY g.id DESC LIMIT 1", reportNo);
        } else if (visitNo != null && !visitNo.isBlank()) {
            rs = jdbc.queryForList("SELECT g.report_no AS reportNo, g.visit_no AS visitNo,"
                    + " IFNULL(p.pe_no, g.visit_no) AS peNo, g.report_status AS reportStatus,"
                    + " g.abnormal_count AS abnormalCount, g.diag_count AS diagCount, g.version AS version,"
                    + " g.conclusion AS conclusion"
                    + " FROM general_report g LEFT JOIN pe_person p ON p.pe_no = g.visit_no"
                    + " WHERE g.visit_no = ? ORDER BY g.id DESC LIMIT 1", visitNo);
        } else {
            rs = jdbc.queryForList("SELECT g.report_no AS reportNo, g.visit_no AS visitNo,"
                    + " IFNULL(p.pe_no, g.visit_no) AS peNo, g.report_status AS reportStatus,"
                    + " g.abnormal_count AS abnormalCount, g.diag_count AS diagCount, g.version AS version,"
                    + " g.conclusion AS conclusion"
                    + " FROM general_report g LEFT JOIN pe_person p ON p.pe_no = g.visit_no"
                    + " WHERE g.visit_no = ? OR p.pe_no = ? ORDER BY g.id DESC LIMIT 1", peNo, peNo);
        }
        return rs.isEmpty() ? null : rs.get(0);
    }

    private String nextSignNo() {
        String prefix = "SG-" + LocalDate.now().format(STAMP) + "-";
        Long n = one("SELECT COUNT(*) FROM pe_report_sign WHERE sign_no LIKE ?", Long.class, prefix + "%");
        return prefix + String.format("%04d", (n == null ? 0 : n) + 1);
    }

    @SuppressWarnings("unchecked")
    private <T> T one(String sql, Class<T> type, Object... args) {
        try {
            return (T) jdbc.queryForObject(sql, type, args);
        } catch (Exception e) {
            return null;
        }
    }

    private String nvl(Object o) {
        return o == null ? "" : String.valueOf(o);
    }

    private String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }
}
