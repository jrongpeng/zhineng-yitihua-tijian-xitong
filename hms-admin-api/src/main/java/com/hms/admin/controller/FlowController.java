package com.hms.admin.controller;

import com.hms.common.core.PageResult;
import com.hms.common.core.R;
import com.hms.security.annotation.RequiresPerm;
import io.swagger.v3.oas.annotations.Operation;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.*;

/**
 * 体检主干流程统一接口。
 *
 * <p>以 pe_exam_order（主干订单）为唯一事实源，提供：体检列表、预总检/总检/总审
 * 状态流转、报告生成与发放。所有列表读主干数据，未匹配体检号一律报错，返回演示
 * 数据。修复「登记与主干数据分裂」「报告流程终点缺失」两类 P0 问题。</p>
 *
 * @author hms
 */
@RestController
@RequestMapping("/admin/flow")
public class FlowController {

    private final JdbcTemplate jdbc;

    public FlowController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 体检列表：直接读主干订单 + 人员，字段与前端 RegisterList 列对齐。 */
    @GetMapping("/visit-list")
    @RequiresPerm("exam:register:list")
    @Operation(summary = "体检列表（主干数据）")
    public R<PageResult<Map<String, Object>>> visitList(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String visitNo,
            @RequestParam(required = false) String name,
            @RequestParam(required = false) String gender,
            @RequestParam(required = false) String companyName,
            @RequestParam(required = false) String packageName,
            @RequestParam(defaultValue = "1") Integer pageNum,
            @RequestParam(defaultValue = "20") Integer pageSize) {
        int[] np = PageResult.normalize(pageNum, pageSize);
        StringBuilder where = new StringBuilder(" WHERE o.order_id IS NOT NULL ");
        List<Object> args = new ArrayList<>();
        if (has(visitNo)) { where.append(" AND o.pe_no LIKE ? "); args.add("%" + visitNo.trim() + "%"); }
        else if (has(keyword)) { where.append(" AND (o.pe_no LIKE ? OR p.name LIKE ? OR p.id_card_no LIKE ?) ");
            String k = "%" + keyword.trim() + "%"; args.add(k); args.add(k); args.add(k); }
        if (has(name)) { where.append(" AND p.name LIKE ? "); args.add("%" + name.trim() + "%"); }
        if (has(gender)) { where.append(" AND p.sex_flag = ? "); args.add(gender.trim()); }
        if (has(companyName)) { where.append(" AND IFNULL(oa.name, p.work_unit) LIKE ? "); args.add("%" + companyName.trim() + "%"); }
        if (has(packageName)) { where.append(" AND o.package_name LIKE ? "); args.add("%" + packageName.trim() + "%"); }

        String base = " FROM pe_exam_order o "
                + "LEFT JOIN pe_person p ON p.person_id = o.person_id "
                + "LEFT JOIN organization_archives oa ON oa.organization_archives_id = p.unit_id ";
        Long total = jdbc.queryForObject("SELECT COUNT(*)" + base + where, Long.class, args.toArray());
        String sql = "SELECT o.order_id AS id, o.pe_no AS visitNo, p.name AS name, p.sex_flag AS gender, "
                + "p.age AS age, IFNULL(oa.name, p.work_unit) AS companyName,"
                + " IFNULL(NULLIF(o.package_name,''), IFNULL(p.unit_package_name,'')) AS packageName, "
                + "o.total_receivable AS totalPrice, o.total_origin AS originalPrice, o.register_time AS checkinTime, "
                + "o.package_id AS packageId, o.physical_type_flag AS examType, p.archive_no AS archiveNo, "
                + "p.id_card_no AS idCard, p.phone AS phone, p.person_status AS personStatus, "
                // 五个日期列：登记 / 体检 / 总检 / 审核 / 报告打印（报告打印优先取打印任务，无则取报告发放时间）
                + "DATE_FORMAT(IFNULL(p.register_date, DATE(o.register_time)), '%Y-%m-%d') AS regDate, "
                + "DATE_FORMAT(p.exam_date, '%Y-%m-%d') AS examDate, "
                + "DATE_FORMAT(p.chief_date, '%Y-%m-%d') AS chiefDate, "
                + "DATE_FORMAT(p.audit_date, '%Y-%m-%d') AS auditDate, "
                + "DATE_FORMAT(COALESCE("
                + "  (SELECT MAX(t.print_time) FROM pe_print_task t WHERE t.exam_no = o.pe_no AND t.print_type = 5), "
                + "  (SELECT MAX(r.publish_time) FROM exam_report r WHERE r.visit_no = o.pe_no)"
                + "), '%Y-%m-%d') AS reportPrintDate, "
                + "CASE WHEN p.person_status IS NULL OR p.person_status IN ('10','20') THEN '已登记' "
                + "WHEN p.person_status IN ('30') THEN '在检' WHEN p.person_status IN ('40') THEN '预总检通过' "
                + "WHEN p.person_status IN ('50','60') THEN '总检' WHEN p.person_status IN ('70') THEN '总审' "
                + "WHEN p.person_status IN ('80','90') THEN '可发报告' WHEN p.person_status IN ('100','110') THEN '已发报告' "
                + "ELSE '已登记' END AS statusText, o.operator AS operator, o.package_remark AS remark "
                + base + where + " ORDER BY o.register_time DESC, o.order_id DESC LIMIT ? OFFSET ? ";
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(np[1]);
        pageArgs.add((np[0] - 1) * np[1]);
        List<Map<String, Object>> list = jdbc.queryForList(sql, pageArgs.toArray());
        list.forEach(this::formatRow);
        return R.ok(PageResult.of(list, total == null ? 0 : total, np[0], np[1]));
    }

