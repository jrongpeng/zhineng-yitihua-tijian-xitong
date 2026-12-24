package com.hms.admin.controller;

import com.hms.common.core.BizCode;
import com.hms.common.core.R;
import com.hms.common.util.SnowflakeIdWorker;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * 总检三角色工作台接口（预备总检1 / 总检工作台1 / 审核工作台1）。
 *
 * <p>数据全部来自真实库表：
 * pe_person（受检人）+ pe_exam_order（套餐）+ pe_order_item（应收项目）
 * + dept_result_record（科室结果）+ general_check_record / general_positive /
 * general_check_diagnosis / general_report（总检流程）。</p>
 *
 * <p>状态口径：general_status 0 未总检 / 10 暂存(待写报告) / 20 待总审 / 30 已审核 /
 * 40 撤销 / 50 重新总检；pre_status 0 待核对 / 1 已放行 / 2 已退回。</p>
 */
@RestController
@RequestMapping("/admin/v7/chief")
@Tag(name = "V7 总检三角色工作台", description = "预备总检、总检工作台、审核工作台")
public class ChiefDeskController {

    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final Set<String> SORTABLE = Set.of("examDate", "submittedAt", "abnormalCount", "positiveCount",
            "diagCount", "missCount", "age", "visitNo", "name", "preAt", "auditAt");
    private static final Map<String, String> SORT_COL = new HashMap<>();

    static {
        SORT_COL.put("examDate", "p.exam_date");
        SORT_COL.put("submittedAt", "g.submitted_at");
        SORT_COL.put("abnormalCount", "g.abnormal_count");
        SORT_COL.put("positiveCount", "g.positive_count");
        SORT_COL.put("diagCount", "g.diag_count");
        SORT_COL.put("missCount", "g.miss_count");
        SORT_COL.put("age", "p.age");
        SORT_COL.put("visitNo", "g.visit_no");
        SORT_COL.put("name", "p.name");
        SORT_COL.put("preAt", "g.pre_at");
        SORT_COL.put("auditAt", "g.audit_at");
    }

    private static final String BASE_SQL = "SELECT g.visit_no, p.name, p.sex_flag, p.age, p.work_unit, p.phone, "
            + "p.id_card_no, p.birthday, p.exam_date, p.register_date, p.guide_no, "
            + "g.general_status, g.pre_status, g.pre_note, g.pre_by, g.pre_at, g.miss_count, g.photo_missing, "
            + "g.conflict_count, g.dept_total, g.dept_done, g.abnormal_count, g.positive_count, g.diag_count, "
            + "g.ai_flag, g.follow_flag, g.doctor, g.doctor_name, g.campus_name, g.submitted_at, g.audit_by, "
            + "g.audit_at, g.audit_reason, g.revoke_reason, g.conclusion, g.created_at, g.updated_at, "
            + "o.package_name, o.total_receivable, r.report_no, r.report_status, r.version "
            + "FROM general_check_record g "
            + "JOIN pe_person p ON p.pe_no = g.visit_no AND p.is_deleted = 0 "
            + "LEFT JOIN pe_exam_order o ON o.pe_no = g.visit_no "
            + "LEFT JOIN general_report r ON r.visit_no = g.visit_no ";

    private static final long ID_BASE = 6_000_000_000_000_000_000L;
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(ChiefDeskController.class);

    private final JdbcTemplate jdbc;
    private final HttpServletRequest request;
    private final SnowflakeIdWorker idWorker = new SnowflakeIdWorker();

    public ChiefDeskController(JdbcTemplate jdbc, HttpServletRequest request) {
        this.jdbc = jdbc;
        this.request = request;
    }

    // ==================== 1. KPI ====================

    @GetMapping("/stats")
    @Operation(summary = "三个角色的 KPI 卡片数值")
    public R<Map<String, Object>> stats(@RequestParam(defaultValue = "pre") String role) {
        Map<String, Object> data = new LinkedHashMap<>();
        String today = LocalDate.now().toString();
        try {
            if ("pre".equals(role)) {
                Map<String, Object> m = jdbc.queryForMap(
                        "SELECT COUNT(*) total, "
                                + "SUM(g.pre_status=0) pending, "
                                + "SUM(g.pre_status=1 AND DATE(g.pre_at)=?) passedToday, "
                                + "SUM(g.pre_status=0 AND (g.miss_count>0 OR g.photo_missing=1)) incomplete, "
                                + "SUM(g.pre_status=0 AND g.conflict_count>0) conflict, "
                                + "SUM(g.pre_status=0 AND g.ai_flag=1) ai, "
                                + "SUM(g.pre_status=2) returned "
                                + "FROM general_check_record g JOIN pe_person p ON p.pe_no=g.visit_no AND p.is_deleted=0", today);
                data.put("cards", cards(
                        card("pending", "待核对", num(m.get("pending")), "已完成科室结果的受检人", "primary"),
                        card("passedToday", "今日已放行", num(m.get("passedToday")), "流转至总检工作台", "ok"),
                        card("incomplete", "缺项缺图", num(m.get("incomplete")), "需科室补做/补传", "warn"),
                        card("conflict", "结果矛盾", num(m.get("conflict")), "同一项目两次结果不一致", "bad"),
                        card("ai", "AI 待处理", num(m.get("ai")), "AI 归纳待人工确认", "ai")));
                data.put("total", num(m.get("total")));
            } else if ("doc".equals(role)) {
                Map<String, Object> m = jdbc.queryForMap(
                        "SELECT COUNT(*) total, "
                                + "SUM(g.general_status=10) pending, "
                                + "SUM(g.general_status>=20 AND DATE(g.submitted_at)=?) doneToday, "
                                + "SUM(g.follow_flag=1 AND g.general_status IN (10,20,30)) follow, "
                                + "SUM(g.ai_flag=1 AND g.general_status=10) ai, "
                                + "SUM(g.general_status=10 AND g.audit_reason IS NOT NULL) rejected "
                                + "FROM general_check_record g JOIN pe_person p ON p.pe_no=g.visit_no AND p.is_deleted=0", today);
                data.put("cards", cards(
                        card("pending", "待写报告", num(m.get("pending")), "已放行待总检", "primary"),
                        card("doneToday", "今日已完成", num(m.get("doneToday")), "已提交总审", "ok"),
                        card("follow", "需安排随访", num(m.get("follow")), "结节/影像异常需随访", "warn"),
                        card("ai", "AI 待处理", num(m.get("ai")), "AI 诊断建议待采纳", "ai"),
                        card("rejected", "审核退回", num(m.get("rejected")), "需修改后重报", "bad")));
                data.put("total", num(m.get("total")));
            } else {
                Map<String, Object> m = jdbc.queryForMap(
                        "SELECT COUNT(*) total, "
                                + "SUM(g.general_status=20) pending, "
                                + "SUM(g.general_status=30 AND DATE(g.audit_at)=?) passedToday, "
                                + "SUM(g.general_status=10 AND g.audit_reason IS NOT NULL) rejected, "
                                + "SUM(g.general_status=20 AND g.audit_reason IS NOT NULL) resubmit "
                                + "FROM general_check_record g JOIN pe_person p ON p.pe_no=g.visit_no AND p.is_deleted=0", today);
                data.put("cards", cards(
                        card("pending", "待审核", num(m.get("pending")), "总检已提交", "primary"),
                        card("passedToday", "今日已通过", num(m.get("passedToday")), "报告可发布", "ok"),
                        card("rejected", "今日退回", num(m.get("rejected")), "已退回总检医生", "warn"),
                        card("resubmit", "二次提交", num(m.get("resubmit")), "退回后重新提交", "ai"),
                        card("avgAudit", "平均审核", Math.round(avgAuditMinutes()), "分钟 / 份", "muted")));
                data.put("total", num(m.get("total")));
            }
        } catch (Exception e) {
            return R.fail(BizCode.BIZ_ERROR, "统计查询失败：" + e.getMessage());
        }
        return R.ok(data);
    }

