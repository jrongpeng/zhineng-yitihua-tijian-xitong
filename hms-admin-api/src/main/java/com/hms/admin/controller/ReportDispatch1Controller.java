package com.hms.admin.controller;

import com.hms.admin.service.PdfTemplateService;
import com.hms.common.core.BizCode;
import com.hms.common.core.R;
import com.hms.security.context.LoginUser;
import com.hms.security.context.LoginUserContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.PostConstruct;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 发放报告1（报告检索折叠 + 发放 / 领取 / 入柜 / 封存 / 审核 / 签字 / 打印 / PDF / 导出 / 扫描 / 作废）后端能力。
 *
 * <p>页面根元素：顶部五格统计、四个标签页（发放报告 / 批量扫描打印 / 批量扫描入柜 / 批量扫描领取）、
 * 可折叠检索条件、报告主表、批量操作坞、项目明细与操作日志下钻。</p>
 *
 * <p>数据来源：pe_person + pe_exam_order + pe_order_item + exam_report + general_report，
 * 发放状态落 pe_report_dispatch，操作流水落 pe_report_log。新增表 / 字段由
 * sql/page-backend-upgrade.sql 幂等补齐。</p>
 *
 * @author hms
 */
@RestController
@RequestMapping("/admin/v2/report1")
@Tag(name = "发放报告1", description = "报告发放、领取、入柜、出柜、封存、审核、签字、打印、PDF 下载、扫描识别、作废与台账导出")
public class ReportDispatch1Controller {

    private static final Logger log = LoggerFactory.getLogger(ReportDispatch1Controller.class);

    /** 报告发放状态：1待发放 2已发放 3已领取 4已入柜 5待审核 6已封存 7已作废 */
    private static final String S_PENDING = "1";
    private static final String S_GRANTED = "2";
    private static final String S_CLAIMED = "3";
    private static final String S_CABINET = "4";
    private static final String S_AUDIT = "5";
    private static final String S_SEALED = "6";
    private static final String S_VOID = "7";

    private static final Map<String, String[]> STATUS_META = new LinkedHashMap<>();
    static {
        STATUS_META.put(S_PENDING,  new String[]{"待发放", "amber"});
        STATUS_META.put(S_GRANTED,  new String[]{"已发放", "green"});
        STATUS_META.put(S_CLAIMED,  new String[]{"已领取", "teal"});
        STATUS_META.put(S_CABINET,  new String[]{"已入柜", "violet"});
        STATUS_META.put(S_AUDIT,    new String[]{"待审核", "red"});
        STATUS_META.put(S_SEALED,   new String[]{"已封存", "gray"});
        STATUS_META.put(S_VOID,     new String[]{"已作废", "red"});
    }

    private final JdbcTemplate jdbc;
    private final PdfTemplateService pdfTemplateService;
    /** 榆中版个人报告的数据装配（人员、结果分科、汇总、建议、结论）。 */
    private final com.hms.admin.service.report.PersonalReportDataService personalReportDataService;
    /** 真实出纸服务：配了打印机就送纸，没配就落 PDF。 */
    private final com.hms.admin.service.PrintDispatchService printDispatchService;
    /** 数据权限：院区隔离 + 「仅项目结果」屏蔽总检结论（S2-P1-4）。 */
    private final com.hms.admin.v2.DataScopeService dataScope;
    private final AtomicLong idSeq = new AtomicLong(System.currentTimeMillis() + 4_000_000L);

    public ReportDispatch1Controller(JdbcTemplate jdbc, PdfTemplateService pdfTemplateService,
                                     com.hms.admin.service.report.PersonalReportDataService personalReportDataService,
                                     com.hms.admin.service.PrintDispatchService printDispatchService,
                                     com.hms.admin.v2.DataScopeService dataScope) {
        this.jdbc = jdbc;
        this.pdfTemplateService = pdfTemplateService;
        this.personalReportDataService = personalReportDataService;
        this.printDispatchService = printDispatchService;
        this.dataScope = dataScope;
    }

    @PostConstruct
    public void bootstrap() {
        try {
            String text = new String(new ClassPathResource("page-backend-upgrade.sql")
                    .getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            List<String> stmts = Arrays.stream(text.split(";"))
                    .map(x -> x.replaceAll("(?m)^\\s*--.*$", "").trim())
                    .filter(x -> !x.isEmpty()).toList();
            int ok = 0;
            for (String stmt : stmts) {
                try { jdbc.execute(stmt); ok++; } catch (Exception e) { log.warn("[REPORT1-DDL] 跳过: {}", e.getMessage()); }
            }
            log.info("[REPORT1-DDL] 发放报告1表结构就绪，执行 {}/{} 条语句", ok, stmts.size());
        } catch (Exception e) {
            log.warn("[REPORT1-DDL] 自举失败（可手动执行 sql/page-backend-upgrade.sql）: {}", e.getMessage());
        }
    }

    private List<Map<String, Object>> rows(String sql, Object... args) {
        try { return jdbc.queryForList(sql, args); } catch (Exception e) { log.warn("SQL 失败: {}", e.getMessage()); return new ArrayList<>(); }
    }
    private static String s(Object o) { return o == null ? "" : String.valueOf(o); }
    private static int i(Object o, int d) {
        if (o == null) return d;
        if (o instanceof Number n) return n.intValue();
        try { return new BigDecimal(String.valueOf(o).trim()).intValue(); } catch (Exception e) { return d; }
    }
    private String operator() {
        LoginUser u = LoginUserContext.get();
        return u == null || u.getUsername() == null ? "系统" : u.getUsername();
    }
    private String now() { return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new Date()); }

    /** 日期类型 → 日期列：体检日期 / 总检日期 / 审核（发布）日期。 */
    private static String dateColumn(String dateType) {
        if ("chief".equals(dateType) || "总检日期".equals(dateType)) return "gr.updated_at";
        if ("audit".equals(dateType) || "审核日期".equals(dateType)) return "er.publish_time";
        return "p.exam_date";
    }

    /** 检索条件装配：WHERE 片段 + 占位参数（顺序与 SQL 严格一致）。 */
    private void applyWhere(StringBuilder where, List<Object> args, Map<String, Object> q) {
        where.append(" WHERE IFNULL(p.is_deleted,0)=0");

        String keyword = s(q.get("keyword")).trim();
        if (!keyword.isEmpty()) {
            String like = "%" + keyword + "%";
            where.append(" AND (p.pe_no LIKE ? OR p.name LIKE ? OR IFNULL(p.phone,'') LIKE ?"
                    + " OR IFNULL(p.id_card_no,'') LIKE ? OR IFNULL(p.guide_no,'') LIKE ?)");
            for (int k = 0; k < 5; k++) args.add(like);
        }
        addLike(where, args, q, "name", "p.name");
        addLike(where, args, q, "phone", "IFNULL(p.phone,'')");
        addLike(where, args, q, "tjno", "p.pe_no");
        addRange(where, args, q, "tjnoFrom", "tjnoTo", "p.pe_no");
        addLike(where, args, q, "idno", "IFNULL(p.id_card_no,'')");
        addLike(where, args, q, "his", "IFNULL(p.guide_no,'')");
        addIdType(where, args, s(q.get("idType")).trim());
        addLike(where, args, q, "unit", "IFNULL(p.work_unit,'')");
        addEq(where, args, q, "sex", "p.sex_flag", v -> "女".equals(v) ? "2" : "1");
        addEq(where, args, q, "type", "IFNULL(p.physical_type_flag,'')", null);
        addEq(where, args, q, "method", "IFNULL(d.grant_method,'')", null);
        addEq(where, args, q, "status", "IFNULL(d.report_status,'1')", null);
        addEq(where, args, q, "category", "IFNULL(d.source_flag,'1')", null);

        String dateCol = dateColumn(s(q.get("dateType")).trim());
        String dateFrom = s(q.get("dateFrom")).trim(), dateTo = s(q.get("dateTo")).trim();
        if (!dateFrom.isEmpty()) { where.append(" AND ").append(dateCol).append(">=?"); args.add(dateFrom); }
        if (!dateTo.isEmpty()) { where.append(" AND ").append(dateCol).append("<=?"); args.add(dateTo); }
    }

