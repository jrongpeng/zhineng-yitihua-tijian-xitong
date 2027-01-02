package com.hms.admin.controller;

import com.hms.admin.service.PdfTemplateService;
import com.hms.common.core.R;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * C 端（受检者自助）报告查询：体检号 + 手机号后四位验证身份后，签发一次性查询令牌。
 *
 * <p>三种 C 端形态（小程序 / 公众号 H5 / 独立 H5）共用本接口；形态由参数
 * {@code c.end.mode} 决定入口与授权方式，数据口径一致。</p>
 *
 * <p>安全口径：令牌 30 分钟有效、绑定体检号；同一体检号连续 5 次校验失败锁 10 分钟；
 * 报告未出（结论未完成）时不给 PDF，只提示预计出报告时间。</p>
 */
@RestController
@RequestMapping("/c/report")
@Tag(name = "C 端报告查询", description = "受检者自助：身份校验、报告摘要、报告 PDF")
public class CReportController {

    private static final Logger log = LoggerFactory.getLogger(CReportController.class);

    /** 连续失败上限与锁定时长。 */
    private static final int MAX_FAIL = 5;
    private static final long LOCK_MS = 10 * 60 * 1000L;

    /** no -> {failCount, lockedUntil}；失败清零后移除。 */
    private static final Map<String, long[]> FAILS = new ConcurrentHashMap<>();

    private final JdbcTemplate jdbc;
    private final PdfTemplateService pdfTemplateService;
    private final com.hms.admin.service.report.PersonalReportDataService personalReportDataService;
    private final com.hms.admin.service.cend.CReportTokenStore tokenStore;

    public CReportController(JdbcTemplate jdbc,
                             PdfTemplateService pdfTemplateService,
                             com.hms.admin.service.report.PersonalReportDataService personalReportDataService,
                             com.hms.admin.service.cend.CReportTokenStore tokenStore) {
        this.jdbc = jdbc;
        this.pdfTemplateService = pdfTemplateService;
        this.personalReportDataService = personalReportDataService;
        this.tokenStore = tokenStore;
    }

    /** 身份校验：体检号 + 手机号后四位 → 查询令牌。 */
    @PostMapping("/auth")
    @Operation(summary = "C 端身份校验")
    public R<Map<String, Object>> auth(@RequestBody Map<String, Object> body, HttpServletRequest req) {
        String no = str(body.get("no"));
        String phone4 = str(body.get("phone4"));
        if (no.isEmpty()) return R.fail("40000", "请输入体检号");
        if (!phone4.matches("\\d{4}")) return R.fail("40000", "请输入手机号后 4 位数字");

        long now = System.currentTimeMillis();
        // 防爆破：同一体检号连续失败锁定
        long[] f = FAILS.get(no);
        if (f != null && f[1] > now) {
            long min = Math.max(1, (f[1] - now) / 60000L);
            return R.fail("42900", "该体检号校验失败次数过多，请 " + min + " 分钟后再试");
        }

        List<Map<String, Object>> ps;
        try {
            ps = jdbc.queryForList("SELECT pe_no, name, phone, sex_flag, age, "
                    + "DATE_FORMAT(exam_date,'%Y-%m-%d') AS examDate "
                    + "FROM pe_person WHERE pe_no=? AND IFNULL(is_deleted,0)=0 ORDER BY person_id DESC LIMIT 1", no);
        } catch (Exception e) {
            return R.fail("50000", "查询失败，请稍后再试");
        }

        boolean ok = false;
        Map<String, Object> p = ps.isEmpty() ? null : ps.get(0);
        if (p != null) {
            String phone = str(p.get("phone")).replaceAll("\\D", "");
            ok = phone.length() >= 4 && phone.substring(phone.length() - 4).equals(phone4);
            // 无手机号的历史数据：校验身份证后 4 位不再支持，直接判失败，避免越权
        }
        if (!ok) {
            long[] cur = FAILS.computeIfAbsent(no, k -> new long[2]);
            cur[0]++;
            if (cur[0] >= MAX_FAIL) {
                cur[1] = now + LOCK_MS;
                cur[0] = 0;
                log.warn("[C-REPORT] {} 校验失败达上限，锁定 {} 分钟（ip={}）", no, LOCK_MS / 60000, ipOf(req));
            }
            return R.fail("40100", "体检号或手机号后四位不正确");
        }
        FAILS.remove(no);

        String token = tokenStore.issue(no);
        cleanup(now);

        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Object> rep = reportOf(no);
        out.put("token", token);
        out.put("expireIn", com.hms.admin.service.cend.CReportTokenStore.TTL_MS / 1000);
        out.put("no", no);
        out.put("nameMasked", maskName(str(p.get("name"))));
        out.put("sex", "2".equals(str(p.get("sex_flag"))) ? "女" : "男");
        out.put("age", p.get("age"));
        out.put("examDate", p.get("examDate"));
        out.put("reportStatus", rep.get("status"));
        out.put("reportStatusName", rep.get("statusName"));
        out.put("reportReady", rep.get("ready"));
        out.put("reportHint", rep.get("hint"));
        return R.ok(out);
    }