    // ==================== 2. 分队列列表 ====================

    @GetMapping("/queue")
    @Operation(summary = "角色队列（列头检索 / 排序 / 分页）")
    public R<Map<String, Object>> queue(@RequestParam(defaultValue = "pre") String role,
                                        @RequestParam(required = false) String status,
                                        @RequestParam(required = false) String flag,
                                        @RequestParam(required = false) String keyword,
                                        @RequestParam(defaultValue = "1") int pageNum,
                                        @RequestParam(defaultValue = "20") int pageSize,
                                        @RequestParam(required = false) String sortProp,
                                        @RequestParam(required = false) String sortOrder) {
        StringBuilder where = new StringBuilder(" WHERE 1=1 ");
        List<Object> args = new ArrayList<>();
        String st = str(status, "pending");
        String today = LocalDate.now().toString();

        if ("pre".equals(role)) {
            switch (st) {
                case "passed" -> where.append(" AND g.pre_status=1 ");
                case "returned" -> where.append(" AND g.pre_status=2 ");
                case "all" -> { }
                default -> where.append(" AND g.pre_status=0 ");
            }
            if ("miss".equals(flag)) where.append(" AND (g.miss_count>0 OR g.photo_missing=1) ");
            if ("conflict".equals(flag)) where.append(" AND g.conflict_count>0 ");
            if ("ai".equals(flag)) where.append(" AND g.ai_flag=1 ");
            if ("passedToday".equals(flag)) {
                where.append(" AND g.pre_status=1 AND DATE(g.pre_at)=? ");
                args.add(today);
            }
        } else if ("doc".equals(role)) {
            switch (st) {
                case "done" -> {
                    where.append(" AND g.general_status>=20 AND DATE(g.submitted_at)=? ");
                    args.add(today);
                }
                case "follow" -> where.append(" AND g.follow_flag=1 AND g.general_status IN (10,20,30) ");
                case "ai" -> where.append(" AND g.ai_flag=1 AND g.general_status=10 ");
                case "rejected" -> where.append(" AND g.general_status=10 AND g.audit_reason IS NOT NULL ");
                case "all" -> { }
                default -> where.append(" AND g.general_status=10 ");
            }
        } else {
            switch (st) {
                case "passed" -> where.append(" AND g.general_status=30 ");
                case "rejected" -> where.append(" AND g.general_status=10 AND g.audit_reason IS NOT NULL ");
                case "resubmit" -> where.append(" AND g.general_status=20 AND g.audit_reason IS NOT NULL ");
                case "all" -> { }
                default -> where.append(" AND g.general_status=20 ");
            }
            if ("passedToday".equals(flag)) {
                where.append(" AND DATE(g.audit_at)=? ");
                args.add(today);
            }
        }

        // 预总检队列：已有总检记录的人走记录状态；未生成总检记录、但已建档/有订单的人自动补一条待核对记录，
        // 避免现场登记后在预备总检1 检索不到（建档 → 待核对 → 放行/退回 流转以 general_check_record 为准）。
        if ("pre".equals(role)) {
            ensurePreRecords();
        }

        String kw = str(keyword, "").trim();
        if (!kw.isEmpty()) {
            where.append(" AND (g.visit_no LIKE ? OR p.name LIKE ? OR p.work_unit LIKE ? OR o.package_name LIKE ?) ");
            String like = "%" + kw + "%";
            args.add(like);
            args.add(like);
            args.add(like);
            args.add(like);
        }

        String orderCol = SORT_COL.getOrDefault(str(sortProp, ""), null);
        if (orderCol == null) {
            orderCol = "audit".equals(role) ? "g.submitted_at" : "pre".equals(role) ? "g.pre_at" : "g.updated_at";
        }
        boolean asc = "ascending".equalsIgnoreCase(str(sortOrder, "")) || "asc".equalsIgnoreCase(str(sortOrder, ""));
        String orderSql = " ORDER BY " + orderCol + (asc ? " ASC" : " DESC") + ", g.visit_no ASC ";

        int pn = Math.max(pageNum, 1);
        int ps = Math.min(Math.max(pageSize, 1), 200);
        try {
            Long total = jdbc.queryForObject("SELECT COUNT(*) FROM (" + BASE_SQL + where + ") t", Long.class, args.toArray());
            List<Object> pageArgs = new ArrayList<>(args);
            pageArgs.add(ps);
            pageArgs.add((pn - 1) * ps);
            List<Map<String, Object>> rows = jdbc.queryForList(BASE_SQL + where + orderSql + " LIMIT ? OFFSET ?",
                    pageArgs.toArray());
            List<Map<String, Object>> list = new ArrayList<>();
            for (Map<String, Object> row : rows) list.add(queueRow(row));
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("list", list);
            data.put("total", total == null ? 0 : total);
            data.put("pageNum", pn);
            data.put("pageSize", ps);
            return R.ok(data);
        } catch (Exception e) {
            return R.fail(BizCode.BIZ_ERROR, "队列查询失败：" + e.getMessage());
        }
    }

    // ==================== 3. 人员档案 ====================

    /** 为已建档/有订单但尚未生成总检记录的人补一条 pre_status=0 待核对记录。 */
    private void ensurePreRecords() {
        try {
            List<Map<String, Object>> missing = jdbc.queryForList(
                    "SELECT p.pe_no, e.order_id, "
                            + " (SELECT COUNT(*) FROM pe_order_item oi WHERE oi.order_id=e.order_id AND (oi.parent_item_id=0 OR oi.parent_item_id IS NULL)) AS dept_total, "
                            + " (SELECT COUNT(*) FROM dept_result_record d WHERE d.visit_no=p.pe_no) AS dept_done "
                            + " FROM pe_person p LEFT JOIN pe_exam_order e ON e.pe_no=p.pe_no "
                            + " LEFT JOIN general_check_record g ON g.visit_no=p.pe_no "
                            + " WHERE IFNULL(p.is_deleted,0)=0 AND g.visit_no IS NULL AND e.order_id IS NOT NULL "
                            + " GROUP BY p.pe_no, e.order_id");
            for (Map<String, Object> r : missing) {
                jdbc.update("INSERT INTO general_check_record (id, visit_no, general_status, pre_status, dept_total, dept_done, created_at, updated_at) "
                                + "VALUES (?,?,10,0,?,?,NOW(),NOW())",
                        ID_BASE + idWorker.nextId(), r.get("pe_no"),
                        num(r.get("dept_total")), num(r.get("dept_done")));
            }
        } catch (Exception e) {
            log.warn("补建预总检记录失败：{}", e.getMessage());
        }
    }