    private void addLike(StringBuilder where, List<Object> args, Map<String, Object> q, String key, String col) {
        String v = s(q.get(key)).trim();
        if (v.isEmpty()) return;
        where.append(" AND ").append(col).append(" LIKE ?");
        args.add("%" + v + "%");
    }

    private void addRange(StringBuilder where, List<Object> args, Map<String, Object> q, String fromKey, String toKey, String col) {
        String from = s(q.get(fromKey)).trim(), to = s(q.get(toKey)).trim();
        if (!from.isEmpty()) { where.append(" AND ").append(col).append(">=?"); args.add(from); }
        if (!to.isEmpty()) { where.append(" AND ").append(col).append("<=?"); args.add(to); }
    }

    private void addEq(StringBuilder where, List<Object> args, Map<String, Object> q, String key, String col) {
        addEq(where, args, q, key, col, null);
    }
    private void addEq(StringBuilder where, List<Object> args, Map<String, Object> q, String key, String col,
                       java.util.function.Function<String, String> map) {
        String v = s(q.get(key)).trim();
        if (v.isEmpty()) return;
        where.append(" AND ").append(col).append("=?");
        args.add(map == null ? v : map.apply(v));
    }

    /** 证件类型：身份证 → id_type_flag=1；市民卡 / 医保卡 → 证件名称模糊匹配。 */
    private void addIdType(StringBuilder where, List<Object> args, String idType) {
        if (idType.isEmpty()) return;
        if (idType.contains("身份")) {
            where.append(" AND IFNULL(p.id_type_flag,'')='1'");
        } else {
            where.append(" AND IFNULL(p.certificate_type_name,'') LIKE ?");
            args.add("%" + idType + "%");
        }
    }

    private String dispatchJoin() {
        return " LEFT JOIN (SELECT r.* FROM pe_report_dispatch r"
                + " INNER JOIN (SELECT pe_no, MAX(id) mid FROM pe_report_dispatch GROUP BY pe_no) t"
                + " ON t.pe_no=r.pe_no AND t.mid=r.id) d ON d.pe_no=p.pe_no";
    }

    /** 最新总检 / 报告关联（用于报告编号、总检日期、审核日期）。 */
    private String reportJoin() {
        return " LEFT JOIN (SELECT visit_no, MAX(id) mid FROM exam_report GROUP BY visit_no) erx ON erx.visit_no=p.pe_no"
                + " LEFT JOIN exam_report er ON er.id=erx.mid"
                + " LEFT JOIN (SELECT visit_no, MAX(id) mid FROM general_report GROUP BY visit_no) grx ON grx.visit_no=p.pe_no"
                + " LEFT JOIN general_report gr ON gr.id=grx.mid";
    }

    private String personSelect() {
        return "SELECT p.person_id AS personId, p.pe_no AS no, p.name,"
                + " CASE p.sex_flag WHEN '2' THEN '女' ELSE '男' END AS sex, p.age, IFNULL(p.phone,'') AS phone,"
                + " IFNULL(p.work_unit,'') AS unit, IFNULL(p.dept_name,'') AS dept, IFNULL(p.id_card_no,'') AS idNo,"
                + " IFNULL(p.id_type_flag,'') AS idType, IFNULL(p.certificate_type_name,'') AS idTypeName,"
                + " IFNULL(p.guide_no,'') AS his, DATE_FORMAT(p.exam_date,'%Y-%m-%d') AS examDate,"
                + " COALESCE(er.report_no, gr.report_no) AS reportNo,"
                + " DATE_FORMAT(gr.updated_at,'%Y-%m-%d') AS chiefDate,"
                + " DATE_FORMAT(er.publish_time,'%Y-%m-%d') AS auditDate,"
                + " IFNULL(p.remark,'') AS remark, IFNULL(d.report_status,'1') AS status,"
                + " IFNULL(d.grant_method,'') AS method, IFNULL(d.cabinet_no,'') AS cabinetNo,"
                + " IFNULL(d.print_count,0) AS printCount, IFNULL(d.signed_flag,0) AS signedFlag,"
                + " IFNULL(d.sealed_flag,0) AS sealedFlag, IFNULL(d.audit_flag,0) AS auditFlag,"
                + " IFNULL(d.source_flag,'1') AS source,"
                + " DATE_FORMAT(d.grant_time,'%Y-%m-%d %H:%i') AS grantTime,"
                + " DATE_FORMAT(d.claim_time,'%Y-%m-%d %H:%i') AS claimTime,"
                + " DATE_FORMAT(d.cabinet_time,'%Y-%m-%d %H:%i') AS cabinetTime,"
                + " DATE_FORMAT(d.sign_time,'%Y-%m-%d %H:%i') AS signTime,"
                + " DATE_FORMAT(d.void_time,'%Y-%m-%d %H:%i') AS voidTime";
    }

    private String fromClause(StringBuilder where, List<Object> args) {
        return " FROM pe_person p" + dispatchJoin() + reportJoin() + where;
    }

    /** 报告主表：分页 + 条件检索 + 顶部统计。 */
    @Operation(summary = "发放报告分页列表（含统计）")
    @GetMapping("/page")
    public R<?> page(@RequestParam(defaultValue = "") String keyword,
                     @RequestParam(defaultValue = "") String name,
                     @RequestParam(defaultValue = "") String phone,
                     @RequestParam(defaultValue = "") String tjno,
                     @RequestParam(defaultValue = "") String tjnoFrom,
                     @RequestParam(defaultValue = "") String tjnoTo,
                     @RequestParam(defaultValue = "") String idno,
                     @RequestParam(defaultValue = "") String his,
                     @RequestParam(defaultValue = "") String idType,
                     @RequestParam(defaultValue = "") String sex,
                     @RequestParam(defaultValue = "") String unit,
                     @RequestParam(defaultValue = "") String type,
                     @RequestParam(defaultValue = "") String method,
                     @RequestParam(defaultValue = "") String status,
                     @RequestParam(defaultValue = "") String category,
                     @RequestParam(defaultValue = "") String dateType,
                     @RequestParam(defaultValue = "") String dateFrom,
                     @RequestParam(defaultValue = "") String dateTo,
                     @RequestParam(defaultValue = "1") int current,
                     @RequestParam(defaultValue = "50") int size) {
        Map<String, Object> q = new HashMap<>();
        q.put("keyword", keyword); q.put("name", name); q.put("phone", phone); q.put("tjno", tjno);
        q.put("tjnoFrom", tjnoFrom); q.put("tjnoTo", tjnoTo); q.put("idno", idno); q.put("his", his);
        q.put("idType", idType); q.put("sex", sex); q.put("unit", unit); q.put("type", type);
        q.put("method", method); q.put("status", status); q.put("category", category);
        q.put("dateType", dateType); q.put("dateFrom", dateFrom); q.put("dateTo", dateTo);

        StringBuilder where = new StringBuilder();
        List<Object> args = new ArrayList<>();
        applyWhere(where, args, q);

        Long total = 0L;
        try { total = jdbc.queryForObject("SELECT COUNT(*)" + fromClause(where, args), Long.class, args.toArray()); } catch (Exception ignored) { }

        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(Math.max(0, (current - 1) * size));
        pageArgs.add(Math.min(200, Math.max(1, size)));
        List<Map<String, Object>> records = rows(
                personSelect() + fromClause(where, args) + " ORDER BY p.person_id DESC LIMIT ?,?", pageArgs.toArray());

        for (Map<String, Object> m : records) decorate(m);

        // 顶部统计（跟随当前检索条件，未建发放登记的人员计入待发放）
        List<Map<String, Object>> st = rows("SELECT"
                + " SUM(CASE WHEN IFNULL(d.report_status,'1')='1' THEN 1 ELSE 0 END) pending,"
                + " SUM(CASE WHEN IFNULL(d.report_status,'1')='2' THEN 1 ELSE 0 END) granted,"
                + " SUM(CASE WHEN IFNULL(d.report_status,'1')='4' THEN 1 ELSE 0 END) cabinet,"
                + " SUM(CASE WHEN IFNULL(d.report_status,'1')='5' THEN 1 ELSE 0 END) audit,"
                + " IFNULL(SUM(IFNULL(d.print_count,0)),0) printTotal" + fromClause(where, args), args.toArray());
        Map<String, Object> stats = st.isEmpty() ? new LinkedHashMap<>() : new LinkedHashMap<>(st.get(0));
        stats.putIfAbsent("pending", 0); stats.putIfAbsent("granted", 0);
        stats.putIfAbsent("cabinet", 0); stats.putIfAbsent("audit", 0);
        stats.putIfAbsent("printTotal", 0);

        return R.ok(Map.of("records", records, "total", total == null ? 0 : total,
                "current", current, "size", size, "stats", stats));
    }

