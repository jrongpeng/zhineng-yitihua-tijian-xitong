package com.hms.admin.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;

/**
 * 复查（复检）轮次支撑：体检号不变，同一 pe_no 下用 round_no 区分
 * 「1 初检 / 2 第1次复查 / 3 第2次复查…」。
 *
 * <p>职责：
 * <ul>
 *   <li>当前轮次与轮次清单（{@link #currentRound}、{@link #rounds}）</li>
 *   <li>新建复查批次并把上一轮组合项目「带原值快照」复制到新轮次（{@link #createBatch}、{@link #copyRound}）</li>
 *   <li>保存结果时判定变化（转阴 / 好转 / 无变化 / 加重 / 新增异常）({@link #changeFlag})</li>
 *   <li>复查报告与初检报告的逐项对照数据（{@link #compare}）</li>
 * </ul>
 * 不建「复查人员表」：人口学信息仍只在 pe_person / pe_exam_order 一份，避免两套姓名性别单位。
 *
 * @author hms
 */
@Service
public class ReexamSupport {

    private static final Logger LOGGER = LoggerFactory.getLogger(ReexamSupport.class);

    private final JdbcTemplate jdbc;

    public ReexamSupport(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 该体检号当前轮次（无复查记录时为 1）。 */
    public int currentRound(String visitNo) {
        if (visitNo == null || visitNo.isBlank()) return 1;
        int r = 1;
        try {
            Integer a = jdbc.queryForObject("SELECT IFNULL(MAX(round_no),0) FROM pe_dept_combo WHERE visit_no=?", Integer.class, visitNo);
            if (a != null && a > r) r = a;
        } catch (Exception ignore) { }
        try {
            Integer b = jdbc.queryForObject("SELECT IFNULL(MAX(round_no),0) FROM pe_reexam_batch WHERE visit_no=? AND IFNULL(is_deleted,0)=0",
                    Integer.class, visitNo);
            if (b != null && b > r) r = b;
        } catch (Exception ignore) { }
        return r;
    }

    /** 轮次清单：初检 + 各次复查批次，供前端「复查轮次」下拉。 */
    public List<Map<String, Object>> rounds(String visitNo) {
        List<Map<String, Object>> out = new ArrayList<>();
        Map<String, Object> first = new LinkedHashMap<>();
        first.put("roundNo", 1);
        first.put("label", "初检");
        first.put("status", "0");
        first.put("statusName", "初检");
        first.put("reason", "");
        first.put("planDate", "");
        try {
            List<Map<String, Object>> p = jdbc.queryForList(
                    "SELECT DATE_FORMAT(exam_date,'%Y-%m-%d') AS d FROM pe_person WHERE pe_no=? LIMIT 1", visitNo);
            first.put("examDate", p.isEmpty() ? "" : s(p.get(0).get("d")));
        } catch (Exception ignore) { first.put("examDate", ""); }
        out.add(first);
        try {
            for (Map<String, Object> b : jdbc.queryForList(
                    "SELECT id, round_no, reexam_reason, DATE_FORMAT(plan_date,'%Y-%m-%d') AS plan_date, exam_status,"
                            + " item_count, origin_report_no, DATE_FORMAT(created_at,'%Y-%m-%d %H:%i') AS created_at"
                            + " FROM pe_reexam_batch WHERE visit_no=? AND IFNULL(is_deleted,0)=0 ORDER BY round_no", visitNo)) {
                int rn = num(b.get("round_no"), 2);
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("roundNo", rn);
                m.put("batchId", b.get("id"));
                m.put("label", "第" + (rn - 1) + "次复查");
                m.put("status", s(b.get("exam_status")));
                m.put("statusName", batchStatusName(s(b.get("exam_status"))));
                m.put("reason", s(b.get("reexam_reason")));
                m.put("planDate", s(b.get("plan_date")));
                m.put("itemCount", b.get("item_count"));
                m.put("originReportNo", s(b.get("origin_report_no")));
                m.put("createdAt", s(b.get("created_at")));
                m.put("reportNo", reportNo(visitNo, rn));
                out.add(m);
            }
        } catch (Exception e) {
            LOGGER.warn("[REEXAM] 读取批次失败 {}: {}", visitNo, e.getMessage());
        }
        return out;
    }

    public static String batchStatusName(String st) {
        return switch (st == null ? "" : st) {
            case "1" -> "复查中";
            case "2" -> "已检";
            case "3" -> "已出复查报告";
            case "4" -> "已作废";
            default -> "待复查";
        };
    }

    /** 复查报告编号：FC + 体检号 + 轮次，与初检报告互标而不覆盖。 */
    public static String reportNo(String visitNo, int round) {
        if (round <= 1) return visitNo;
        return "FC" + visitNo + "-" + round;
    }

    /**
     * 新建复查批次：下一轮次 = max(现有轮次)+1，并把上一轮组合项目带原值快照复制过来。
     *
     * @param itemCodes 为空表示整单复查；非空只复制这些项目编码（部分项目复查）
     * @return roundNo / batchId / copiedCombos / copiedItems
     */
    public Map<String, Object> createBatch(String visitNo, String reason, String planDate, String originReportNo,
                                           List<String> itemCodes, String doctor) {
        if (visitNo == null || visitNo.isBlank()) throw new IllegalArgumentException("缺少体检号");
        Integer exists = jdbc.queryForObject("SELECT COUNT(*) FROM pe_person WHERE pe_no=? AND IFNULL(is_deleted,0)=0",
                Integer.class, visitNo);
        if (exists == null || exists == 0) throw new IllegalArgumentException("未找到体检号：" + visitNo);
        int from = currentRound(visitNo);
        int to = from + 1;
        String originReport = originReportNo == null || originReportNo.isBlank() ? defaultOriginReport(visitNo) : originReportNo;
        jdbc.update("INSERT INTO pe_reexam_batch (visit_no, round_no, origin_visit_no, origin_round_no, origin_report_no,"
                        + " reexam_reason, plan_date, exam_status, chief_doctor, item_count)"
                        + " VALUES (?,?,?,?,?,?,?, '0', ?, 0)",
                visitNo, to, visitNo, 1, originReport, s(reason), planDate == null || planDate.isBlank() ? null : planDate,
                s(doctor));
        Long batchId = jdbc.queryForObject("SELECT id FROM pe_reexam_batch WHERE visit_no=? AND round_no=?",
                Long.class, visitNo, to);
        int[] copied = copyRound(visitNo, from, to, batchId, null, itemCodes);
        jdbc.update("UPDATE pe_reexam_batch SET item_count=? WHERE id=?", copied[1], batchId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("visitNo", visitNo);
        out.put("roundNo", to);
        out.put("batchId", batchId);
        out.put("fromRound", from);
        out.put("copiedCombos", copied[0]);
        out.put("copiedItems", copied[1]);
        out.put("reportNo", reportNo(visitNo, to));
        out.put("originReportNo", originReport);
        return out;
    }

    /** 初检报告号兜底：取该体检号已有报告表里的最新一条，没有就用体检号本身。 */
    private String defaultOriginReport(String visitNo) {
        for (String sql : new String[]{
                "SELECT report_no FROM exam_report WHERE pe_no=? ORDER BY id DESC LIMIT 1",
                "SELECT report_no FROM general_report WHERE pe_no=? ORDER BY id DESC LIMIT 1"}) {
            try {
                List<String> ls = jdbc.queryForList(sql, String.class, visitNo);
                if (!ls.isEmpty() && ls.get(0) != null && !ls.get(0).isBlank()) return ls.get(0);
            } catch (Exception ignore) { }
        }
        return visitNo;
    }

    /**
     * 把 fromRound 的组合项目复制到 toRound：结果清空、状态置未检，原结果写进 origin_* 快照。
     *
     * @return [复制的组合数, 复制的项目数]
     */
    public int[] copyRound(String visitNo, int fromRound, int toRound, Long batchId, String dept, List<String> itemCodes) {
        int combos = 0, items = 0;
        String deptCond = dept == null || dept.isBlank() ? "" : " AND dept_name=?";
        List<Object> args = new ArrayList<>();
        args.add(visitNo);
        args.add(fromRound);
        if (!deptCond.isEmpty()) args.add(dept);
        List<Map<String, Object>> src = new ArrayList<>();
        try {
            src = jdbc.queryForList("SELECT id, person_id, person_name, dept_name, combo_code, combo_name"
                    + " FROM pe_dept_combo WHERE visit_no=? AND round_no=? AND IFNULL(is_deleted,0)=0" + deptCond + " ORDER BY id",
                    args.toArray());
        } catch (Exception e) {
            LOGGER.warn("[REEXAM] 读取源轮次组合失败 {}: {}", visitNo, e.getMessage());
        }
        for (Map<String, Object> c : src) {
            Long newId = null;
            try {
                jdbc.update("INSERT INTO pe_dept_combo (visit_no, round_no, batch_id, person_id, person_name, dept_name,"
                                + " combo_code, combo_name, item_count, done_count, exam_status, synced_flag, is_deleted)"
                                + " VALUES (?,?,?,?,?,?,?,?,0,0,'0',0,0)",
                        visitNo, toRound, batchId, c.get("person_id"), c.get("person_name"), c.get("dept_name"),
                        c.get("combo_code"), c.get("combo_name"));
                newId = jdbc.queryForObject("SELECT id FROM pe_dept_combo WHERE visit_no=? AND round_no=? AND dept_name=?"
                        + " AND combo_code=? LIMIT 1", Long.class, visitNo, toRound, c.get("dept_name"), c.get("combo_code"));
            } catch (Exception e) {
                LOGGER.warn("[REEXAM] 建复查组合失败 {} / {}: {}", visitNo, c.get("combo_code"), e.getMessage());
                continue;
            }
            if (newId == null) continue;
            combos++;
            List<Object> ia = new ArrayList<>();
            ia.add(newId);
            StringBuilder isql = new StringBuilder("INSERT INTO pe_dept_combo_item (combo_id, visit_no, round_no, batch_id,"
                    + " dept_name, item_code, item_name, unit, ref_range, origin_value, origin_unit, origin_ref, origin_hint,"
                    + " templates, sort_no) SELECT ?, i.visit_no, ?, ?, i.dept_name, i.item_code, i.item_name, i.unit, i.ref_range,"
                    + " COALESCE(NULLIF(i.result_value,''), NULLIF(i.prev_value,'')), i.unit, i.ref_range, i.hint_level,"
                    + " i.templates, i.sort_no FROM pe_dept_combo_item i WHERE i.combo_id=?");
            ia.add(toRound);
            ia.add(batchId);
            ia.add(c.get("id"));
            if (itemCodes != null && !itemCodes.isEmpty()) {
                isql.append(" AND i.item_code IN (").append(String.join(",", Collections.nCopies(itemCodes.size(), "?"))).append(")");
                ia.addAll(itemCodes);
            }
            try {
                items += jdbc.update(isql.toString(), ia.toArray());
            } catch (Exception e) {
                LOGGER.warn("[REEXAM] 复制明细失败 {}: {}", visitNo, e.getMessage());
            }
            try {
                jdbc.update("UPDATE pe_dept_combo SET item_count=(SELECT COUNT(*) FROM pe_dept_combo_item WHERE combo_id=?)"
                        + " WHERE id=?", newId, newId);
            } catch (Exception ignore) { }
        }
        return new int[]{combos, items};
    }

    /**
     * 变化判定（保存结果时调用）。
     * 规则：数值型按参考区间 + 偏离幅度 10% 阈值；文本型按阳性/正常归属判断。
     *
     * @return 转阴 / 好转 / 无变化 / 加重 / 新增异常；本次留空返回 null（视为「本次未复查」）
     */
    public String changeFlag(String value, String hint, String originValue, String originHint, String originRef, String ref) {
        String v = s(value).trim();
        if (v.isEmpty()) return null;
        String o = s(originValue).trim();
        if (o.isEmpty()) return isAbnormal(v, hint, ref) ? "新增异常" : null;
        BigDecimal bv = num(v), bo = num(o);
        String useRef = s(originRef).trim().isEmpty() ? s(ref).trim() : s(originRef).trim();
        if (bv != null && bo != null) {
            BigDecimal[] r = parseRef(useRef);
            if (r != null) {
                boolean an = outsideRange(bv, r), ao = outsideRange(bo, r);
                if (!an && ao) return "转阴";
                if (an && !ao) return "新增异常";
                if (!an) return "无变化";
                BigDecimal dn = deviation(bv, r), d0 = deviation(bo, r);
                if (d0.signum() == 0) return "加重";
                BigDecimal ratio = dn.divide(d0, 4, RoundingMode.HALF_UP);
                if (ratio.compareTo(new BigDecimal("0.9")) < 0) return "好转";
                if (ratio.compareTo(new BigDecimal("1.1")) > 0) return "加重";
                return "无变化";
            }
        }
        boolean an = isAbnormal(v, hint, ref), ao = isAbnormal(o, originHint, originRef);
        if (!an && ao) return "转阴";
        if (an && !ao) return "新增异常";
        if (v.equals(o)) return "无变化";
        return ao && an ? "加重" : "好转";
    }

    static final Set<String> NORMAL_HINTS = Set.of("", "正常", "阴性", "0", "n", "N", "正常范围");

    boolean isAbnormal(String value, String hint, String ref) {
        String h = s(hint).trim();
        if (!h.isEmpty() && !NORMAL_HINTS.contains(h)) return true;
        BigDecimal v = num(value);
        if (v == null) return false;
        BigDecimal[] r = parseRef(ref);
        return r != null && outsideRange(v, r);
    }

    static boolean outsideRange(BigDecimal v, BigDecimal[] r) {
        if (r == null) return false;
        if (r[0] != null && v.compareTo(r[0]) < 0) return true;
        return r[1] != null && v.compareTo(r[1]) > 0;
    }

    static BigDecimal deviation(BigDecimal v, BigDecimal[] r) {
        if (r == null) return BigDecimal.ZERO;
        if (r[0] != null && v.compareTo(r[0]) < 0) return r[0].subtract(v);
        if (r[1] != null && v.compareTo(r[1]) > 0) return v.subtract(r[1]);
        return BigDecimal.ZERO;
    }

    /** 解析参考区间：支持 3.5-9.5 / 3.5~9.5 / 3.5—9.5 / ≤40 / <5.2 / ≥1.0 / >3 等写法。 */
    static BigDecimal[] parseRef(String ref) {
        String t = s(ref).trim().replace('～', '~').replace('—', '-').replace('－', '-').replace(" ", "");
        if (t.isEmpty()) return null;
        try {
            if (t.startsWith("≤") || t.startsWith("<=")) {
                BigDecimal hi = num(t.replace("≤", "").replace("<=", ""));
                return hi == null ? null : new BigDecimal[]{null, hi};
            }
            if (t.startsWith("<")) {
                BigDecimal hi = num(t.substring(1));
                return hi == null ? null : new BigDecimal[]{null, hi};
            }
            if (t.startsWith("≥") || t.startsWith(">=")) {
                BigDecimal lo = num(t.replace("≥", "").replace(">=", ""));
                return lo == null ? null : new BigDecimal[]{lo, null};
            }
            if (t.startsWith(">")) {
                BigDecimal lo = num(t.substring(1));
                return lo == null ? null : new BigDecimal[]{lo, null};
            }
            String[] parts = t.split("[-~至]");
            if (parts.length == 2) {
                BigDecimal lo = num(parts[0]), hi = num(parts[1]);
                if (lo != null && hi != null) return new BigDecimal[]{lo, hi};
            }
        } catch (Exception ignore) { }
        return null;
    }

    static BigDecimal num(Object o) {
        String t = s(o).trim();
        if (t.isEmpty()) return null;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("[-+]?\\d+(\\.\\d+)?").matcher(t);
        if (!m.find()) return null;
        try { return new BigDecimal(m.group()); } catch (Exception e) { return null; }
    }

    public static int num(Object o, int d) {
        BigDecimal v = num(o);
        return v == null ? d : v.intValue();
    }

    /**
     * 复查报告对照数据：本次轮次逐项 + 原值快照 + 变化判定。
     * 只按「项目编码 + 单位」匹配，避免库内同名不同编码项目错配。
     */
    public Map<String, Object> compare(String visitNo, int round) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("visitNo", visitNo);
        out.put("roundNo", round);
        out.put("reportNo", reportNo(visitNo, round));
        Map<String, Object> batch = new LinkedHashMap<>();
        try {
            List<Map<String, Object>> bs = jdbc.queryForList("SELECT * FROM pe_reexam_batch WHERE visit_no=? AND round_no=?",
                    visitNo, round);
            if (!bs.isEmpty()) {
                Map<String, Object> b = bs.get(0);
                batch.put("batchId", b.get("id"));
                batch.put("reason", s(b.get("reexam_reason")));
                batch.put("planDate", s(b.get("plan_date")));
                batch.put("status", s(b.get("exam_status")));
                batch.put("statusName", batchStatusName(s(b.get("exam_status"))));
                batch.put("originReportNo", s(b.get("origin_report_no")));
                batch.put("chiefDoctor", s(b.get("chief_doctor")));
                batch.put("remark", s(b.get("remark")));
            }
        } catch (Exception ignore) { }
        out.put("batch", batch);

        List<Map<String, Object>> rows2 = new ArrayList<>();
        int normal = 0, better = 0, worse = 0, neg = 0, added = 0, missed = 0;
        try {
            for (Map<String, Object> r : jdbc.queryForList(
                    "SELECT i.dept_name, i.item_name, i.item_code, i.unit, i.ref_range,"
                            + " IFNULL(i.origin_value,'') AS origin_value, IFNULL(i.origin_unit,'') AS origin_unit,"
                            + " IFNULL(i.origin_ref,'') AS origin_ref, IFNULL(i.origin_hint,'') AS origin_hint,"
                            + " IFNULL(i.result_value,'') AS result_value, IFNULL(i.hint_level,'') AS hint_level,"
                            + " IFNULL(i.change_flag,'') AS change_flag"
                            + " FROM pe_dept_combo_item i JOIN pe_dept_combo c ON c.id=i.combo_id"
                            + " WHERE c.visit_no=? AND IFNULL(c.round_no,1)=? AND IFNULL(c.is_deleted,0)=0"
                            + " ORDER BY i.dept_name, i.sort_no, i.id", visitNo, round)) {
                Map<String, Object> m = new LinkedHashMap<>(r);
                String cur = s(r.get("result_value")).trim();
                String flag = s(r.get("change_flag")).trim();
                if (cur.isEmpty()) { flag = "本次未查"; missed++; }
                else if (flag.isEmpty()) flag = "待判定";
                m.put("changeFlag", flag);
                switch (flag) {
                    case "转阴" -> neg++;
                    case "好转" -> better++;
                    case "加重", "新增异常" -> { if ("加重".equals(flag)) worse++; else added++; }
                    case "无变化" -> normal++;
                    default -> { }
                }
                rows2.add(m);
            }
        } catch (Exception e) {
            LOGGER.warn("[REEXAM] 对照读取失败 {}: {}", visitNo, e.getMessage());
        }
        Map<String, Object> stat = new LinkedHashMap<>();
        stat.put("total", rows2.size());
        stat.put("turnedNegative", neg);
        stat.put("improved", better);
        stat.put("worsened", worse);
        stat.put("newAbnormal", added);
        stat.put("unchanged", normal);
        stat.put("notExamined", missed);
        out.put("rows", rows2);
        out.put("stat", stat);
        return out;
    }

    /** 复查结论与状态回写（出复查报告 / 作废）。 */
    public void closeBatch(String visitNo, int round, String status, String conclusion, String doctor) {
        try {
            jdbc.update("UPDATE pe_reexam_batch SET exam_status=?, remark=IFNULL(NULLIF(?,''), remark),"
                            + " chief_doctor=IFNULL(NULLIF(?,''), chief_doctor) WHERE visit_no=? AND round_no=?",
                    status, s(conclusion), s(doctor), visitNo, round);
        } catch (Exception e) {
            LOGGER.warn("[REEXAM] 更新批次状态失败 {}: {}", visitNo, e.getMessage());
        }
    }

    static String s(Object o) { return o == null ? "" : String.valueOf(o); }
}