    @GetMapping("/person")
    @Operation(summary = "人员档案（基本信息 + 结果计数 + 套餐）")
    public R<Map<String, Object>> person(@RequestParam String visitNo) {
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(BASE_SQL + " WHERE g.visit_no=? ", visitNo);
            if (rows.isEmpty()) return R.fail(BizCode.PARAM_NOT_FOUND, "未找到该体检号：" + visitNo);
            Map<String, Object> raw = rows.get(0);
            Map<String, Object> p = queueRow(raw);
            p.put("phone", str(raw.get("phone"), ""));
            p.put("idCard", maskId(str(raw.get("id_card_no"), "")));
            p.put("birthday", str(raw.get("birthday"), ""));
            p.put("registerDate", str(raw.get("register_date"), ""));
            p.put("guideNo", str(raw.get("guide_no"), ""));
            p.put("totalReceivable", raw.get("total_receivable"));
            p.put("conclusion", str(raw.get("conclusion"), ""));
            p.put("preNote", str(raw.get("pre_note"), ""));
            p.put("preBy", str(raw.get("pre_by"), ""));
            p.put("preAt", str(raw.get("pre_at"), ""));
            p.put("revokeReason", str(raw.get("revoke_reason"), ""));

            List<Map<String, Object>> depts = jdbc.queryForList(
                    "SELECT dept_name, COUNT(*) total, SUM(positive_flag<>'正常') abn, MAX(created_at) last_at "
                            + "FROM dept_result_record WHERE visit_no=? GROUP BY dept_name ORDER BY dept_name", visitNo);
            List<Map<String, Object>> deptList = new ArrayList<>();
            for (Map<String, Object> d : depts) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("deptName", str(d.get("dept_name"), ""));
                m.put("total", num(d.get("total")));
                m.put("abnormal", num(d.get("abn")));
                m.put("lastAt", str(d.get("last_at"), ""));
                deptList.add(m);
            }
            p.put("depts", deptList);
            Map<String, Object> report = new LinkedHashMap<>();
            List<Map<String, Object>> reports = jdbc.queryForList(
                    "SELECT report_no, report_status, version, updated_at FROM general_report WHERE visit_no=?", visitNo);
            if (!reports.isEmpty()) report.putAll(reports.get(0));
            p.put("report", report);
            return R.ok(p);
        } catch (Exception e) {
            return R.fail(BizCode.BIZ_ERROR, "人员档案查询失败：" + e.getMessage());
        }
    }

    // ==================== 4. 科室结果 / 阳性发现 ====================

    @GetMapping("/results")
    @Operation(summary = "科室结果明细（按科室分组）")
    public R<List<Map<String, Object>>> results(@RequestParam String visitNo,
                                                @RequestParam(defaultValue = "false") boolean abnormalOnly) {
        try {
            String sql = "SELECT dept_name, combo_name, item_name, raw_text, unit, ref_range, abnormal, positive_flag "
                    + "FROM dept_result_record WHERE visit_no=? ";
            if (abnormalOnly) sql += " AND positive_flag<>'正常' ";
            sql += " ORDER BY dept_name, combo_name, id";
            List<Map<String, Object>> out = new ArrayList<>();
            for (Map<String, Object> r : jdbc.queryForList(sql, visitNo)) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("deptName", str(r.get("dept_name"), ""));
                m.put("comboName", str(r.get("combo_name"), ""));
                m.put("itemName", str(r.get("item_name"), ""));
                m.put("rawText", str(r.get("raw_text"), ""));
                m.put("unit", str(r.get("unit"), ""));
                m.put("refRange", str(r.get("ref_range"), "-"));
                m.put("abnormal", str(r.get("abnormal"), "正常"));
                m.put("positive", !"正常".equals(str(r.get("positive_flag"), "正常")));
                out.add(m);
            }
            return R.ok(out);
        } catch (Exception e) {
            return R.fail(BizCode.BIZ_ERROR, "结果查询失败：" + e.getMessage());
        }
    }

    @GetMapping("/positive")
    @Operation(summary = "阳性发现（总检工作台左栏）")
    public R<List<Map<String, Object>>> positive(@RequestParam String visitNo) {
        try {
            List<Map<String, Object>> out = new ArrayList<>();
            for (Map<String, Object> r : jdbc.queryForList(
                    "SELECT * FROM general_positive WHERE visit_no=? ORDER BY top_flag DESC, sort_no, id", visitNo)) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", String.valueOf(r.get("id")));
                m.put("visitNo", str(r.get("visit_no"), ""));
                m.put("groupName", str(r.get("group_name"), ""));
                m.put("itemCode", str(r.get("item_code"), ""));
                m.put("itemName", str(r.get("item_name"), ""));
                m.put("rawText", str(r.get("raw_text"), ""));
                m.put("arrow", str(r.get("arrow"), ""));
                m.put("refRange", str(r.get("ref_range"), "-"));
                m.put("unit", str(r.get("unit"), ""));
                m.put("aiNote", str(r.get("ai_note"), ""));
                m.put("enabled", num(r.get("enabled")));
                m.put("topFlag", num(r.get("top_flag")));
                m.put("noduleFlag", num(r.get("nodule_flag")));
                m.put("reportShow", num(r.get("report_show")));
                m.put("sortNo", num(r.get("sort_no")));
                out.add(m);
            }
            return R.ok(out);
        } catch (Exception e) {
            return R.fail(BizCode.BIZ_ERROR, "阳性发现查询失败：" + e.getMessage());
        }
    }

    @PostMapping("/positive/update")
    @Operation(summary = "阳性发现：启停 / 置顶 / 报告显示 / 修改 AI 说明")
    public R<Map<String, Object>> positiveUpdate(@RequestBody Map<String, Object> body) {
        String visitNo = str(body.get("visitNo"), "");
        String id = str(body.get("id"), "");
        if (visitNo.isEmpty() || id.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "体检号与阳性ID不能为空");
        try {
            if (body.containsKey("enabled")) {
                jdbc.update("UPDATE general_positive SET enabled=? WHERE id=? AND visit_no=?",
                        intVal(body.get("enabled"), 1), Long.parseLong(id), visitNo);
            }
            if (body.containsKey("topFlag")) {
                jdbc.update("UPDATE general_positive SET top_flag=? WHERE id=? AND visit_no=?",
                        intVal(body.get("topFlag"), 0), Long.parseLong(id), visitNo);
            }
            if (body.containsKey("reportShow")) {
                jdbc.update("UPDATE general_positive SET report_show=? WHERE id=? AND visit_no=?",
                        intVal(body.get("reportShow"), 1), Long.parseLong(id), visitNo);
            }
            if (body.containsKey("aiNote")) {
                jdbc.update("UPDATE general_positive SET ai_note=? WHERE id=? AND visit_no=?",
                        str(body.get("aiNote"), ""), Long.parseLong(id), visitNo);
            }
            return R.ok(mapOf("visitNo", visitNo, "id", id));
        } catch (Exception e) {
            return R.fail(BizCode.BIZ_ERROR, "阳性发现更新失败：" + e.getMessage());
        }
    }

    // ==================== 5. 诊断 ====================

    @GetMapping("/diagnosis/search")
    @Operation(summary = "诊断库检索")
    public R<List<Map<String, Object>>> diagnosisSearch(@RequestParam(required = false) String keyword) {
        List<Map<String, Object>> out = new ArrayList<>();
        try {
            String kw = "%" + str(keyword, "").trim() + "%";
            for (Map<String, Object> r : jdbc.queryForList(
                    "SELECT diag_code, diag_name, suggestion, dept_name, star FROM diagnosis_catalog "
                            + "WHERE status=1 AND (diag_name LIKE ? OR diag_code LIKE ?) ORDER BY star DESC, diag_code LIMIT 30",
                    kw, kw)) {
                out.add(diagRow(r));
            }
        } catch (Exception e) {
            return R.fail(BizCode.BIZ_ERROR, "诊断库检索失败：" + e.getMessage());
        }
        return R.ok(out);
    }

    @GetMapping("/diagnosis")
    @Operation(summary = "已选诊断（总检工作台右栏）")
    public R<List<Map<String, Object>>> diagnosisList(@RequestParam String visitNo) {
        List<Map<String, Object>> out = new ArrayList<>();
        try {
            for (Map<String, Object> r : jdbc.queryForList(
                    "SELECT * FROM general_check_diagnosis WHERE visit_no=? ORDER BY top_flag DESC, sort_no, id", visitNo)) {
                Map<String, Object> m = diagRow(r);
                m.put("id", String.valueOf(r.get("id")));
                m.put("suggestion", str(r.get("suggestion"), ""));
                m.put("deptName", str(r.get("dept_name"), ""));
                m.put("sortNo", num(r.get("sort_no")));
                m.put("topFlag", num(r.get("top_flag")));
                m.put("source", str(r.get("source"), "诊断库"));
                out.add(m);
            }
        } catch (Exception e) {
            return R.fail(BizCode.BIZ_ERROR, "诊断查询失败：" + e.getMessage());
        }
        return R.ok(out);
    }

    @PostMapping("/diagnosis/add")
    @Operation(summary = "新增诊断（手工 / 诊断库 / AI）")
    public R<Map<String, Object>> diagnosisAdd(@RequestBody Map<String, Object> body) {
        String visitNo = str(body.get("visitNo"), "");
        String code = str(body.get("diagCode"), "");
        String name = str(body.get("diagName"), "");
        if (visitNo.isEmpty() || name.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "体检号与诊断名称不能为空");
        if (code.isEmpty()) code = "M" + Math.abs(name.hashCode());
        try {
            Integer exists = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM general_check_diagnosis WHERE visit_no=? AND diag_code=?",
                    Integer.class, visitNo, code);
            if (exists != null && exists > 0) return R.fail(BizCode.CONFLICT, "该诊断已存在：" + name);
            Integer maxSort = jdbc.queryForObject(
                    "SELECT COALESCE(MAX(sort_no),0) FROM general_check_diagnosis WHERE visit_no=?", Integer.class, visitNo);
            int sort = (maxSort == null ? 0 : maxSort) + 1;
            long id = idWorker.nextId();
            jdbc.update("INSERT INTO general_check_diagnosis (id,visit_no,diag_code,diag_name,suggestion,dept_name,"
                            + "star,sort_no,report_flag,top_flag,bottom_flag,report_up,sync_flag,source) "
                            + "VALUES (?,?,?,?,?,?,?,?,1,0,0,0,0,?)",
                    id, visitNo, code, name, str(body.get("suggestion"), ""),
                    str(body.get("deptName"), ""), intVal(body.get("star"), 0), sort,
                    str(body.get("source"), "手工"));
            refreshCounters(visitNo);
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("id", String.valueOf(id));
            data.put("diagCode", code);
            data.put("diagName", name);
            data.put("suggestion", str(body.get("suggestion"), ""));
            data.put("deptName", str(body.get("deptName"), ""));
            data.put("sortNo", sort);
            data.put("source", str(body.get("source"), "手工"));
            return R.ok(data);
        } catch (Exception e) {
            return R.fail(BizCode.BIZ_ERROR, "诊断新增失败：" + e.getMessage());
        }
    }

    @PostMapping("/diagnosis/remove")
    @Operation(summary = "删除已选诊断")
    public R<Void> diagnosisRemove(@RequestBody Map<String, Object> body) {
        String visitNo = str(body.get("visitNo"), "");
        String id = str(body.get("id"), "");
        if (visitNo.isEmpty() || id.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "体检号与诊断ID不能为空");
        try {
            jdbc.update("DELETE FROM general_check_diagnosis WHERE id=? AND visit_no=?", Long.parseLong(id), visitNo);
            refreshCounters(visitNo);
            return R.ok();
        } catch (Exception e) {
            return R.fail(BizCode.BIZ_ERROR, "诊断删除失败：" + e.getMessage());
        }
    }

    // ==================== 6. 报告 ====================

    @GetMapping("/report")
    @Operation(summary = "报告快照")
    public R<Map<String, Object>> report(@RequestParam String visitNo) {
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT * FROM general_report WHERE visit_no=?", visitNo);
            if (rows.isEmpty()) {
                Map<String, Object> empty = new LinkedHashMap<>();
                empty.put("visitNo", visitNo);
                empty.put("reportStatus", "none");
                empty.put("summaryHtml", "");
                return R.ok(empty);
            }
            Map<String, Object> r = rows.get(0);
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("visitNo", str(r.get("visit_no"), ""));
            data.put("reportNo", str(r.get("report_no"), ""));
            data.put("reportStatus", str(r.get("report_status"), "draft"));
            data.put("conclusion", str(r.get("conclusion"), ""));
            data.put("advice", str(r.get("advice"), ""));
            data.put("followPlan", str(r.get("follow_plan"), ""));
            data.put("summaryHtml", str(r.get("summary_html"), ""));
            data.put("abnormalCount", num(r.get("abnormal_count")));
            data.put("diagCount", num(r.get("diag_count")));
            data.put("version", num(r.get("version")));
            data.put("updatedAt", str(r.get("updated_at"), ""));
            return R.ok(data);
        } catch (Exception e) {
            return R.fail(BizCode.BIZ_ERROR, "报告查询失败：" + e.getMessage());
        }
    }

    @PostMapping("/report/save")
    @Operation(summary = "保存报告（结论 / 建议 / 随访）")
    public R<Map<String, Object>> reportSave(@RequestBody Map<String, Object> body) {
        String visitNo = str(body.get("visitNo"), "");
        if (visitNo.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "体检号不能为空");
        try {
            String conclusion = str(body.get("conclusion"), "");
            String advice = str(body.get("advice"), "");
            String followPlan = str(body.get("followPlan"), "");
            jdbc.update("UPDATE general_check_record SET conclusion=?, follow_flag=? WHERE visit_no=?",
                    conclusion, followPlan.isEmpty() ? 0 : 1, visitNo);
            String html = renderReport(visitNo, conclusion, advice, followPlan);
            Integer cnt = jdbc.queryForObject("SELECT COUNT(*) FROM general_report WHERE visit_no=?", Integer.class, visitNo);
            if (cnt == null || cnt == 0) {
                jdbc.update("INSERT INTO general_report (id,visit_no,report_no,report_status,conclusion,advice,follow_plan,"
                                + "summary_html,abnormal_count,diag_count,version) VALUES (?,?,?,?,?,?,?,?,0,0,1)",
                        idWorker.nextId(), visitNo, "BG" + visitNo, "draft", conclusion, advice, followPlan, html);
            } else {
                jdbc.update("UPDATE general_report SET conclusion=?,advice=?,follow_plan=?,summary_html=?,"
                        + "version=version+1 WHERE visit_no=?", conclusion, advice, followPlan, html, visitNo);
            }
            refreshCounters(visitNo);
            return R.ok(mapOf("visitNo", visitNo, "version", 1, "savedAt", LocalDateTime.now().format(FMT)));
        } catch (Exception e) {
            return R.fail(BizCode.BIZ_ERROR, "报告保存失败：" + e.getMessage());
        }
    }

    // ==================== 6.5 核对问题 / 审核核查 / 历年记录 ====================

    @GetMapping("/issues")
    @Operation(summary = "预备总检：四条核对规则 + 缺项/缺图/矛盾/超范围明细")
    public R<Map<String, Object>> issues(@RequestParam String visitNo) {
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT * FROM general_check_record WHERE visit_no=?", visitNo);
            if (rows.isEmpty()) return R.fail(BizCode.PARAM_NOT_FOUND, "总检记录不存在：" + visitNo);
            Map<String, Object> g = rows.get(0);
            int miss = (int) num(g.get("miss_count"));
            int photo = (int) num(g.get("photo_missing"));
            int conflict = (int) num(g.get("conflict_count"));
            int pos = (int) num(g.get("positive_count"));
            int diag = (int) num(g.get("diag_count"));
            int done = (int) num(g.get("dept_done"));
            int total = (int) num(g.get("dept_total"));
            int pct = total > 0 ? Math.round(done * 100f / total) : 100;

            List<Map<String, Object>> rules = new ArrayList<>();
            rules.add(rule("complete", "科室完成 100%", total > 0 && done >= total,
                    done + "/" + total + " 科室已出结果"));
            rules.add(rule("photo", "影像齐全", photo == 0,
                    photo == 0 ? "无缺图" : photo + " 份影像未回传"));
            rules.add(rule("conflict", "无逻辑矛盾", conflict == 0,
                    conflict == 0 ? "AI 逻辑核查未命中" : "AI 逻辑核查命中 " + conflict + " 处"));
            rules.add(rule("diag", "异常均有诊断", pos == 0 || diag >= pos,
                    pos == 0 ? "本次无阳性发现" : diag + "/" + pos + " 条阳性已有诊断"));

            List<Map<String, Object>> issues = new ArrayList<>();
            if (miss > 0) {
                List<Map<String, Object>> left = jdbc.queryForList(
                        "SELECT i.name_snapshot nm, i.dept_name_snapshot dept FROM pe_order_item i "
                                + "JOIN pe_exam_order o ON o.order_id=i.order_id WHERE o.pe_no=? AND i.discard_flag=0 "
                                + "AND i.name_snapshot<>'' AND NOT EXISTS (SELECT 1 FROM dept_result_record d "
                                + "WHERE d.visit_no=? AND d.item_name=i.name_snapshot) ORDER BY i.sort_no LIMIT 3",
                        visitNo, visitNo);
                for (Map<String, Object> r : left) {
                    issues.add(issue("miss", "缺项（未检 / 弃检）", "缺",
                            str(r.get("nm"), "") + " 未检，无弃检理由",
                            str(r.get("dept"), "相关科室"), true));
                }
                if (left.isEmpty()) {
                    issues.add(issue("miss", "缺项（未检 / 弃检）", "缺",
                            miss + " 项未检，明细待科室确认", "相关科室", true));
                }
            }
            if (photo > 0) {
                List<Map<String, Object>> img = jdbc.queryForList(
                        "SELECT dept_name, combo_name, item_name FROM dept_result_record WHERE visit_no=? "
                                + "AND (dept_name LIKE '%放射%' OR dept_name LIKE '%超%' OR combo_name LIKE '%CT%' "
                                + "OR combo_name LIKE '%DR%' OR combo_name LIKE '%片%') LIMIT 2", visitNo);
                if (img.isEmpty()) {
                    issues.add(issue("photo", "缺图", "图", "影像未回传，报告已出", "放射科", true));
                }
                for (Map<String, Object> r : img) {
                    issues.add(issue("photo", "缺图", "图",
                            str(r.get("combo_name"), str(r.get("item_name"), "影像")) + " 缺图，报告已出",
                            str(r.get("dept_name"), "放射科"), true));
                }
            }
            if (conflict > 0) {
                List<Map<String, Object>> dup = jdbc.queryForList(
                        "SELECT item_name, COUNT(DISTINCT raw_text) c, GROUP_CONCAT(DISTINCT raw_text SEPARATOR ' / ') vals, "
                                + "MAX(dept_name) dept FROM dept_result_record WHERE visit_no=? "
                                + "GROUP BY item_name HAVING c>1 LIMIT 2", visitNo);
                for (Map<String, Object> r : dup) {
                    issues.add(issue("conflict", "明显矛盾", "≠",
                            str(r.get("item_name"), "") + " 出现 " + str(r.get("vals"), "") + " 两种结果，前后不一致",
                            str(r.get("dept"), "AI 逻辑核查"), false));
                }
                if (dup.isEmpty()) {
                    issues.add(issue("conflict", "明显矛盾", "≠",
                            conflict + " 处前后不一致，待人工确认", "AI 逻辑核查", false));
                }
            }
            if (pos > 0 && diag < pos) {
                List<Map<String, Object>> abn = jdbc.queryForList(
                        "SELECT dept_name, item_name, raw_text FROM dept_result_record WHERE visit_no=? "
                                + "AND positive_flag<>'正常' ORDER BY id LIMIT 2", visitNo);
                for (Map<String, Object> r : abn) {
                    issues.add(issue("over", "超范围未处理", "↑",
                            str(r.get("item_name"), "") + " " + str(r.get("raw_text"), "") + " 未在科室诊断中体现",
                            str(r.get("dept_name"), ""), false));
                }
            }

            Map<String, Object> data = new LinkedHashMap<>();
            data.put("visitNo", visitNo);
            data.put("completeness", mapOf("done", done, "total", total, "pct", pct));
            data.put("rules", rules);
            data.put("issues", issues);
            data.put("blocking", miss > 0 || photo > 0);
            return R.ok(data);
        } catch (Exception e) {
            return R.fail(BizCode.BIZ_ERROR, "核对问题查询失败：" + e.getMessage());
        }
    }

    @GetMapping("/auditCheck")
    @Operation(summary = "审核工作台：核查清单 + 结论差异")
    public R<Map<String, Object>> auditCheck(@RequestParam String visitNo) {
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    BASE_SQL + " WHERE g.visit_no=?", visitNo);
            if (rows.isEmpty()) return R.fail(BizCode.PARAM_NOT_FOUND, "未找到该体检号：" + visitNo);
            Map<String, Object> p = queueRow(rows.get(0));
            Map<String, Object> rpt = new LinkedHashMap<>();
            List<Map<String, Object>> reports = jdbc.queryForList(
                    "SELECT conclusion, advice, follow_plan, version, report_no, report_status "
                            + "FROM general_report WHERE visit_no=?", visitNo);
            if (!reports.isEmpty()) rpt = reports.get(0);
            String conclusion = str(rpt.get("conclusion"), "");
            String advice = str(rpt.get("advice"), "");
            String followPlan = str(rpt.get("follow_plan"), "");
            int pos = Integer.parseInt(String.valueOf(p.get("positiveCount")));
            int diag = Integer.parseInt(String.valueOf(p.get("diagCount")));
            int done = Integer.parseInt(String.valueOf(p.get("deptDone")));
            int total = Integer.parseInt(String.valueOf(p.get("deptTotal")));
            boolean hasFollow = "1".equals(String.valueOf(p.get("followFlag")));

            List<Map<String, Object>> checklist = new ArrayList<>();
            List<Map<String, Object>> positives = jdbc.queryForList(
                    "SELECT item_name, raw_text, arrow FROM general_positive WHERE visit_no=? ORDER BY sort_no LIMIT 6", visitNo);
            boolean covered = !conclusion.isBlank() && !(conclusion.contains("未见明显异常") && pos > 0);
            checklist.add(rule("cover", "结论覆盖主要阳性", covered,
                    pos == 0 ? "本次无阳性发现" : (covered ? pos + " 条阳性已在结论/诊断中体现" : "结论写「未见明显异常」但存在阳性")));
            boolean diagOk = pos == 0 || diag > 0;
            checklist.add(rule("diag", "诊断与指标一致", diagOk,
                    pos == 0 ? "无阳性需诊断" : diag + " 条诊断对应 " + pos + " 条阳性"));
            boolean followOk = !hasFollow || !followPlan.isBlank();
            checklist.add(rule("follow", "随访计划可执行", followOk,
                    hasFollow ? (followPlan.isBlank() ? "标记需随访但随访计划为空" : "随访：" + followPlan) : "无需随访"));
            boolean aiOk = "0".equals(String.valueOf(p.get("aiFlag")));
            checklist.add(rule("ai", "AI 提示已处理", aiOk,
                    aiOk ? "无待确认 AI 提示" : "仍有 AI 提示未确认"));

            List<Map<String, Object>> diffs = new ArrayList<>();
            for (Map<String, Object> x : positives) {
                String item = str(x.get("item_name"), "");
                String val = str(x.get("raw_text"), "") + str(x.get("arrow"), "");
                boolean hit = !conclusion.isBlank() && conclusion.contains(item);
                Map<String, Object> d = new LinkedHashMap<>();
                d.put("tag", hit ? "一致" : "补充");
                d.put("text", hit ? item + " " + val + "，结论已体现"
                        : item + " " + val + "，结论未提及，建议补充复查建议");
                diffs.add(d);
                if (diffs.size() >= 4) break;
            }
            if (diffs.isEmpty()) {
                Map<String, Object> d = new LinkedHashMap<>();
                d.put("tag", "一致");
                d.put("text", "无阳性发现，结论与科室结果一致");
                diffs.add(d);
            }

            Map<String, Object> meta = new LinkedHashMap<>();
            meta.put("examDate", str(rows.get(0).get("exam_date"), ""));
            meta.put("deptDone", done);
            meta.put("deptTotal", total);
            meta.put("diagCount", diag);
            meta.put("followPlan", followPlan);
            meta.put("version", rpt.get("version") == null ? 1 : num(rpt.get("version")));
            meta.put("reportNo", str(rpt.get("report_no"), str(p.get("reportNo"), "")));
            meta.put("submittedAt", str(p.get("submittedAt"), ""));
            meta.put("doctorName", str(p.get("doctorName"), ""));
            meta.put("auditReason", str(p.get("auditReason"), ""));
            meta.put("conclusion", conclusion);
            meta.put("advice", advice);
            meta.put("positives", positives.size());

            Map<String, Object> data = new LinkedHashMap<>();
            data.put("visitNo", visitNo);
            data.put("checklist", checklist);
            data.put("diffs", diffs);
            data.put("meta", meta);
            return R.ok(data);
        } catch (Exception e) {
            return R.fail(BizCode.BIZ_ERROR, "审核核查查询失败：" + e.getMessage());
        }
    }

    @GetMapping("/history")
    @Operation(summary = "同一受检人历年体检记录")
    public R<List<Map<String, Object>>> history(@RequestParam String visitNo) {
        List<Map<String, Object>> out = new ArrayList<>();
        try {
            for (Map<String, Object> r : jdbc.queryForList(
                    "SELECT p2.pe_no, p2.exam_date, g2.conclusion, g2.abnormal_count "
                            + "FROM pe_person p1 JOIN pe_person p2 ON p2.id_card_no=p1.id_card_no AND p2.pe_no<>p1.pe_no "
                            + "LEFT JOIN general_check_record g2 ON g2.visit_no=p2.pe_no "
                            + "WHERE p1.pe_no=? ORDER BY p2.exam_date DESC LIMIT 4", visitNo)) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("visitNo", str(r.get("pe_no"), ""));
                m.put("examDate", str(r.get("exam_date"), ""));
                m.put("conclusion", str(r.get("conclusion"), ""));
                m.put("abnormalCount", num(r.get("abnormal_count")));
                out.add(m);
            }
            return R.ok(out);
        } catch (Exception e) {
            return R.fail(BizCode.BIZ_ERROR, "历年记录查询失败：" + e.getMessage());
        }
    }

    // ==================== 7. 动作（放行 / 退回 / 提交 / 审核） ====================

    @PostMapping("/action")
    @Operation(summary = "流程动作：prePass/preBack/docSave/docSubmit/docFollow/aiApply/auditPass/auditBack")
    public R<Map<String, Object>> action(@RequestBody Map<String, Object> body) {
        String visitNo = str(body.get("visitNo"), "");
        String action = str(body.get("action"), "");
        String note = str(body.get("note"), "");
        if (visitNo.isEmpty() || action.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "体检号与动作不能为空");
        String operator = operatorName();
        try {
            Integer exists = jdbc.queryForObject("SELECT COUNT(*) FROM general_check_record WHERE visit_no=?",
                    Integer.class, visitNo);
            if (exists == null || exists == 0) return R.fail(BizCode.PARAM_NOT_FOUND, "总检记录不存在：" + visitNo);
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("visitNo", visitNo);
            data.put("action", action);
            data.put("operator", operator);
            switch (action) {
                case "prePass" -> {
                    jdbc.update("UPDATE general_check_record SET pre_status=1, pre_by=?, pre_at=NOW(), pre_note=?, "
                            + "general_status=IF(general_status=0,10,general_status) WHERE visit_no=?",
                            operator, note, visitNo);
                    data.put("message", "已放行至总检工作台");
                }
                case "preBack" -> {
                    if (note.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "退回必须填写原因");
                    jdbc.update("UPDATE general_check_record SET pre_status=2, pre_by=?, pre_at=NOW(), pre_note=?, "
                            + "general_status=0 WHERE visit_no=?", operator, note, visitNo);
                    data.put("message", "已退回科室补做");
                }
                case "preDelete" -> {
                    // 从预总检队列移除：删除总检记录（仅待核对/退回状态可移除，已放行/已总检不可删）
                    Integer ps = jdbc.queryForObject("SELECT pre_status FROM general_check_record WHERE visit_no=?",
                            Integer.class, visitNo);
                    if (ps != null && ps == 1) return R.fail(BizCode.BIZ_ERROR, "已放行人员不可从待核对队列删除");
                    jdbc.update("DELETE FROM general_check_record WHERE visit_no=? AND pre_status IN (0,2)", visitNo);
                    data.put("message", "已从待核对队列移除");
                }
                case "docSave", "docSubmit" -> {
                    String conclusion = str(body.get("conclusion"), "");
                    String advice = str(body.get("advice"), "");
                    String followPlan = str(body.get("followPlan"), "");
                    jdbc.update("UPDATE general_check_record SET conclusion=?, follow_flag=? WHERE visit_no=?",
                            conclusion, followPlan.isEmpty() ? 0 : 1, visitNo);
                    String html = renderReport(visitNo, conclusion, advice, followPlan);
                    Integer cnt = jdbc.queryForObject("SELECT COUNT(*) FROM general_report WHERE visit_no=?",
                            Integer.class, visitNo);
                    String status = "docSubmit".equals(action) ? "pending" : "draft";
                    if (cnt == null || cnt == 0) {
                        jdbc.update("INSERT INTO general_report (id,visit_no,report_no,report_status,conclusion,advice,"
                                        + "follow_plan,summary_html,abnormal_count,diag_count,version) "
                                        + "VALUES (?,?,?,?,?,?,?,?,0,0,1)",
                                idWorker.nextId(), visitNo, "BG" + visitNo, status, conclusion, advice, followPlan, html);
                    } else {
                        jdbc.update("UPDATE general_report SET conclusion=?,advice=?,follow_plan=?,summary_html=?,"
                                        + "report_status=?, version=version+1 WHERE visit_no=?",
                                conclusion, advice, followPlan, html, status, visitNo);
                    }
                    if ("docSubmit".equals(action)) {
                        jdbc.update("UPDATE general_check_record SET general_status=20, submitted_at=NOW(), "
                                + "doctor=?, doctor_name=? WHERE visit_no=?", operator, operator, visitNo);
                        data.put("message", "已提交总审");
                    } else {
                        jdbc.update("UPDATE general_check_record SET doctor=?, doctor_name=? WHERE visit_no=?",
                                operator, operator, visitNo);
                        data.put("message", "报告已保存（暂存）");
                    }
                    data.put("reportStatus", status);
                }
                case "docFollow" -> {
                    String plan = note.isEmpty() ? "3 个月后电话随访复查结果" : note;
                    jdbc.update("UPDATE general_check_record SET follow_flag=1 WHERE visit_no=?", visitNo);
                    jdbc.update("UPDATE general_report SET follow_plan=? WHERE visit_no=?", plan, visitNo);
                    data.put("message", "已生成随访安排：" + plan);
                }
                case "aiApply" -> {
                    int added = applyAiDiagnosis(visitNo);
                    refreshCounters(visitNo);
                    data.put("message", "AI 建议已采纳：" + added + " 条诊断");
                    data.put("added", added);
                }
                case "auditPass" -> {
                    jdbc.update("UPDATE general_check_record SET general_status=30, audit_by=?, audit_at=NOW(), "
                            + "audit_reason=NULL WHERE visit_no=?", operator, visitNo);
                    jdbc.update("UPDATE general_report SET report_status='approved' WHERE visit_no=?", visitNo);
                    data.put("message", "审核通过，报告可发布");
                }
                case "auditBack" -> {
                    if (note.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "退回必须填写原因");
                    jdbc.update("UPDATE general_check_record SET general_status=10, audit_by=?, audit_at=NOW(), "
                            + "audit_reason=? WHERE visit_no=?", operator, note, visitNo);
                    jdbc.update("UPDATE general_report SET report_status='draft' WHERE visit_no=?", visitNo);
                    data.put("message", "已退回总检医生修改");
                }
                default -> {
                    return R.fail(BizCode.PARAM_ERROR, "不支持的动作：" + action);
                }
            }
            refreshCounters(visitNo);
            data.put("generalStatus", jdbc.queryForObject(
                    "SELECT general_status FROM general_check_record WHERE visit_no=?", Integer.class, visitNo));
            data.put("preStatus", jdbc.queryForObject(
                    "SELECT pre_status FROM general_check_record WHERE visit_no=?", Integer.class, visitNo));
            data.put("at", LocalDateTime.now().format(FMT));
            return R.ok(data);
        } catch (Exception e) {
            return R.fail(BizCode.BIZ_ERROR, "流程动作失败：" + e.getMessage());
        }
    }

    // ==================== 内部方法 ====================

    private int applyAiDiagnosis(String visitNo) {
        Map<String, String> deptToDiag = new HashMap<>();
        deptToDiag.put("检验科", "D001");
        deptToDiag.put("影像科", "D006");
        deptToDiag.put("放射科", "D006");
        deptToDiag.put("心电室", "D005");
        deptToDiag.put("内科", "D004");
        List<Map<String, Object>> positives = jdbc.queryForList(
                "SELECT p.group_name, p.item_name, p.ai_note, r.dept_name FROM general_positive p "
                        + "LEFT JOIN dept_result_record r ON r.visit_no=p.visit_no AND r.item_name=p.item_name "
                        + "WHERE p.visit_no=? GROUP BY p.group_name, p.item_name, p.ai_note, r.dept_name", visitNo);
        int added = 0;
        for (Map<String, Object> p : positives) {
            String code = deptToDiag.get(str(p.get("dept_name"), ""));
            if (code == null) code = "D001";
            Map<String, Object> diag = null;
            try {
                diag = jdbc.queryForMap("SELECT diag_code, diag_name, suggestion, dept_name FROM diagnosis_catalog "
                        + "WHERE diag_code=?", code);
            } catch (Exception ignored) {
            }
            if (diag == null) continue;
            Integer exists = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM general_check_diagnosis WHERE visit_no=? AND diag_code=?", Integer.class,
                    visitNo, code);
            if (exists != null && exists > 0) continue;
            Integer maxSort = jdbc.queryForObject(
                    "SELECT COALESCE(MAX(sort_no),0) FROM general_check_diagnosis WHERE visit_no=?", Integer.class, visitNo);
            jdbc.update("INSERT INTO general_check_diagnosis (id,visit_no,diag_code,diag_name,suggestion,dept_name,"
                            + "star,sort_no,report_flag,top_flag,bottom_flag,report_up,sync_flag,source) "
                            + "VALUES (?,?,?,?,?,?,3,?,1,0,0,0,0,'AI补充')",
                    idWorker.nextId(), visitNo, code, diag.get("diag_name"), diag.get("suggestion"),
                    diag.get("dept_name"), (maxSort == null ? 0 : maxSort) + 1);
            added++;
        }
        return added;
    }

    /** 重新渲染报告正文，保证报告与阳性/诊断/结论一致。 */
    private String renderReport(String visitNo, String conclusion, String advice, String followPlan) {
        Map<String, Object> p;
        try {
            p = jdbc.queryForMap("SELECT p.name, p.sex_flag, p.age, p.work_unit, p.pe_no, p.exam_date, g.doctor_name, "
                    + "g.audit_by FROM pe_person p JOIN general_check_record g ON g.visit_no=p.pe_no WHERE p.pe_no=?", visitNo);
        } catch (Exception e) {
            p = new HashMap<>();
        }
        String name = str(p.get("name"), "");
        String sex = "2".equals(str(p.get("sex_flag"), "")) ? "男" : "女";
        List<Map<String, Object>> positives = jdbc.queryForList(
                "SELECT group_name, item_name, raw_text, arrow, ref_range, unit FROM general_positive "
                        + "WHERE visit_no=? AND report_show=1 ORDER BY sort_no LIMIT 20", visitNo);
        List<Map<String, Object>> diags = jdbc.queryForList(
                "SELECT diag_name, suggestion FROM general_check_diagnosis WHERE visit_no=? AND report_flag=1 "
                        + "ORDER BY sort_no", visitNo);
        StringBuilder sb = new StringBuilder();
        sb.append("<div class='rep'><h3>健康体检报告</h3>");
        sb.append("<p class='meta'>").append(esc(name)).append("｜").append(sex).append("｜")
                .append(str(p.get("age"), "")).append("岁｜体检号 ").append(esc(visitNo)).append("｜")
                .append(esc(str(p.get("work_unit"), "个人体检"))).append("｜")
                .append(esc(str(p.get("exam_date"), ""))).append("</p>");
        sb.append("<h4>阳性发现</h4><table><thead><tr><th>组合项目</th><th>指标</th><th>结果</th>")
                .append("<th>参考范围</th><th>单位</th></tr></thead><tbody>");
        if (positives.isEmpty()) {
            sb.append("<tr><td colspan=\"5\">未见明显异常</td></tr>");
        } else {
            for (Map<String, Object> r : positives) {
                sb.append("<tr><td>").append(esc(str(r.get("group_name"), ""))).append("</td><td>")
                        .append(esc(str(r.get("item_name"), ""))).append("</td><td class='v'>")
                        .append(esc(str(r.get("raw_text"), ""))).append(esc(str(r.get("arrow"), "")))
                        .append("</td><td>").append(esc(str(r.get("ref_range"), "-"))).append("</td><td>")
                        .append(esc(str(r.get("unit"), ""))).append("</td></tr>");
            }
        }
        sb.append("</tbody></table><h4>诊断意见</h4><ol>");
        if (diags.isEmpty()) {
            sb.append("<li>未见明显异常</li>");
        } else {
            for (Map<String, Object> d : diags) {
                sb.append("<li>").append(esc(str(d.get("diag_name"), ""))).append("：")
                        .append(esc(str(d.get("suggestion"), ""))).append("</li>");
            }
        }
        sb.append("</ol><h4>总检结论</h4><p>").append(esc(conclusion)).append("</p>");
        sb.append("<h4>健康建议</h4><p>").append(esc(advice)).append("</p>");
        if (!followPlan.isEmpty()) sb.append("<p class='fu'>随访安排：").append(esc(followPlan)).append("</p>");
        sb.append("<p class='sig'>总检医师：").append(esc(str(p.get("doctor_name"), "—")))
                .append("　审核医师：").append(esc(str(p.get("audit_by"), "—"))).append("</p></div>");
        return sb.toString();
    }

    private void refreshCounters(String visitNo) {
        try {
            Integer positives = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM general_positive WHERE visit_no=? AND enabled=1", Integer.class, visitNo);
            Integer diags = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM general_check_diagnosis WHERE visit_no=?", Integer.class, visitNo);
            Integer abnormal = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM dept_result_record WHERE visit_no=? AND positive_flag<>'正常'",
                    Integer.class, visitNo);
            jdbc.update("UPDATE general_check_record SET positive_count=?, diag_count=?, abnormal_count=? WHERE visit_no=?",
                    positives == null ? 0 : positives, diags == null ? 0 : diags,
                    abnormal == null ? 0 : abnormal, visitNo);
            jdbc.update("UPDATE general_report SET abnormal_count=?, diag_count=? WHERE visit_no=?",
                    abnormal == null ? 0 : abnormal, diags == null ? 0 : diags, visitNo);
        } catch (Exception ignored) {
        }
    }

    private Map<String, Object> queueRow(Map<String, Object> r) {
        Map<String, Object> m = new LinkedHashMap<>();
        int gs = intVal(r.get("general_status"), 0);
        int ps = intVal(r.get("pre_status"), 0);
        m.put("visitNo", str(r.get("visit_no"), ""));
        m.put("name", str(r.get("name"), ""));
        m.put("gender", "2".equals(str(r.get("sex_flag"), "")) ? "男" : "女");
        m.put("age", num(r.get("age")));
        m.put("company", str(r.get("work_unit"), "个人体检"));
        m.put("packageName", str(r.get("package_name"), "—"));
        m.put("examDate", str(r.get("exam_date"), ""));
        m.put("campusName", str(r.get("campus_name"), ""));
        m.put("generalStatus", gs);
        m.put("generalStatusText", statusText(gs));
        m.put("preStatus", ps);
        m.put("preStatusText", ps == 1 ? "已放行" : ps == 2 ? "已退回" : "待核对");
        m.put("missCount", num(r.get("miss_count")));
        m.put("photoMissing", num(r.get("photo_missing")));
        m.put("conflictCount", num(r.get("conflict_count")));
        m.put("deptTotal", num(r.get("dept_total")));
        m.put("deptDone", num(r.get("dept_done")));
        m.put("abnormalCount", num(r.get("abnormal_count")));
        m.put("positiveCount", num(r.get("positive_count")));
        m.put("diagCount", num(r.get("diag_count")));
        m.put("aiFlag", num(r.get("ai_flag")));
        m.put("followFlag", num(r.get("follow_flag")));
        m.put("doctorName", str(r.get("doctor_name"), ""));
        m.put("submittedAt", str(r.get("submitted_at"), ""));
        m.put("auditBy", str(r.get("audit_by"), ""));
        m.put("auditAt", str(r.get("audit_at"), ""));
        m.put("auditReason", str(r.get("audit_reason"), ""));
        m.put("preAt", str(r.get("pre_at"), ""));
        m.put("reportNo", str(r.get("report_no"), ""));
        m.put("reportStatus", str(r.get("report_status"), ""));
        m.put("updatedAt", str(r.get("updated_at"), ""));
        return m;
    }

    private Map<String, Object> diagRow(Map<String, Object> r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("diagCode", str(r.get("diag_code"), ""));
        m.put("diagName", str(r.get("diag_name"), ""));
        m.put("suggestion", str(r.get("suggestion"), ""));
        m.put("deptName", str(r.get("dept_name"), ""));
        m.put("star", num(r.get("star")));
        return m;
    }

    private List<Map<String, Object>> cards(Map<String, Object>... items) {
        return new ArrayList<>(Arrays.asList(items));
    }

    private Map<String, Object> mapOf(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) m.put(String.valueOf(kv[i]), kv[i + 1]);
        return m;
    }

    private Map<String, Object> card(String key, String label, long value, String sub, String tone) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("key", key);
        m.put("label", label);
        m.put("value", value);
        m.put("sub", sub);
        m.put("tone", tone);
        return m;
    }

    private long avgAuditMinutes() {
        try {
            Double v = jdbc.queryForObject(
                    "SELECT AVG(TIMESTAMPDIFF(MINUTE, submitted_at, audit_at)) FROM general_check_record "
                            + "WHERE audit_at IS NOT NULL AND submitted_at IS NOT NULL "
                            + "AND TIMESTAMPDIFF(MINUTE, submitted_at, audit_at) BETWEEN 0 AND 240", Double.class);
            return v == null ? 0 : Math.round(v);
        } catch (Exception e) {
            return 0;
        }
    }

    private Map<String, Object> rule(String key, String label, boolean ok, String note) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("key", key);
        m.put("label", label);
        m.put("ok", ok);
        m.put("note", note);
        return m;
    }

    private Map<String, Object> issue(String type, String title, String tag, String desc, String dept, boolean blocking) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", type);
        m.put("title", title);
        m.put("tag", tag);
        m.put("desc", desc);
        m.put("dept", dept);
        m.put("blocking", blocking);
        m.put("confirmed", false);
        return m;
    }

    private String statusText(int s) {
        return switch (s) {
            case 0 -> "未总检";
            case 10 -> "待写报告";
            case 20 -> "待总审";
            case 30 -> "已审核";
            case 40 -> "已撤销";
            case 50 -> "重新总检";
            default -> "未知";
        };
    }

    private String operatorName() {
        Object attr = request.getAttribute("loginUser");
        if (attr != null) {
            try {
                Object n = attr.getClass().getMethod("getRealName").invoke(attr);
                if (n != null && !String.valueOf(n).isBlank()) return String.valueOf(n);
            } catch (Exception ignored) {
            }
        }
        String header = request.getHeader("X-Operator");
        return header == null || header.isBlank() ? "总检医师" : header;
    }

    private String maskId(String id) {
        if (id == null || id.length() < 8) return id == null ? "" : id;
        return id.substring(0, 4) + "**********" + id.substring(id.length() - 4);
    }

    private String esc(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private String str(Object o, String def) {
        if (o == null) return def;
        String s = String.valueOf(o);
        return s.isEmpty() || "null".equals(s) ? def : s;
    }

    private long num(Object o) {
        if (o instanceof Number n) return n.longValue();
        try {
            return Long.parseLong(String.valueOf(o));
        } catch (Exception e) {
            return 0;
        }
    }

    private int intVal(Object o, int def) {
        if (o == null) return def;
        if (o instanceof Number n) return n.intValue();
        try {
            return Integer.parseInt(String.valueOf(o));
        } catch (Exception e) {
            return def;
        }
    }
}

