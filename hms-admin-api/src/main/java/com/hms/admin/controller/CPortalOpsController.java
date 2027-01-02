package com.hms.admin.controller;

import com.hms.common.core.R;
import com.hms.security.annotation.RequiresPerm;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * C 端运营台（管理端视角）：把 C 端产生的数据看回来。
 *
 * <p>接口前缀 {@code /admin/v2/c/ops}：</p>
 * <ul>
 *   <li>{@code GET /overview}：会员数、有效卡、积分发放/结余、问卷量、推荐转化、等级与推荐套餐分布；</li>
 *   <li>{@code GET /members?keyword=&level=&page=&size=}：会员台账（含到检次数、最近到检日）；</li>
 *   <li>{@code GET /member/points?memberNo=}：单个会员的积分明细；</li>
 *   <li>{@code POST /member/adjust}：人工调整积分（写 {@code ADJUST} 明细，同步等级）；</li>
 *   <li>{@code GET /quiz?page=&size=}：健康问卷答案台账（答案码值翻译成中文，带是否已转化）。</li>
 * </ul>
 *
 * <p>数据源全部是 C 端三表：{@code pe_c_member} / {@code pe_c_member_point} / {@code pe_c_quiz_answer}。</p>
 *
 * @author hms
 */
@RestController
@RequestMapping("/admin/v2/c/ops")
@Tag(name = "C 端运营台", description = "会员卡台账、积分明细、问卷答案与推荐转化")
public class CPortalOpsController {

    private static final Logger log = LoggerFactory.getLogger(CPortalOpsController.class);

    private final JdbcTemplate jdbc;

    public CPortalOpsController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // ==================================================================== 概览

    @GetMapping("/overview")
    @RequiresPerm("exam:register:list")
    @Operation(summary = "C 端运营概览")
    public R<Map<String, Object>> overview() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("memberTotal", qLong("SELECT COUNT(*) FROM pe_c_member WHERE IFNULL(status,1)=1"));
        out.put("memberActive", qLong("SELECT COUNT(*) FROM pe_c_member WHERE IFNULL(status,1)=1 "
                + "AND (expire_date IS NULL OR expire_date >= CURDATE())"));
        out.put("memberExpired", qLong("SELECT COUNT(*) FROM pe_c_member WHERE IFNULL(status,1)=1 "
                + "AND expire_date IS NOT NULL AND expire_date < CURDATE()"));
        out.put("memberNewThisMonth", qLong("SELECT COUNT(*) FROM pe_c_member "
                + "WHERE DATE_FORMAT(join_date,'%Y-%m')=DATE_FORMAT(CURDATE(),'%Y-%m')"));
        out.put("pointBalance", qLong("SELECT IFNULL(SUM(points),0) FROM pe_c_member"));
        out.put("pointIssued", qLong("SELECT IFNULL(SUM(change_points),0) FROM pe_c_member_point WHERE change_points>0"));
        out.put("pointUsed", qLong("SELECT IFNULL(SUM(-change_points),0) FROM pe_c_member_point WHERE change_points<0"));
        out.put("quizTotal", qLong("SELECT COUNT(*) FROM pe_c_quiz_answer"));
        out.put("quizToday", qLong("SELECT COUNT(*) FROM pe_c_quiz_answer WHERE DATE(create_time)=CURDATE()"));
        out.put("quizConverted", qLong("SELECT COUNT(*) FROM pe_c_quiz_answer a WHERE EXISTS ("
                + "SELECT 1 FROM pe_exam_order o WHERE o.pe_no=a.pe_no AND o.register_time>=a.create_time)"));

        List<Map<String, Object>> levelDist = jdbc.queryForList(
                "SELECT IFNULL(level,'SILVER') AS level, COUNT(*) AS cnt FROM pe_c_member "
                        + "WHERE IFNULL(status,1)=1 GROUP BY IFNULL(level,'SILVER') ORDER BY cnt DESC");
        for (Map<String, Object> r : levelDist) {
            r.put("levelName", levelName(str(r.get("level"))));
        }
        out.put("levelDist", levelDist);

        out.put("topPackages", jdbc.queryForList(
                "SELECT IFNULL(top_pkg_name,'未匹配') AS name, COUNT(*) AS cnt FROM pe_c_quiz_answer "
                        + "GROUP BY IFNULL(top_pkg_name,'未匹配') ORDER BY cnt DESC, name ASC LIMIT 5"));

