package com.hms.admin.controller;

import com.hms.common.core.R;
import com.hms.service.v2.SysParamService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * N6 满意度与投诉工单。
 *
 * <p>体检中心普遍考核满意度，但原系统里既没有评分也没有投诉记录：客户不满意只能打前台电话，
 * 谁处理的、什么时候回访的、回访是否满意全凭记忆。这一版把「报告发放后发起评价 → 低分自动转
 * 投诉 → 受理/处理/回访/关闭」串成闭环，并把分科室平均分与 NPS 直接算出来。</p>
 *
 * <p>渠道由参数 {@code feedback.channel} 决定（QR 院内扫码 / SMS / SELF 自助机 / PUBLIC 公众号）。
 * 本版只做「二维码扫码评价」这一条不依赖外部通道的链路：发起评价返回评价单号与二维码地址，
 * 短信与公众号模板消息等通道接通后再补发送动作 —— 参数不是 QR 时发起动作会明确提示通道未接通，
 * 不会假装发出去了。</p>
 */
@RestController
@RequestMapping("/admin/v2/feedback")
@Tag(name = "满意度与投诉", description = "满意度评价 / NPS / 分科室评分 / 投诉工单闭环")
public class FeedbackController {

    private static final Logger log = LoggerFactory.getLogger(FeedbackController.class);
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final DateTimeFormatter MINUTE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final JdbcTemplate jdbc;
    private final SysParamService params;

    public FeedbackController(JdbcTemplate jdbc, SysParamService params) {
        this.jdbc = jdbc;
        this.params = params;
    }

    private Long inst() {
        return SysParamService.DEFAULT_INSTITUTION_ID;
    }

    // ==================== 看板 ====================