    /** 行装饰：状态文案 / 标签色 / 来源类别 / 副线。 */
    private void decorate(Map<String, Object> m) {
        String st = s(m.get("status"));
        String[] meta = STATUS_META.getOrDefault(st, STATUS_META.get(S_PENDING));
        m.put("statusText", meta[0]);
        m.put("statusTag", meta[1]);
        String source = s(m.get("source"));
        m.put("sourceText", "2".equals(source) ? "单位" : "个人");
        String remark = s(m.get("remark"));
        m.put("sub", remark.isBlank() ? "-" : remark);
        m.put("signed", i(m.get("signedFlag"), 0) == 1);
        m.put("sealed", i(m.get("sealedFlag"), 0) == 1);
        m.put("audited", i(m.get("auditFlag"), 0) == 1);
    }

    /** 明细：人员信息 + 组合项目 + 操作日志。 */
    @Operation(summary = "报告明细（项目组合 / 操作日志）")
    @GetMapping("/detail")
    public R<?> detail(@RequestParam String no) {
        List<Map<String, Object>> ps = rows(personSelect()
                + " FROM pe_person p" + dispatchJoin() + reportJoin()
                + " WHERE p.pe_no=? AND IFNULL(p.is_deleted,0)=0 ORDER BY p.person_id DESC LIMIT 1", no);
        if (ps.isEmpty()) return R.fail(BizCode.PARAM_NOT_FOUND, "未找到体检号：" + no);
        Map<String, Object> person = new LinkedHashMap<>(ps.get(0));
        decorate(person);

        List<Map<String, Object>> order = rows("SELECT order_id AS orderId, IFNULL(package_name,'') AS pkgName,"
                + " DATE_FORMAT(register_time,'%Y-%m-%d') AS registerDate FROM pe_exam_order"
                + " WHERE person_id=? ORDER BY order_id DESC LIMIT 1", person.get("personId"));
        Long orderId = order.isEmpty() ? null : ((Number) order.get(0).get("orderId")).longValue();
        person.put("order", order.isEmpty() ? new LinkedHashMap<>() : order.get(0));

        List<Map<String, Object>> combos = new ArrayList<>();
        if (orderId != null) {
            combos = rows("SELECT oi.item_id AS itemId, oi.source_id AS code, oi.name_snapshot AS name,"
                    + " IFNULL(oi.dept_name_snapshot,'') AS dept, oi.exec_status AS execStatus,"
                    + " IFNULL(oi.final_price,0) AS finalPrice, oi.sort_no AS sortNo"
                    + " FROM pe_order_item oi WHERE oi.order_id=? AND (oi.parent_item_id=0 OR oi.parent_item_id IS NULL)"
                    + " ORDER BY oi.sort_no, oi.item_id", orderId);
            for (Map<String, Object> c : combos) {
                int es = i(c.get("execStatus"), 0);
                c.put("st", es == 2 ? "完成" : (es == 1 ? "在检" : "登记"));
                c.put("stTag", es == 2 ? "green" : "amber");
            }
        }
        person.put("combos", combos);

        List<Map<String, Object>> logs = rows("SELECT id, pe_no AS no, person_name AS personName,"
                + " category, action, detail, before_status AS beforeStatus, after_status AS afterStatus,"
                + " operator, DATE_FORMAT(create_time,'%Y-%m-%d %H:%i') AS createTime"
                + " FROM pe_report_log WHERE pe_no=? ORDER BY id DESC", no);
        person.put("logs", logs);
        return R.ok(person);
    }

    /** 预览：组装 PDF / 预览面板所需的人员与项目数据。 */
    @Operation(summary = "报告预览数据")
    @GetMapping("/preview")
    public R<?> preview(@RequestParam String no) {
        List<Map<String, Object>> ps = rows("SELECT p.pe_no AS no, p.name,"
                + " CASE p.sex_flag WHEN '2' THEN '女' ELSE '男' END AS sex, p.age,"
                + " IFNULL(p.work_unit,'') AS unit, DATE_FORMAT(p.exam_date,'%Y-%m-%d') AS examDate"
                + " FROM pe_person p WHERE p.pe_no=? AND IFNULL(p.is_deleted,0)=0 ORDER BY p.person_id DESC LIMIT 1", no);
        if (ps.isEmpty()) return R.fail(BizCode.PARAM_NOT_FOUND, "未找到体检号：" + no);
        Map<String, Object> person = new LinkedHashMap<>(ps.get(0));
        List<Map<String, Object>> os = rows("SELECT order_id FROM pe_exam_order WHERE person_id="
                + " (SELECT person_id FROM pe_person WHERE pe_no=? ORDER BY person_id DESC LIMIT 1)"
                + " ORDER BY order_id DESC LIMIT 1", no);
        Long orderId = os.isEmpty() ? null : ((Number) os.get(0).get("order_id")).longValue();
        List<Map<String, Object>> combos = new ArrayList<>();
        if (orderId != null) {
            combos = rows("SELECT oi.name_snapshot AS itemName, IFNULL(oi.dept_name_snapshot,'') AS dept,"
                    + " oi.exec_status AS execStatus FROM pe_order_item oi"
                    + " WHERE oi.order_id=? AND (oi.parent_item_id=0 OR oi.parent_item_id IS NULL)"
                    + " ORDER BY oi.sort_no, oi.item_id", orderId);
        }
        person.put("items", combos);
        // 预览面板与 PDF 同一份总检结论，避免「库里有一份、预览显示暂无」
        // 数据级别=2（仅项目结果）时只给项目结果，结论置空并标记，供前端提示
        boolean resultOnly = dataScope.current().projectResultOnly();
        person.put("conclusion", resultOnly ? "" : conclusionOf(no));
        person.put("conclusionMasked", resultOnly);
        return R.ok(person);
    }

    /** 取总检结论：总检记录优先，缺失时按异常条数兜底。 */
    private String conclusionOf(String no) {
        try {
            Map<String, Object> b = personalReportDataService.build(no);
            return s(b.get("conclusion"));
        } catch (Exception e) {
            log.warn("总检结论读取失败 {}: {}", no, e.getMessage());
            return "";
        }
    }

    /** 扫描识别：按体检号 / HIS 卡号 / 证件号码定位受检人，返回匹配记录与当前发放状态。 */
    @Operation(summary = "扫描定位报告（打印 / 入柜 / 领取通用）")
    @GetMapping("/scan")
    public R<?> scan(@RequestParam String no, @RequestParam(defaultValue = "") String mode) {
        String v = s(no).trim();
        if (v.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "请扫描或输入体检号 / 卡号");
        List<Map<String, Object>> list = rows(personSelect()
                + " FROM pe_person p" + dispatchJoin() + reportJoin()
                + " WHERE IFNULL(p.is_deleted,0)=0 AND (p.pe_no LIKE ? OR IFNULL(p.guide_no,'') LIKE ?"
                + " OR IFNULL(p.id_card_no,'') LIKE ?) ORDER BY p.person_id DESC LIMIT 5",
                "%" + v + "%", "%" + v + "%", "%" + v + "%");
        for (Map<String, Object> m : list) decorate(m);
        return R.ok(Map.of("records", list, "mode", mode, "total", list.size()));
    }