        List<Map<String, Object>> topMembers = jdbc.queryForList(
                "SELECT member_no AS memberNo, " + maskName("name") + " AS nameMasked, IFNULL(level,'SILVER') AS level, "
                        + "points_total AS pointsTotal FROM pe_c_member WHERE IFNULL(status,1)=1 "
                        + "ORDER BY points_total DESC, id ASC LIMIT 5");
        for (Map<String, Object> r : topMembers) {
            r.put("levelName", levelName(str(r.get("level"))));
        }
        out.put("topMembers", topMembers);
        out.put("pointRule", "到检 +100 / 评价 +20；累计 1000 升黄金、3000 升铂金、8000 升钻石");
        return R.ok(out);
    }

    // ==================================================================== 会员台账

    @GetMapping("/members")
    @RequiresPerm("exam:register:list")
    @Operation(summary = "会员卡台账")
    public R<Map<String, Object>> members(@RequestParam(required = false) String keyword,
                                          @RequestParam(required = false) String level,
                                          @RequestParam(defaultValue = "1") int page,
                                          @RequestParam(defaultValue = "20") int size) {
        StringBuilder where = new StringBuilder(" WHERE IFNULL(m.status,1)=1 ");
        List<Object> args = new ArrayList<>();
        String kw = keyword == null ? "" : keyword.trim();
        if (!kw.isEmpty()) {
            where.append(" AND (m.member_no LIKE ? OR m.pe_no LIKE ? OR m.name LIKE ?) ");
            args.add("%" + kw + "%");
            args.add("%" + kw + "%");
            args.add("%" + kw + "%");
        }
        if (level != null && !level.trim().isEmpty() && !"ALL".equalsIgnoreCase(level)) {
            where.append(" AND IFNULL(m.level,'SILVER')=? ");
            args.add(level.trim());
        }
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM pe_c_member m" + where, Long.class, args.toArray());
        int p = Math.max(1, page);
        int s = Math.min(200, Math.max(5, size));
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add((p - 1) * s);
        pageArgs.add(s);
        List<Map<String, Object>> list = jdbc.queryForList(
                "SELECT m.member_no AS memberNo, m.pe_no AS peNo, " + maskName("m.name") + " AS nameMasked, "
                        + "COALESCE(NULLIF(p.sex_name,''), CASE p.sex_flag WHEN '1' THEN '男' WHEN '2' THEN '女' ELSE '-' END) AS sexName, "
                        + "p.age, " + maskPhone("p.phone") + " AS phoneMasked, "
                        + "IFNULL(m.level,'SILVER') AS level, m.points, m.points_total AS pointsTotal, "
                        + "IFNULL(DATE_FORMAT(m.join_date,'%Y-%m-%d'),'-') AS joinDate, "
                        + "IFNULL(DATE_FORMAT(m.expire_date,'%Y-%m-%d'),'-') AS expireDate, "
                        + "(SELECT COUNT(*) FROM pe_exam_order o WHERE o.person_id=p.person_id) AS visitCount, "
                        + "IFNULL(DATE_FORMAT((SELECT MAX(o.register_time) FROM pe_exam_order o WHERE o.person_id=p.person_id),'%Y-%m-%d'),'-') AS lastVisit, "
                        + "CASE WHEN m.expire_date IS NOT NULL AND m.expire_date < CURDATE() THEN 'EXPIRED' ELSE 'VALID' END AS cardState "
                        + "FROM pe_c_member m LEFT JOIN pe_person p ON p.pe_no=m.pe_no AND IFNULL(p.is_deleted,0)=0"
                        + where + " ORDER BY m.points_total DESC, m.id ASC LIMIT ?, ?",
                pageArgs.toArray());
        for (Map<String, Object> r : list) {
            r.put("levelName", levelName(str(r.get("level"))));
            r.put("cardStateName", "EXPIRED".equals(str(r.get("cardState"))) ? "已到期" : "有效");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("list", list);
        out.put("total", total == null ? 0 : total);
        out.put("page", p);
        out.put("size", s);
        return R.ok(out);
    }

    @GetMapping("/member/points")
    @RequiresPerm("exam:register:list")
    @Operation(summary = "会员积分明细")
    public R<Map<String, Object>> memberPoints(@RequestParam String memberNo) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT change_points AS changePoints, biz_type AS bizType, IFNULL(biz_ref,'') AS bizRef, "
                        + "IFNULL(remark,'') AS remark, DATE_FORMAT(create_time,'%Y-%m-%d %H:%i') AS time "
                        + "FROM pe_c_member_point WHERE member_no=? ORDER BY id DESC LIMIT 100", memberNo);
        for (Map<String, Object> r : rows) {
            r.put("typeName", bizName(str(r.get("bizType"))));
        }
        Map<String, Object> card = new LinkedHashMap<>();
        List<Map<String, Object>> ms = jdbc.queryForList(
                "SELECT member_no AS memberNo, " + maskName("name") + " AS nameMasked, points, points_total AS pointsTotal, "
                        + "IFNULL(level,'SILVER') AS level FROM pe_c_member WHERE member_no=? LIMIT 1", memberNo);
        if (!ms.isEmpty()) {
            card = ms.get(0);
            card.put("levelName", levelName(str(card.get("level"))));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("member", card);
        out.put("list", rows);
        out.put("total", rows.size());
        return R.ok(out);
    }

    @PostMapping("/member/adjust")
    @RequiresPerm("exam:register:list")
    @Operation(summary = "人工调整会员积分")
    public R<Map<String, Object>> adjust(@RequestBody Map<String, Object> body) {
        String memberNo = str(body.get("memberNo"));
        int delta = intOf(body.get("changePoints"));
        String remark = str(body.get("remark"));
        if (memberNo.isEmpty()) return R.fail("40001", "缺少会员号");
        if (delta == 0) return R.fail("40002", "调整分值不能为 0");
        List<Map<String, Object>> ms = jdbc.queryForList(
                "SELECT points, points_total AS pointsTotal FROM pe_c_member WHERE member_no=? LIMIT 1", memberNo);
        if (ms.isEmpty()) return R.fail("40401", "会员卡不存在");
        int points = intOf(ms.get(0).get("points"));
        int total = intOf(ms.get(0).get("pointsTotal"));
        int newPoints = Math.max(0, points + delta);
        int newTotal = delta > 0 ? total + delta : total;
        String level = levelOf(newTotal);
        jdbc.update("UPDATE pe_c_member SET points=?, points_total=?, level=? WHERE member_no=?",
                newPoints, newTotal, level, memberNo);
        jdbc.update("INSERT INTO pe_c_member_point (member_no, change_points, biz_type, biz_ref, remark) VALUES (?,?,?,?,?)",
                memberNo, delta, "ADJUST", "MANUAL", remark.isEmpty() ? "运营人工调整" : remark);
        log.info("[C-OPS] 会员 {} 积分调整 {}{} → 可用 {} 累计 {} 等级 {}", memberNo, delta > 0 ? "+" : "", delta,
                newPoints, newTotal, level);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("memberNo", memberNo);
        out.put("points", newPoints);
        out.put("pointsTotal", newTotal);
        out.put("level", level);
        out.put("levelName", levelName(level));
        return R.ok(out);
    }

    // ==================================================================== 问卷答案

    @GetMapping("/quiz")
    @RequiresPerm("exam:register:list")
    @Operation(summary = "健康问卷答案台账")
    public R<Map<String, Object>> quiz(@RequestParam(defaultValue = "1") int page,
                                       @RequestParam(defaultValue = "20") int size) {
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM pe_c_quiz_answer", Long.class);
        int p = Math.max(1, page);
        int s = Math.min(200, Math.max(5, size));
        List<Map<String, Object>> list = jdbc.queryForList(
                "SELECT id, pe_no AS peNo, IFNULL(answers,'') AS answers, IFNULL(top_pkg_name,'') AS topPkgName, "
                        + "IFNULL(top_names,'') AS topNames, DATE_FORMAT(create_time,'%Y-%m-%d %H:%i') AS time, "
                        + "EXISTS (SELECT 1 FROM pe_exam_order o WHERE o.pe_no=a.pe_no AND o.register_time>=a.create_time) AS converted "
                        + "FROM pe_c_quiz_answer a ORDER BY id DESC LIMIT ?, ?",
                (p - 1) * s, s);
        for (Map<String, Object> r : list) {
            Map<String, String> ans = parseAnswers(str(r.get("answers")));
            r.put("purposeName", dictLabel(PURPOSE, ans.get("purpose")));
            r.put("ageName", dictLabel(AGE, ans.get("age")));
            r.put("budgetName", dictLabel(BUDGET, ans.get("budget")));
            r.put("chronicName", multiLabel(CHRONIC, ans.get("chronic")));
            r.put("focusName", multiLabel(FOCUS, ans.get("focus")));
            r.put("convertedName", intOf(r.get("converted")) > 0 ? "已预约" : "未预约");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("list", list);
        out.put("total", total == null ? 0 : total);
        out.put("page", p);
        out.put("size", s);
        return R.ok(out);
    }

    // ==================================================================== 内部

    private static final String[][] PURPOSE = {
            {"JOB", "入职/上岗"}, {"ROUTINE", "定期健康体检"}, {"DEEP", "深度筛查"},
            {"CHRONIC", "慢病复查"}, {"OCC", "职业健康检查"}};
    private static final String[][] AGE = {
            {"U30", "30 岁以下"}, {"A30", "30~44 岁"}, {"A45", "45~59 岁"}, {"A60", "60 岁及以上"}};
    private static final String[][] BUDGET = {
            {"B500", "500 元以内"}, {"B1500", "500~1500 元"}, {"B3000", "1500~3000 元"}, {"ANY", "不设限"}};
    private static final String[][] CHRONIC = {
            {"NONE", "都没有"}, {"BP", "血压高"}, {"GLU", "血糖高"}, {"LIP", "血脂异常"}, {"LIVER", "脂肪肝/肝功能异常"}};
    private static final String[][] FOCUS = {
            {"HEART", "心脑血管"}, {"TUMOR", "肿瘤标志物"}, {"THYROID", "甲状腺"}, {"ABD", "肝胆胰脾"},
            {"LUNG", "肺（胸片/CT）"}, {"NONE", "听医生安排"}};

    private long qLong(String sql) {
        Long v = jdbc.queryForObject(sql, Long.class);
        return v == null ? 0L : v;
    }

    private static Map<String, String> parseAnswers(String flat) {
        Map<String, String> m = new LinkedHashMap<>();
        if (flat == null || flat.isEmpty()) return m;
        for (String seg : flat.split("&")) {
            int i = seg.indexOf('=');
            if (i <= 0) continue;
            m.put(seg.substring(0, i), seg.substring(i + 1));
        }
        return m;
    }

    private static String dictLabel(String[][] dict, String code) {
        if (code == null || code.isEmpty()) return "-";
        for (String[] d : dict) {
            if (d[0].equals(code)) return d[1];
        }
        return code;
    }

    private static String multiLabel(String[][] dict, String codes) {
        if (codes == null || codes.isEmpty()) return "-";
        List<String> outs = new ArrayList<>();
        for (String c : codes.split(",")) {
            if (!c.trim().isEmpty()) outs.add(dictLabel(dict, c.trim()));
        }
        return outs.isEmpty() ? "-" : String.join("、", outs);
    }

    private static String maskName(String col) {
        return "CASE WHEN " + col + " IS NULL OR " + col + "='' THEN '-' "
                + "WHEN CHAR_LENGTH(" + col + ")=1 THEN CONCAT(" + col + ",'*') "
                + "ELSE CONCAT(LEFT(" + col + ",1),'**') END";
    }

    private static String maskPhone(String col) {
        return "CASE WHEN " + col + " IS NULL OR CHAR_LENGTH(" + col + ")<7 THEN IFNULL(" + col + ",'-') "
                + "ELSE CONCAT(LEFT(" + col + ",3),'****',RIGHT(" + col + ",4)) END";
    }

    private static String levelOf(int points) {
        if (points >= 8000) return "DIAMOND";
        if (points >= 3000) return "PLATINUM";
        if (points >= 1000) return "GOLD";
        return "SILVER";
    }

    private static String levelName(String level) {
        switch (level) {
            case "GOLD": return "黄金会员";
            case "PLATINUM": return "铂金会员";
            case "DIAMOND": return "钻石会员";
            default: return "白银会员";
        }
    }

    private static String bizName(String bizType) {
        switch (bizType) {
            case "VISIT": return "体检到检";
            case "FEEDBACK": return "满意度评价";
            case "INTERPRET": return "报告解读";
            case "REDEEM": return "积分兑换";
            case "ADJUST": return "人工调整";
            default: return "历史结转";
        }
    }

    private static int intOf(Object o) {
        try {
            return o == null ? 0 : Integer.parseInt(String.valueOf(o).trim());
        } catch (Exception e) {
            if (o instanceof Boolean) return ((Boolean) o) ? 1 : 0;
            return 0;
        }
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }
}