    /** 总检/总审候选列表：读主干中处于科室结束之后的人员。stage=chief|audit|report|pre。 */
    @GetMapping("/chief-list")
    @RequiresPerm("exam:chief")
    @Operation(summary = "总检链路列表（主干数据）")
    public R<List<Map<String, Object>>> chiefList(
            @RequestParam(defaultValue = "chief") String stage,
            @RequestParam(required = false) String keyword) {
        String statusFilter = switch (stage) {
            case "pre" -> " AND IFNULL(p.person_status,'10') IN ('10','20','30') ";
            case "audit" -> " AND IFNULL(p.person_status,'10') IN ('60','70') ";
            case "report" -> " AND IFNULL(p.person_status,'10') IN ('80','90','100','110') ";
            default -> " AND IFNULL(p.person_status,'10') IN ('40','50','60') ";
        };
        List<Object> args = new ArrayList<>();
        String kw = "";
        if (has(keyword)) { kw = " AND (o.pe_no LIKE ? OR p.name LIKE ?) "; args.add("%" + keyword.trim() + "%"); args.add("%" + keyword.trim() + "%"); }
        String sql = "SELECT o.order_id AS id, o.pe_no AS visitNo, p.name AS name, p.sex_flag AS gender, "
                + "p.age AS age, p.person_status AS personStatus, o.package_name AS packageName, "
                + "o.physical_type_flag AS examType, o.register_time AS checkinTime, "
                + "IFNULL(p.person_status,'10') AS status, "
                + "CASE WHEN IFNULL(p.person_status,'10') IN ('40') THEN '预总检通过' "
                + "WHEN IFNULL(p.person_status,'10') IN ('50') THEN '总检中' "
                + "WHEN IFNULL(p.person_status,'10') IN ('60') THEN '总检结束' "
                + "WHEN IFNULL(p.person_status,'10') IN ('70') THEN '审核中' "
                + "WHEN IFNULL(p.person_status,'10') IN ('80','90') THEN '可发报告' "
                + "WHEN IFNULL(p.person_status,'10') IN ('100','110') THEN '已发报告' ELSE '在检' END AS statusText, "
                + "'-' AS hazardFactors "
                + "FROM pe_exam_order o LEFT JOIN pe_person p ON p.person_id=o.person_id "
                + "WHERE 1=1 " + statusFilter + kw
                + " ORDER BY o.register_time DESC LIMIT 200";
        List<Map<String, Object>> list = jdbc.queryForList(sql, args.toArray());
        list.forEach(this::formatRow);
        return R.ok(list);
    }