    /** 360 视图：人员信息 + 总检结论 + 项目清单（按科室）+ 照片 / 日志，供前端弹层直接渲染。 */
    @Operation(summary = "360 视图（人员 / 结论 / 项目 / 照片）")
    @GetMapping("/body3d")
    public R<?> body3d(@RequestParam String no) {
        List<Map<String, Object>> ps = rows(personSelect()
                + " FROM pe_person p" + dispatchJoin() + reportJoin()
                + " WHERE p.pe_no=? AND IFNULL(p.is_deleted,0)=0 ORDER BY p.person_id DESC LIMIT 1", no);
        if (ps.isEmpty()) return R.fail(BizCode.PARAM_NOT_FOUND, "未找到体检号：" + no);
        Map<String, Object> person = new LinkedHashMap<>(ps.get(0));
        decorate(person);

        Long personId = person.get("personId") instanceof Number n ? n.longValue() : null;
        List<Map<String, Object>> order = personId == null ? List.of()
                : rows("SELECT order_id AS orderId, IFNULL(package_name,'') AS pkgName,"
                + " DATE_FORMAT(register_time,'%Y-%m-%d') AS registerDate FROM pe_exam_order"
                + " WHERE person_id=? ORDER BY order_id DESC LIMIT 1", personId);
        Long orderId = order.isEmpty() ? null : ((Number) order.get(0).get("orderId")).longValue();

        List<Map<String, Object>> combos = new ArrayList<>();
        if (orderId != null) {
            combos = rows("SELECT oi.source_id AS code, oi.name_snapshot AS name,"
                    + " IFNULL(oi.dept_name_snapshot,'') AS dept, oi.exec_status AS execStatus,"
                    + " IFNULL(oi.final_price,0) AS finalPrice"
                    + " FROM pe_order_item oi WHERE oi.order_id=? AND (oi.parent_item_id=0 OR oi.parent_item_id IS NULL)"
                    + " ORDER BY oi.sort_no, oi.item_id", orderId);
        }
        // 按科室归并，前端直接按科室分组展示
        Map<String, List<Map<String, Object>>> byDept = new LinkedHashMap<>();
        int done = 0;
        for (Map<String, Object> c : combos) {
            int es = i(c.get("execStatus"), 0);
            c.put("st", es == 2 ? "完成" : (es == 1 ? "在检" : "未检"));
            c.put("stTag", es == 2 ? "green" : (es == 1 ? "teal" : "amber"));
            if (es == 2) done++;
            String dept = s(c.get("dept"));
            byDept.computeIfAbsent(dept.isBlank() ? "未分科" : dept, k -> new ArrayList<>()).add(c);
        }
        List<Map<String, Object>> depts = new ArrayList<>();
        byDept.forEach((k, v) -> {
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("dept", k);
            d.put("total", v.size());
            d.put("done", v.stream().filter(x -> "完成".equals(x.get("st"))).count());
            d.put("items", v);
            depts.add(d);
        });

        List<Map<String, Object>> ph = rows("SELECT idcard_photo, site_photo FROM pe_person_photo"
                + " WHERE pe_no=? ORDER BY photo_id DESC LIMIT 1", no);
        boolean hasIdPhoto = !ph.isEmpty() && !s(ph.get(0).get("idcard_photo")).isBlank();
        boolean hasSitePhoto = !ph.isEmpty() && !s(ph.get(0).get("site_photo")).isBlank();

        List<Map<String, Object>> logs = rows("SELECT action, detail, operator,"
                + " DATE_FORMAT(create_time,'%Y-%m-%d %H:%i') AS createTime"
                + " FROM pe_report_log WHERE pe_no=? ORDER BY id DESC LIMIT 6", no);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("person", person);
        out.put("order", order.isEmpty() ? new LinkedHashMap<>() : order.get(0));
        boolean resultOnly = dataScope.current().projectResultOnly();
        out.put("conclusion", resultOnly ? "" : conclusionOf(no));
        out.put("conclusionMasked", resultOnly);
        out.put("depts", depts);
        out.put("comboTotal", combos.size());
        out.put("comboDone", done);
        out.put("hasIdPhoto", hasIdPhoto);
        out.put("hasSitePhoto", hasSitePhoto);
        out.put("logs", logs);
        return R.ok(out);
    }

    /** 360 视图里的证件照 / 现场照：库内存 base64，这里解码成图片字节，前端带鉴权取用。 */
    @Operation(summary = "360 视图照片")
    @GetMapping("/body3d/photo")
    public ResponseEntity<byte[]> body3dPhoto(@RequestParam String no,
                                              @RequestParam(defaultValue = "idcard") String kind) {
        List<Map<String, Object>> ph = rows("SELECT idcard_photo, site_photo FROM pe_person_photo"
                + " WHERE pe_no=? ORDER BY photo_id DESC LIMIT 1", no);
        String raw = ph.isEmpty() ? "" : s("site".equals(kind) ? ph.get(0).get("site_photo") : ph.get(0).get("idcard_photo"));
        if (raw.isBlank()) return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .header("X-Error-Message", "该体检号没有照片").build();
        try {
            int comma = raw.indexOf(',');
            String base64 = raw.startsWith("data:") && comma > 0 ? raw.substring(comma + 1) : raw;
            byte[] bytes = java.util.Base64.getDecoder().decode(base64.replaceAll("\\s", ""));
            MediaType type = raw.startsWith("data:image/png") ? MediaType.IMAGE_PNG
                    : raw.startsWith("data:image/svg") ? MediaType.valueOf("image/svg+xml")
                    : MediaType.IMAGE_JPEG;
            return ResponseEntity.ok().contentType(type).contentLength(bytes.length)
                    .header("Cache-Control", "no-store").body(bytes);
        } catch (Exception e) {
            log.warn("照片解码失败 {}: {}", no, e.getMessage());
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .header("X-Error-Message", "照片数据无法解码").build();
        }
    }

    /** 取最新发放登记（无则按人员建档补一条待发放）。 */
    private Long ensureDispatch(String no) {
        List<Map<String, Object>> ds = rows("SELECT id FROM pe_report_dispatch WHERE pe_no=? ORDER BY id DESC LIMIT 1", no);
        if (!ds.isEmpty()) return ((Number) ds.get(0).get("id")).longValue();
        List<Map<String, Object>> ps = rows("SELECT person_id, name, work_unit, campus_id FROM pe_person"
                + " WHERE pe_no=? AND IFNULL(is_deleted,0)=0 ORDER BY person_id DESC LIMIT 1", no);
        if (ps.isEmpty()) return null;
        Long personId = ((Number) ps.get(0).get("person_id")).longValue();
        String unit = s(ps.get(0).get("work_unit"));
        Object campus = ps.get(0).get("campus_id");
        long id = idSeq.incrementAndGet();
        jdbc.update("INSERT INTO pe_report_dispatch (id, person_id, pe_no, person_name, report_status, source_flag, operator, campus_id)"
                + " VALUES (?,?,?,?,?,?,?,?)", id, personId, no, s(ps.get(0).get("name")),
                S_PENDING, unit.isBlank() ? "1" : "2", operator(), campus);
        return id;
    }

    private String dispatchStatus(Long id) {
        List<Map<String, Object>> rs = rows("SELECT report_status FROM pe_report_dispatch WHERE id=?", id);
        return rs.isEmpty() ? S_PENDING : s(rs.get(0).get("report_status"));
    }

    private int flagOf(Long id, String col) {
        List<Map<String, Object>> rs = rows("SELECT " + col + " f FROM pe_report_dispatch WHERE id=?", id);
        return rs.isEmpty() ? 0 : i(rs.get(0).get("f"), 0);
    }

    private String personName(String no) {
        List<Map<String, Object>> ps = rows("SELECT name FROM pe_person WHERE pe_no=? ORDER BY person_id DESC LIMIT 1", no);
        return ps.isEmpty() ? "" : s(ps.get(0).get("name"));
    }