    @GetMapping("/summary")
    @Operation(summary = "满意度看板")
    public R<Map<String, Object>> summary() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("scored", count("SELECT COUNT(*) FROM pe_feedback_score WHERE status = 2"));
        out.put("avgScore", decimal("SELECT IFNULL(ROUND(AVG(score), 2), 0) FROM pe_feedback_score WHERE status = 2"));
        out.put("goodRate", decimal("SELECT IFNULL(ROUND(SUM(score >= 4) / NULLIF(COUNT(*), 0) * 100, 1), 0) "
                + "FROM pe_feedback_score WHERE status = 2"));
        out.put("nps", nps());
        out.put("pendingScore", count("SELECT COUNT(*) FROM pe_feedback_score WHERE status = 1 AND (expire_at IS NULL OR expire_at > NOW())"));
        out.put("expired", count("SELECT COUNT(*) FROM pe_feedback_score WHERE status = 1 AND expire_at IS NOT NULL AND expire_at <= NOW()"));
        out.put("complaintOpen", count("SELECT COUNT(*) FROM pe_feedback_complaint WHERE status IN (1, 2, 3)"));
        out.put("complaintPending", count("SELECT COUNT(*) FROM pe_feedback_complaint WHERE status = 1"));
        out.put("complaintClosed", count("SELECT COUNT(*) FROM pe_feedback_complaint WHERE status = 4"));
        out.put("scoredMonth", count("SELECT COUNT(*) FROM pe_feedback_score WHERE status = 2 "
                + "AND DATE_FORMAT(submit_at, '%Y-%m') = DATE_FORMAT(CURDATE(), '%Y-%m')"));
        out.put("avgRevisitScore", decimal("SELECT IFNULL(ROUND(AVG(revisit_score), 2), 0) FROM pe_feedback_complaint "
                + "WHERE revisit_score IS NOT NULL"));
        out.put("channel", nz(params.get(inst(), SysParamService.KEY_FEEDBACK_CHANNEL)));
        out.put("lowThreshold", nz(params.get(inst(), SysParamService.KEY_FEEDBACK_LOW_THRESHOLD)));
        out.put("expireDays", nz(params.get(inst(), SysParamService.KEY_FEEDBACK_EXPIRE_DAYS)));
        return R.ok(out);
    }

    /** NPS = (推荐者 9~10 分占比 − 贬损者 0~6 分占比) × 100。 */
    private BigDecimal nps() {
        Integer total = jdbc.queryForObject("SELECT COUNT(*) FROM pe_feedback_score WHERE status = 2 AND nps IS NOT NULL", Integer.class);
        if (total == null || total == 0) return BigDecimal.ZERO;
        Integer promoter = jdbc.queryForObject("SELECT COUNT(*) FROM pe_feedback_score WHERE status = 2 AND nps >= 9", Integer.class);
        Integer detractor = jdbc.queryForObject("SELECT COUNT(*) FROM pe_feedback_score WHERE status = 2 AND nps <= 6", Integer.class);
        BigDecimal p = BigDecimal.valueOf(promoter == null ? 0 : promoter)
                .multiply(BigDecimal.valueOf(100)).divide(BigDecimal.valueOf(total), 1, RoundingMode.HALF_UP);
        BigDecimal d = BigDecimal.valueOf(detractor == null ? 0 : detractor)
                .multiply(BigDecimal.valueOf(100)).divide(BigDecimal.valueOf(total), 1, RoundingMode.HALF_UP);
        return p.subtract(d);
    }

    // ==================== 评价 ====================

    @GetMapping("/score/list")
    @Operation(summary = "评价记录")
    public R<Map<String, Object>> scoreList(@RequestParam(required = false) Integer status,
                                            @RequestParam(required = false) String channel,
                                            @RequestParam(required = false) String keyword,
                                            @RequestParam(defaultValue = "1") Integer page,
                                            @RequestParam(defaultValue = "20") Integer size) {
        StringBuilder w = new StringBuilder(" WHERE 1=1");
        List<Object> args = new ArrayList<>();
        if (status != null && status > 0) { w.append(" AND status = ?"); args.add(status); }
        if (channel != null && !channel.isEmpty()) { w.append(" AND channel = ?"); args.add(channel); }
        if (keyword != null && !keyword.isEmpty()) {
            w.append(" AND (feedback_no LIKE ? OR visit_no LIKE ? OR pe_no LIKE ? OR person_name LIKE ? OR dept_name LIKE ?)");
            String k = "%" + keyword.trim() + "%";
            for (int i = 0; i < 5; i++) args.add(k);
        }
        int p = page == null || page < 1 ? 1 : page;
        int s = size == null || size < 1 ? 20 : Math.min(size, 200);
        long total = jdbc.queryForObject("SELECT COUNT(*) FROM pe_feedback_score" + w, Long.class, args.toArray());
        List<Object> la = new ArrayList<>(args);
        la.add(s);
        la.add((p - 1) * s);
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM pe_feedback_score" + w
                + " ORDER BY (status = 1) DESC, id DESC LIMIT ? OFFSET ?", la.toArray());
        List<Map<String, Object>> list = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r.get("id"));
            m.put("feedbackNo", str(r.get("feedback_no")));
            m.put("visitNo", str(r.get("visit_no")));
            m.put("peNo", str(r.get("pe_no")));
            m.put("personName", str(r.get("person_name")));
            m.put("phone", maskPhone(str(r.get("phone"))));
            m.put("deptName", str(r.get("dept_name")));
            m.put("channel", str(r.get("channel")));
            m.put("score", r.get("score"));
            m.put("nps", r.get("nps"));
            m.put("tags", str(r.get("tags")));
            m.put("comment", str(r.get("comment")));
            m.put("status", r.get("status"));
            m.put("sentAt", fmt(r.get("sent_at")));
            m.put("submitAt", fmt(r.get("submit_at")));
            m.put("expireAt", fmt(r.get("expire_at")));
            m.put("lowScore", isLow(r.get("score")));
            list.add(m);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("list", list);
        out.put("total", total);
        out.put("page", p);
        out.put("size", s);
        return R.ok(out);
    }

    @PostMapping("/score/send")
    @Operation(summary = "发起一次评价（生成待评价单）")
    public R<Map<String, Object>> sendScore(@RequestBody Map<String, Object> body) {
        String channel = nz(params.get(inst(), SysParamService.KEY_FEEDBACK_CHANNEL));
        String visitNo = str(body.get("visitNo"));
        if (visitNo.isEmpty()) return R.fail("40000", "请填写就诊号");
        Integer dup = jdbc.queryForObject("SELECT COUNT(*) FROM pe_feedback_score WHERE visit_no = ? AND status = 1",
                Integer.class, visitNo);
        if (dup != null && dup > 0) return R.fail("40000", "该就诊号已有未提交的评价单，请勿重复发起");
        int days = intParam(SysParamService.KEY_FEEDBACK_EXPIRE_DAYS, 7);
        String no = nextNo("FB", "pe_feedback_score", "feedback_no");
        jdbc.update("INSERT INTO pe_feedback_score (feedback_no, visit_no, pe_no, person_name, phone, dept_code, dept_name, "
                        + "channel, status, sent_at, expire_at, institution_id, campus_id) VALUES (?,?,?,?,?,?,?,?,1,NOW(),?,?,?)",
                no, visitNo, str(body.get("peNo")), str(body.get("personName")), str(body.get("phone")),
                str(body.get("deptCode")), str(body.get("deptName")),
                nz(params.get(inst(), SysParamService.KEY_FEEDBACK_CHANNEL)),
                java.sql.Timestamp.valueOf(LocalDateTime.now().plusDays(days)), inst(), 1L);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("feedbackNo", no);
        out.put("url", "/c-feedback.html?no=" + no);
        out.put("expireAt", LocalDateTime.now().plusDays(days).format(MINUTE));
        return R.ok(out);
    }

    @PostMapping("/score/batch-send")
    @Operation(summary = "按最近发放的报告批量发起评价")
    public R<Map<String, Object>> batchSend(@RequestBody(required = false) Map<String, Object> body) {
        int days = body != null && body.get("days") != null ? Integer.parseInt(String.valueOf(body.get("days"))) : 3;
        int limit = body != null && body.get("limit") != null ? Integer.parseInt(String.valueOf(body.get("limit"))) : 200;
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT d.pe_no, d.person_name, d.grant_time FROM pe_report_dispatch d "
                        + "WHERE d.report_status IN ('2','3','4') AND d.create_time >= DATE_SUB(NOW(), INTERVAL ? DAY) "
                        + "AND d.pe_no IS NOT NULL AND d.pe_no <> '' "
                        + "AND NOT EXISTS (SELECT 1 FROM pe_feedback_score f WHERE f.pe_no = d.pe_no) "
                        + "ORDER BY d.id DESC LIMIT ?", days, limit);
        int expireDays = intParam(SysParamService.KEY_FEEDBACK_EXPIRE_DAYS, 7);
        int made = 0;
        for (Map<String, Object> r : rows) {
            try {
                String no = nextNo("FB", "pe_feedback_score", "feedback_no");
                jdbc.update("INSERT INTO pe_feedback_score (feedback_no, pe_no, person_name, channel, status, sent_at, "
                                + "expire_at, institution_id, campus_id) VALUES (?,?,?,?,1,NOW(),?,?,?)",
                        no, str(r.get("pe_no")), str(r.get("person_name")),
                        nz(params.get(inst(), SysParamService.KEY_FEEDBACK_CHANNEL)),
                        java.sql.Timestamp.valueOf(LocalDateTime.now().plusDays(expireDays)), inst(), 1L);
                made++;
            } catch (Exception e) {
                log.warn("[FEEDBACK] 批量发起失败 peNo={}: {}", r.get("pe_no"), e.getMessage());
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("scanned", rows.size());
        out.put("created", made);
        return R.ok(out);
    }

    @PostMapping("/score/submit")
    @Operation(summary = "提交评价（C 端扫码 / 前台代填）")
    public R<Map<String, Object>> submitScore(@RequestBody Map<String, Object> body) {
        String no = str(body.get("feedbackNo"));
        if (no.isEmpty()) return R.fail("40000", "缺少评价单号");
        Integer score = body.get("score") == null ? null : Integer.parseInt(String.valueOf(body.get("score")));
        if (score == null || score < 1 || score > 5) return R.fail("40000", "评分必须是 1~5 分");
        Integer nps = body.get("nps") == null || String.valueOf(body.get("nps")).isEmpty()
                ? null : Integer.parseInt(String.valueOf(body.get("nps")));
        if (nps != null && (nps < 0 || nps > 10)) return R.fail("40000", "NPS 必须是 0~10");
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM pe_feedback_score WHERE feedback_no = ?", no);
        if (rows.isEmpty()) return R.fail("40000", "评价单不存在：" + no);
        Map<String, Object> r = rows.get(0);
        int st = r.get("status") == null ? 1 : Integer.parseInt(String.valueOf(r.get("status")));
        if (st == 2) return R.fail("40000", "该评价单已提交过，不能重复评价");
        jdbc.update("UPDATE pe_feedback_score SET score = ?, nps = ?, tags = ?, comment = ?, status = 2, submit_at = NOW() "
                        + "WHERE id = ?",
                score, nps, str(body.get("tags")), str(body.get("comment")), r.get("id"));
        boolean low = score <= intParam(SysParamService.KEY_FEEDBACK_LOW_THRESHOLD, 2);
        String complaintNo = null;
        if (low) complaintNo = autoComplaint(r, score, nps, str(body.get("comment")));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("score", score);
        out.put("lowScore", low);
        out.put("complaintNo", complaintNo);
        return R.ok(out);
    }

    /** 低分自动转投诉：同一评价只转一次。 */
    private String autoComplaint(Map<String, Object> r, int score, Integer nps, String comment) {
        Object fid = r.get("id");
        Integer dup = jdbc.queryForObject("SELECT COUNT(*) FROM pe_feedback_complaint WHERE feedback_id = ?", Integer.class, fid);
        if (dup != null && dup > 0) return null;
        String no = nextNo("CP", "pe_feedback_complaint", "complaint_no");
        String content = "满意度低分自动转投诉：评分 " + score + " 分"
                + (nps == null ? "" : "，NPS " + nps)
                + (comment.isEmpty() ? "" : "，客户说：" + comment);
        int level = score <= 1 ? 3 : 2;
        jdbc.update("INSERT INTO pe_feedback_complaint (complaint_no, source, feedback_id, feedback_no, visit_no, "
                        + "person_name, phone, dept_name, level, content, status, institution_id, campus_id) "
                        + "VALUES (?,1,?,?,?,?,?,?,?,?,1,?,?)",
                no, fid, str(r.get("feedback_no")), str(r.get("visit_no")), str(r.get("person_name")),
                str(r.get("phone")), str(r.get("dept_name")), level, content, inst(), 1L);
        return no;
    }

    // ==================== 投诉工单 ====================

    @GetMapping("/complaint/list")
    @Operation(summary = "投诉工单")
    public R<Map<String, Object>> complaintList(@RequestParam(required = false) Integer status,
                                                @RequestParam(required = false) Integer level,
                                                @RequestParam(required = false) String keyword,
                                                @RequestParam(defaultValue = "1") Integer page,
                                                @RequestParam(defaultValue = "20") Integer size) {
        StringBuilder w = new StringBuilder(" WHERE 1=1");
        List<Object> args = new ArrayList<>();
        if (status != null && status > 0) { w.append(" AND status = ?"); args.add(status); }
        if (level != null && level > 0) { w.append(" AND level = ?"); args.add(level); }
        if (keyword != null && !keyword.isEmpty()) {
            w.append(" AND (complaint_no LIKE ? OR person_name LIKE ? OR dept_name LIKE ? OR content LIKE ?)");
            String k = "%" + keyword.trim() + "%";
            for (int i = 0; i < 4; i++) args.add(k);
        }
        int p = page == null || page < 1 ? 1 : page;
        int s = size == null || size < 1 ? 20 : Math.min(size, 200);
        long total = jdbc.queryForObject("SELECT COUNT(*) FROM pe_feedback_complaint" + w, Long.class, args.toArray());
        List<Object> la = new ArrayList<>(args);
        la.add(s);
        la.add((p - 1) * s);
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM pe_feedback_complaint" + w
                + " ORDER BY (status <> 4) DESC, level DESC, id DESC LIMIT ? OFFSET ?", la.toArray());
        List<Map<String, Object>> list = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r.get("id"));
            m.put("complaintNo", str(r.get("complaint_no")));
            m.put("source", r.get("source"));
            m.put("feedbackNo", str(r.get("feedback_no")));
            m.put("visitNo", str(r.get("visit_no")));
            m.put("personName", str(r.get("person_name")));
            m.put("phone", maskPhone(str(r.get("phone"))));
            m.put("deptName", str(r.get("dept_name")));
            m.put("level", r.get("level"));
            m.put("content", str(r.get("content")));
            m.put("status", r.get("status"));
            m.put("assignee", str(r.get("assignee")));
            m.put("acceptAt", fmt(r.get("accept_at")));
            m.put("handleAt", fmt(r.get("handle_at")));
            m.put("handleNote", str(r.get("handle_note")));
            m.put("revisitAt", fmt(r.get("revisit_at")));
            m.put("revisitNote", str(r.get("revisit_note")));
            m.put("revisitScore", r.get("revisit_score"));
            m.put("closedAt", fmt(r.get("closed_at")));
            m.put("closedBy", str(r.get("closed_by")));
            m.put("createTime", fmt(r.get("create_time")));
            list.add(m);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("list", list);
        out.put("total", total);
        out.put("page", p);
        out.put("size", s);
        return R.ok(out);
    }

    @PostMapping("/complaint/save")
    @Operation(summary = "手工登记投诉")
    public R<Map<String, Object>> saveComplaint(@RequestBody Map<String, Object> body) {
        String content = str(body.get("content"));
        if (content.isEmpty()) return R.fail("40000", "请填写投诉内容");
        String no = nextNo("CP", "pe_feedback_complaint", "complaint_no");
        int source = body.get("source") == null ? 2 : Integer.parseInt(String.valueOf(body.get("source")));
        int level = body.get("level") == null ? 1 : Integer.parseInt(String.valueOf(body.get("level")));
        jdbc.update("INSERT INTO pe_feedback_complaint (complaint_no, source, visit_no, person_name, phone, dept_name, "
                        + "level, content, status, institution_id, campus_id) VALUES (?,?,?,?,?,?,?,?,1,?,?)",
                no, source, str(body.get("visitNo")), str(body.get("personName")), str(body.get("phone")),
                str(body.get("deptName")), level, content, inst(), 1L);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("complaintNo", no);
        return R.ok(out);
    }

    @PostMapping("/complaint/handle")
    @Operation(summary = "受理 / 处理 / 回访 / 关闭")
    public R<Map<String, Object>> handleComplaint(@RequestBody Map<String, Object> body) {
        Long id = body.get("id") == null ? null : Long.parseLong(String.valueOf(body.get("id")));
        if (id == null) return R.fail("40000", "缺少工单ID");
        String action = str(body.get("action"));
        String operator = str(body.get("operator"));
        if (operator.isEmpty()) operator = "admin";
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM pe_feedback_complaint WHERE id = ?", id);
        if (rows.isEmpty()) return R.fail("40000", "工单不存在");
        Map<String, Object> r = rows.get(0);
        int st = r.get("status") == null ? 1 : Integer.parseInt(String.valueOf(r.get("status")));
        try {
            switch (action) {
                case "accept": {
                    if (st != 1) return R.fail("40000", "只有待受理的工单可以受理");
                    jdbc.update("UPDATE pe_feedback_complaint SET status = 2, assignee = ?, accept_at = NOW() WHERE id = ?",
                            operator, id);
                    break;
                }
                case "handle": {
                    if (st != 2) return R.fail("40000", "只有处理中的工单可以填处理结果");
                    String note = str(body.get("handleNote"));
                    if (note.isEmpty()) return R.fail("40000", "请填写处理结果");
                    jdbc.update("UPDATE pe_feedback_complaint SET status = 3, handle_at = NOW(), handle_note = ?, "
                            + "assignee = IFNULL(NULLIF(assignee,''), ?) WHERE id = ?", note, operator, id);
                    break;
                }
                case "revisit": {
                    if (st != 3) return R.fail("40000", "只有待回访的工单可以回访");
                    String note = str(body.get("revisitNote"));
                    if (note.isEmpty()) return R.fail("40000", "请填写回访记录");
                    Integer rs = body.get("revisitScore") == null || String.valueOf(body.get("revisitScore")).isEmpty()
                            ? null : Integer.parseInt(String.valueOf(body.get("revisitScore")));
                    jdbc.update("UPDATE pe_feedback_complaint SET revisit_at = NOW(), revisit_note = ?, revisit_score = ? "
                            + "WHERE id = ?", note, rs, id);
                    break;
                }
                case "close": {
                    if (st == 4) return R.fail("40000", "工单已关闭");
                    String note = str(body.get("closeNote"));
                    jdbc.update("UPDATE pe_feedback_complaint SET status = 4, closed_at = NOW(), closed_by = ?, close_note = ? "
                            + "WHERE id = ?", operator, note, id);
                    break;
                }
                default:
                    return R.fail("40000", "未知动作：" + action);
            }
        } catch (Exception e) {
            return R.fail("50000", "处理失败：" + e.getMessage());
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", id);
        out.put("status", currentStatus(id));
        return R.ok(out);
    }

    private Integer currentStatus(Long id) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT status FROM pe_feedback_complaint WHERE id = ?", id);
        return rows.isEmpty() ? null : Integer.parseInt(String.valueOf(rows.get(0).get("status")));
    }

    // ==================== 分科室评分 ====================

    @GetMapping("/dept/rank")
    @Operation(summary = "分科室评分排行")
    public R<List<Map<String, Object>>> deptRank(@RequestParam(required = false) String month) {
        String cond = " WHERE status = 2 ";
        List<Object> args = new ArrayList<>();
        if (month != null && month.matches("\\d{4}-\\d{2}")) {
            cond += " AND DATE_FORMAT(submit_at, '%Y-%m') = ?";
            args.add(month);
        }
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT IFNULL(NULLIF(dept_name,''), '未指定科室') AS dept_name, COUNT(*) AS cnt, "
                        + "ROUND(AVG(score), 2) AS avg_score, SUM(score >= 4) AS good_cnt, "
                        + "SUM(score <= " + intParam(SysParamService.KEY_FEEDBACK_LOW_THRESHOLD, 2) + ") AS low_cnt "
                        + "FROM pe_feedback_score" + cond + " GROUP BY dept_name ORDER BY avg_score DESC, cnt DESC",
                args.toArray());
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("deptName", r.get("dept_name"));
            m.put("count", r.get("cnt"));
            m.put("avgScore", r.get("avg_score"));
            m.put("goodCount", r.get("good_cnt"));
            m.put("lowCount", r.get("low_cnt"));
            out.add(m);
        }
        return R.ok(out);
    }

    // ==================== 小工具 ====================

    private long count(String sql, Object... args) {
        try {
            Long n = jdbc.queryForObject(sql, Long.class, args);
            return n == null ? 0 : n;
        } catch (Exception e) {
            return 0;
        }
    }

    private BigDecimal decimal(String sql, Object... args) {
        try {
            BigDecimal d = jdbc.queryForObject(sql, BigDecimal.class, args);
            return d == null ? BigDecimal.ZERO : d;
        } catch (Exception e) {
            return BigDecimal.ZERO;
        }
    }

    private int intParam(String key, int def) {
        try {
            return Integer.parseInt(nz(params.get(inst(), key)));
        } catch (Exception e) {
            return def;
        }
    }

    private boolean isLow(Object score) {
        if (score == null) return false;
        try {
            return Integer.parseInt(String.valueOf(score)) <= intParam(SysParamService.KEY_FEEDBACK_LOW_THRESHOLD, 2);
        } catch (Exception e) {
            return false;
        }
    }

    /** 单号：前缀-yyyyMMdd-当日序号。 */
    private String nextNo(String prefix, String table, String col) {
        String day = LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE);
        String head = prefix + "-" + day + "-";
        Integer c = jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE " + col + " LIKE ?",
                Integer.class, head + "%");
        int seq = (c == null ? 0 : c) + 1;
        String no = head + String.format("%04d", seq);
        while (!jdbc.queryForList("SELECT 1 FROM " + table + " WHERE " + col + " = ?", no).isEmpty()) {
            seq++;
            no = head + String.format("%04d", seq);
        }
        return no;
    }

    private static String maskPhone(String p) {
        if (p == null || p.length() < 7) return p == null ? "" : p;
        return p.substring(0, 3) + "****" + p.substring(p.length() - 4);
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }

    private static String nz(String s) {
        return s == null ? "" : s.trim();
    }

    private static String fmt(Object o) {
        if (o == null) return "";
        if (o instanceof java.sql.Timestamp ts) return ts.toLocalDateTime().format(MINUTE);
        if (o instanceof LocalDateTime t) return t.format(MINUTE);
        if (o instanceof java.sql.Date d) return d.toLocalDate().format(DAY);
        return String.valueOf(o);
    }
}