    /** 状态流转：按体检号更新主干人员状态。target 为 pe_person_status_dict 编码。 */
    @PostMapping("/transition")
    @RequiresPerm("exam:chief")
    @Operation(summary = "主干状态流转")
    public R<Map<String, Object>> transition(@RequestBody Map<String, Object> body) {
        String visitNo = str(body.get("visitNo"));
        String target = str(body.get("target"));
        if (visitNo.isEmpty() || target.isEmpty()) return R.fail("10000", "体检号与目标状态不能为空");
        List<Map<String, Object>> found = jdbc.queryForList(
                "SELECT p.person_id, p.person_status FROM pe_exam_order o "
                        + "JOIN pe_person p ON p.person_id=o.person_id WHERE o.pe_no=? "
                        + "ORDER BY o.register_time DESC LIMIT 1", visitNo);
        if (found.isEmpty()) return R.fail("10002", "未找到体检号 " + visitNo + " 对应的体检记录");
        if (!jdbc.queryForObject("SELECT COUNT(*) FROM pe_person_status_dict WHERE status_code=?", Integer.class, target).equals(1)) {
            return R.fail("10000", "非法目标状态：" + target);
        }
        // 按目标状态顺带补写关键日期：置为在检记体检日期，总检结束记总检日期，审核结束记审核日期（已存在则保留首次值）
        String extra = "";
        if ("20".equals(target)) extra = ", exam_date = IFNULL(exam_date, CURDATE())";
        else if ("60".equals(target)) extra = ", chief_date = IFNULL(chief_date, CURDATE())";
        else if ("80".equals(target)) extra = ", audit_date = IFNULL(audit_date, CURDATE())";
        jdbc.update("UPDATE pe_person SET person_status=?, modify_time=NOW()" + extra + " WHERE person_id=?",
                target, found.get(0).get("person_id"));
        return R.ok(map("visitNo", visitNo, "status", target, "ok", true));
    }

    /** 报告生成：按体检号从主干生成 exam_report 记录（可重复生成则升版本）。 */
    @PostMapping("/report/generate")
    @RequiresPerm("report:export")
    @Operation(summary = "生成体检报告")
    public R<Map<String, Object>> reportGenerate(@RequestBody Map<String, Object> body) {
        String visitNo = str(body.get("visitNo"));
        if (visitNo.isEmpty()) return R.fail("10000", "体检号不能为空");
        List<Map<String, Object>> found = jdbc.queryForList(
                "SELECT o.order_id, o.pe_no, p.person_id FROM pe_exam_order o "
                        + "JOIN pe_person p ON p.person_id=o.person_id WHERE o.pe_no=? "
                        + "ORDER BY o.register_time DESC LIMIT 1", visitNo);
        if (found.isEmpty()) return R.fail("10002", "未找到体检号 " + visitNo + " 对应的体检记录");
        Map<String, Object> o = found.get(0);
        Long visitId = ((Number) o.get("order_id")).longValue();
        List<Map<String, Object>> exist = jdbc.queryForList(
                "SELECT id, version FROM exam_report WHERE visit_no=? ORDER BY version DESC LIMIT 1", visitNo);
        Long reportId;
        int version = 1;
        String reportNo = "BG" + visitNo;
        if (exist.isEmpty()) {
            reportId = System.nanoTime() % 1_000_000_000_000L + 1_000_000_000_000L;
            jdbc.update("INSERT INTO exam_report (id,visit_id,visit_no,report_no,report_type,report_status,version,created_at) "
                            + "VALUES (?,?,?,?,1,2,1,NOW())",
                    reportId, visitId, visitNo, reportNo);
        } else {
            reportId = ((Number) exist.get(0).get("id")).longValue();
            version = ((Number) exist.get(0).get("version")).intValue() + 1;
            jdbc.update("UPDATE exam_report SET version=?, report_status=2, created_at=NOW() WHERE id=?", version, reportId);
        }
        // 同步主干状态为「可发报告」
        jdbc.update("UPDATE pe_person SET person_status='90', modify_time=NOW() WHERE person_id=?", o.get("person_id"));
        return R.ok(map("id", reportId, "visitNo", visitNo, "reportNo", reportNo,
                "version", version, "status", 2));
    }

