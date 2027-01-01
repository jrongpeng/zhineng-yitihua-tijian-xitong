package com.hms.admin.controller;

import com.hms.common.core.R;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.PostConstruct;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.nio.charset.StandardCharsets;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 排队叫号与导检（P1-3）。
 *
 * <p>三段：①分诊取号（{@code pe_queue_ticket}：科室 × 日期 × 票号，优先队列按「优先标记 + 先来先服务」排序）；
 * ②检查室叫号（{@code pe_queue_room}：科室下的窗口号，叫号时把票绑到窗口）；
 * ③留痕与统计（{@code pe_queue_log} 全动作流水 + 候检/检查时长）。</p>
 *
 * <p>状态机：1 等待 → 2 已呼号 → 3 检查中 → 4 已完成；1/2 → 5 过号（可回叫回 2）；1/2/5 → 6 已取消。
 * 过号票不参与「叫下一位」自动挑选，只能显式回叫。</p>
 *
 * <p>大屏：{@link #screen} 一次取全量快照，{@link #screenStream} 用 SSE 每 3 秒推一次同样的快照；
 * 前端 EventSource 失败会回落成轮询，不影响使用。语音播报在前端用浏览器 speechSynthesis，服务端不出声。</p>
 */
@RestController
@RequestMapping("/admin/v2/queue")
@Tag(name = "排队叫号", description = "分诊取号、科室队列、检查室叫号、大屏快照与 SSE、候检统计")
public class QueueController {

    private static final Logger log = LoggerFactory.getLogger(QueueController.class);

    /** 票状态 */
    public static final int ST_WAITING = 1;
    public static final int ST_CALLING = 2;
    public static final int ST_TESTING = 3;
    public static final int ST_FINISHED = 4;
    public static final int ST_SKIPPED = 5;
    public static final int ST_CANCELED = 6;

    private static final DateTimeFormatter D = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final DateTimeFormatter DT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final JdbcTemplate jdbc;

    /** 大屏 SSE 连接：seq → (emitter, date, deptCode) */
    private final Map<Long, ScreenSub> subs = new ConcurrentHashMap<>();
    private final AtomicLong subSeq = new AtomicLong();
    private ScheduledExecutorService ticker;

    public QueueController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    private static class ScreenSub {
        final SseEmitter emitter;
        final String date;
        final String deptCode;

        ScreenSub(SseEmitter e, String d, String c) {
            this.emitter = e;
            this.date = d;
            this.deptCode = c;
        }
    }

    // ============================================================ 自举

    @PostConstruct
    public void bootstrap() {
        try {
            ClassPathResource res = new ClassPathResource("queue-upgrade.sql");
            String text = new String(res.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            if (text.startsWith("\uFEFF")) text = text.substring(1);
            int ok = 0, total = 0;
            for (String st : text.split(";")) {
                String s = st.replaceAll("(?m)^\\s*--.*$", "").trim();
                if (s.isEmpty()) continue;
                total++;
                try { jdbc.execute(s); ok++; } catch (Exception e) { log.warn("[QUEUE-DDL] 跳过: {}", e.getMessage()); }
            }
            log.info("[QUEUE-DDL] 排队叫号表就绪，执行 {}/{} 条语句", ok, total);
        } catch (Exception e) {
            log.warn("[QUEUE-DDL] 自举失败（可手动执行 sql/queue-call.sql）: {}", e.getMessage());
        }
        // 每个启用科室默认 1 号检查室（幂等）
        try {
            int n = jdbc.update("INSERT IGNORE INTO pe_queue_room(institution_id, dept_code, dept_name, room_no, room_name, sort_no) "
                    + "SELECT 0, d.dept_code, d.dept_name, '1', CONCAT(d.dept_name, '1号检查室'), 10 "
                    + "FROM pe_exam_dept d WHERE d.status_flag = 1");
            log.info("[QUEUE-DDL] 默认检查室补齐 {} 条", n);
        } catch (Exception e) {
            log.warn("[QUEUE-DDL] 默认检查室补齐跳过: {}", e.getMessage());
        }
    }

    // ============================================================ 看板与列表

    @Operation(summary = "当日队列概览（KPI）")
    @GetMapping("/summary")
    public R<Map<String, Object>> summary(@RequestParam(required = false) String date) {
        String d = date == null || date.isBlank() ? LocalDate.now().format(D) : date;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("date", d);

        Map<String, Object> cnt = jdbc.queryForMap(
                "SELECT COUNT(*) AS issued, "
                        + "SUM(CASE WHEN status = 1 THEN 1 ELSE 0 END) AS waiting, "
                        + "SUM(CASE WHEN status = 2 THEN 1 ELSE 0 END) AS calling, "
                        + "SUM(CASE WHEN status = 3 THEN 1 ELSE 0 END) AS testing, "
                        + "SUM(CASE WHEN status = 4 THEN 1 ELSE 0 END) AS finished, "
                        + "SUM(CASE WHEN status = 5 THEN 1 ELSE 0 END) AS skipped, "
                        + "SUM(CASE WHEN status = 6 THEN 1 ELSE 0 END) AS canceled, "
                        + "SUM(CASE WHEN priority = 1 AND status IN (1,2,3) THEN 1 ELSE 0 END) AS priorityNow, "
                        + "AVG(wait_seconds) AS avgWaitSec "
                        + "FROM pe_queue_ticket WHERE queue_date = ?", d);
        putNum(out, "issued", cnt.get("issued"));
        putNum(out, "waiting", cnt.get("waiting"));
        putNum(out, "calling", cnt.get("calling"));
        putNum(out, "testing", cnt.get("testing"));
        putNum(out, "finished", cnt.get("finished"));
        putNum(out, "skipped", cnt.get("skipped"));
        putNum(out, "canceled", cnt.get("canceled"));
        putNum(out, "priorityNow", cnt.get("priorityNow"));
        long avg = cnt.get("avgWaitSec") == null ? 0L : Math.round(num(cnt.get("avgWaitSec")));
        out.put("avgWaitSec", avg);
        out.put("avgWaitMin", Math.round(avg / 6.0) / 10.0);

        Integer longest = jdbc.queryForObject(
                "SELECT IFNULL(MAX(TIMESTAMPDIFF(SECOND, issued_at, NOW())), 0) FROM pe_queue_ticket "
                        + "WHERE queue_date = ? AND status = 1", Integer.class, d);
        out.put("longestWaitSec", longest == null ? 0 : longest);

        Integer rooms = jdbc.queryForObject("SELECT COUNT(*) FROM pe_queue_room WHERE status_flag = 1", Integer.class);
        out.put("roomCount", rooms == null ? 0 : rooms);

        List<Map<String, Object>> depts = jdbc.queryForList(
                "SELECT dept_code AS deptCode, dept_name AS deptName, COUNT(*) AS waiting FROM pe_queue_ticket "
                        + "WHERE queue_date = ? AND status = 1 GROUP BY dept_code, dept_name ORDER BY waiting DESC", d);
        out.put("waitingByDept", depts);
        return R.ok(out);
    }

    @Operation(summary = "科室队列看板（等待/检查中/完成/过号/平均候检）")
    @GetMapping("/board")
    public R<Map<String, Object>> board(@RequestParam(required = false) String date) {
        String d = date == null || date.isBlank() ? LocalDate.now().format(D) : date;
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT t.dept_code AS deptCode, t.dept_name AS deptName, "
                        + "SUM(CASE WHEN t.status = 1 THEN 1 ELSE 0 END) AS waiting, "
                        + "SUM(CASE WHEN t.status = 2 THEN 1 ELSE 0 END) AS calling, "
                        + "SUM(CASE WHEN t.status = 3 THEN 1 ELSE 0 END) AS testing, "
                        + "SUM(CASE WHEN t.status = 4 THEN 1 ELSE 0 END) AS finished, "
                        + "SUM(CASE WHEN t.status = 5 THEN 1 ELSE 0 END) AS skipped, "
                        + "COUNT(*) AS issued, "
                        + "ROUND(AVG(t.wait_seconds) / 60, 1) AS avgWaitMin, "
                        + "ROUND(MAX(CASE WHEN t.status = 1 THEN TIMESTAMPDIFF(SECOND, t.issued_at, NOW()) ELSE 0 END) / 60, 1) AS longestWaitMin "
                        + "FROM pe_queue_ticket t WHERE t.queue_date = ? "
                        + "GROUP BY t.dept_code, t.dept_name ORDER BY waiting DESC, issued DESC", d);
        // 补上没有任何票但启用的科室，让分诊台看到全量科室
        List<Map<String, Object>> allDepts = jdbc.queryForList(
                "SELECT dept_code AS deptCode, dept_name AS deptName FROM pe_exam_dept WHERE status_flag = 1 ORDER BY sort_no, id");
        Set<String> has = new HashSet<>();
        for (Map<String, Object> r : rows) has.add(str(r.get("deptCode")));
        for (Map<String, Object> dd : allDepts) {
            String code = str(dd.get("deptCode"));
            if (has.contains(code)) continue;
            Map<String, Object> z = new LinkedHashMap<>();
            z.put("deptCode", code);
            z.put("deptName", dd.get("deptName"));
            z.put("waiting", 0);
            z.put("calling", 0);
            z.put("testing", 0);
            z.put("finished", 0);
            z.put("skipped", 0);
            z.put("issued", 0);
            z.put("avgWaitMin", 0);
            z.put("longestWaitMin", 0);
            rows.add(z);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("date", d);
        out.put("rows", rows);
        return R.ok(out);
    }

    @Operation(summary = "队列明细（分页）")
    @GetMapping("/list")
    public R<Map<String, Object>> list(@RequestParam(required = false) String date,
                                       @RequestParam(required = false) String deptCode,
                                       @RequestParam(required = false) Integer status,
                                       @RequestParam(required = false) String keyword,
                                       @RequestParam(defaultValue = "1") int page,
                                       @RequestParam(defaultValue = "20") int size) {
        String d = date == null || date.isBlank() ? LocalDate.now().format(D) : date;
        StringBuilder w = new StringBuilder(" WHERE queue_date = ? ");
        List<Object> args = new ArrayList<>();
        args.add(d);
        if (deptCode != null && !deptCode.isBlank()) { w.append(" AND dept_code = ? "); args.add(deptCode); }
        if (status != null && status > 0) { w.append(" AND status = ? "); args.add(status); }
        if (keyword != null && !keyword.isBlank()) {
            w.append(" AND (ticket_no LIKE ? OR person_name LIKE ? OR IFNULL(pe_no,'') LIKE ? OR IFNULL(phone,'') LIKE ?) ");
            String kw = "%" + keyword.trim() + "%";
            args.add(kw); args.add(kw); args.add(kw); args.add(kw);
        }
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM pe_queue_ticket " + w, Long.class, args.toArray());
        int p = Math.max(1, page);
        int s = Math.min(200, Math.max(1, size));
        List<Object> qa = new ArrayList<>(args);
        qa.add(s);
        qa.add((p - 1) * s);
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, queue_date AS queueDate, dept_code AS deptCode, dept_name AS deptName, ticket_no AS ticketNo, "
                        + "seq_no AS seqNo, pe_no AS peNo, person_name AS personName, sex_name AS sexName, age, phone, "
                        + "unit_name AS unitName, priority, priority_reason AS priorityReason, source, status, room_no AS roomNo, "
                        + "call_count AS callCount, "
                        + "DATE_FORMAT(issued_at, '%H:%i:%s') AS issuedAt, "
                        + "DATE_FORMAT(first_call_at, '%H:%i:%s') AS firstCallAt, "
                        + "DATE_FORMAT(start_at, '%H:%i:%s') AS startAt, "
                        + "DATE_FORMAT(finish_at, '%H:%i:%s') AS finishAt, "
                        + "wait_seconds AS waitSeconds, serve_seconds AS serveSeconds, "
                        + "TIMESTAMPDIFF(SECOND, issued_at, NOW()) AS nowWaitSeconds, operator, remark "
                        + "FROM pe_queue_ticket " + w + " ORDER BY priority DESC, seq_no ASC LIMIT ? OFFSET ?", qa.toArray());
        for (Map<String, Object> r : rows) r.put("statusText", statusText(intOf(r.get("status"))));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("list", rows);
        out.put("total", total == null ? 0 : total.intValue());
        out.put("date", d);
        return R.ok(out);
    }

    @Operation(summary = "叫号流水（分页）")
    @GetMapping("/logs")
    public R<Map<String, Object>> logs(@RequestParam(required = false) String date,
                                       @RequestParam(required = false) String deptCode,
                                       @RequestParam(defaultValue = "1") int page,
                                       @RequestParam(defaultValue = "20") int size) {
        String d = date == null || date.isBlank() ? LocalDate.now().format(D) : date;
        StringBuilder w = new StringBuilder(" WHERE queue_date = ? ");
        List<Object> args = new ArrayList<>();
        args.add(d);
        if (deptCode != null && !deptCode.isBlank()) { w.append(" AND dept_code = ? "); args.add(deptCode); }
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM pe_queue_log " + w, Long.class, args.toArray());
        List<Object> qa = new ArrayList<>(args);
        int s = Math.min(200, Math.max(1, size));
        qa.add(s);
        qa.add((Math.max(1, page) - 1) * s);
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, ticket_no AS ticketNo, pe_no AS peNo, dept_code AS deptCode, action, "
                        + "from_status AS fromStatus, to_status AS toStatus, room_no AS roomNo, detail, operator, "
                        + "DATE_FORMAT(created_at, '%H:%i:%s') AS at, created_at AS createdAt "
                        + "FROM pe_queue_log " + w + " ORDER BY id DESC LIMIT ? OFFSET ?", qa.toArray());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("list", rows);
        out.put("total", total == null ? 0 : total.intValue());
        return R.ok(out);
    }

    @Operation(summary = "可入队的在检人员（按日期/科室，排除已在队列未完成的人）")
    @GetMapping("/persons")
    public R<Map<String, Object>> persons(@RequestParam(required = false) String date,
                                          @RequestParam(required = false) String deptCode,
                                          @RequestParam(required = false) String keyword) {
        String d = date == null || date.isBlank() ? LocalDate.now().format(D) : date;
        StringBuilder sql = new StringBuilder(
                "SELECT p.pe_no AS peNo, p.name, p.sex_name AS sexName, "
                        + "TIMESTAMPDIFF(YEAR, p.birthday, CURDATE()) AS age, p.phone, "
                        + "IFNULL(p.work_unit,'') AS unitName, IFNULL(p.dept_name,'') AS regDept, "
                        + "IFNULL(p.unit_package_name,'') AS pkgName, p.breakfast_flag AS breakfastFlag "
                        + "FROM pe_person p WHERE p.register_date = ? AND p.person_status IN (10, 20) ");
        List<Object> args = new ArrayList<>();
        args.add(d);
        if (deptCode != null && !deptCode.isBlank()) {
            sql.append(" AND NOT EXISTS (SELECT 1 FROM pe_queue_ticket t WHERE t.queue_date = ? AND t.dept_code = ? "
                    + "AND t.pe_no = p.pe_no AND t.status IN (1,2,3)) ");
            args.add(d); args.add(deptCode);
        }
        if (keyword != null && !keyword.isBlank()) {
            sql.append(" AND (p.name LIKE ? OR IFNULL(p.pe_no,'') LIKE ? OR IFNULL(p.phone,'') LIKE ?) ");
            String kw = "%" + keyword.trim() + "%";
            args.add(kw); args.add(kw); args.add(kw);
        }
        sql.append(" ORDER BY p.breakfast_flag DESC, p.pe_no DESC LIMIT 300");
        List<Map<String, Object>> rows = jdbc.queryForList(sql.toString(), args.toArray());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("date", d);
        out.put("list", rows);
        out.put("total", rows.size());
        return R.ok(out);
    }

    // ============================================================ 取号

    @Operation(summary = "取号（单人）")
    @PostMapping("/issue")
    @Transactional
    public R<Map<String, Object>> issue(@RequestBody Map<String, Object> body) {
        String date = str(body.get("date"));
        if (date.isEmpty()) date = LocalDate.now().format(D);
        try { LocalDate.parse(date, D); } catch (Exception e) { return R.fail("40000", "日期格式不正确：" + date); }
        String deptCode = str(body.get("deptCode"));
        if (deptCode.isEmpty()) return R.fail("40000", "请选择科室");
        String peNo = str(body.get("peNo"));

        String deptName = str(body.get("deptName"));
        if (deptName.isEmpty()) deptName = deptName(deptCode);

        String personName = str(body.get("personName"));
        String sexName = str(body.get("sexName"));
        String phone = str(body.get("phone"));
        String unitName = str(body.get("unitName"));
        Integer age = body.get("age") == null ? null : intOf(body.get("age"));
        Integer priority = body.get("priority") == null ? null : intOf(body.get("priority"));
        String priorityReason = str(body.get("priorityReason"));
        String source = str(body.get("source"));
        if (source.isEmpty()) source = "ONSITE";
        String operator = str(body.get("operator"));
        if (operator.isEmpty()) operator = "admin";

        if (!peNo.isEmpty()) {
            List<Map<String, Object>> ps = jdbc.queryForList(
                    "SELECT name, sex_name AS sexName, TIMESTAMPDIFF(YEAR, birthday, CURDATE()) AS age, phone, "
                            + "IFNULL(work_unit,'') AS unitName FROM pe_person WHERE pe_no = ? LIMIT 1", peNo);
            if (!ps.isEmpty()) {
                Map<String, Object> p = ps.get(0);
                if (personName.isEmpty()) personName = str(p.get("name"));
                if (sexName.isEmpty()) sexName = str(p.get("sexName"));
                if (age == null) age = p.get("age") == null ? null : intOf(p.get("age"));
                if (phone.isEmpty()) phone = str(p.get("phone"));
                if (unitName.isEmpty()) unitName = str(p.get("unitName"));
            } else if (personName.isEmpty()) {
                return R.fail("40400", "体检号不存在：" + peNo);
            }
            // 同科室当天重复取号（未完成）拦截
            List<Map<String, Object>> dup = jdbc.queryForList(
                    "SELECT ticket_no AS ticketNo, status FROM pe_queue_ticket "
                            + "WHERE queue_date = ? AND dept_code = ? AND pe_no = ? AND status IN (1,2,3) LIMIT 1",
                    date, deptCode, peNo);
            if (!dup.isEmpty()) {
                return R.fail("40900", "该人员在该科室已有排队中票号 " + str(dup.get(0).get("ticketNo"))
                        + "（" + statusText(intOf(dup.get(0).get("status"))) + "），请勿重复取号");
            }
        }
        if (personName.isEmpty()) return R.fail("40000", "请填写姓名或选择体检号");

        // 优先规则：未显式指定时，≥70 岁自动优先
        if (priority == null) {
            if (age != null && age >= 70) { priority = 1; if (priorityReason.isEmpty()) priorityReason = "≥70 岁"; }
            else priority = 0;
        }
        if (priority == 1 && priorityReason.isEmpty()) priorityReason = "优先";

        int seq = nextSeq(date, deptCode);
        String ticketNo = ticketNo(deptCode, seq);
        Long id = insertTicket(date, deptCode, deptName, ticketNo, seq, peNo, personName, sexName, age, phone,
                unitName, priority, priorityReason, source, operator, str(body.get("remark")));
        writeLog(id, date, deptCode, ticketNo, peNo, "ISSUE", null, ST_WAITING, null, "取号", operator);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", id);
        out.put("ticketNo", ticketNo);
        out.put("seqNo", seq);
        out.put("queueDate", date);
        out.put("deptCode", deptCode);
        out.put("deptName", deptName);
        out.put("personName", personName);
        out.put("priority", priority);
        out.put("priorityReason", priorityReason);
        out.put("status", ST_WAITING);
        out.put("statusText", statusText(ST_WAITING));
        out.put("aheadCount", aheadCount(date, deptCode, priority, seq));
        return R.ok(out);
    }

    @Operation(summary = "批量取号（单位批次/团队一键入队）")
    @PostMapping("/issue/batch")
    @Transactional
    public R<Map<String, Object>> issueBatch(@RequestBody Map<String, Object> body) {
        String date = str(body.get("date"));
        if (date.isEmpty()) date = LocalDate.now().format(D);
        String deptCode = str(body.get("deptCode"));
        if (deptCode.isEmpty()) return R.fail("40000", "请选择科室");
        Object raw = body.get("peNos");
        List<String> peNos = new ArrayList<>();
        if (raw instanceof List<?> l) {
            for (Object o : l) { String s = str(o); if (!s.isEmpty()) peNos.add(s); }
        }
        if (peNos.isEmpty()) return R.fail("40000", "请提供体检号列表");

        int ok = 0;
        List<Map<String, Object>> failed = new ArrayList<>();
        for (String peNo : peNos) {
            Map<String, Object> one = new LinkedHashMap<>(body);
            one.put("peNo", peNo);
            one.remove("peNos");
            R<Map<String, Object>> r = issue(one);
            if ("0".equals(r.getCode())) ok++;
            else {
                Map<String, Object> f = new LinkedHashMap<>();
                f.put("peNo", peNo);
                f.put("reason", r.getMessage());
                failed.add(f);
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("date", date);
        out.put("deptCode", deptCode);
        out.put("requested", peNos.size());
        out.put("issued", ok);
        out.put("failed", failed);
        return R.ok(out);
    }

    // ============================================================ 叫号

    @Operation(summary = "叫下一位（优先队列：优先标记在前，先来先服务）")
    @PostMapping("/next")
    public R<Map<String, Object>> next(@RequestBody Map<String, Object> body) {
        String date = str(body.get("date"));
        if (date.isEmpty()) date = LocalDate.now().format(D);
        String deptCode = str(body.get("deptCode"));
        if (deptCode.isEmpty()) return R.fail("40000", "请选择科室");
        List<Map<String, Object>> ws = jdbc.queryForList(
                "SELECT id FROM pe_queue_ticket WHERE queue_date = ? AND dept_code = ? AND status = 1 "
                        + "ORDER BY priority DESC, seq_no ASC LIMIT 1", date, deptCode);
        if (ws.isEmpty()) return R.fail("40400", "该科室当前没有等待中的人员");
        Map<String, Object> one = new LinkedHashMap<>();
        one.put("id", ws.get(0).get("id"));
        one.put("roomNo", body.get("roomNo"));
        one.put("operator", body.get("operator"));
        return call(one);
    }

    @Operation(summary = "呼号（等待/过号 → 已呼号，绑定窗口）")
    @PostMapping("/call")
    public R<Map<String, Object>> call(@RequestBody Map<String, Object> body) {
        Long id = body.get("id") == null ? null : longOf(body.get("id"));
        if (id == null) return R.fail("40000", "缺少票 id");
        Map<String, Object> t = ticket(id);
        if (t == null) return R.fail("40400", "票不存在");
        int st = intOf(t.get("status"));
        if (st == ST_FINISHED) return R.fail("40900", "该票已完成，无需再呼号");
        if (st == ST_CANCELED) return R.fail("40900", "该票已取消");
        if (st == ST_TESTING) return R.fail("40900", "该人员正在检查中");
        String date = str(t.get("queueDate"));
        String deptCode = str(t.get("deptCode"));
        String roomNo = str(body.get("roomNo"));
        if (roomNo.isEmpty()) roomNo = firstRoom(deptCode);
        String operator = str(body.get("operator"));
        if (operator.isEmpty()) operator = "admin";

        jdbc.update("UPDATE pe_queue_ticket SET status = ?, room_no = ?, call_count = call_count + 1, "
                        + "first_call_at = IFNULL(first_call_at, NOW()), last_call_at = NOW(), operator = ? WHERE id = ?",
                ST_CALLING, roomNo, operator, id);
        writeLog(id, date, deptCode, str(t.get("ticketNo")), str(t.get("peNo")),
                st == ST_SKIPPED ? "RECALL" : "CALL", st, ST_CALLING, roomNo,
                st == ST_SKIPPED ? "过号回叫" : "呼号", operator);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", id);
        out.put("ticketNo", str(t.get("ticketNo")));
        out.put("personName", str(t.get("personName")));
        out.put("roomNo", roomNo);
        out.put("roomName", roomName(deptCode, roomNo));
        out.put("callCount", intOf(t.get("callCount")) + 1);
        out.put("status", ST_CALLING);
        out.put("statusText", statusText(ST_CALLING));
        out.put("voice", "请 " + str(t.get("personName")) + " 到 " + roomName(deptCode, roomNo));
        out.put("calledAt", LocalDateTime.now().format(DT));
        return R.ok(out);
    }

    @Operation(summary = "开始检查（已呼号 → 检查中）")
    @PostMapping("/start")
    public R<Boolean> start(@RequestBody Map<String, Object> body) {
        Long id = body.get("id") == null ? null : longOf(body.get("id"));
        if (id == null) return R.fail("40000", "缺少票 id");
        Map<String, Object> t = ticket(id);
        if (t == null) return R.fail("40400", "票不存在");
        int st = intOf(t.get("status"));
        if (st == ST_TESTING) return R.ok(true);
        if (st != ST_CALLING) return R.fail("40900", "只有「已呼号」的票能开始检查（当前：" + statusText(st) + "）");
        jdbc.update("UPDATE pe_queue_ticket SET status = ?, start_at = NOW(), operator = ? WHERE id = ?",
                ST_TESTING, op(body), id);
        writeLog(id, str(t.get("queueDate")), str(t.get("deptCode")), str(t.get("ticketNo")), str(t.get("peNo")),
                "START", st, ST_TESTING, str(t.get("roomNo")), "开始检查", op(body));
        return R.ok(true);
    }

    @Operation(summary = "完成检查（已呼号/检查中 → 已完成，写候检与检查时长）")
    @PostMapping("/finish")
    public R<Boolean> finish(@RequestBody Map<String, Object> body) {
        Long id = body.get("id") == null ? null : longOf(body.get("id"));
        if (id == null) return R.fail("40000", "缺少票 id");
        Map<String, Object> t = ticket(id);
        if (t == null) return R.fail("40400", "票不存在");
        int st = intOf(t.get("status"));
        if (st == ST_FINISHED) return R.ok(true);
        if (st != ST_CALLING && st != ST_TESTING) {
            return R.fail("40900", "只有「已呼号/检查中」的票能完成（当前：" + statusText(st) + "）");
        }
        jdbc.update("UPDATE pe_queue_ticket SET status = ?, finish_at = NOW(), "
                        + "start_at = IFNULL(start_at, last_call_at), "
                        + "wait_seconds = TIMESTAMPDIFF(SECOND, issued_at, IFNULL(first_call_at, NOW())), "
                        + "serve_seconds = TIMESTAMPDIFF(SECOND, IFNULL(start_at, IFNULL(last_call_at, NOW())), NOW()), "
                        + "operator = ? WHERE id = ?", ST_FINISHED, op(body), id);
        writeLog(id, str(t.get("queueDate")), str(t.get("deptCode")), str(t.get("ticketNo")), str(t.get("peNo")),
                "FINISH", st, ST_FINISHED, str(t.get("roomNo")), "完成检查", op(body));
        return R.ok(true);
    }

    @Operation(summary = "过号（等待/已呼号 → 过号，可回叫）")
    @PostMapping("/skip")
    public R<Boolean> skip(@RequestBody Map<String, Object> body) {
        Long id = body.get("id") == null ? null : longOf(body.get("id"));
        if (id == null) return R.fail("40000", "缺少票 id");
        Map<String, Object> t = ticket(id);
        if (t == null) return R.fail("40400", "票不存在");
        int st = intOf(t.get("status"));
        if (st == ST_SKIPPED) return R.ok(true);
        if (st != ST_WAITING && st != ST_CALLING) {
            return R.fail("40900", "只有「等待/已呼号」的票能过号（当前：" + statusText(st) + "）");
        }
        String reason = str(body.get("reason"));
        jdbc.update("UPDATE pe_queue_ticket SET status = ?, remark = ?, operator = ? WHERE id = ?",
                ST_SKIPPED, reason.isEmpty() ? null : reason, op(body), id);
        writeLog(id, str(t.get("queueDate")), str(t.get("deptCode")), str(t.get("ticketNo")), str(t.get("peNo")),
                "SKIP", st, ST_SKIPPED, str(t.get("roomNo")), reason.isEmpty() ? "过号" : "过号：" + reason, op(body));
        return R.ok(true);
    }

    @Operation(summary = "取消排队（等待/已呼号/过号 → 已取消）")
    @PostMapping("/cancel")
    public R<Boolean> cancel(@RequestBody Map<String, Object> body) {
        Long id = body.get("id") == null ? null : longOf(body.get("id"));
        if (id == null) return R.fail("40000", "缺少票 id");
        Map<String, Object> t = ticket(id);
        if (t == null) return R.fail("40400", "票不存在");
        int st = intOf(t.get("status"));
        if (st == ST_CANCELED) return R.ok(true);
        if (st == ST_FINISHED) return R.fail("40900", "已完成的检查不能取消");
        if (st == ST_TESTING) return R.fail("40900", "正在检查中，请先完成或过号");
        jdbc.update("UPDATE pe_queue_ticket SET status = ?, operator = ? WHERE id = ?", ST_CANCELED, op(body), id);
        writeLog(id, str(t.get("queueDate")), str(t.get("deptCode")), str(t.get("ticketNo")), str(t.get("peNo")),
                "CANCEL", st, ST_CANCELED, str(t.get("roomNo")), "取消排队", op(body));
        return R.ok(true);
    }

    // ============================================================ 大屏

    @Operation(summary = "大屏快照（当前叫号 × 窗口 + 等待队列 + 统计）")
    @GetMapping("/screen")
    public R<Map<String, Object>> screen(@RequestParam(required = false) String date,
                                         @RequestParam(required = false) String deptCode) {
        return R.ok(screenData(date, deptCode));
    }

    @Operation(summary = "大屏 SSE 推送（每 3 秒一帧；前端失败可回落轮询）")
    @GetMapping(value = "/screen/stream", produces = "text/event-stream;charset=UTF-8")
    public SseEmitter screenStream(@RequestParam(required = false) String date,
                                   @RequestParam(required = false) String deptCode,
                                   HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-cache");
        response.setHeader("X-Accel-Buffering", "no");
        String d = date == null || date.isBlank() ? LocalDate.now().format(D) : date;
        SseEmitter emitter = new SseEmitter(0L);
        long seq = subSeq.incrementAndGet();
        subs.put(seq, new ScreenSub(emitter, d, deptCode == null ? "" : deptCode));
        emitter.onCompletion(() -> subs.remove(seq));
        emitter.onTimeout(() -> subs.remove(seq));
        emitter.onError(e -> subs.remove(seq));
        try {
            emitter.send(SseEmitter.event().name("screen").data(screenData(d, deptCode), org.springframework.http.MediaType.APPLICATION_JSON));
        } catch (Exception e) {
            subs.remove(seq);
        }
        ensureTicker();
        return emitter;
    }

    private void ensureTicker() {
        if (ticker != null) return;
        synchronized (QueueController.class) {
            if (ticker != null) return;
            ticker = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "queue-screen-sse");
                t.setDaemon(true);
                return t;
            });
            ticker.scheduleWithFixedDelay(() -> {
                if (subs.isEmpty()) return;
                for (Map.Entry<Long, ScreenSub> e : subs.entrySet()) {
                    ScreenSub s = e.getValue();
                    try {
                        s.emitter.send(SseEmitter.event().name("screen")
                                .data(screenData(s.date, s.deptCode.isEmpty() ? null : s.deptCode),
                                        org.springframework.http.MediaType.APPLICATION_JSON));
                    } catch (Exception ex) {
                        subs.remove(e.getKey());
                        try { s.emitter.complete(); } catch (Exception ignored) { }
                    }
                }
            }, 3, 3, TimeUnit.SECONDS);
        }
    }

    private Map<String, Object> screenData(String date, String deptCode) {
        String d = date == null || date.isBlank() ? LocalDate.now().format(D) : date;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("date", d);
        out.put("serverTime", LocalDateTime.now().format(DT));

        StringBuilder w = new StringBuilder(" WHERE queue_date = ? ");
        List<Object> args = new ArrayList<>();
        args.add(d);
        if (deptCode != null && !deptCode.isBlank()) { w.append(" AND dept_code = ? "); args.add(deptCode); }

        // 正在叫号（已呼号 + 检查中）
        List<Map<String, Object>> calling = jdbc.queryForList(
                "SELECT id, ticket_no AS ticketNo, person_name AS personName, dept_code AS deptCode, dept_name AS deptName, "
                        + "room_no AS roomNo, status, priority, call_count AS callCount, "
                        + "DATE_FORMAT(last_call_at, '%H:%i') AS calledAt, "
                        + "TIMESTAMPDIFF(MINUTE, IFNULL(last_call_at, issued_at), NOW()) AS callMinutes "
                        + "FROM pe_queue_ticket " + w + " AND status IN (2,3) ORDER BY last_call_at DESC LIMIT 30", args.toArray());
        for (Map<String, Object> r : calling) {
            r.put("statusText", statusText(intOf(r.get("status"))));
            r.put("roomName", roomName(str(r.get("deptCode")), str(r.get("roomNo"))));
            r.put("voice", "请 " + str(r.get("personName")) + " 到 " + r.get("roomName"));
        }
        out.put("calling", calling);

        // 等待队列（优先在前，最多 12 条）
        List<Map<String, Object>> waiting = jdbc.queryForList(
                "SELECT id, ticket_no AS ticketNo, person_name AS personName, priority, priority_reason AS priorityReason, "
                        + "dept_code AS deptCode, dept_name AS deptName, "
                        + "TIMESTAMPDIFF(MINUTE, issued_at, NOW()) AS waitMinutes "
                        + "FROM pe_queue_ticket " + w + " AND status = 1 ORDER BY priority DESC, issued_at ASC LIMIT 12", args.toArray());
        out.put("waiting", waiting);
        Integer waitTotal = jdbc.queryForObject("SELECT COUNT(*) FROM pe_queue_ticket " + w + " AND status = 1", Integer.class, args.toArray());
        out.put("waitingTotal", waitTotal == null ? 0 : waitTotal);

        // 窗口 × 当前人
        List<Map<String, Object>> rooms;
        if (deptCode != null && !deptCode.isBlank()) {
            rooms = jdbc.queryForList("SELECT room_no AS roomNo, room_name AS roomName, dept_code AS deptCode, "
                    + "dept_name AS deptName FROM pe_queue_room WHERE status_flag = 1 AND dept_code = ? ORDER BY sort_no, id", deptCode);
        } else {
            rooms = jdbc.queryForList("SELECT room_no AS roomNo, room_name AS roomName, dept_code AS deptCode, "
                    + "dept_name AS deptName FROM pe_queue_room WHERE status_flag = 1 ORDER BY sort_no, id LIMIT 60");
        }
        for (Map<String, Object> rm : rooms) {
            List<Map<String, Object>> cur = jdbc.queryForList(
                    "SELECT ticket_no AS ticketNo, person_name AS personName, status, "
                            + "DATE_FORMAT(last_call_at, '%H:%i') AS calledAt FROM pe_queue_ticket "
                            + "WHERE queue_date = ? AND dept_code = ? AND room_no = ? AND status IN (2,3) "
                            + "ORDER BY last_call_at DESC LIMIT 1", d, str(rm.get("deptCode")), str(rm.get("roomNo")));
            rm.put("current", cur.isEmpty() ? null : cur.get(0));
        }
        out.put("rooms", rooms);

        Map<String, Object> st = jdbc.queryForMap(
                "SELECT SUM(CASE WHEN status = 2 THEN 1 ELSE 0 END) AS calling, "
                        + "SUM(CASE WHEN status = 3 THEN 1 ELSE 0 END) AS testing, "
                        + "SUM(CASE WHEN status = 4 THEN 1 ELSE 0 END) AS finished, "
                        + "SUM(CASE WHEN status = 5 THEN 1 ELSE 0 END) AS skipped, "
                        + "ROUND(AVG(wait_seconds) / 60, 1) AS avgWaitMin FROM pe_queue_ticket " + w, args.toArray());
        putNum(st, "calling", st.get("calling"));
        putNum(st, "testing", st.get("testing"));
        putNum(st, "finished", st.get("finished"));
        putNum(st, "skipped", st.get("skipped"));
        st.put("avgWaitMin", st.get("avgWaitMin") == null ? 0 : num(st.get("avgWaitMin")));
        out.put("stats", st);

        List<Map<String, Object>> last = jdbc.queryForList(
                "SELECT ticket_no AS ticketNo, person_name AS personName, dept_code AS deptCode, room_no AS roomNo, "
                        + "DATE_FORMAT(last_call_at, '%H:%i:%s') AS calledAt FROM pe_queue_ticket " + w
                        + " AND status IN (2,3) ORDER BY last_call_at DESC LIMIT 1", args.toArray());
        Map<String, Object> lastCall = last.isEmpty() ? null : last.get(0);
        if (lastCall != null) {
            lastCall.put("roomName", roomName(str(lastCall.get("deptCode")), str(lastCall.get("roomNo"))));
            lastCall.put("voice", "请 " + str(lastCall.get("personName")) + " 到 " + lastCall.get("roomName"));
        }
        out.put("lastCall", lastCall);
        return out;
    }

    // ============================================================ 窗口配置

    @Operation(summary = "检查室窗口列表")
    @GetMapping("/rooms")
    public R<Map<String, Object>> rooms(@RequestParam(required = false) String deptCode) {
        List<Map<String, Object>> rows;
        if (deptCode != null && !deptCode.isBlank()) {
            rows = jdbc.queryForList("SELECT id, dept_code AS deptCode, dept_name AS deptName, room_no AS roomNo, "
                    + "room_name AS roomName, status_flag AS statusFlag, sort_no AS sortNo, remark "
                    + "FROM pe_queue_room WHERE dept_code = ? ORDER BY sort_no, id", deptCode);
        } else {
            rows = jdbc.queryForList("SELECT id, dept_code AS deptCode, dept_name AS deptName, room_no AS roomNo, "
                    + "room_name AS roomName, status_flag AS statusFlag, sort_no AS sortNo, remark "
                    + "FROM pe_queue_room ORDER BY dept_code, sort_no, id LIMIT 500");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("list", rows);
        out.put("total", rows.size());
        return R.ok(out);
    }

    @Operation(summary = "新增/修改检查室窗口（按 科室+窗口号 幂等）")
    @PostMapping("/rooms/save")
    public R<Map<String, Object>> saveRoom(@RequestBody Map<String, Object> body) {
        String deptCode = str(body.get("deptCode"));
        if (deptCode.isEmpty()) return R.fail("40000", "请选择科室");
        String roomNo = str(body.get("roomNo"));
        if (roomNo.isEmpty()) return R.fail("40000", "请填写窗口号");
        String deptName = deptName(deptCode);
        String roomName = str(body.get("roomName"));
        if (roomName.isEmpty()) roomName = deptName + roomNo + "号检查室";
        int statusFlag = body.get("statusFlag") == null ? 1 : intOf(body.get("statusFlag"));
        int sortNo = body.get("sortNo") == null ? 10 : intOf(body.get("sortNo"));
        String remark = str(body.get("remark"));
        Long id = body.get("id") == null ? null : longOf(body.get("id"));
        if (id != null) {
            jdbc.update("UPDATE pe_queue_room SET dept_code = ?, dept_name = ?, room_no = ?, room_name = ?, "
                            + "status_flag = ?, sort_no = ?, remark = ? WHERE id = ?",
                    deptCode, deptName, roomNo, roomName, statusFlag, sortNo, remark.isEmpty() ? null : remark, id);
        } else {
            jdbc.update("INSERT INTO pe_queue_room(institution_id, dept_code, dept_name, room_no, room_name, status_flag, sort_no, remark) "
                            + "VALUES (0, ?, ?, ?, ?, ?, ?, ?) "
                            + "ON DUPLICATE KEY UPDATE room_name = VALUES(room_name), status_flag = VALUES(status_flag), "
                            + "sort_no = VALUES(sort_no), remark = VALUES(remark)",
                    deptCode, deptName, roomNo, roomName, statusFlag, sortNo, remark.isEmpty() ? null : remark);
        }
        List<Map<String, Object>> one = jdbc.queryForList("SELECT id, dept_code AS deptCode, dept_name AS deptName, "
                + "room_no AS roomNo, room_name AS roomName, status_flag AS statusFlag, sort_no AS sortNo, remark "
                + "FROM pe_queue_room WHERE dept_code = ? AND room_no = ? LIMIT 1", deptCode, roomNo);
        return R.ok(one.isEmpty() ? null : one.get(0));
    }

    // ============================================================ 统计

    @Operation(summary = "候检时长与科室工作量统计")
    @GetMapping("/stats")
    public R<Map<String, Object>> stats(@RequestParam(required = false) String dateFrom,
                                        @RequestParam(required = false) String dateTo,
                                        @RequestParam(required = false) String deptCode) {
        String to = dateTo == null || dateTo.isBlank() ? LocalDate.now().format(D) : dateTo;
        String from = dateFrom == null || dateFrom.isBlank() ? LocalDate.parse(to, D).minusDays(6).format(D) : dateFrom;
        StringBuilder w = new StringBuilder(" WHERE queue_date BETWEEN ? AND ? ");
        List<Object> args = new ArrayList<>();
        args.add(from);
        args.add(to);
        if (deptCode != null && !deptCode.isBlank()) { w.append(" AND dept_code = ? "); args.add(deptCode); }

        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT dept_code AS deptCode, dept_name AS deptName, COUNT(*) AS issued, "
                        + "SUM(CASE WHEN status = 4 THEN 1 ELSE 0 END) AS finished, "
                        + "SUM(CASE WHEN status = 5 THEN 1 ELSE 0 END) AS skipped, "
                        + "SUM(CASE WHEN status IN (1,2,3) THEN 1 ELSE 0 END) AS pending, "
                        + "ROUND(AVG(wait_seconds) / 60, 1) AS avgWaitMin, "
                        + "ROUND(MAX(wait_seconds) / 60, 1) AS maxWaitMin, "
                        + "ROUND(AVG(serve_seconds) / 60, 1) AS avgServeMin "
                        + "FROM pe_queue_ticket " + w
                        + " GROUP BY dept_code, dept_name ORDER BY issued DESC", args.toArray());
        for (Map<String, Object> r : rows) {
            int fin = intOf(r.get("finished"));
            int skip = intOf(r.get("skipped"));
            r.put("skipRate", fin + skip == 0 ? 0 : Math.round(skip * 1000.0 / (fin + skip)) / 10.0);
        }

        List<Map<String, Object>> daily = jdbc.queryForList(
                "SELECT queue_date AS date, COUNT(*) AS issued, "
                        + "SUM(CASE WHEN status = 4 THEN 1 ELSE 0 END) AS finished, "
                        + "ROUND(AVG(wait_seconds) / 60, 1) AS avgWaitMin FROM pe_queue_ticket " + w
                        + " GROUP BY queue_date ORDER BY queue_date", args.toArray());

        Map<String, Object> total = jdbc.queryForMap(
                "SELECT COUNT(*) AS issued, "
                        + "SUM(CASE WHEN status = 4 THEN 1 ELSE 0 END) AS finished, "
                        + "SUM(CASE WHEN status = 5 THEN 1 ELSE 0 END) AS skipped, "
                        + "ROUND(AVG(wait_seconds) / 60, 1) AS avgWaitMin FROM pe_queue_ticket " + w, args.toArray());
        putNum(total, "issued", total.get("issued"));
        putNum(total, "finished", total.get("finished"));
        putNum(total, "skipped", total.get("skipped"));
        total.put("avgWaitMin", total.get("avgWaitMin") == null ? 0 : num(total.get("avgWaitMin")));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("from", from);
        out.put("to", to);
        out.put("total", total);
        out.put("rows", rows);
        out.put("daily", daily);
        return R.ok(out);
    }

    // ============================================================ 内部工具

    private Long insertTicket(String date, String deptCode, String deptName, String ticketNo, int seq, String peNo,
                              String personName, String sexName, Integer age, String phone, String unitName,
                              int priority, String priorityReason, String source, String operator, String remark) {
        KeyHolder kh = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement(
                    "INSERT INTO pe_queue_ticket(institution_id, queue_date, dept_code, dept_name, ticket_no, seq_no, "
                            + "pe_no, person_name, sex_name, age, phone, unit_name, priority, priority_reason, source, "
                            + "status, issued_at, operator, remark) "
                            + "VALUES (0, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NOW(), ?, ?)",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, date);
            ps.setString(2, deptCode);
            ps.setString(3, deptName);
            ps.setString(4, ticketNo);
            ps.setInt(5, seq);
            ps.setString(6, peNo.isEmpty() ? null : peNo);
            ps.setString(7, personName);
            ps.setString(8, sexName.isEmpty() ? null : sexName);
            if (age == null) ps.setNull(9, java.sql.Types.INTEGER); else ps.setInt(9, age);
            ps.setString(10, phone.isEmpty() ? null : phone);
            ps.setString(11, unitName.isEmpty() ? null : unitName);
            ps.setInt(12, priority);
            ps.setString(13, priorityReason.isEmpty() ? null : priorityReason);
            ps.setString(14, source);
            ps.setInt(15, ST_WAITING);
            ps.setString(16, operator);
            ps.setString(17, remark.isEmpty() ? null : remark);
            return ps;
        }, kh);
        Number k = kh.getKey();
        return k == null ? null : k.longValue();
    }

    private int nextSeq(String date, String deptCode) {
        Integer max = jdbc.queryForObject(
                "SELECT IFNULL(MAX(seq_no), 0) FROM pe_queue_ticket WHERE queue_date = ? AND dept_code = ?",
                Integer.class, date, deptCode);
        return (max == null ? 0 : max) + 1;
    }

    /** 票号：科室字母前缀 + 3 位序号，如 A007；前缀取 alphabet 首字母，缺失时用 dept_code 归一化 */
    private String ticketNo(String deptCode, int seq) {
        String prefix = "";
        try {
            List<Map<String, Object>> r = jdbc.queryForList(
                    "SELECT alphabet FROM pe_exam_dept WHERE dept_code = ? LIMIT 1", deptCode);
            if (!r.isEmpty()) prefix = str(r.get(0).get("alphabet")).trim();
        } catch (Exception ignored) { }
        if (prefix.isEmpty()) {
            StringBuilder sb = new StringBuilder();
            for (char c : deptCode.toCharArray()) if (Character.isLetterOrDigit(c)) sb.append(Character.toUpperCase(c));
            prefix = sb.length() == 0 ? "Q" : sb.substring(0, 1);
        } else {
            prefix = prefix.substring(0, 1).toUpperCase();
        }
        return prefix + String.format("%03d", Math.min(seq, 999));
    }

    private int aheadCount(String date, String deptCode, int priority, int seq) {
        Integer n = jdbc.queryForObject(
                "SELECT COUNT(*) FROM pe_queue_ticket WHERE queue_date = ? AND dept_code = ? AND status = 1 "
                        + "AND (priority > ? OR (priority = ? AND seq_no < ?))",
                Integer.class, date, deptCode, priority, priority, seq);
        return n == null ? 0 : n;
    }

    private Map<String, Object> ticket(Long id) {
        List<Map<String, Object>> r = jdbc.queryForList(
                "SELECT id, queue_date AS queueDate, dept_code AS deptCode, dept_name AS deptName, "
                        + "ticket_no AS ticketNo, pe_no AS peNo, person_name AS personName, status, room_no AS roomNo, "
                        + "call_count AS callCount FROM pe_queue_ticket WHERE id = ? LIMIT 1", id);
        return r.isEmpty() ? null : r.get(0);
    }

    private void writeLog(Long ticketId, String date, String deptCode, String ticketNo, String peNo,
                          String action, Integer from, int to, String roomNo, String detail, String operator) {
        try {
            jdbc.update("INSERT INTO pe_queue_log(ticket_id, queue_date, dept_code, ticket_no, pe_no, action, "
                            + "from_status, to_status, room_no, detail, operator) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    ticketId, date, deptCode, ticketNo.isEmpty() ? null : ticketNo, peNo.isEmpty() ? null : peNo,
                    action, from, to, roomNo == null || roomNo.isEmpty() ? null : roomNo,
                    detail == null || detail.isEmpty() ? null : detail, operator);
        } catch (Exception e) {
            log.warn("[QUEUE-LOG] 写流水失败 ticket={} action={}: {}", ticketId, action, e.getMessage());
        }
    }

    private String deptName(String deptCode) {
        List<Map<String, Object>> r = jdbc.queryForList(
                "SELECT dept_name AS deptName FROM pe_exam_dept WHERE dept_code = ? LIMIT 1", deptCode);
        return r.isEmpty() ? deptCode : str(r.get(0).get("deptName"));
    }

    private String firstRoom(String deptCode) {
        List<Map<String, Object>> r = jdbc.queryForList(
                "SELECT room_no AS roomNo FROM pe_queue_room WHERE dept_code = ? AND status_flag = 1 "
                        + "ORDER BY sort_no, id LIMIT 1", deptCode);
        return r.isEmpty() ? "" : str(r.get(0).get("roomNo"));
    }

    private String roomName(String deptCode, String roomNo) {
        if (roomNo == null || roomNo.isEmpty()) return "";
        List<Map<String, Object>> r = jdbc.queryForList(
                "SELECT room_name AS roomName FROM pe_queue_room WHERE dept_code = ? AND room_no = ? LIMIT 1",
                deptCode, roomNo);
        if (!r.isEmpty()) return str(r.get(0).get("roomName"));
        return (deptCode.isEmpty() ? "" : deptName(deptCode)) + roomNo + "号检查室";
    }

    public static String statusText(int st) {
        return switch (st) {
            case ST_WAITING -> "等待中";
            case ST_CALLING -> "已呼号";
            case ST_TESTING -> "检查中";
            case ST_FINISHED -> "已完成";
            case ST_SKIPPED -> "已过号";
            case ST_CANCELED -> "已取消";
            default -> "未知";
        };
    }

    private static String op(Map<String, Object> body) {
        String o = str(body.get("operator"));
        return o.isEmpty() ? "admin" : o;
    }

    private static void putNum(Map<String, Object> m, String k, Object v) {
        m.put(k, v == null ? 0 : intOf(v));
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }

    private static int intOf(Object o) {
        if (o == null) return 0;
        if (o instanceof Number n) return n.intValue();
        try { return (int) Double.parseDouble(String.valueOf(o)); } catch (Exception e) { return 0; }
    }

    private static long longOf(Object o) {
        if (o == null) return 0L;
        if (o instanceof Number n) return n.longValue();
        try { return (long) Double.parseDouble(String.valueOf(o)); } catch (Exception e) { return 0L; }
    }

    private static double num(Object o) {
        if (o == null) return 0;
        if (o instanceof Number n) return n.doubleValue();
        try { return Double.parseDouble(String.valueOf(o)); } catch (Exception e) { return 0; }
    }
}
