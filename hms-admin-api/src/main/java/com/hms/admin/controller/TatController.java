package com.hms.admin.controller;

import com.hms.common.core.BizCode;
import com.hms.common.core.R;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * TAT 时效与质控看板（P1-4）。
 *
 * <p>五段耗时（口径见 {@link #STAGES}）：S1 预约→到检、S2 到检→开单、S3 开单→科室完成、
 * S4 科室完成→报告生成、S5 报告生成→发出；另有 S0 全流程（开单→报告发出）。</p>
 *
 * <p>数据源（人级串联键均为 {@code pe_no == visit_no}）：
 * 到检 {@code exam_appointment.checkin_at}（缺失回退 {@code pe_person.exam_date} 当日 0 点）、
 * 开单 {@code pe_exam_order.register_time}、科室完成 {@code MAX(dept_result_record.created_at)}、
 * 报告生成 {@code general_report.created_at}、报告发出 {@code exam_report.publish_time}
 * → {@code report_delivery.created_at} → {@code pe_report_dispatch.grant_time} 依次兜底。</p>
 *
 * <p>阈值存 {@code pe_tat_config}（自举默认值），报告抽检存 {@code pe_qc_sample}。
 * 各段样本数 {@code n} 与缺失量一并返回，前端据「数据完整度」判断哪段还不可用。</p>
 */
@RestController
@RequestMapping("/admin/v2/tat")
@Tag(name = "TAT 时效与质控", description = "五段耗时、科室工作量、超时预警、报告抽检、阈值配置")
public class TatController {

    private static final Logger log = LoggerFactory.getLogger(TatController.class);
    private static final DateTimeFormatter D = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final DateTimeFormatter DT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    /** 阶段编码 → 名称 */
    public static final String S0 = "S0", S1 = "S1", S2 = "S2", S3 = "S3", S4 = "S4", S5 = "S5";
    private static final Map<String, String> STAGES = new LinkedHashMap<>() {{
        put(S1, "预约→到检");
        put(S2, "到检→开单");
        put(S3, "开单→科室完成");
        put(S4, "科室完成→报告生成");
        put(S5, "报告生成→发出");
    }};

    private final JdbcTemplate jdbc;

    public TatController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // ============================================================ 自举

    @PostConstruct
    public void bootstrap() {
        try {
            ClassPathResource res = new ClassPathResource("tat-upgrade.sql");
            String text = new String(res.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            if (text.startsWith("\uFEFF")) text = text.substring(1);
            int ok = 0, total = 0;
            for (String st : text.split(";")) {
                String s = st.replaceAll("(?m)^\\s*--.*$", "").trim();
                if (s.isEmpty()) continue;
                total++;
                try {
                    jdbc.execute(s);
                    ok++;
                } catch (Exception e) {
                    log.warn("[TAT-DDL] 跳过: {}", e.getMessage());
                }
            }
            log.info("[TAT-DDL] TAT 质控表就绪，执行 {}/{} 条语句", ok, total);
        } catch (Exception e) {
            log.warn("[TAT-DDL] 自举失败（可手动执行 sql/tat-qc.sql）: {}", e.getMessage());
        }
        try {
            int n = jdbc.update("INSERT IGNORE INTO pe_tat_config(stage_code, stage_name, target_min, warn_min, sort_no, enabled, remark) VALUES "
                    + "('S1','预约→到检',1440,2880,10,1,'从预约成功到前台到检'),"
                    + "('S2','到检→开单',30,60,20,1,'到检后完成登记开单'),"
                    + "('S3','开单→科室完成',180,360,30,1,'各科室检查录入完毕'),"
                    + "('S4','科室完成→报告生成',720,1440,40,1,'总检汇总出报告'),"
                    + "('S5','报告生成→发出',1440,2880,50,1,'打印/推送/交付到人')");
            log.info("[TAT-DDL] 阶段阈值补齐 {} 条", n);
        } catch (Exception e) {
            log.warn("[TAT-DDL] 阶段阈值补齐跳过: {}", e.getMessage());
        }
    }

    // ============================================================ 人级取数

    /** 一个人的五个时间点（可能为 null） */
    static class Row {
        String peNo, name, pstatus, examDate;
        /** 到检时刻来源：appointment 预约到检 / queue 排队取号 / examDate 仅体检日期（估算） */
        String checkinSrc;
        LocalDateTime appoint, checkin, issued, regTime, deptDone, repGen, repOut;
    }

    private List<Row> loadRows(String start, String end) {
        String sql = """
                SELECT p.pe_no AS peNo, p.name AS name, p.person_status AS pstatus, p.exam_date AS examDate,
                       a.appoint AS appoint, a.checkin AS checkin, q.issued AS issued,
                       o.regTime AS regTime, d.deptDone AS deptDone, g.repGen AS repGen,
                       COALESCE(r.repOut, dl.repOut, pd.repOut) AS repOut
                FROM pe_person p
                LEFT JOIN (SELECT pe_no, MIN(register_time) regTime FROM pe_exam_order GROUP BY pe_no) o ON o.pe_no = p.pe_no
                LEFT JOIN (SELECT visit_no, MAX(created_at) deptDone FROM dept_result_record GROUP BY visit_no) d ON d.visit_no = p.pe_no
                LEFT JOIN (SELECT visit_no, MIN(created_at) repGen FROM general_report GROUP BY visit_no) g ON g.visit_no = p.pe_no
                LEFT JOIN (SELECT visit_no, MIN(publish_time) repOut FROM exam_report WHERE publish_time IS NOT NULL GROUP BY visit_no) r ON r.visit_no = p.pe_no
                LEFT JOIN (SELECT pe_no, MIN(created_at) repOut FROM report_delivery GROUP BY pe_no) dl ON dl.pe_no = p.pe_no
                LEFT JOIN (SELECT pe_no, MIN(grant_time) repOut FROM pe_report_dispatch WHERE grant_time IS NOT NULL GROUP BY pe_no) pd ON pd.pe_no = p.pe_no
                LEFT JOIN (SELECT visit_no, MIN(created_at) appoint, MAX(checkin_at) checkin FROM exam_appointment GROUP BY visit_no) a ON a.visit_no = p.pe_no
                LEFT JOIN (SELECT pe_no, MIN(issued_at) issued FROM pe_queue_ticket GROUP BY pe_no) q ON q.pe_no = p.pe_no
                WHERE DATE(COALESCE(o.regTime, p.create_time)) BETWEEN ? AND ?
                ORDER BY p.pe_no
                LIMIT 30000
                """;
        List<Map<String, Object>> list = jdbc.queryForList(sql, start, end);
        List<Row> out = new ArrayList<>(list.size());
        for (Map<String, Object> m : list) {
            Row r = new Row();
            r.peNo = str(m.get("peNo"));
            r.name = str(m.get("name"));
            r.pstatus = str(m.get("pstatus"));
            r.examDate = str(m.get("examDate"));
            r.appoint = ts(m.get("appoint"));
            r.checkin = ts(m.get("checkin"));
            r.issued = ts(m.get("issued"));
            r.regTime = ts(m.get("regTime"));
            r.deptDone = ts(m.get("deptDone"));
            r.repGen = ts(m.get("repGen"));
            r.repOut = ts(m.get("repOut"));
            out.add(r);
        }
        return out;
    }

    /**
     * 到检时刻，按可靠性依次取：预约到检 checkin_at → 排队取号 issued_at → 体检日期当日 0 点（估算）。
     * 同时把来源写进 {@link Row#checkinSrc}，summary 据此区分真实样本与估算样本。
     */
    private LocalDateTime checkinOf(Row r) {
        if (r.checkinSrc != null) {
            if ("appointment".equals(r.checkinSrc)) return r.checkin;
            if ("queue".equals(r.checkinSrc)) return r.issued;
            if ("examDate".equals(r.checkinSrc)) return examDateStart(r);
            return null;
        }
        if (r.checkin != null) {
            r.checkinSrc = "appointment";
            return r.checkin;
        }
        if (r.issued != null) {
            r.checkinSrc = "queue";
            return r.issued;
        }
        LocalDateTime ed = examDateStart(r);
        if (ed != null) {
            r.checkinSrc = "examDate";
            return ed;
        }
        r.checkinSrc = "";
        return null;
    }

    private static LocalDateTime examDateStart(Row r) {
        if (r.examDate == null || r.examDate.isEmpty()) return null;
        try {
            return LocalDate.parse(r.examDate).atStartOfDay();
        } catch (Exception e) {
            return null;
        }
    }

    private static Double minutes(LocalDateTime from, LocalDateTime to) {
        if (from == null || to == null) return null;
        double v = Duration.between(from, to).toSeconds() / 60.0;
        if (v < 0) return null; // 时间倒挂视为脏数据，不计入
        return v;
    }

    // ============================================================ 总览

    @Operation(summary = "TAT 总览：五段耗时 + KPI + 数据完整度")
    @GetMapping("/summary")
    public R<Map<String, Object>> summary(@RequestParam(required = false) String startDate,
                                          @RequestParam(required = false) String endDate) {
        String e = blank(endDate) ? LocalDate.now().format(D) : endDate;
        String s = blank(startDate) ? LocalDate.now().format(D) : startDate;
        if (s.compareTo(e) > 0) {
            String tmp = s;
            s = e;
            e = tmp;
        }
        List<Row> rows = loadRows(s, e);

        List<Double> s1 = new ArrayList<>(), s2 = new ArrayList<>(), s2Est = new ArrayList<>(),
                s3 = new ArrayList<>(), s4 = new ArrayList<>(), s5 = new ArrayList<>(), s0 = new ArrayList<>();

        int registered = 0, checked = 0, deptDone = 0, repGen = 0, repOut = 0;
        for (Row r : rows) {
            if (r.regTime != null) registered++;
            LocalDateTime ci = checkinOf(r);
            if (ci != null) checked++;
            if (r.deptDone != null) deptDone++;
            if (r.repGen != null) repGen++;
            if (r.repOut != null) repOut++;
            add(s1, minutes(r.appoint, r.checkin));
            // 到检→开单：只有预约到检/排队取号这种真实到检才计入指标，仅靠体检日期的估算单独计数
            Double v2 = minutes(ci, r.regTime);
            if (v2 != null) {
                if ("examDate".equals(r.checkinSrc)) s2Est.add(v2);
                else s2.add(v2);
            }
            add(s3, minutes(r.regTime, r.deptDone));
            add(s4, minutes(r.deptDone, r.repGen));
            add(s5, minutes(r.repGen, r.repOut));
            add(s0, minutes(r.regTime, r.repOut));
        }

        List<Map<String, Object>> cfg = configList();
        Map<String, Map<String, Object>> cfgMap = new LinkedHashMap<>();
        for (Map<String, Object> c : cfg) cfgMap.put(str(c.get("stageCode")), c);

        List<Map<String, Object>> stages = new ArrayList<>();
        Map<String, List<Double>> vals = new LinkedHashMap<>();
        vals.put(S1, s1);
        vals.put(S2, s2);
        vals.put(S3, s3);
        vals.put(S4, s4);
        vals.put(S5, s5);
        for (Map.Entry<String, String> en : STAGES.entrySet()) {
            Map<String, Object> c = cfgMap.getOrDefault(en.getKey(), Map.of());
            Map<String, Object> stat = statOf(vals.get(en.getKey()), intOf(c.get("targetMin")));
            Map<String, Object> one = new LinkedHashMap<>();
            one.put("stage", en.getKey());
            one.put("stageName", en.getValue());
            one.put("targetMin", intOf(c.get("targetMin")));
            one.put("warnMin", intOf(c.get("warnMin")));
            one.putAll(stat);
            one.put("missing", rows.size() - vals.get(en.getKey()).size());
            one.put("enabled", intOf(c.getOrDefault("enabled", 1)));
            if (S2.equals(en.getKey())) {
                one.put("estN", s2Est.size());
                Map<String, Object> est = statOf(s2Est, intOf(c.get("targetMin")));
                one.put("estAvgMin", est.get("avgMin"));
                one.put("estP50Min", est.get("p50Min"));
                one.put("note", "到检时间未采集时按体检日期估算，估算样本只计 estN，不计入正式指标");
            }
            stages.add(one);
        }

        // 在途超阈：只统计区间末日当天登记且在途的人，历史区间不再整体算作超时
        List<Row> openRows = new ArrayList<>();
        for (Row r : rows) {
            if (r.repOut != null) continue;
            if (r.regTime != null && r.regTime.toLocalDate().format(D).equals(e)) openRows.add(r);
        }
        int openOver = 0;
        List<Map<String, Object>> openList = timeoutList(openRows, cfgMap, true);
        for (Map<String, Object> t : openList) if (intOf(t.get("level")) >= 1) openOver++;

        Map<String, Object> kpi = new LinkedHashMap<>();
        kpi.put("personCount", rows.size());
        kpi.put("registered", registered);
        kpi.put("checked", checked);
        kpi.put("deptDone", deptDone);
        kpi.put("repGen", repGen);
        kpi.put("repOut", repOut);
        kpi.put("openTimeout", openOver);
        Map<String, Object> all = statOf(s0, 24 * 60);
        kpi.put("avgTotalMin", all.get("avgMin"));
        kpi.put("p50TotalMin", all.get("p50Min"));
        kpi.put("p90TotalMin", all.get("p90Min"));
        kpi.put("totalN", all.get("n"));
        kpi.put("repOutRate", rows.isEmpty() ? 0 : r1d(100.0 * repOut / rows.size()));
        kpi.put("deptDoneRate", rows.isEmpty() ? 0 : r1d(100.0 * deptDone / rows.size()));

        Map<String, Object> quality = new LinkedHashMap<>();
        quality.put("personCount", rows.size());
        quality.put("hasAppointment", countNonNull(rows, R_APPOINT));
        quality.put("hasCheckin", countNonNull(rows, R_CHECKIN));
        quality.put("hasQueueCheckin", countNonNull(rows, R_QUEUE));
        quality.put("hasRegTime", registered);
        quality.put("hasDeptDone", deptDone);
        quality.put("hasRepGen", repGen);
        quality.put("hasRepOut", repOut);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("startDate", s);
        out.put("endDate", e);
        out.put("kpi", kpi);
        out.put("stages", stages);
        out.put("totalStat", all);
        out.put("dataQuality", quality);
        return R.ok(out);
    }

    private static final int R_APPOINT = 1, R_CHECKIN = 2, R_QUEUE = 3;

    private int countNonNull(List<Row> rows, int flag) {
        int c = 0;
        for (Row r : rows) {
            if (flag == R_APPOINT && r.appoint != null) c++;
            if (flag == R_CHECKIN && r.checkin != null) c++;
            if (flag == R_QUEUE && r.issued != null) c++;
        }
        return c;
    }

    @Operation(summary = "近 N 天趋势：每日登记/完成/报告量与全流程中位数")
    @GetMapping("/trend")
    public R<List<Map<String, Object>>> trend(@RequestParam(required = false) String startDate,
                                              @RequestParam(required = false) String endDate) {
        String e = blank(endDate) ? LocalDate.now().format(D) : endDate;
        String s = blank(startDate) ? LocalDate.parse(e).minusDays(6).format(D) : startDate;
        if (s.compareTo(e) > 0) {
            String tmp = s;
            s = e;
            e = tmp;
        }
        Map<String, Map<String, Object>> day = new LinkedHashMap<>();
        LocalDate cur = LocalDate.parse(s);
        LocalDate last = LocalDate.parse(e);
        while (!cur.isAfter(last)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("date", cur.format(D));
            m.put("registered", 0);
            m.put("deptDone", 0);
            m.put("repGen", 0);
            m.put("p50TotalMin", 0);
            day.put(cur.format(D), m);
            cur = cur.plusDays(1);
        }

        jdbc.queryForList("SELECT DATE(register_time) d, COUNT(*) c FROM pe_exam_order "
                        + "WHERE DATE(register_time) BETWEEN ? AND ? GROUP BY DATE(register_time)", s, e)
                .forEach(m -> bump(day, str(m.get("d")), "registered", intOf(m.get("c"))));
        jdbc.queryForList("SELECT d, COUNT(*) c FROM (SELECT visit_no, DATE(MAX(created_at)) d FROM dept_result_record "
                                + "WHERE DATE(created_at) BETWEEN ? AND ? GROUP BY visit_no) t GROUP BY d", s, e)
                .forEach(m -> bump(day, str(m.get("d")), "deptDone", intOf(m.get("c"))));
        jdbc.queryForList("SELECT DATE(created_at) d, COUNT(DISTINCT visit_no) c FROM general_report "
                        + "WHERE DATE(created_at) BETWEEN ? AND ? GROUP BY DATE(created_at)", s, e)
                .forEach(m -> bump(day, str(m.get("d")), "repGen", intOf(m.get("c"))));

        List<Row> rows = loadRows(s, e);
        Map<String, List<Double>> byDay = new LinkedHashMap<>();
        for (Row r : rows) {
            Double v = minutes(r.regTime, r.repOut);
            if (v == null || r.regTime == null) continue;
            byDay.computeIfAbsent(r.regTime.toLocalDate().format(D), k -> new ArrayList<>()).add(v);
        }
        for (Map.Entry<String, List<Double>> en : byDay.entrySet()) {
            Map<String, Object> m = day.get(en.getKey());
            if (m != null) m.put("p50TotalMin", r1d(pct(sorted(en.getValue()), 0.5)));
        }
        return R.ok(new ArrayList<>(day.values()));
    }

    private void bump(Map<String, Map<String, Object>> day, String date, String key, int c) {
        Map<String, Object> m = day.get(date);
        if (m == null) return;
        m.put(key, intOf(m.get(key)) + c);
    }

    @Operation(summary = "科室工作量")
    @GetMapping("/dept")
    public R<List<Map<String, Object>>> dept(@RequestParam(required = false) String startDate,
                                             @RequestParam(required = false) String endDate) {
        String e = blank(endDate) ? LocalDate.now().format(D) : endDate;
        String s = blank(startDate) ? LocalDate.now().format(D) : startDate;
        if (s.compareTo(e) > 0) {
            String tmp = s;
            s = e;
            e = tmp;
        }
        String sql = """
                SELECT t.dept_name AS deptName,
                       COUNT(*) AS persons,
                       SUM(t.items) AS items,
                       SUM(t.abnormalCnt) AS abnormalCnt,
                       SUM(t.positiveCnt) AS positiveCnt,
                       MIN(t.firstAt) AS firstAt,
                       MAX(t.lastAt) AS lastAt,
                       AVG(CASE WHEN o.regTime IS NOT NULL AND t.lastAt > o.regTime
                                THEN TIMESTAMPDIFF(MINUTE, o.regTime, t.lastAt) END) AS avgMin
                FROM (SELECT visit_no, dept_name, COUNT(*) items,
                             SUM(CASE WHEN abnormal = '异常' THEN 1 ELSE 0 END) abnormalCnt,
                             SUM(CASE WHEN positive_flag IN ('A', 'B', '异常') THEN 1 ELSE 0 END) positiveCnt,
                             MIN(created_at) firstAt, MAX(created_at) lastAt
                      FROM dept_result_record
                      WHERE DATE(created_at) BETWEEN ? AND ?
                      GROUP BY visit_no, dept_name) t
                LEFT JOIN (SELECT pe_no, MIN(register_time) regTime FROM pe_exam_order GROUP BY pe_no) o ON o.pe_no = t.visit_no
                GROUP BY t.dept_name
                ORDER BY persons DESC
                """;
        List<Map<String, Object>> list = jdbc.queryForList(sql, s, e);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> m : list) {
            Map<String, Object> one = new LinkedHashMap<>();
            one.put("deptName", str(m.get("deptName")));
            int persons = intOf(m.get("persons"));
            int items = intOf(m.get("items"));
            one.put("persons", persons);
            one.put("items", items);
            one.put("avgItems", persons == 0 ? 0 : r1d((double) items / persons));
            one.put("abnormalCnt", intOf(m.get("abnormalCnt")));
            one.put("positiveCnt", intOf(m.get("positiveCnt")));
            one.put("avgMin", r1d(num(m.get("avgMin"))));
            one.put("firstAt", fmt(ts(m.get("firstAt"))));
            one.put("lastAt", fmt(ts(m.get("lastAt"))));
            LocalDateTime f = ts(m.get("firstAt")), l = ts(m.get("lastAt"));
            one.put("spanMin", f == null || l == null ? 0 : Math.round(Duration.between(f, l).toMinutes()));
            out.add(one);
        }
        return R.ok(out);
    }

    @Operation(summary = "超时预警清单")
    @GetMapping("/timeout")
    public R<Map<String, Object>> timeout(@RequestParam(required = false) String date,
                                          @RequestParam(required = false) String stage,
                                          @RequestParam(required = false, defaultValue = "open") String scope,
                                          @RequestParam(required = false, defaultValue = "200") Integer limit) {
        String d = blank(date) ? LocalDate.now().format(D) : date;
        List<Row> rows = loadRows(d, d);
        List<Map<String, Object>> cfg = configList();
        Map<String, Map<String, Object>> cfgMap = new LinkedHashMap<>();
        for (Map<String, Object> c : cfg) cfgMap.put(str(c.get("stageCode")), c);

        boolean onlyOpen = !"all".equalsIgnoreCase(scope);
        List<Map<String, Object>> list = timeoutList(rows, cfgMap, onlyOpen);
        if (!blank(stage)) {
            List<Map<String, Object>> f = new ArrayList<>();
            for (Map<String, Object> m : list) if (stage.equals(str(m.get("stage")))) f.add(m);
            list = f;
        }
        int over = 0, warn = 0;
        for (Map<String, Object> m : list) {
            int lv = intOf(m.get("level"));
            if (lv >= 2) warn++;
            else if (lv == 1) over++;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("date", d);
        out.put("scope", onlyOpen ? "open" : "all");
        out.put("total", list.size());
        out.put("overTarget", over);
        out.put("overWarn", warn);
        int cap = limit == null || limit <= 0 ? 200 : Math.min(limit, 1000);
        out.put("list", list.size() > cap ? list.subList(0, cap) : list);
        return R.ok(out);
    }

    /**
     * 逐人判定「卡在哪一段、超没超」。
     * onlyOpen=true 只返回还没走完（repOut 为空）的人。
     */
    private List<Map<String, Object>> timeoutList(List<Row> rows, Map<String, Map<String, Object>> cfgMap, boolean onlyOpen) {
        List<Map<String, Object>> out = new ArrayList<>();
        LocalDateTime now = LocalDateTime.now();
        for (Row r : rows) {
            LocalDateTime ci = checkinOf(r);
            String stage = null;
            String stageName = null;
            LocalDateTime start = null;
            LocalDateTime end = null;

            if (r.repOut != null) {
                if (onlyOpen) continue;
                // 已完成：逐段看是否超阈
                Segment[] segs = {
                        new Segment(S1, r.appoint, r.checkin),
                        new Segment(S2, ci, r.regTime),
                        new Segment(S3, r.regTime, r.deptDone),
                        new Segment(S4, r.deptDone, r.repGen),
                        new Segment(S5, r.repGen, r.repOut)
                };
                for (Segment sg : segs) {
                    if (sg.from == null || sg.to == null) continue;
                    double mins = Duration.between(sg.from, sg.to).toSeconds() / 60.0;
                    if (mins < 0) continue;
                    Map<String, Object> c = cfgMap.getOrDefault(sg.code, Map.of());
                    int target = intOf(c.get("targetMin")), warnMin = intOf(c.get("warnMin"));
                    if (target <= 0 || mins <= target) continue;
                    out.add(timeoutRow(r, sg.code, STAGES.get(sg.code), sg.from, sg.to, mins, target, warnMin, true));
                }
                continue;
            }

            // 在途：定位当前停留段
            if (r.regTime == null) {
                stage = S2;
                start = ci;
            } else if (r.deptDone == null) {
                stage = S3;
                start = r.regTime;
            } else if (r.repGen == null) {
                stage = S4;
                start = r.deptDone;
            } else {
                stage = S5;
                start = r.repGen;
            }
            stageName = STAGES.get(stage);
            end = now;
            if (start == null) continue;
            double mins = Duration.between(start, end).toSeconds() / 60.0;
            Map<String, Object> c = cfgMap.getOrDefault(stage, Map.of());
            int target = intOf(c.get("targetMin")), warnMin = intOf(c.get("warnMin"));
            Map<String, Object> one = timeoutRow(r, stage, stageName, start, end, mins, target, warnMin, false);
            // 在途也返回，level=0 表示未超阈（前端可过滤）
            out.add(one);
        }
        out.sort((a, b) -> Double.compare(num(b.get("elapsedMin")), num(a.get("elapsedMin"))));
        return out;
    }

    private record Segment(String code, LocalDateTime from, LocalDateTime to) {
    }

    private Map<String, Object> timeoutRow(Row r, String stage, String stageName, LocalDateTime from,
                                           LocalDateTime to, double mins, int target, int warnMin, boolean done) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("peNo", r.peNo);
        m.put("name", r.name);
        m.put("stage", stage);
        m.put("stageName", stageName);
        m.put("startAt", fmt(from));
        m.put("endAt", done ? fmt(to) : null);
        m.put("elapsedMin", r1d(mins));
        m.put("targetMin", target);
        m.put("overMin", r1d(Math.max(0, mins - target)));
        int level = 0;
        if (target > 0 && mins > target) level = warnMin > 0 && mins > warnMin ? 2 : 1;
        m.put("level", level);
        m.put("done", done);
        return m;
    }

    // ============================================================ 阈值配置

    @Operation(summary = "读取五段阈值")
    @GetMapping("/config")
    public R<List<Map<String, Object>>> config() {
        return R.ok(configList());
    }

    private List<Map<String, Object>> configList() {
        List<Map<String, Object>> raw = jdbc.queryForList(
                "SELECT id, stage_code AS stageCode, stage_name AS stageName, target_min AS targetMin, "
                        + "warn_min AS warnMin, sort_no AS sortNo, enabled, remark FROM pe_tat_config ORDER BY sort_no, stage_code");
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> m : raw) {
            Map<String, Object> one = new LinkedHashMap<>();
            one.put("id", m.get("id"));
            one.put("stageCode", str(m.get("stageCode")));
            one.put("stageName", str(m.get("stageName")));
            one.put("targetMin", intOf(m.get("targetMin")));
            one.put("warnMin", intOf(m.get("warnMin")));
            one.put("sortNo", intOf(m.get("sortNo")));
            one.put("enabled", intOf(m.get("enabled")));
            one.put("remark", str(m.get("remark")));
            out.add(one);
        }
        return out;
    }

    @Operation(summary = "保存五段阈值（逐条 upsert）")
    @PostMapping("/config")
    @Transactional
    public R<List<Map<String, Object>>> saveConfig(@RequestBody List<Map<String, Object>> items) {
        if (items == null || items.isEmpty()) return R.ok(configList());
        for (Map<String, Object> it : items) {
            String code = str(it.get("stageCode"));
            if (code.isEmpty()) continue;
            int target = Math.max(0, intOf(it.get("targetMin")));
            int warnMin = Math.max(0, intOf(it.get("warnMin")));
            int enabled = it.get("enabled") == null ? 1 : intOf(it.get("enabled"));
            jdbc.update("INSERT INTO pe_tat_config(stage_code, stage_name, target_min, warn_min, sort_no, enabled) "
                            + "VALUES(?,?,?,?,?,?) ON DUPLICATE KEY UPDATE target_min=VALUES(target_min), "
                            + "warn_min=VALUES(warn_min), enabled=VALUES(enabled)",
                    code, STAGES.getOrDefault(code, str(it.get("stageName"))), target, warnMin,
                    intOf(it.get("sortNo")), enabled == 0 ? 0 : 1);
        }
        return R.ok(configList());
    }

    // ============================================================ 报告抽检

    @Operation(summary = "抽检列表（分页）")
    @GetMapping("/sample/page")
    public R<Map<String, Object>> samplePage(@RequestParam(required = false) String date,
                                             @RequestParam(required = false) String keyword,
                                             @RequestParam(required = false) Integer judge,
                                             @RequestParam(defaultValue = "1") Integer page,
                                             @RequestParam(defaultValue = "20") Integer size) {
        StringBuilder w = new StringBuilder(" WHERE 1=1");
        List<Object> args = new ArrayList<>();
        if (!blank(date)) {
            w.append(" AND sample_date = ?");
            args.add(date);
        }
        if (!blank(keyword)) {
            w.append(" AND (pe_no LIKE ? OR person_name LIKE ? OR report_no LIKE ?)");
            String k = "%" + keyword.trim() + "%";
            args.add(k);
            args.add(k);
            args.add(k);
        }
        if (judge != null) {
            w.append(" AND judge = ?");
            args.add(judge);
        }
        Integer total = jdbc.queryForObject("SELECT COUNT(*) FROM pe_qc_sample" + w, Integer.class, args.toArray());
        int p = page == null || page < 1 ? 1 : page;
        int sz = size == null || size < 1 ? 20 : Math.min(size, 200);
        args.add(sz);
        args.add((p - 1) * sz);
        List<Map<String, Object>> list = jdbc.queryForList(
                "SELECT id, sample_no AS sampleNo, pe_no AS peNo, report_no AS reportNo, person_name AS personName, "
                        + "unit_name AS unitName, DATE_FORMAT(sample_date,'%Y-%m-%d') AS sampleDate, source, checker, judge, "
                        + "issue_type AS issueType, issue_desc AS issueDesc, "
                        + "DATE_FORMAT(created_at,'%Y-%m-%d %H:%i:%s') AS createdAt, "
                        + "DATE_FORMAT(judged_at,'%Y-%m-%d %H:%i:%s') AS judgedAt "
                        + "FROM pe_qc_sample" + w + " ORDER BY id DESC LIMIT ? OFFSET ?", args.toArray());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("list", list);
        out.put("total", total == null ? 0 : total);
        return R.ok(out);
    }

    @Operation(summary = "抽检统计（KPI）")
    @GetMapping("/sample/stats")
    public R<Map<String, Object>> sampleStats(@RequestParam(required = false) String date) {
        String d = blank(date) ? LocalDate.now().format(D) : date;
        Map<String, Object> m = jdbc.queryForMap(
                "SELECT COUNT(*) total, "
                        + "SUM(judge = 1) pass, SUM(judge = 2) fail, SUM(judge = 0) pending "
                        + "FROM pe_qc_sample WHERE sample_date = ?", d);
        int total = intOf(m.get("total"));
        int fail = intOf(m.get("fail"));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("date", d);
        out.put("total", total);
        out.put("pass", intOf(m.get("pass")));
        out.put("fail", fail);
        out.put("pending", intOf(m.get("pending")));
        out.put("passRate", total == 0 ? 0 : r1d(100.0 * (total - fail - intOf(m.get("pending"))) / Math.max(1, total - intOf(m.get("pending")))));
        Integer repTotal = jdbc.queryForObject(
                "SELECT COUNT(DISTINCT visit_no) FROM general_report WHERE DATE(created_at) = ?", Integer.class, d);
        out.put("reportTotal", repTotal == null ? 0 : repTotal);
        out.put("ratio", repTotal == null || repTotal == 0 ? 0 : r1d(100.0 * total / repTotal));
        return R.ok(out);
    }

    @Operation(summary = "自动抽样：按比例从当日已生成报告里随机抽")
    @PostMapping("/sample/auto")
    @Transactional
    public R<Map<String, Object>> sampleAuto(@RequestBody Map<String, Object> body) {
        String d = blank(str(body.get("date"))) ? LocalDate.now().format(D) : str(body.get("date"));
        double ratio = body.get("ratio") == null ? 0.1 : num(body.get("ratio"));
        int limit = body.get("limit") == null ? 50 : intOf(body.get("limit"));
        String checker = str(body.get("checker"));
        if (ratio > 1) ratio = ratio / 100.0; // 允许传 10 表示 10%
        if (ratio <= 0) ratio = 0.1;
        limit = limit <= 0 ? 50 : Math.min(limit, 500);

        List<Map<String, Object>> cand = jdbc.queryForList(
                "SELECT g.visit_no AS peNo, g.report_no AS reportNo, p.name AS personName, p.work_unit AS unitName "
                        + "FROM (SELECT visit_no, MIN(report_no) report_no FROM general_report WHERE DATE(created_at) = ? GROUP BY visit_no) g "
                        + "LEFT JOIN pe_person p ON p.pe_no = g.visit_no "
                        + "LEFT JOIN pe_qc_sample s ON s.pe_no = g.visit_no AND s.sample_date = ? "
                        + "WHERE s.id IS NULL ORDER BY RAND()", d, d);
        int want = (int) Math.ceil(cand.size() * ratio);
        if (want > limit) want = limit;
        if (want > cand.size()) want = cand.size();
        int seq = nextSampleSeq(d);
        int ok = 0;
        for (int i = 0; i < want; i++) {
            Map<String, Object> c = cand.get(i);
            String no = "QC" + d.replace("-", "") + String.format("%03d", seq + i);
            try {
                ok += jdbc.update("INSERT INTO pe_qc_sample(sample_no, pe_no, report_no, person_name, unit_name, sample_date, source, checker) "
                                + "VALUES(?,?,?,?,?,?, 'auto', ?)",
                        no, str(c.get("peNo")), str(c.get("reportNo")), str(c.get("personName")), str(c.get("unitName")), d,
                        checker.isEmpty() ? null : checker);
            } catch (Exception e) {
                log.warn("[TAT-QC] 抽样插入跳过 {}: {}", no, e.getMessage());
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("date", d);
        out.put("candidates", cand.size());
        out.put("ratio", ratio);
        out.put("created", ok);
        return R.ok(out);
    }

    private int nextSampleSeq(String d) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM pe_qc_sample WHERE sample_date = ?", Integer.class, d);
        return (n == null ? 0 : n) + 1;
    }

    @Operation(summary = "新增手工抽检")
    @PostMapping("/sample")
    @Transactional
    public R<Map<String, Object>> sampleAdd(@RequestBody Map<String, Object> body) {
        String peNo = str(body.get("peNo"));
        if (peNo.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "请填写体检号");
        String d = blank(str(body.get("sampleDate"))) ? LocalDate.now().format(D) : str(body.get("sampleDate"));
        Map<String, Object> p;
        try {
            p = jdbc.queryForMap("SELECT name, work_unit AS unitName FROM pe_person WHERE pe_no = ?", peNo);
        } catch (Exception e) {
            return R.fail(BizCode.PARAM_NOT_FOUND, "体检号不存在：" + peNo);
        }
        String no = "QC" + d.replace("-", "") + String.format("%03d", nextSampleSeq(d));
        jdbc.update("INSERT INTO pe_qc_sample(sample_no, pe_no, report_no, person_name, unit_name, sample_date, source, checker) "
                        + "VALUES(?,?,?,?,?,?, 'manual', ?)",
                no, peNo, str(body.get("reportNo")), str(p.get("name")), str(p.get("unitName")), d, str(body.get("checker")));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("sampleNo", no);
        return R.ok(out);
    }

    @Operation(summary = "抽检判定")
    @PostMapping("/sample/{id}/judge")
    @Transactional
    public R<String> sampleJudge(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        int judge = intOf(body.get("judge"));
        if (judge < 1 || judge > 2) return R.fail(BizCode.PARAM_ERROR, "判定值只能是 1 通过 / 2 不通过");
        int n = jdbc.update("UPDATE pe_qc_sample SET judge = ?, issue_type = ?, issue_desc = ?, checker = COALESCE(?, checker), "
                        + "judged_at = NOW() WHERE id = ?",
                judge, str(body.get("issueType")), str(body.get("issueDesc")),
                blank(str(body.get("checker"))) ? null : str(body.get("checker")), id);
        return n > 0 ? R.ok("ok") : R.fail(BizCode.BIZ_ERROR, "抽检记录不存在");
    }

    @Operation(summary = "删除抽检记录")
    @DeleteMapping("/sample/{id}")
    @Transactional
    public R<String> sampleDel(@PathVariable Long id) {
        return jdbc.update("DELETE FROM pe_qc_sample WHERE id = ?", id) > 0 ? R.ok("ok") : R.fail(BizCode.BIZ_ERROR, "抽检记录不存在");
    }

    // ============================================================ 工具

    private static Map<String, Object> statOf(List<Double> vals, int targetMin) {
        Map<String, Object> m = new LinkedHashMap<>();
        int n = vals.size();
        m.put("n", n);
        if (n == 0) {
            m.put("avgMin", 0);
            m.put("p50Min", 0);
            m.put("p90Min", 0);
            m.put("maxMin", 0);
            m.put("overCount", 0);
            m.put("overRate", 0);
            return m;
        }
        List<Double> s = sorted(vals);
        double sum = 0;
        int over = 0;
        for (double v : s) {
            sum += v;
            if (targetMin > 0 && v > targetMin) over++;
        }
        m.put("avgMin", r1d(sum / n));
        m.put("p50Min", r1d(pct(s, 0.5)));
        m.put("p90Min", r1d(pct(s, 0.9)));
        m.put("maxMin", r1d(s.get(n - 1)));
        m.put("overCount", over);
        m.put("overRate", r1d(100.0 * over / n));
        return m;
    }

    private static List<Double> sorted(List<Double> vals) {
        List<Double> s = new ArrayList<>(vals);
        Collections.sort(s);
        return s;
    }

    private static double pct(List<Double> sorted, double p) {
        int n = sorted.size();
        if (n == 0) return 0;
        int idx = (int) Math.round(p * (n - 1));
        idx = Math.max(0, Math.min(n - 1, idx));
        return sorted.get(idx);
    }

    private static void add(List<Double> list, Double v) {
        if (v != null) list.add(v);
    }

    private static double r1d(double v) {
        return Math.round(v * 10) / 10.0;
    }

    private static boolean blank(String s) {
        return s == null || s.trim().isEmpty();
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }

    private static int intOf(Object o) {
        if (o == null) return 0;
        if (o instanceof Number n) return n.intValue();
        try {
            return (int) Double.parseDouble(String.valueOf(o));
        } catch (Exception e) {
            return 0;
        }
    }

    private static double num(Object o) {
        if (o == null) return 0;
        if (o instanceof Number n) return n.doubleValue();
        try {
            return Double.parseDouble(String.valueOf(o));
        } catch (Exception e) {
            return 0;
        }
    }

    private static LocalDateTime ts(Object o) {
        if (o == null) return null;
        if (o instanceof LocalDateTime l) return l;
        if (o instanceof Timestamp t) return t.toLocalDateTime();
        String s = String.valueOf(o).trim();
        if (s.isEmpty() || "null".equalsIgnoreCase(s)) return null;
        try {
            if (s.length() == 10) return LocalDate.parse(s).atStartOfDay();
            return LocalDateTime.parse(s.replace('T', ' '), DT);
        } catch (Exception e) {
            return null;
        }
    }

    private static String fmt(LocalDateTime t) {
        return t == null ? null : t.format(DT);
    }
}