    private String categoryOf(String no) {
        List<Map<String, Object>> ps = rows("SELECT IFNULL(work_unit,'') u FROM pe_person WHERE pe_no=? ORDER BY person_id DESC LIMIT 1", no);
        return ps.isEmpty() || s(ps.get(0).get("u")).isBlank() ? "个人" : "单位";
    }

    private void writeLog(String no, String action, String detail, String before, String after) {
        jdbc.update("INSERT INTO pe_report_log (pe_no, person_name, category, action, detail, before_status, after_status, operator)"
                + " VALUES (?,?,?,?,?,?,?,?)", no, personName(no), categoryOf(no), action, detail, before, after, operator());
    }

    /** 单条办理结果：现场可据此知道谁办成了、谁没办成、为什么。 */
    private Map<String, Object> opRow(String no, boolean ok, String from, String to, String message) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("no", no);
        r.put("name", personName(no));
        r.put("ok", ok);
        r.put("from", statusText(from));
        r.put("to", ok ? statusText(to) : "");
        r.put("message", message);
        return r;
    }

    /** 状态码 → 中文（未知状态显示「未登记」）。 */
    private String statusText(String st) {
        String[] meta = st == null ? null : STATUS_META.get(st);
        return meta == null ? "未登记" : meta[0];
    }

    /** 批量办理汇总：action + 成功/跳过/总数 + 逐条结果。 */
    private Map<String, Object> opOut(String action, List<Map<String, Object>> results) {
        int ok = 0;
        for (Map<String, Object> r : results) if (Boolean.TRUE.equals(r.get("ok"))) ok++;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("action", action);
        out.put("ok", ok);
        out.put("skipped", results.size() - ok);
        out.put("failed", 0);
        out.put("total", results.size());
        out.put("results", results);
        return out;
    }

    /** 报告是否已出具（exam_report 有该体检号的正式报告才能发放）。 */
    private boolean reportReady(String no) {
        Long c = jdbc.queryForObject("SELECT COUNT(*) FROM exam_report WHERE visit_no=?", Long.class, no);
        return c != null && c > 0;
    }

    /** 批量操作入参解析：体检号列表。 */
    private List<String> parseNos(Map<String, Object> body) {
        List<String> nos = new ArrayList<>();
        if (body.get("nos") instanceof List<?> l) for (Object x : l) {
            String v = s(x).trim();
            if (!v.isEmpty()) nos.add(v);
        }
        return nos;
    }

    /** 批量发放：报告须已出具；封存 / 作废不可发放；逐条回传办理结果。 */
    @Operation(summary = "批量发放报告")
    @PostMapping("/grant")
    @Transactional(rollbackFor = Exception.class)
    public R<?> grant(@RequestBody Map<String, Object> body) {
        List<String> nos = parseNos(body);
        if (nos.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "请先勾选需要发放的报告");
        List<Map<String, Object>> results = new ArrayList<>();
        for (String no : nos) {
            Long id = ensureDispatch(no);
            if (id == null) { results.add(opRow(no, false, null, null, "未找到该体检号的人员档案")); continue; }
            String st = dispatchStatus(id);
            if (S_SEALED.equals(st)) { results.add(opRow(no, false, st, null, "报告已封存，不能发放")); continue; }
            if (S_VOID.equals(st)) { results.add(opRow(no, false, st, null, "报告已作废，不能发放")); continue; }
            if (!reportReady(no)) { results.add(opRow(no, false, st, null, "报告尚未出具（无正式报告），不能发放")); continue; }
            int n = jdbc.update("UPDATE pe_report_dispatch SET report_status=?, grant_time=NOW(), operator=? "
                            + "WHERE id=? AND report_status<>?",
                    S_GRANTED, operator(), id, S_GRANTED);
            if (n <= 0) { results.add(opRow(no, false, st, null, "该报告已发放，重复提交已忽略")); continue; }
            writeLog(no, "发放", "报告发放成功", st, S_GRANTED);
            results.add(opRow(no, true, st, S_GRANTED, "已发放"));
        }
        Map<String, Object> out = opOut("发放", results);
        out.put("granted", out.get("ok"));
        return R.ok(out);
    }

    /** 批量领取：已发放 / 已入柜 → 已领取，登记领取方式；未发放的报告不能领取。 */
    @Operation(summary = "批量领取报告")
    @PostMapping("/claim")
    @Transactional(rollbackFor = Exception.class)
    public R<?> claim(@RequestBody Map<String, Object> body) {
        List<String> nos = parseNos(body);
        String method = s(body.get("method")).trim();
        if (method.isEmpty()) method = "自取";
        if (nos.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "请先勾选需要领取的报告");
        List<Map<String, Object>> results = new ArrayList<>();
        for (String no : nos) {
            Long id = ensureDispatch(no);
            if (id == null) { results.add(opRow(no, false, null, null, "未找到该体检号的人员档案")); continue; }
            String st = dispatchStatus(id);
            if (S_VOID.equals(st)) { results.add(opRow(no, false, st, null, "报告已作废，不能领取")); continue; }
            if (S_SEALED.equals(st)) { results.add(opRow(no, false, st, null, "报告已封存，不能领取")); continue; }
            if (!S_GRANTED.equals(st) && !S_CABINET.equals(st) && !S_CLAIMED.equals(st)) {
                results.add(opRow(no, false, st, null, "报告尚未发放，不能领取")); continue;
            }
            int n = jdbc.update("UPDATE pe_report_dispatch SET report_status=?, claim_time=NOW(), grant_method=?, operator=? "
                            + "WHERE id=? AND report_status<>?",
                    S_CLAIMED, method, operator(), id, S_CLAIMED);
            if (n <= 0) { results.add(opRow(no, false, st, null, "该报告已领取，重复提交已忽略")); continue; }
            writeLog(no, "领取", "报告领取（" + method + "）", st, S_CLAIMED);
            results.add(opRow(no, true, st, S_CLAIMED, "已领取（" + method + "）"));
        }
        Map<String, Object> out = opOut("领取", results);
        out.put("claimed", out.get("ok"));
        return R.ok(out);
    }

    /** 取消领取：已领取 → 已发放，清空领取时间与领取方式。 */
    @Operation(summary = "取消领取")
    @PostMapping("/claim/cancel")
    @Transactional(rollbackFor = Exception.class)
    public R<?> claimCancel(@RequestBody Map<String, Object> body) {
        List<String> nos = parseNos(body);
        if (nos.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "请先勾选需要取消领取的报告");
        List<Map<String, Object>> results = new ArrayList<>();
        for (String no : nos) {
            Long id = ensureDispatch(no);
            if (id == null) { results.add(opRow(no, false, null, null, "未找到该体检号的人员档案")); continue; }
            String st = dispatchStatus(id);
            if (!S_CLAIMED.equals(st)) { results.add(opRow(no, false, st, null, "报告当前不是「已领取」，无需取消")); continue; }
            int n = jdbc.update("UPDATE pe_report_dispatch SET report_status=?, claim_time=NULL, grant_method=NULL, operator=? WHERE id=?",
                    S_GRANTED, operator(), id);
            if (n <= 0) { results.add(opRow(no, false, st, null, "状态更新失败，请重试")); continue; }
            writeLog(no, "取消领取", "取消报告领取", st, S_GRANTED);
            results.add(opRow(no, true, st, S_GRANTED, "已取消领取，回到已发放"));
        }
        Map<String, Object> out = opOut("取消领取", results);
        out.put("cancelled", out.get("ok"));
        return R.ok(out);
    }

    /** 存入报告柜：已发放 / 已领取 → 已入柜，柜位编号必填。 */
    @Operation(summary = "存入报告柜")
    @PostMapping("/cabinet/in")
    @Transactional(rollbackFor = Exception.class)
    public R<?> cabinetIn(@RequestBody Map<String, Object> body) {
        List<String> nos = parseNos(body);
        String cabinet = s(body.get("cabinetNo")).trim();
        if (nos.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "请先勾选需要入柜的报告");
        if (cabinet.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "请填写柜位编号（如 A-03-12）");
        List<Map<String, Object>> results = new ArrayList<>();
        for (String no : nos) {
            Long id = ensureDispatch(no);
            if (id == null) { results.add(opRow(no, false, null, null, "未找到该体检号的人员档案")); continue; }
            String st = dispatchStatus(id);
            if (S_VOID.equals(st)) { results.add(opRow(no, false, st, null, "报告已作废，不能入柜")); continue; }
            if (S_SEALED.equals(st)) { results.add(opRow(no, false, st, null, "报告已封存，不能入柜")); continue; }
            if (!S_GRANTED.equals(st) && !S_CLAIMED.equals(st) && !S_CABINET.equals(st)) {
                results.add(opRow(no, false, st, null, "报告尚未发放，不能入柜")); continue;
            }
            int n = jdbc.update("UPDATE pe_report_dispatch SET report_status=?, cabinet_no=?, cabinet_time=NOW(), operator=? WHERE id=?",
                    S_CABINET, cabinet, operator(), id);
            if (n <= 0) { results.add(opRow(no, false, st, null, "状态更新失败，请重试")); continue; }
            writeLog(no, "入柜", "报告入柜 " + cabinet, st, S_CABINET);
            results.add(opRow(no, true, st, S_CABINET, "已入柜 " + cabinet));
        }
        Map<String, Object> out = opOut("入柜", results);
        out.put("cabinetIn", out.get("ok"));
        out.put("cabinetNo", cabinet);
        return R.ok(out);
    }

    /** 出柜：已入柜 → 已发放，清空柜位。 */
    @Operation(summary = "报告出柜")
    @PostMapping("/cabinet/out")
    @Transactional(rollbackFor = Exception.class)
    public R<?> cabinetOut(@RequestBody Map<String, Object> body) {
        List<String> nos = parseNos(body);
        if (nos.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "请先勾选需要出柜的报告");
        List<Map<String, Object>> results = new ArrayList<>();
        for (String no : nos) {
            Long id = ensureDispatch(no);
            if (id == null) { results.add(opRow(no, false, null, null, "未找到该体检号的人员档案")); continue; }
            String st = dispatchStatus(id);
            if (!S_CABINET.equals(st)) { results.add(opRow(no, false, st, null, "报告当前不在柜中，无需出柜")); continue; }
            int n = jdbc.update("UPDATE pe_report_dispatch SET report_status=?, cabinet_no=NULL, cabinet_time=NULL, operator=? WHERE id=?",
                    S_GRANTED, operator(), id);
            if (n <= 0) { results.add(opRow(no, false, st, null, "状态更新失败，请重试")); continue; }
            writeLog(no, "出柜", "报告出柜", st, S_GRANTED);
            results.add(opRow(no, true, st, S_GRANTED, "已出柜"));
        }
        Map<String, Object> out = opOut("出柜", results);
        out.put("cabinetOut", out.get("ok"));
        return R.ok(out);
    }

    /** 取消发放：回退为待发放，清空领取 / 柜位 / 发放时间。 */
    @Operation(summary = "取消发放")
    @PostMapping("/grant/cancel")
    @Transactional(rollbackFor = Exception.class)
    public R<?> grantCancel(@RequestBody Map<String, Object> body) {
        List<String> nos = parseNos(body);
        if (nos.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "请先勾选需要取消发放的报告");
        List<Map<String, Object>> results = new ArrayList<>();
        for (String no : nos) {
            Long id = ensureDispatch(no);
            if (id == null) { results.add(opRow(no, false, null, null, "未找到该体检号的人员档案")); continue; }
            String st = dispatchStatus(id);
            if (S_PENDING.equals(st)) { results.add(opRow(no, false, st, null, "报告当前就是待发放状态")); continue; }
            if (S_SEALED.equals(st)) { results.add(opRow(no, false, st, null, "报告已封存，不能取消发放")); continue; }
            if (S_VOID.equals(st)) { results.add(opRow(no, false, st, null, "报告已作废，不能取消发放")); continue; }
            int n = jdbc.update("UPDATE pe_report_dispatch SET report_status=?, grant_time=NULL, claim_time=NULL,"
                    + " cabinet_no=NULL, cabinet_time=NULL, grant_method=NULL, operator=? WHERE id=?",
                    S_PENDING, operator(), id);
            if (n <= 0) { results.add(opRow(no, false, st, null, "状态更新失败，请重试")); continue; }
            writeLog(no, "取消发放", "取消报告发放，回退为待发放", st, S_PENDING);
            results.add(opRow(no, true, st, S_PENDING, "已取消发放，回到待发放"));
        }
        Map<String, Object> out = opOut("取消发放", results);
        out.put("cancelled", out.get("ok"));
        return R.ok(out);
    }

    /** 封存：不可再发放 / 领取，记录封存时间。 */
    @Operation(summary = "报告封存")
    @PostMapping("/seal")
    @Transactional(rollbackFor = Exception.class)
    public R<?> seal(@RequestBody Map<String, Object> body) {
        List<String> nos = parseNos(body);
        if (nos.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "请先勾选需要封存的报告");
        List<Map<String, Object>> results = new ArrayList<>();
        for (String no : nos) {
            Long id = ensureDispatch(no);
            if (id == null) { results.add(opRow(no, false, null, null, "未找到该体检号的人员档案")); continue; }
            String st = dispatchStatus(id);
            if (S_SEALED.equals(st)) { results.add(opRow(no, false, st, null, "报告已封存，无需重复封存")); continue; }
            if (S_VOID.equals(st)) { results.add(opRow(no, false, st, null, "报告已作废，不能封存")); continue; }
            int n = jdbc.update("UPDATE pe_report_dispatch SET report_status=?, sealed_flag=1, seal_time=NOW(), operator=? WHERE id=?",
                    S_SEALED, operator(), id);
            if (n <= 0) { results.add(opRow(no, false, st, null, "状态更新失败，请重试")); continue; }
            writeLog(no, "封存", "报告封存", st, S_SEALED);
            results.add(opRow(no, true, st, S_SEALED, "已封存"));
        }
        Map<String, Object> out = opOut("封存", results);
        out.put("sealed", out.get("ok"));
        return R.ok(out);
    }

    /** 审核：记录审核通过；待审核 → 已发放。 */
    @Operation(summary = "报告审核通过")
    @PostMapping("/audit")
    @Transactional(rollbackFor = Exception.class)
    public R<?> audit(@RequestBody Map<String, Object> body) {
        List<String> nos = parseNos(body);
        String remark = s(body.get("remark")).trim();
        if (nos.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "请先勾选需要审核的报告");
        List<Map<String, Object>> results = new ArrayList<>();
        for (String no : nos) {
            Long id = ensureDispatch(no);
            if (id == null) { results.add(opRow(no, false, null, null, "未找到该体检号的人员档案")); continue; }
            String st = dispatchStatus(id);
            if (S_SEALED.equals(st)) { results.add(opRow(no, false, st, null, "报告已封存，不能审核")); continue; }
            if (S_VOID.equals(st)) { results.add(opRow(no, false, st, null, "报告已作废，不能审核")); continue; }
            String next = S_AUDIT.equals(st) ? S_GRANTED : st;
            int n = jdbc.update("UPDATE pe_report_dispatch SET audit_flag=1, audit_time=NOW(), audit_remark=?,"
                    + " report_status=? WHERE id=?", remark.isBlank() ? null : remark, next, id);
            if (n <= 0) { results.add(opRow(no, false, st, null, "审核写入失败，请重试")); continue; }
            writeLog(no, "审核", "报告审核通过" + (remark.isBlank() ? "" : "（" + remark + "）"), st, next);
            results.add(opRow(no, true, st, next, "审核通过" + (remark.isBlank() ? "" : "（" + remark + "）")));
        }
        Map<String, Object> out = opOut("审核", results);
        out.put("audited", out.get("ok"));
        return R.ok(out);
    }

    /** 签字：报告已发放到现场才签收，记录签字时间。 */
    @Operation(summary = "报告签字")
    @PostMapping("/sign")
    @Transactional(rollbackFor = Exception.class)
    public R<?> sign(@RequestBody Map<String, Object> body) {
        List<String> nos = parseNos(body);
        if (nos.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "请先勾选需要签字的报告");
        List<Map<String, Object>> results = new ArrayList<>();
        for (String no : nos) {
            Long id = ensureDispatch(no);
            if (id == null) { results.add(opRow(no, false, null, null, "未找到该体检号的人员档案")); continue; }
            String st = dispatchStatus(id);
            if (flagOf(id, "signed_flag") == 1) { results.add(opRow(no, false, st, st, "报告已签过字")); continue; }
            if (S_VOID.equals(st)) { results.add(opRow(no, false, st, null, "报告已作废，不能签字")); continue; }
            if (!S_GRANTED.equals(st) && !S_CLAIMED.equals(st) && !S_CABINET.equals(st)) {
                results.add(opRow(no, false, st, null, "报告尚未发放到现场，不能签字")); continue;
            }
            int n = jdbc.update("UPDATE pe_report_dispatch SET signed_flag=1, sign_time=NOW(), operator=? WHERE id=?", operator(), id);
            if (n <= 0) { results.add(opRow(no, false, st, null, "签字写入失败，请重试")); continue; }
            writeLog(no, "签字", "报告签收（电子签名）", st, st);
            results.add(opRow(no, true, st, st, "已签字"));
        }
        Map<String, Object> out = opOut("签字", results);
        out.put("signed", out.get("ok"));
        return R.ok(out);
    }

    /** 作废：终态，作废原因必填；封存 / 已作废不可再次作废。 */
    @Operation(summary = "报告作废")
    @PostMapping("/void")
    @Transactional(rollbackFor = Exception.class)
    public R<?> voidReport(@RequestBody Map<String, Object> body) {
        List<String> nos = parseNos(body);
        String reason = s(body.get("reason")).trim();
        if (nos.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "请先勾选需要作废的报告");
        if (reason.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "请填写作废原因");
        List<Map<String, Object>> results = new ArrayList<>();
        for (String no : nos) {
            Long id = ensureDispatch(no);
            if (id == null) { results.add(opRow(no, false, null, null, "未找到该体检号的人员档案")); continue; }
            String st = dispatchStatus(id);
            if (S_SEALED.equals(st)) { results.add(opRow(no, false, st, null, "报告已封存，不能作废")); continue; }
            if (S_VOID.equals(st)) { results.add(opRow(no, false, st, null, "报告已作废，无需重复作废")); continue; }
            int n = jdbc.update("UPDATE pe_report_dispatch SET report_status=?, void_time=NOW(), void_reason=?, operator=? WHERE id=?",
                    S_VOID, reason, operator(), id);
            if (n <= 0) { results.add(opRow(no, false, st, null, "作废写入失败，请重试")); continue; }
            writeLog(no, "作废", "报告作废（" + reason + "）", st, S_VOID);
            results.add(opRow(no, true, st, S_VOID, "已作废：" + reason));
        }
        Map<String, Object> out = opOut("作废", results);
        out.put("voided", out.get("ok"));
        return R.ok(out);
    }

    /**
     * 打印：按体检号装配个人报告 → 渲染榆中版 PDF → 走打印通道，真正出纸。
     *
     * <p>配了打印机（系统参数 print.printer.name）就送打印机出纸；没配或打印机故障则落 PDF
     * 到 print.pdf.dir，并把落盘路径回给前端提示。只有出纸或落盘成功后，才累加 print_count、
     * 记一条操作日志；打印任务流水由 {@code PrintDispatchService#logTask} 落 pe_print_task。</p>
     */
    @Operation(summary = "报告打印（真实出纸 / 无打印机落 PDF）")
    @PostMapping("/print")
    public R<?> print(@RequestBody Map<String, Object> body) {
        List<String> nos = parseNos(body);
        if (nos.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "请先勾选需要打印的报告");
        List<Map<String, Object>> results = new ArrayList<>();
        int ok = 0, failed = 0, pages = 0;
        String lastMode = "", lastPrinter = "";
        for (String no : nos) {
            Long id = ensureDispatch(no);
            if (id == null) {
                failed++;
                results.add(printFail(no, "未找到该体检号的报告发放记录"));
                continue;
            }
            String st = dispatchStatus(id);
            if (S_VOID.equals(st) || S_SEALED.equals(st)) {
                failed++;
                results.add(printFail(no, "报告已作废或已封存，不能打印"));
                continue;
            }
            Map<String, Object> payload;
            try {
                payload = reportPrintBody(no);
            } catch (Exception e) {
                log.warn("报告打印装配失败 {}: {}", no, e.getMessage());
                failed++;
                results.add(printFail(no, "报告数据装配失败：" + e.getMessage()));
                continue;
            }
            Map<String, Object> res;
            try {
                res = printDispatchService.dispatch(payload);
            } catch (Exception e) {
                log.warn("报告打印失败 {}: {}", no, e.getMessage());
                failed++;
                results.add(printFail(no, "打印失败：" + e.getMessage()));
                continue;
            }
            int count = flagOf(id, "print_count") + 1;
            jdbc.update("UPDATE pe_report_dispatch SET print_count=? WHERE id=?", count, id);
            String mode = s(res.get("mode"));
            int p = res.get("pages") instanceof Number ? ((Number) res.get("pages")).intValue() : 0;
            writeLog(no, "打印", "报告打印（第 " + count + " 次）"
                    + ("PRINTER".equals(mode) ? "，出纸 " + p + " 页" : "，生成 PDF"), st, st);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("no", no);
            row.putAll(res);
            results.add(row);
            ok++;
            pages += p;
            lastMode = mode;
            if (!s(res.get("printer")).isEmpty()) lastPrinter = s(res.get("printer"));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("printed", ok);
        out.put("failed", failed);
        out.put("total", nos.size());
        out.put("mode", lastMode);
        out.put("printer", lastPrinter);
        out.put("pages", pages);
        out.put("results", results);
        return R.ok(out);
    }

    /** 组装个人报告打印载荷：人员信息 + 榆中版装配结果，交给打印通道渲染。 */
    private Map<String, Object> reportPrintBody(String no) {
        List<Map<String, Object>> ps = rows("SELECT p.pe_no AS no, p.name,"
                + " CASE p.sex_flag WHEN '2' THEN '女' ELSE '男' END AS sex, p.age,"
                + " IFNULL(p.work_unit,'') AS unit, DATE_FORMAT(p.exam_date,'%Y-%m-%d') AS examDate,"
                + " p.person_id FROM pe_person p WHERE p.pe_no=? AND IFNULL(p.is_deleted,0)=0"
                + " ORDER BY p.person_id DESC LIMIT 1", no);
        Map<String, Object> p = ps.isEmpty() ? Map.of() : ps.get(0);
        Map<String, Object> payload;
        try {
            payload = personalReportDataService.build(no);
        } catch (Exception e) {
            payload = new HashMap<>();
            payload.put("visitNo", no);
        }
        payload.put("type", "REPORT");
        payload.put("visitNo", no);
        if (s(payload.get("name")).isEmpty()) payload.put("name", s(p.get("name")));
        if (s(payload.get("sexText")).isEmpty()) payload.put("sexText", s(p.get("sex")));
        if (s(payload.get("age")).isEmpty()) payload.put("age", s(p.get("age")));
        if (s(payload.get("examDate")).isEmpty()) payload.put("examDate", s(p.get("examDate")));
        if (s(payload.get("companyName")).isEmpty()) payload.put("companyName", s(p.get("unit")));
        payload.put("personName", s(payload.get("name")));
        payload.put("person", Map.of("name", s(payload.get("name")), "visitNo", no));
        payload.put("fileName", "体检报告_" + s(payload.get("name")) + "_" + no);
        return payload;
    }

    private Map<String, Object> printFail(String no, String message) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("no", no);
        row.put("mode", "FAILED");
        row.put("message", message);
        return row;
    }

    /** 报告 PDF：默认按附件下载；inline=true 时直接内联返回，供「预览」按钮在页面内嵌预览。 */
    @Operation(summary = "下载/预览报告 PDF")
    @GetMapping("/pdf")
    public ResponseEntity<byte[]> pdf(@RequestParam String no,
                                      @RequestParam(defaultValue = "false") boolean inline) {
        List<Map<String, Object>> ps = rows("SELECT p.pe_no AS no, p.name,"
                + " CASE p.sex_flag WHEN '2' THEN '女' ELSE '男' END AS sex, p.age,"
                + " IFNULL(p.work_unit,'') AS unit, DATE_FORMAT(p.exam_date,'%Y-%m-%d') AS examDate,"
                + " p.person_id FROM pe_person p WHERE p.pe_no=? AND IFNULL(p.is_deleted,0)=0 ORDER BY p.person_id DESC LIMIT 1", no);
        if (ps.isEmpty()) return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .header("X-Error-Message", "未找到体检号：" + no).build();
        Map<String, Object> p = ps.get(0);
        Map<String, Object> body;
        try {
            // 结果表 / 汇总 / 建议 / 结论 / 人员照片统一由装配器按榆中版式整理
            body = personalReportDataService.build(no);
        } catch (Exception e) {
            log.warn("报告数据装配失败 {}，退回基础信息: {}", no, e.getMessage());
            body = new HashMap<>();
            body.put("visitNo", s(p.get("no")));
            body.put("name", s(p.get("name")));
            body.put("sexText", s(p.get("sex")));
            body.put("age", s(p.get("age")));
            body.put("examDate", s(p.get("examDate")));
            body.put("companyName", s(p.get("unit")));
        }
        body.put("type", "PERSONAL_REPORT_YZ");
        if (s(body.get("visitNo")).isEmpty()) body.put("visitNo", s(p.get("no")));
        if (s(body.get("name")).isEmpty()) body.put("name", s(p.get("name")));
        if (s(body.get("sexText")).isEmpty()) body.put("sexText", s(p.get("sex")));
        if (s(body.get("examDate")).isEmpty()) body.put("examDate", s(p.get("examDate")));
        try {
            byte[] pdf = pdfTemplateService.render("个人报告-榆中版", body);
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_PDF);
            headers.setContentLength(pdf.length);
            String fileName = "体检报告_" + s(p.get("name")) + "_" + s(p.get("no")) + ".pdf";
            ContentDisposition disposition = inline
                    ? ContentDisposition.inline().filename(fileName, StandardCharsets.UTF_8).build()
                    : ContentDisposition.attachment().filename(fileName, StandardCharsets.UTF_8).build();
            headers.setContentDisposition(disposition);
            headers.add("X-Content-Type-Options", "nosniff");
            headers.add("Cache-Control", "no-store");
            return new ResponseEntity<>(pdf, headers, HttpStatus.OK);
        } catch (Exception e) {
            log.warn("报告 PDF 生成失败 {}: {}", no, e.getMessage());
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .header("X-Error-Message", safeHeader(e.getMessage())).build();
        }
    }

    /** 导出台账 CSV（带 BOM，跟随当前检索条件）。 */
    @Operation(summary = "导出发放报告台账 CSV")
    @GetMapping("/export.csv")
    public void export(HttpServletResponse resp,
                      @RequestParam(defaultValue = "") String keyword,
                      @RequestParam(defaultValue = "") String name,
                      @RequestParam(defaultValue = "") String phone,
                      @RequestParam(defaultValue = "") String tjno,
                      @RequestParam(defaultValue = "") String tjnoFrom,
                      @RequestParam(defaultValue = "") String tjnoTo,
                      @RequestParam(defaultValue = "") String idno,
                      @RequestParam(defaultValue = "") String his,
                      @RequestParam(defaultValue = "") String idType,
                      @RequestParam(defaultValue = "") String sex,
                      @RequestParam(defaultValue = "") String unit,
                      @RequestParam(defaultValue = "") String type,
                      @RequestParam(defaultValue = "") String method,
                      @RequestParam(defaultValue = "") String status,
                      @RequestParam(defaultValue = "") String dateType,
                      @RequestParam(defaultValue = "") String dateFrom,
                      @RequestParam(defaultValue = "") String dateTo) throws java.io.IOException {
        Map<String, Object> q = new HashMap<>();
        q.put("keyword", keyword); q.put("name", name); q.put("phone", phone); q.put("tjno", tjno);
        q.put("tjnoFrom", tjnoFrom); q.put("tjnoTo", tjnoTo); q.put("idno", idno); q.put("his", his);
        q.put("idType", idType); q.put("sex", sex); q.put("unit", unit); q.put("type", type);
        q.put("method", method); q.put("status", status); q.put("dateType", dateType);
        q.put("dateFrom", dateFrom); q.put("dateTo", dateTo);
        StringBuilder where = new StringBuilder();
        List<Object> args = new ArrayList<>();
        applyWhere(where, args, q);
        List<Map<String, Object>> list = rows(
                "SELECT p.pe_no AS no, p.name, CASE p.sex_flag WHEN '2' THEN '女' ELSE '男' END AS sex, p.age,"
                + " IFNULL(p.phone,'') AS phone, IFNULL(p.work_unit,'') AS unit, DATE_FORMAT(p.exam_date,'%Y-%m-%d') AS examDate,"
                + " COALESCE(er.report_no, gr.report_no) AS reportNo,"
                + " IFNULL(d.report_status,'1') AS status, IFNULL(d.grant_method,'') AS method,"
                + " IFNULL(d.cabinet_no,'') AS cabinetNo, IFNULL(d.print_count,0) AS printCount"
                + " FROM pe_person p" + dispatchJoin() + reportJoin() + where + " ORDER BY p.person_id DESC", args.toArray());

        resp.setContentType("text/csv;charset=UTF-8");
        resp.setHeader("Content-Disposition", "attachment; filename=report-dispatch.csv");
        StringBuilder sb = new StringBuilder("\uFEFF体检号,姓名,性别,年龄,联系电话,单位名称,报告编号,体检日期,报告状态,领取方式,柜位,打印次数\n");
        for (Map<String, Object> m : list) {
            String[] meta = STATUS_META.getOrDefault(s(m.get("status")), STATUS_META.get(S_PENDING));
            sb.append(String.join(",", csv(s(m.get("no"))), csv(s(m.get("name"))), csv(s(m.get("sex"))),
                    csv(s(m.get("age"))), csv(s(m.get("phone"))), csv(s(m.get("unit"))), csv(s(m.get("reportNo"))),
                    csv(s(m.get("examDate"))), csv(meta[0]), csv(s(m.get("method"))), csv(s(m.get("cabinetNo"))),
                    s(m.get("printCount")))).append('\n');
        }
        resp.getWriter().write(sb.toString());
    }

    /** 历年报告：按体检号汇总历史报告记录。 */
    @Operation(summary = "历年报告")
    @GetMapping("/history")
    public R<?> history(@RequestParam String no) {
        List<Map<String, Object>> list = rows("SELECT er.id, er.visit_no AS no, er.report_no AS reportNo,"
                + " er.report_status AS status, DATE_FORMAT(er.publish_time,'%Y-%m-%d') AS published,"
                + " DATE_FORMAT(er.created_at,'%Y-%m-%d') AS created"
                + " FROM exam_report er WHERE er.visit_no=? ORDER BY er.id DESC", no);
        return R.ok(Map.of("records", list, "placeholder", list.isEmpty()));
    }

    private static String csv(String v) { return "\"" + v.replace("\"", "\"\"") + "\""; }
    private static String safeHeader(String v) {
        String s = v == null ? "PDF 生成失败" : v;
        return s.replaceAll("[\\r\\n]+", " ").substring(0, Math.min(180, s.length()));
    }
}