    /** 报告摘要：项目清单 + 结论（按报告状态给或隐藏）。 */
    @GetMapping("/data")
    @Operation(summary = "C 端报告摘要")
    public R<Map<String, Object>> data(@RequestParam String token) {
        String no = validNo(token);
        if (no == null) return R.fail("40110", "查询已超时，请重新验证身份");

        List<Map<String, Object>> ps = jdbc.queryForList("SELECT person_id, pe_no, name, sex_flag, age, "
                + "DATE_FORMAT(exam_date,'%Y-%m-%d') AS examDate, IFNULL(work_unit,'') AS unit "
                + "FROM pe_person WHERE pe_no=? AND IFNULL(is_deleted,0)=0 ORDER BY person_id DESC LIMIT 1", no);
        if (ps.isEmpty()) return R.fail("40400", "未找到体检记录");
        Map<String, Object> p = ps.get(0);
        Long personId = p.get("person_id") == null ? null : ((Number) p.get("person_id")).longValue();

        List<Map<String, Object>> items = new ArrayList<>();
        if (personId != null) {
            try {
                List<Map<String, Object>> orders = jdbc.queryForList(
                        "SELECT order_id FROM pe_exam_order WHERE person_id=? ORDER BY order_id DESC LIMIT 1", personId);
                if (!orders.isEmpty()) {
                    Long orderId = ((Number) orders.get(0).get("order_id")).longValue();
                    // 项目清单优先取明细项（套餐下的实际检查项目，item_type='2'），
                    // 排除服务性收费行（科室=其他 / 名称含调价），这样受检者看到的是真正要做的检查，
                    // 进度条与「已完成 N / M 项」才有意义；没有明细时退回顶层非套餐行，再退回顶层全部行。
                    items = jdbc.queryForList("SELECT oi.name_snapshot AS itemName, IFNULL(oi.dept_name_snapshot,'') AS dept, "
                            + "oi.exec_status AS execStatus FROM pe_order_item oi "
                            + "WHERE oi.order_id=? AND IFNULL(oi.discard_flag,0)=0 AND oi.item_type='2' "
                            + "AND IFNULL(oi.dept_name_snapshot,'')<>'其他' "
                            + "AND IFNULL(oi.name_snapshot,'') NOT LIKE '%调价%' "
                            + "ORDER BY oi.dept_name_snapshot, oi.sort_no, oi.item_id", orderId);
                    if (items.isEmpty()) {
                        items = jdbc.queryForList("SELECT oi.name_snapshot AS itemName, IFNULL(oi.dept_name_snapshot,'') AS dept, "
                                + "oi.exec_status AS execStatus FROM pe_order_item oi "
                                + "WHERE oi.order_id=? AND IFNULL(oi.discard_flag,0)=0 AND IFNULL(oi.item_type,'2')<>'1' "
                                + "ORDER BY oi.sort_no, oi.item_id", orderId);
                    }
                    if (items.isEmpty()) {
                        items = jdbc.queryForList("SELECT oi.name_snapshot AS itemName, IFNULL(oi.dept_name_snapshot,'') AS dept, "
                                + "oi.exec_status AS execStatus FROM pe_order_item oi "
                                + "WHERE oi.order_id=? AND (oi.parent_item_id=0 OR oi.parent_item_id IS NULL) "
                                + "ORDER BY oi.sort_no, oi.item_id", orderId);
                    }
                }
            } catch (Exception e) {
                log.warn("[C-REPORT] 项目清单读取失败 {}: {}", no, e.getMessage());
            }
        }

        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Object> rep = reportOf(no);
        out.put("no", no);
        out.put("nameMasked", maskName(str(p.get("name"))));
        out.put("sex", "2".equals(str(p.get("sex_flag"))) ? "女" : "男");
        out.put("age", p.get("age"));
        out.put("examDate", p.get("examDate"));
        out.put("unit", p.get("unit"));
        out.put("reportStatus", rep.get("status"));
        out.put("reportStatusName", rep.get("statusName"));
        boolean ready = Boolean.TRUE.equals(rep.get("ready"));
        out.put("reportReady", ready);
        out.put("items", items);
        // 结论只在报告已出时给，未出时明确说明，避免受检者误解
        out.put("conclusion", ready ? conclusionOf(no) : "");
        out.put("conclusionTip", ready ? "" : str(rep.get("hint")));
        return R.ok(out);
    }