    /** 报告列表：读 exam_report + 主干人员，已生成报告的人员可见。 */
    @GetMapping("/report-list")
    @RequiresPerm("report:export")
    @Operation(summary = "报告列表（主干数据）")
    public R<PageResult<Map<String, Object>>> reportList(
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") Integer pageNum,
            @RequestParam(defaultValue = "20") Integer pageSize) {
        int[] np = PageResult.normalize(pageNum, pageSize);
        List<Object> args = new ArrayList<>();
        String kw = "";
        if (has(keyword)) { kw = " AND (r.visit_no LIKE ? OR p.name LIKE ?) ";
            args.add("%" + keyword.trim() + "%"); args.add("%" + keyword.trim() + "%"); }
        String base = " FROM exam_report r LEFT JOIN pe_exam_order o ON o.pe_no=r.visit_no "
                + "LEFT JOIN pe_person p ON p.person_id=o.person_id WHERE 1=1 " + kw;
        Long total = jdbc.queryForObject("SELECT COUNT(*)" + base, Long.class, args.toArray());
        String sql = "SELECT r.id, r.visit_no AS visitNo, r.report_no AS reportNo, r.report_status AS reportStatus, "
                + "r.version, r.publish_time AS publishTime, r.publish_by AS publishBy, "
                + "p.name AS name, p.sex_flag AS gender, p.age AS age, p.archive_no AS archiveNo, "
                + "o.package_name AS packageName, "
                // 日期口径与体检列表一致：登记=分配套餐保存日，体检=来检/首个项目录结果日，报告打印=打印或发放日
                + "DATE_FORMAT(p.register_date,'%Y-%m-%d') AS registerDate, "
                + "DATE_FORMAT(p.exam_date,'%Y-%m-%d') AS examDate, "
                + "DATE_FORMAT(COALESCE("
                + "  (SELECT MAX(t.print_time) FROM pe_print_task t WHERE t.exam_no = r.visit_no AND t.print_type = 5),"
                + "  r.publish_time), '%Y-%m-%d') AS reportPrintDate, "
                + "CASE WHEN r.report_status >= 3 THEN '已发报告' ELSE '待发放' END AS statusText "
                + base + " ORDER BY r.created_at DESC LIMIT ? OFFSET ? ";
        List<Object> pa = new ArrayList<>(args);
        pa.add(np[1]); pa.add((np[0] - 1) * np[1]);
        List<Map<String, Object>> list = jdbc.queryForList(sql, pa.toArray());
        list.forEach(this::formatRow);
        return R.ok(PageResult.of(list, total == null ? 0 : total, np[0], np[1]));
    }

    /** 报告发放：更新报告状态为已发 + 主干人员状态为 100。 */
    @PostMapping("/report/publish")
    @RequiresPerm("report:export")
    @Operation(summary = "发放报告")
    public R<Map<String, Object>> reportPublish(@RequestBody Map<String, Object> body) {
        String visitNo = str(body.get("visitNo"));
        if (visitNo.isEmpty()) return R.fail("10000", "体检号不能为空");
        // publish_by 为 bigint，操作人用户名无法存入数值列，留空由数据库处理
        int n = jdbc.update("UPDATE exam_report SET report_status=3, publish_time=NOW() WHERE visit_no=?", visitNo);
        if (n == 0) return R.fail("10002", "未找到体检号 " + visitNo + " 对应的报告，请先生成");
        jdbc.update("UPDATE pe_person SET person_status='100', modify_time=NOW() WHERE person_id IN "
                + "(SELECT person_id FROM pe_exam_order WHERE pe_no=?)", visitNo);
        return R.ok(map("visitNo", visitNo, "status", 3, "ok", true));
    }

    /**
     * 控制台看板：全部由业务表实时聚合，前端不再内置任何示例数字。
     *
     * <p>数据口径：今日 = 当天 00:00 起；状态按 pe_person.person_status 分组；
     * 科室负载与阳性提示取 dept_result_record 当日已录结果。</p>
     */
    @GetMapping("/dashboard")
    @RequiresPerm("exam:register:list")
    @Operation(summary = "控制台看板统计")
    public R<Map<String, Object>> dashboard() {
        Map<String, Object> out = new LinkedHashMap<>();
        long todayRegister = num("SELECT COUNT(*) FROM pe_exam_order WHERE DATE(register_time)=CURDATE()");
        long todayArrived = num("SELECT COUNT(*) FROM pe_exam_order o LEFT JOIN pe_person p ON p.person_id=o.person_id "
                + "WHERE DATE(o.register_time)=CURDATE() AND IFNULL(p.person_status,'10') NOT IN ('10','20')");
        Map<String, Long> st = new LinkedHashMap<>();
        for (Map<String, Object> row : jdbc.queryForList(
                "SELECT IFNULL(p.person_status,'10') AS s, COUNT(*) AS c FROM pe_person p "
                        + "JOIN pe_exam_order o ON o.person_id=p.person_id GROUP BY s")) {
            st.put(str(row.get("s")), ((Number) row.get("c")).longValue());
        }
        long registered = st.getOrDefault("10", 0L) + st.getOrDefault("20", 0L);
        long inExam = st.getOrDefault("30", 0L);
        long preChief = st.getOrDefault("40", 0L);
        long chief = st.getOrDefault("50", 0L) + st.getOrDefault("60", 0L);
        long audit = st.getOrDefault("70", 0L);
        long reportReady = st.getOrDefault("80", 0L) + st.getOrDefault("90", 0L);
        long reportIssued = st.getOrDefault("100", 0L) + st.getOrDefault("110", 0L);

        out.put("todayRegister", todayRegister);
        out.put("todayArrived", todayArrived);
        out.put("registered", registered);
        out.put("inExam", inExam);
        out.put("waitChief", preChief + chief + audit);
        out.put("preChief", preChief);
        out.put("chief", chief);
        out.put("audit", audit);
        out.put("reportReady", reportReady);
        out.put("reportIssued", reportIssued);
        out.put("statusCounts", st);

        // 近 7 日登记 / 到检
        List<Map<String, Object>> trend = new ArrayList<>();
        for (Map<String, Object> row : jdbc.queryForList(
                "SELECT DATE(o.register_time) AS d, COUNT(*) AS reg, "
                        + "SUM(CASE WHEN IFNULL(p.person_status,'10') NOT IN ('10','20') THEN 1 ELSE 0 END) AS arr "
                        + "FROM pe_exam_order o LEFT JOIN pe_person p ON p.person_id=o.person_id "
                        + "WHERE o.register_time >= DATE_SUB(CURDATE(), INTERVAL 6 DAY) "
                        + "GROUP BY d ORDER BY d")) {
            trend.add(map("date", String.valueOf(row.get("d")), "reg", row.get("reg"), "arr", row.get("arr")));
        }
        out.put("trend", trend);

        // 科室负载：当日各科室已录结果人数
        List<Map<String, Object>> deptLoad = new ArrayList<>();
        for (Map<String, Object> row : jdbc.queryForList(
                "SELECT dept_name AS n, COUNT(DISTINCT visit_no) AS c FROM dept_result_record "
                        + "WHERE DATE(created_at)=CURDATE() AND dept_name IS NOT NULL "
                        + "GROUP BY dept_name ORDER BY c DESC LIMIT 8")) {
            deptLoad.add(map("name", str(row.get("n")), "done", row.get("c")));
        }
        out.put("deptLoad", deptLoad);

        // 各科室当日阳性提示数
        List<Map<String, Object>> positiveByDept = new ArrayList<>();
        for (Map<String, Object> row : jdbc.queryForList(
                "SELECT dept_name AS n, COUNT(DISTINCT visit_no) AS c FROM dept_result_record "
                        + "WHERE DATE(created_at)=CURDATE() AND positive_flag='阳性' AND dept_name IS NOT NULL "
                        + "GROUP BY dept_name ORDER BY c DESC LIMIT 8")) {
            positiveByDept.add(map("name", str(row.get("n")), "count", row.get("c")));
        }
        out.put("positiveByDept", positiveByDept);

        // 异常与风险：最近 5 条需确认的阳性
        List<Map<String, Object>> risks = new ArrayList<>();
        for (Map<String, Object> row : jdbc.queryForList(
                "SELECT visit_no, item_name, abnormal FROM dept_result_record "
                        + "WHERE positive_flag='阳性' ORDER BY created_at DESC LIMIT 5")) {
            risks.add(map("visitNo", str(row.get("visit_no")), "item", str(row.get("item_name")), "lv", str(row.get("abnormal"))));
        }
        out.put("risks", risks);

        return R.ok(out);
    }