    /** 报告 PDF：令牌校验通过才给，未出报告直接拒绝。 */
    @GetMapping("/pdf")
    @Operation(summary = "C 端下载报告 PDF")
    public ResponseEntity<byte[]> pdf(@RequestParam String token,
                                      @RequestParam(defaultValue = "false") boolean inline) {
        String no = validNo(token);
        if (no == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .header("X-Error-Message", "查询已超时，请重新验证身份").build();
        }
        List<Map<String, Object>> ps = jdbc.queryForList("SELECT pe_no AS no, name, "
                + "CASE sex_flag WHEN '2' THEN '女' ELSE '男' END AS sex, age, "
                + "IFNULL(work_unit,'') AS unit, DATE_FORMAT(exam_date,'%Y-%m-%d') AS examDate "
                + "FROM pe_person WHERE pe_no=? AND IFNULL(is_deleted,0)=0 "
                + "ORDER BY person_id DESC LIMIT 1", no);
        if (ps.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).header("X-Error-Message", "未找到体检记录").build();
        }
        Map<String, Object> p = ps.get(0);
        if (!Boolean.TRUE.equals(reportOf(no).get("ready"))) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .header("X-Error-Message", "报告尚未出具，请稍后再试").build();
        }
        Map<String, Object> body;
        try {
            body = personalReportDataService.build(no);
        } catch (Exception e) {
            body = new LinkedHashMap<>();
        }
        body.put("type", "PERSONAL_REPORT_YZ");
        body.putIfAbsent("visitNo", str(p.get("no")));
        if (str(body.get("visitNo")).isEmpty()) body.put("visitNo", str(p.get("no")));
        if (str(body.get("name")).isEmpty()) body.put("name", str(p.get("name")));
        if (str(body.get("sexText")).isEmpty()) body.put("sexText", str(p.get("sex")));
        if (str(body.get("examDate")).isEmpty()) body.put("examDate", str(p.get("examDate")));
        try {
            byte[] pdf = pdfTemplateService.render("个人报告-榆中版", body);
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_PDF);
            headers.setContentLength(pdf.length);
            String fileName = "体检报告_" + str(p.get("name")) + "_" + no + ".pdf";
            headers.setContentDisposition((inline ? ContentDisposition.inline() : ContentDisposition.attachment())
                    .filename(fileName, StandardCharsets.UTF_8).build());
            headers.add("X-Content-Type-Options", "nosniff");
            headers.add("Cache-Control", "no-store");
            return new ResponseEntity<>(pdf, headers, HttpStatus.OK);
        } catch (Exception e) {
            log.warn("[C-REPORT] PDF 生成失败 {}: {}", no, e.getMessage());
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .header("X-Error-Message", "报告生成失败，请稍后再试").build();
        }
    }

    /** 令牌 → 体检号；过期或不存在返回 null。 */
    private String validNo(String token) {
        return tokenStore.noOf(token);
    }

    /**
     * 报告状态：取自报告发放台账 {@code pe_report_dispatch.report_status}
     * （1 待发放 / 2 已发放 / 3 已领取 / 4 已入柜 / 5 待审核 / 6 已封存 / 7 已作废）。
     * 2/3/4/6 视为报告已出可查看下载；1 已生成待发放、5 审核中、7 作废、无记录则提示对应文案。
     */
    private Map<String, Object> reportOf(String no) {
        Map<String, Object> out = new LinkedHashMap<>();
        String status = "";
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT report_status FROM pe_report_dispatch WHERE pe_no=? AND IFNULL(report_status,'')<>'' "
                            + "ORDER BY create_time DESC, id DESC LIMIT 1", no);
            if (!rows.isEmpty()) status = str(rows.get(0).get("report_status"));
        } catch (Exception e) {
            log.warn("[C-REPORT] 读取报告发放状态失败 {}: {}", no, e.getMessage());
        }
        String name;
        String hint;
        boolean ready;
        switch (status) {
            case "2" -> { name = "已发放"; hint = ""; ready = true; }
            case "3" -> { name = "已领取"; hint = ""; ready = true; }
            case "4" -> { name = "已入柜"; hint = ""; ready = true; }
            case "6" -> { name = "已封存"; hint = ""; ready = true; }
            case "1" -> { name = "待发放"; hint = "报告已生成，等待体检中心审核发放后即可查看下载"; ready = false; }
            case "5" -> { name = "待审核"; hint = "总检医师正在审核报告，请稍后再查看"; ready = false; }
            case "7" -> { name = "已作废"; hint = "该报告已作废，请联系体检中心核对"; ready = false; }
            default -> { name = "报告未出"; hint = "报告尚未出具，一般于体检结束后 1~3 个工作日完成"; ready = false; }
        }
        out.put("status", status);
        out.put("statusName", name);
        out.put("ready", ready);
        out.put("hint", hint);
        return out;
    }

    private String conclusionOf(String no) {
        try {
            Map<String, Object> b = personalReportDataService.build(no);
            Object c = b.get("conclusion");
            return c == null ? "" : String.valueOf(c);
        } catch (Exception e) {
            return "";
        }
    }

    /** 姓名脱敏：张*、欧阳** 。 */
    private static String maskName(String name) {
        if (name == null || name.isEmpty()) return "";
        if (name.length() == 1) return name + "*";
        StringBuilder sb = new StringBuilder().append(name.charAt(0));
        for (int i = 1; i < name.length(); i++) sb.append('*');
        return sb.toString();
    }

    private static String ipOf(HttpServletRequest req) {
        if (req == null) return "";
        String h = req.getHeader("X-Forwarded-For");
        return h == null || h.isEmpty() ? String.valueOf(req.getRemoteAddr()) : h.split(",")[0].trim();
    }

    /** 令牌池自行清理过期令牌；此处只清理失败计数与锁。 */
    private void cleanup(long now) {
        FAILS.entrySet().removeIf(e -> e.getValue()[1] > 0 && e.getValue()[1] < now);
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }
}