    /** 报告预览数据：按体检号聚合人员 + 组合项目结果，供前端渲染报告。 */
    @GetMapping("/report/detail")
    @RequiresPerm("report:export")
    @Operation(summary = "报告明细")
    public R<Map<String, Object>> reportDetail(@RequestParam String visitNo) {
        List<Map<String, Object>> found = jdbc.queryForList(
                "SELECT o.order_id, o.pe_no, o.package_name, o.register_time, p.name, p.sex_flag, p.age, "
                        + "p.id_card_no, p.archive_no, p.phone, p.work_unit "
                        + "FROM pe_exam_order o JOIN pe_person p ON p.person_id=o.person_id "
                        + "WHERE o.pe_no=? ORDER BY o.register_time DESC LIMIT 1", visitNo);
        if (found.isEmpty()) return R.fail("10002", "未找到体检号 " + visitNo + " 对应的体检记录");
        Map<String, Object> person = new LinkedHashMap<>(found.get(0));
        formatRow(person);
        List<Map<String, Object>> items = jdbc.queryForList(
                "SELECT name_snapshot AS name, dept_name_snapshot AS deptName, final_price AS price, "
                        + "exec_status AS execStatus FROM pe_order_item WHERE order_id=? AND discard_flag=0 "
                        + "AND item_type='2' ORDER BY sort_no", found.get(0).get("order_id"));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("person", person);
        out.put("items", items);
        out.put("visitNo", visitNo);
        return R.ok(out);
    }

    /* ---------------- helpers ---------------- */
    private void formatRow(Map<String, Object> r) {
        Object g = r.get("gender");
        if (g != null) r.put("genderText", "1".equals(String.valueOf(g)) || "男".equals(String.valueOf(g)) ? "男"
                : "2".equals(String.valueOf(g)) || "女".equals(String.valueOf(g)) ? "女" : "未知");
        Object t = r.get("totalPrice");
        if (t != null) r.put("totalPriceText", "¥" + new BigDecimal(String.valueOf(t)).setScale(2, BigDecimal.ROUND_HALF_UP));
        Object ct = r.get("checkinTime");
        if (ct != null) r.put("checkinTimeText", String.valueOf(ct).replace('T', ' ').substring(0, Math.min(19, String.valueOf(ct).length())));
        Object et = r.get("examDate");
        if (et != null) r.put("examDateText", String.valueOf(et).replace('T', ' ').substring(0, Math.min(19, String.valueOf(et).length())));
    }

    private long insert(String sql, Object... args) {
        org.springframework.jdbc.support.GeneratedKeyHolder kh = new org.springframework.jdbc.support.GeneratedKeyHolder();
        jdbc.update(conn -> {
            java.sql.PreparedStatement ps = conn.prepareStatement(sql, java.sql.Statement.RETURN_GENERATED_KEYS);
            for (int i = 0; i < args.length; i++) ps.setObject(i + 1, args[i]);
            return ps;
        }, kh);
        Number k = kh.getKey();
        return k == null ? 0 : k.longValue();
    }

    private long num(String sql, Object... args) {
        Long v = jdbc.queryForObject(sql, Long.class, args);
        return v == null ? 0L : v;
    }

    private static boolean has(String v) { return v != null && !v.trim().isEmpty(); }    private static String str(Object v) { return v == null ? "" : String.valueOf(v).trim(); }
    private static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put(String.valueOf(kv[i]), kv[i + 1]);
        return m;
    }
}
