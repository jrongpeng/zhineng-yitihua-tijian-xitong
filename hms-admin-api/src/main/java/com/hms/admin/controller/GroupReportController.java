package com.hms.admin.controller;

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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.*;

/**
 * 健康团体报告（单位团体体检报告）页面的后端能力。
 *
 * <p>数据只读取既有业务表，不复制业务数据：</p>
 * <ul>
 *   <li>单位档案：organization_archives（编码 / 名称 / 地区 / 行业 / 地址 / 联系人 / 客户经理）</li>
 *   <li>单位合同：grp_contract + grp_contract_package（合同号 / 名称 / 起止 / 套餐）</li>
 *   <li>人员信息：pe_person（体检号 pe_no / 姓名 / 性别 sex_flag 1男 2女 / 年龄 / 电话 / 单位 unit_id）</li>
 *   <li>体检人员项目：pe_exam_order（status=2 已检）+ pe_order_item（parent_item_id=0 一级组合项目）</li>
 *   <li>人员报告：exam_report（visit_no = pe_no，report_status 2已生成 3已发布）</li>
 *   <li>人员诊断：general_check_diagnosis（visit_no = pe_no，report_flag=1 计入报告）</li>
 * </ul>
 *
 * <p>统计口径：应检人数 = 单位在册人员；实际参检 = 存在已检登记单的人员；
 * 参检率 = 实检 ÷ 应检；诊断例数 = 诊断按人去重计数，占比 = 例数 ÷ 实检人数；
 * 榜单同时给出「总前十 / 男前十 / 女前十」，疾病分类按诊断所属科室归集、一人一类计 1 例。</p>
 *
 * <p>新增表（sql/group-report-upgrade.sql，幂等）：pe_group_report / pe_group_report_advice /
 * pe_group_report_exclude / pe_group_report_class，只保存报告成品与人工加工内容。</p>
 *
 * @author hms
 */
@RestController
@RequestMapping("/admin/v2/group-report")
@Tag(name = "健康团体报告", description = "单位团体报告：列表、七节明细、诊断三榜单、建议、生成与打印模板")
public class GroupReportController {

    private static final Logger log = LoggerFactory.getLogger(GroupReportController.class);

    /** 诊断排行默认/展开条数。 */
    private static final int TOP_DEFAULT = 10;
    private static final int TOP_EXPAND = 20;

    private final JdbcTemplate jdbc;

    public GroupReportController(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    /** 启动时自举报告表（失败不阻断启动，可手工执行 SQL）。 */
    @PostConstruct
    public void bootstrap() {
        try {
            String text = new String(new ClassPathResource("group-report-upgrade.sql")
                    .getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            List<String> stmts = Arrays.stream(text.split(";"))
                    .map(x -> x.replaceAll("(?m)^\\s*--.*$", "").trim())
                    .filter(x -> !x.isEmpty()).toList();
            int ok = 0;
            for (String stmt : stmts) {
                try { jdbc.execute(stmt); ok++; } catch (Exception e) { log.warn("[GR-DDL] 跳过: {}", e.getMessage()); }
            }
            log.info("[GR-DDL] 团体报告表结构就绪，执行 {}/{} 条语句", ok, stmts.size());
        } catch (Exception e) {
            log.warn("[GR-DDL] 自举失败（可手动执行 sql/group-report-upgrade.sql）: {}", e.getMessage());
        }
    }

    /* ==================================================================== 基础工具 */

    private List<Map<String, Object>> rows(String sql, Object... args) {
        try { return jdbc.queryForList(sql, args); } catch (Exception e) { log.warn("SQL 失败: {}", e.getMessage()); return new ArrayList<>(); }
    }
    private Map<String, Object> row1(String sql, Object... args) {
        List<Map<String, Object>> rs = rows(sql, args);
        return rs.isEmpty() ? new LinkedHashMap<>() : new LinkedHashMap<>(rs.get(0));
    }
    /**
     * 取 long：兼容 Jackson 把 Long 序列化成字符串（大 ID 超过 JS 安全整数）后前端回传的情况。
     */
    private long l(Object o) {
        if (o == null) return 0L;
        if (o instanceof Number n) return n.longValue();
        String v = String.valueOf(o).trim();
        if (v.isEmpty()) return 0L;
        try { return new BigDecimal(v).longValue(); } catch (Exception e) { return 0L; }
    }
    private int i(Object o, int d) {
        if (o == null) return d;
        if (o instanceof Number n) return n.intValue();
        String v = String.valueOf(o).trim();
        if (v.isEmpty()) return d;
        try { return new BigDecimal(v).intValue(); } catch (Exception e) { return d; }
    }
    private static String s(Object o) { return o == null ? "" : String.valueOf(o); }
    private BigDecimal bd(Object o) {
        if (o == null) return BigDecimal.ZERO;
        try { return new BigDecimal(String.valueOf(o)); } catch (Exception e) { return BigDecimal.ZERO; }
    }
    /** 百分比（保留 2 位）。 */
    private BigDecimal pct(Object a, Object b) {
        BigDecimal bb = bd(b);
        if (bb.signum() == 0) return BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        return bd(a).multiply(BigDecimal.valueOf(100)).divide(bb, 2, RoundingMode.HALF_UP);
    }
    private String operator() {
        LoginUser u = LoginUserContext.get();
        return u == null || u.getUsername() == null ? "系统" : u.getUsername();
    }
    private String today() { return new SimpleDateFormat("yyyy-MM-dd").format(new Date()); }
    private int thisYear() { return Calendar.getInstance().get(Calendar.YEAR); }

    /** 单位在册人员 4 项基础统计（应检 / 实检 / 男 / 女）。 */
    private Map<String, Object> unitKpi(long unitId) {
        Map<String, Object> m = row1("SELECT COUNT(*) AS total,"
                + " IFNULL(SUM(CASE WHEN g.examined=1 THEN 1 ELSE 0 END),0) AS actual,"
                + " IFNULL(SUM(CASE WHEN g.examined=1 AND p.sex_flag='1' THEN 1 ELSE 0 END),0) AS male,"
                + " IFNULL(SUM(CASE WHEN g.examined=1 AND p.sex_flag='2' THEN 1 ELSE 0 END),0) AS female"
                + " FROM pe_person p"
                + " LEFT JOIN (SELECT person_id, MAX(CASE WHEN status='2' THEN 1 ELSE 0 END) examined"
                + "   FROM pe_exam_order GROUP BY person_id) g ON g.person_id=p.person_id"
                + " WHERE p.unit_id=? AND IFNULL(p.is_deleted,0)=0", unitId);
        int total = i(m.get("total"), 0), actual = i(m.get("actual"), 0);
        Map<String, Object> k = new LinkedHashMap<>();
        k.put("total", total);
        k.put("actual", actual);
        k.put("uncheck", Math.max(0, total - actual));
        k.put("male", i(m.get("male"), 0));
        k.put("female", i(m.get("female"), 0));
        k.put("rate", pct(actual, total));
        k.put("items", i(itemCount(unitId), 0));
        return k;
    }

    /** 已检人员涉及的实际检查项目数（item_type=2 明细去重）。 */
    private Object itemCount(long unitId) {
        Map<String, Object> m = row1("SELECT COUNT(DISTINCT oi.name_snapshot) AS items"
                + " FROM pe_person p"
                + " JOIN pe_exam_order e ON e.person_id=p.person_id AND e.status='2'"
                + " JOIN pe_order_item oi ON oi.order_id=e.order_id AND oi.item_type='2'"
                + " WHERE p.unit_id=? AND IFNULL(p.is_deleted,0)=0", unitId);
        return m.get("items") == null ? 0 : m.get("items");
    }

    /** 单位当前合同（未指定时取最近一份）。 */
    private Map<String, Object> contractOf(long unitId, long contractId) {
        if (contractId > 0) {
            return row1("SELECT c.id AS contractId, c.contract_no AS contractNo, c.contract_name AS contractName,"
                    + " DATE_FORMAT(c.start_date,'%Y-%m-%d') AS periodStart, DATE_FORMAT(c.end_date,'%Y-%m-%d') AS periodEnd,"
                    + " c.status, IFNULL(c.contract_amount,0) AS amount, IFNULL(c.exam_type,'') AS examType"
                    + " FROM grp_contract c WHERE c.id=? AND c.is_deleted=0", contractId);
        }
        return row1("SELECT c.id AS contractId, c.contract_no AS contractNo, c.contract_name AS contractName,"
                + " DATE_FORMAT(c.start_date,'%Y-%m-%d') AS periodStart, DATE_FORMAT(c.end_date,'%Y-%m-%d') AS periodEnd,"
                + " c.status, IFNULL(c.contract_amount,0) AS amount, IFNULL(c.exam_type,'') AS examType"
                + " FROM grp_contract c WHERE c.company_id=? AND c.is_deleted=0"
                + " ORDER BY c.start_date DESC, c.id DESC LIMIT 1", unitId);
    }

    /** 合同套餐名串。 */
    private String packagesOf(long contractId) {
        if (contractId <= 0) return "";
        List<Map<String, Object>> rs = rows("SELECT DISTINCT package_name FROM grp_contract_package"
                + " WHERE contract_id=? AND is_deleted=0 AND IFNULL(package_name,'')<>'' ORDER BY package_name", contractId);
        List<String> names = new ArrayList<>();
        for (Map<String, Object> r : rs) names.add(s(r.get("package_name")));
        return String.join("、", names);
    }

    /* ==================================================================== 1. 报告列表 */

    @Operation(summary = "团体报告列表（单位 + 合同维度，含参检概览与是否已生成）")
    @GetMapping("/list")
    public R<?> list(@RequestParam(defaultValue = "") String keyword,
                     @RequestParam(defaultValue = "1") int current,
                     @RequestParam(defaultValue = "50") int size) {
        StringBuilder where = new StringBuilder(" WHERE a.hide_flag=0");
        List<Object> args = new ArrayList<>();
        if (!keyword.isBlank()) {
            where.append(" AND (a.name LIKE ? OR IFNULL(a.organization_code,'') LIKE ? OR IFNULL(a.contact_name,'') LIKE ?)");
            String like = "%" + keyword.trim() + "%";
            args.add(like); args.add(like); args.add(like);
        }
        String base = "SELECT a.organization_archives_id AS unitId, a.name AS unitName,"
                + " IFNULL(a.organization_code,'') AS code, IFNULL(a.area,'') AS area,"
                + " IFNULL(a.industry_category,'') AS industry, IFNULL(a.address,'') AS address,"
                + " IFNULL(a.contact_name,'') AS contactName, IFNULL(a.contact_phone,'') AS contactPhone,"
                + " IFNULL(a.customer_manager,'') AS manager,"
                + " c.id AS contractId, IFNULL(c.contract_no,'') AS contractNo, IFNULL(c.contract_name,'') AS contractName,"
                + " DATE_FORMAT(c.start_date,'%Y-%m-%d') AS periodStart, DATE_FORMAT(c.end_date,'%Y-%m-%d') AS periodEnd,"
                + " IFNULL(k.total,0) AS total, IFNULL(k.actual,0) AS actual,"
                + " IFNULL(k.male,0) AS male, IFNULL(k.female,0) AS female,"
                + " IFNULL(it.items,0) AS items,"
                + " r.report_id AS reportId, IFNULL(r.report_no,'') AS reportNo,"
                + " DATE_FORMAT(r.created_at,'%Y-%m-%d') AS generatedAt, IFNULL(r.creator,'') AS creator,"
                + " IFNULL(r.status,0) AS reportStatus"
                + " FROM organization_archives a"
                + " LEFT JOIN grp_contract c ON c.id=(SELECT MAX(x.id) FROM grp_contract x"
                + "   WHERE x.company_id=a.organization_archives_id AND x.is_deleted=0)"
                + " LEFT JOIN (SELECT p.unit_id AS unit_id, COUNT(*) AS total,"
                + "     SUM(CASE WHEN g.examined=1 THEN 1 ELSE 0 END) AS actual,"
                + "     SUM(CASE WHEN g.examined=1 AND p.sex_flag='1' THEN 1 ELSE 0 END) AS male,"
                + "     SUM(CASE WHEN g.examined=1 AND p.sex_flag='2' THEN 1 ELSE 0 END) AS female"
                + "   FROM pe_person p LEFT JOIN (SELECT person_id, MAX(CASE WHEN status='2' THEN 1 ELSE 0 END) examined"
                + "     FROM pe_exam_order GROUP BY person_id) g ON g.person_id=p.person_id"
                + "   WHERE IFNULL(p.is_deleted,0)=0 AND p.unit_id IS NOT NULL GROUP BY p.unit_id) k"
                + "   ON k.unit_id=a.organization_archives_id"
                + " LEFT JOIN (SELECT p.unit_id AS unit_id, COUNT(DISTINCT oi.name_snapshot) AS items"
                + "   FROM pe_person p"
                + "   JOIN pe_exam_order e ON e.person_id=p.person_id AND e.status='2'"
                + "   JOIN pe_order_item oi ON oi.order_id=e.order_id AND oi.item_type='2'"
                + "   WHERE IFNULL(p.is_deleted,0)=0 GROUP BY p.unit_id) it ON it.unit_id=a.organization_archives_id"
                + " LEFT JOIN pe_group_report r ON r.report_id=(SELECT MAX(y.report_id) FROM pe_group_report y"
                + "   WHERE y.unit_id=a.organization_archives_id)"
                + where;

        Long total = 0L;
        try { total = jdbc.queryForObject("SELECT COUNT(*) FROM organization_archives a" + where, Long.class, args.toArray()); }
        catch (Exception e) { log.warn("统计团体报告列表失败: {}", e.getMessage()); }

        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(Math.max(0, (current - 1) * size));
        pageArgs.add(Math.min(300, Math.max(1, size)));
        List<Map<String, Object>> records = rows(base + " ORDER BY a.organization_archives_id DESC LIMIT ?,?", pageArgs.toArray());

        for (Map<String, Object> m : records) {
            int t = i(m.get("total"), 0), a = i(m.get("actual"), 0);
            m.put("total", t);
            m.put("actual", a);
            m.put("male", i(m.get("male"), 0));
            m.put("female", i(m.get("female"), 0));
            m.put("items", i(m.get("items"), 0));
            m.put("uncheck", Math.max(0, t - a));
            m.put("rate", pct(a, t));
            m.put("contractId", String.valueOf(l(m.get("contractId"))));
            m.put("reportId", String.valueOf(l(m.get("reportId"))));
            m.put("generated", l(m.get("reportId")) > 0);
        }
        return R.ok(Map.of("records", records, "total", total == null ? 0 : total, "current", current, "size", size));
    }

    /* ==================================================================== 2. 报告明细 */

    @Operation(summary = "团体报告明细（七节：概况 / 人员 / 诊断三榜单 / 疾病分类 / 建议 / 往期对比 / 签署）")
    @GetMapping("/detail")
    public R<?> detail(@RequestParam long unitId,
                       @RequestParam(defaultValue = "0") long contractId,
                       @RequestParam(defaultValue = "0") int baseYear) {
        Map<String, Object> unit = row1("SELECT a.organization_archives_id AS unitId, a.name AS unitName,"
                + " IFNULL(a.organization_code,'') AS code, IFNULL(a.area,'') AS area,"
                + " IFNULL(a.industry_category,'') AS industry, IFNULL(a.address,'') AS address,"
                + " IFNULL(a.contact_name,'') AS contactName, IFNULL(a.contact_phone,'') AS contactPhone,"
                + " IFNULL(a.customer_manager,'') AS manager, IFNULL(a.credit_code,'') AS creditCode,"
                + " DATE_FORMAT(a.create_time,'%Y-%m-%d') AS created"
                + " FROM organization_archives a WHERE a.organization_archives_id=?", unitId);
        if (unit.isEmpty()) return R.fail(BizCode.PARAM_NOT_FOUND, "未找到单位档案：" + unitId);

        Map<String, Object> contract = contractOf(unitId, contractId);
        long cid = l(contract.get("contractId"));

        Map<String, Object> kpi = unitKpi(unitId);

        /* ---- 人员 ---- */
        List<Map<String, Object>> personRows = rows("SELECT p.pe_no AS no, p.name,"
                + " CASE p.sex_flag WHEN '2' THEN '女' ELSE '男' END AS sex, p.age, IFNULL(p.phone,'') AS phone,"
                + " IFNULL(p.dept_name,'') AS dept, DATE_FORMAT(p.register_date,'%Y-%m-%d') AS registerDate,"
                + " IFNULL(e.package_name,'') AS pkg, IFNULL(e.status,'') AS orderStatus,"
                + " IFNULL(g.general_status,0) AS generalStatus,"
                + " IFNULL(r.report_no,'') AS reportNo, IFNULL(r.report_status,0) AS reportStatus"
                + " FROM pe_person p"
                + " LEFT JOIN pe_exam_order e ON e.order_id=(SELECT MAX(x.order_id) FROM pe_exam_order x WHERE x.person_id=p.person_id)"
                + " LEFT JOIN general_check_record g ON g.visit_no=p.pe_no"
                + " LEFT JOIN exam_report r ON r.id=(SELECT MAX(z.id) FROM exam_report z WHERE z.visit_no=p.pe_no)"
                + " WHERE p.unit_id=? AND IFNULL(p.is_deleted,0)=0"
                + " ORDER BY CASE WHEN IFNULL(e.status,'')='2' THEN 0 ELSE 1 END, p.person_id LIMIT 300", unitId);

        Map<String, String> summary = new LinkedHashMap<>();
        List<Map<String, Object>> diagByVisit = rows("SELECT d.visit_no AS visitNo,"
                + " GROUP_CONCAT(d.diag_name ORDER BY d.star DESC, d.sort_no SEPARATOR '、') AS names"
                + " FROM general_check_diagnosis d JOIN pe_person p ON p.pe_no=d.visit_no AND p.unit_id=?"
                + " WHERE IFNULL(d.report_flag,1)=1 AND IFNULL(p.is_deleted,0)=0 GROUP BY d.visit_no", unitId);
        for (Map<String, Object> d : diagByVisit) summary.put(s(d.get("visitNo")), s(d.get("names")));

        int shown = 0;
        List<Map<String, Object>> persons = new ArrayList<>();
        for (Map<String, Object> p : personRows) {
            String no = s(p.get("no"));
            int gs = i(p.get("generalStatus"), 0);
            String orderStatus = s(p.get("orderStatus"));
            // 与 KPI 口径保持一致：以「已检登记单」为准，总检状态只细分已检人员的阶段
            boolean examined = "2".equals(orderStatus);
            String st = !examined ? "未检" : (gs == 30 ? "总检完成" : (gs == 20 ? "待总审" : "已检"));
            p.put("status", st);
            p.put("examined", examined);
            String ns = summary.getOrDefault(no, "");
            String brief = "";
            if (!ns.isEmpty()) {
                String[] arr = ns.split("、");
                brief = String.join("、", Arrays.copyOfRange(arr, 0, Math.min(2, arr.length)));
            }
            p.put("summary", brief);
            p.put("positive", !brief.isEmpty());
            persons.add(p);
            if ("2".equals(orderStatus) || gs > 0) shown++;
        }

        /* ---- 诊断排行（总 / 男 / 女 三榜单） ---- */
        List<Map<String, Object>> rankSql = rows("SELECT d.diag_name AS name, IFNULL(MAX(d.dept_name),'') AS dept,"
                + " COUNT(DISTINCT d.visit_no) AS cnt,"
                + " COUNT(DISTINCT CASE WHEN p.sex_flag='1' THEN d.visit_no END) AS male,"
                + " COUNT(DISTINCT CASE WHEN p.sex_flag='2' THEN d.visit_no END) AS female"
                + " FROM general_check_diagnosis d"
                + " JOIN pe_person p ON p.pe_no=d.visit_no AND p.unit_id=? AND IFNULL(p.is_deleted,0)=0"
                + " WHERE IFNULL(d.report_flag,1)=1 GROUP BY d.diag_name", unitId);
        Set<String> excluded = new HashSet<>();
        for (Map<String, Object> e : rows("SELECT diag_name FROM pe_group_report_exclude WHERE unit_id=? AND contract_id=?", unitId, cid))
            excluded.add(s(e.get("diag_name")));

        int actual = i(kpi.get("actual"), 0);
        List<Map<String, Object>> ranks = new ArrayList<>();
        for (Map<String, Object> r : rankSql) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("name", s(r.get("name")));
            m.put("dept", s(r.get("dept")));
            m.put("cnt", i(r.get("cnt"), 0));
            m.put("male", i(r.get("male"), 0));
            m.put("female", i(r.get("female"), 0));
            m.put("rate", pct(r.get("cnt"), actual));
            m.put("excluded", excluded.contains(s(r.get("name"))));
            ranks.add(m);
        }
        Comparator<Map<String, Object>> byCnt = Comparator
                .comparing((Map<String, Object> m) -> i(m.get("cnt"), 0)).reversed()
                .thenComparing(m -> i(m.get("male"), 0), Comparator.reverseOrder())
                .thenComparing(m -> s(m.get("name")));
        Comparator<Map<String, Object>> byMale = Comparator
                .comparing((Map<String, Object> m) -> i(m.get("male"), 0)).reversed()
                .thenComparing(m -> i(m.get("cnt"), 0), Comparator.reverseOrder())
                .thenComparing(m -> s(m.get("name")));
        Comparator<Map<String, Object>> byFemale = Comparator
                .comparing((Map<String, Object> m) -> i(m.get("female"), 0)).reversed()
                .thenComparing(m -> i(m.get("cnt"), 0), Comparator.reverseOrder())
                .thenComparing(m -> s(m.get("name")));

        List<Map<String, Object>> active = new ArrayList<>();
        for (Map<String, Object> m : ranks) if (!Boolean.TRUE.equals(m.get("excluded"))) active.add(m);

        List<Map<String, Object>> byAll = new ArrayList<>(active);
        byAll.sort(byCnt);
        List<Map<String, Object>> byM = new ArrayList<>(active);
        byM.removeIf(m -> i(m.get("male"), 0) <= 0);
        byM.sort(byMale);
        List<Map<String, Object>> byF = new ArrayList<>(active);
        byF.removeIf(m -> i(m.get("female"), 0) <= 0);
        byF.sort(byFemale);

        Map<String, Object> rankBlock = new LinkedHashMap<>();
        rankBlock.put("all", byAll);
        rankBlock.put("male", byM);
        rankBlock.put("female", byF);
        rankBlock.put("topDefault", TOP_DEFAULT);
        rankBlock.put("topExpand", TOP_EXPAND);
        rankBlock.put("diagKinds", active.size());
        rankBlock.put("excludedCount", excluded.size());
        rankBlock.put("excludedNames", new ArrayList<>(excluded));

        /* ---- 疾病分类（按诊断所属科室，一人一类计 1 例） ---- */
        List<Map<String, Object>> classRows = rows("SELECT IFNULL(NULLIF(MAX(d.dept_name),''),'其他') AS name,"
                + " COUNT(DISTINCT d.visit_no) AS total,"
                + " COUNT(DISTINCT CASE WHEN p.sex_flag='1' THEN d.visit_no END) AS male,"
                + " COUNT(DISTINCT CASE WHEN p.sex_flag='2' THEN d.visit_no END) AS female"
                + " FROM general_check_diagnosis d"
                + " JOIN pe_person p ON p.pe_no=d.visit_no AND p.unit_id=? AND IFNULL(p.is_deleted,0)=0"
                + " WHERE IFNULL(d.report_flag,1)=1"
                + " GROUP BY IFNULL(NULLIF(d.dept_name,''),'其他') ORDER BY total DESC", unitId);
        Map<String, Map<String, Object>> knowledge = new LinkedHashMap<>();
        for (Map<String, Object> k : rows("SELECT class_name, IFNULL(expert_desc,'') AS expert_desc,"
                + " IFNULL(expert_tip,'') AS expert_tip FROM pe_group_report_class")) {
            knowledge.put(s(k.get("class_name")), k);
        }
        List<Map<String, Object>> classes = new ArrayList<>();
        for (Map<String, Object> c : classRows) {
            String name = s(c.get("name"));
            Map<String, Object> kn = knowledge.getOrDefault(name, new LinkedHashMap<>());
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("name", name);
            m.put("desc", s(kn.get("expert_desc")));
            m.put("tip", s(kn.get("expert_tip")));
            m.put("total", i(c.get("total"), 0));
            m.put("rate", pct(c.get("total"), actual));
            m.put("male", i(c.get("male"), 0));
            m.put("female", i(c.get("female"), 0));
            classes.add(m);
        }

        /* ---- 健康建议（有存档用存档，没有按诊断自动起草） ---- */
        List<Map<String, Object>> advices = new ArrayList<>();
        for (Map<String, Object> a : rows("SELECT advice_id AS adviceId, sort_no AS sortNo, content,"
                + " IFNULL(source,'人工') AS source, DATE_FORMAT(updated_at,'%Y-%m-%d %H:%i') AS updatedAt"
                + " FROM pe_group_report_advice WHERE unit_id=? AND contract_id=? ORDER BY sort_no, advice_id", unitId, cid)) {
            advices.add(a);
        }
        if (advices.isEmpty()) advices = draftAdvices(kpi, byAll, classes);

        /* ---- 与往期对比 ---- */
        int year = baseYear > 0 ? baseYear : thisYear() - 1;
        Map<String, Object> compare = compareBlock(unitId, year, kpi, byAll);

        /* ---- 报告成品 / 签署 ---- */
        Map<String, Object> report = row1("SELECT report_id AS reportId, report_no AS reportNo,"
                + " IFNULL(conclusion,'') AS conclusion, IFNULL(doctor,'') AS doctor, IFNULL(auditor,'') AS auditor,"
                + " IFNULL(stamp,'') AS stamp, status, DATE_FORMAT(created_at,'%Y-%m-%d') AS generatedAt,"
                + " IFNULL(creator,'') AS creator FROM pe_group_report"
                + " WHERE unit_id=? ORDER BY report_id DESC LIMIT 1", unitId);

        Map<String, Object> overview = new LinkedHashMap<>(unit);
        overview.put("contractId", cid);
        overview.put("contractNo", s(contract.get("contractNo")));
        overview.put("contractName", s(contract.get("contractName")));
        String pStart = s(contract.get("periodStart"));
        String pEnd = s(contract.get("periodEnd"));
        if (pStart.isEmpty() || pEnd.isEmpty()) {
            // 未签合同：报告期间回落到本单位人员的登记日期区间
            Map<String, Object> range = row1("SELECT DATE_FORMAT(MIN(register_date),'%Y-%m-%d') AS mn,"
                    + " DATE_FORMAT(MAX(register_date),'%Y-%m-%d') AS mx FROM pe_person WHERE unit_id=?", unitId);
            if (range != null) {
                if (pStart.isEmpty()) pStart = s(range.get("mn"));
                if (pEnd.isEmpty()) pEnd = s(range.get("mx"));
            }
        }
        overview.put("periodStart", pStart);
        overview.put("periodEnd", pEnd);
        overview.put("contractAmount", bd(contract.get("amount")));
        overview.put("packages", packagesOf(cid));
        overview.put("reportNo", s(report.get("reportNo")));
        overview.put("generatedAt", s(report.get("generatedAt")));
        overview.put("creator", s(report.get("creator")));
        overview.put("reportStatus", i(report.get("status"), 0));
        String conclusion = s(report.get("conclusion"));
        overview.put("conclusion", conclusion.isEmpty() ? autoConclusion(kpi, byAll) : conclusion);

        Map<String, Object> sign = new LinkedHashMap<>();
        sign.put("doctor", s(report.get("doctor")).isEmpty() ? operator() : s(report.get("doctor")));
        sign.put("auditor", s(report.get("auditor")));
        sign.put("stamp", s(report.get("stamp")).isEmpty() ? (s(unit.get("unitName")) + " 体检中心") : s(report.get("stamp")));
        sign.put("date", s(report.get("generatedAt")).isEmpty() ? today() : s(report.get("generatedAt")));
        sign.put("status", "待审核");
        sign.put("template", "健康团体报告 A · 7 节");

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("overview", overview);
        data.put("kpis", kpi);
        data.put("persons", Map.of("rows", persons, "examinedShown", shown, "total", persons.size()));
        data.put("ranks", rankBlock);
        data.put("classes", classes);
        data.put("advices", advices);
        data.put("compare", compare);
        data.put("sign", sign);
        data.put("baseYear", year);
        return R.ok(data);
    }

    /** 按诊断排行与分类自动起草健康建议（模板：代谢 / 专项复查 / 健康教育 / 随访）。 */
    private List<Map<String, Object>> draftAdvices(Map<String, Object> kpi, List<Map<String, Object>> byAll,
                                                   List<Map<String, Object>> classes) {
        List<Map<String, Object>> list = new ArrayList<>();
        int actual = i(kpi.get("actual"), 0);
        String topNames = "";
        if (!byAll.isEmpty()) {
            List<String> ns = new ArrayList<>();
            for (int k = 0; k < Math.min(3, byAll.size()); k++) {
                Map<String, Object> m = byAll.get(k);
                ns.add(s(m.get("name")) + " " + i(m.get("cnt"), 0) + " 例（" + pct(m.get("cnt"), actual) + "%）");
            }
            topNames = String.join("、", ns);
        }
        addAdvice(list, 1, "总体情况：本次参检 " + actual + " 人，参检率 " + pct(kpi.get("actual"), kpi.get("total"))
                + "%。" + (topNames.isEmpty() ? "本期未检出可归集的阳性诊断。" : "检出例数居前的诊断为 " + topNames + "。"), "系统");
        Map<String, Object> metabolic = null;
        for (Map<String, Object> m : byAll) {
            String n = s(m.get("name"));
            if (n.contains("血脂") || n.contains("脂肪肝") || n.contains("肥胖") || n.contains("尿酸")
                    || n.contains("血压") || n.contains("血糖")) { metabolic = m; break; }
        }
        if (metabolic != null) {
            addAdvice(list, 2, "代谢干预：针对" + s(metabolic.get("name")) + "等代谢与生活方式相关异常人员，"
                    + "开展 3 个月饮食与运动干预，复查血脂、肝功能、腹部超声与血压。", "系统");
        }
        String image = "";
        for (Map<String, Object> m : byAll) {
            String n = s(m.get("name"));
            if (n.contains("结节") || n.contains("钙化") || n.contains("增生")) { image = n; break; }
        }
        addAdvice(list, 3, "专项复查：" + (image.isEmpty() ? "对影像与专科检查异常人员" : "对" + image + "等影像异常人员")
                + "按检查提示定期复查（结节类建议薄层 CT / 超声随访），甲状腺、乳腺异常者专科随诊。", "系统");
        addAdvice(list, 4, "健康教育：建议单位每季度组织一次健康讲座，主题覆盖控盐控油、久坐危害、颈腰保护与科学用眼；"
                + "本期疾病分类共归集 " + classes.size() + " 类。", "系统");
        addAdvice(list, 5, "随访管理：将阳性结果人员纳入系统随访任务，按 A / B 类分级管理，A 类 1 个月内完成首次随访。", "系统");
        return list;
    }

    private void addAdvice(List<Map<String, Object>> list, int no, String content, String source) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("adviceId", 0);
        m.put("sortNo", no * 10);
        m.put("content", content);
        m.put("source", source);
        m.put("updatedAt", "");
        list.add(m);
    }

    /** 自动生成单位体检结论。 */
    private String autoConclusion(Map<String, Object> kpi, List<Map<String, Object>> byAll) {
        int actual = i(kpi.get("actual"), 0);
        StringBuilder sb = new StringBuilder();
        sb.append("本次参检 ").append(actual).append(" 人，参检率 ")
                .append(pct(kpi.get("actual"), kpi.get("total"))).append("%。");
        if (byAll.isEmpty()) {
            sb.append("本期未检出可归集的阳性诊断，建议保持年度体检。");
        } else {
            List<String> ns = new ArrayList<>();
            for (int k = 0; k < Math.min(3, byAll.size()); k++) {
                Map<String, Object> m = byAll.get(k);
                ns.add(s(m.get("name")) + " " + i(m.get("cnt"), 0) + " 例（" + pct(m.get("cnt"), actual) + "%）");
            }
            sb.append("检出以 ").append(String.join("、", ns)).append(" 为主。");
            boolean nodule = byAll.stream().anyMatch(m -> s(m.get("name")).contains("结节"));
            if (nodule) sb.append("检出结节类结果人员建议按提示定期复查薄层 CT 或超声。");
            sb.append("未发现需立即处理的危急值，建议将阳性结果人员纳入年度随访。");
        }
        return sb.toString();
    }

    /** 与往期（基准年度）对比。 */
    private Map<String, Object> compareBlock(long unitId, int year, Map<String, Object> kpi,
                                             List<Map<String, Object>> byAll) {
        Map<String, Object> prev = row1("SELECT COUNT(*) AS total,"
                + " IFNULL(SUM(CASE WHEN g.examined=1 THEN 1 ELSE 0 END),0) AS actual,"
                + " IFNULL(AVG(CASE WHEN g.examined=1 THEN p.age END),0) AS avgAge"
                + " FROM pe_person p"
                + " LEFT JOIN (SELECT person_id, MAX(CASE WHEN status='2' THEN 1 ELSE 0 END) examined"
                + "   FROM pe_exam_order GROUP BY person_id) g ON g.person_id=p.person_id"
                + " WHERE p.unit_id=? AND IFNULL(p.is_deleted,0)=0 AND YEAR(p.register_date)=?", unitId, year);
        Map<String, Object> cur = row1("SELECT IFNULL(AVG(p.age),0) AS avgAge FROM pe_person p"
                + " JOIN (SELECT person_id FROM pe_exam_order WHERE status='2' GROUP BY person_id) g ON g.person_id=p.person_id"
                + " WHERE p.unit_id=? AND IFNULL(p.is_deleted,0)=0", unitId);

        Map<String, Integer> prevDiag = new LinkedHashMap<>();
        for (Map<String, Object> d : rows("SELECT d.diag_name AS name, COUNT(DISTINCT d.visit_no) AS cnt"
                + " FROM general_check_diagnosis d JOIN pe_person p ON p.pe_no=d.visit_no AND p.unit_id=?"
                + " WHERE IFNULL(d.report_flag,1)=1 AND IFNULL(p.is_deleted,0)=0 AND YEAR(p.register_date)=?"
                + " GROUP BY d.diag_name", unitId, year)) {
            prevDiag.put(s(d.get("name")), i(d.get("cnt"), 0));
        }

        List<Map<String, Object>> list = new ArrayList<>();
        list.add(cmpRow("实际参检率", pct(prev.get("actual"), prev.get("total")), pct(kpi.get("actual"), kpi.get("total")), true, "%"));
        list.add(cmpRow("体检人数", bd(prev.get("actual")), bd(kpi.get("actual")), true, " 人"));
        list.add(cmpRow("应检人数", bd(prev.get("total")), bd(kpi.get("total")), false, " 人"));
        list.add(cmpRow("平均年龄", bd(prev.get("avgAge")).setScale(1, RoundingMode.HALF_UP),
                bd(cur.get("avgAge")).setScale(1, RoundingMode.HALF_UP), false, " 岁"));
        for (int k = 0; k < Math.min(6, byAll.size()); k++) {
            Map<String, Object> m = byAll.get(k);
            String name = s(m.get("name"));
            list.add(cmpRow(name, BigDecimal.valueOf(prevDiag.getOrDefault(name, 0)),
                    BigDecimal.valueOf(i(m.get("cnt"), 0)), false, " 例"));
        }
        boolean hasPrev = i(prev.get("total"), 0) > 0;

        Map<String, Object> block = new LinkedHashMap<>();
        block.put("baseYear", year);
        block.put("rows", list);
        block.put("hasPrev", hasPrev);
        block.put("note", hasPrev
                ? "与 " + year + " 年度同单位体检数据对比：完成率、人数与诊断例数按当年实际数据计算。"
                : year + " 年度该单位无体检记录，往期列为 0，仅供口径参考。");
        return block;
    }

    /** 对比行：值与方向（goodUp=true 表示上升为好）。 */
    private Map<String, Object> cmpRow(String k, BigDecimal prev, BigDecimal cur, boolean goodUp, String unit) {
        Map<String, Object> m = new LinkedHashMap<>();
        BigDecimal diff = cur.subtract(prev);
        m.put("k", k);
        m.put("prev", prev.stripTrailingZeros().toPlainString() + unit);
        m.put("cur", cur.stripTrailingZeros().toPlainString() + unit);
        m.put("diff", diff.stripTrailingZeros().toPlainString() + unit);
        m.put("dir", diff.signum() > 0 ? "up" : (diff.signum() < 0 ? "down" : "flat"));
        m.put("good", diff.signum() == 0 ? "flat" : ((diff.signum() > 0) == goodUp ? "good" : "bad"));
        m.put("prevVal", prev);
        m.put("curVal", cur);
        return m;
    }

    /* ==================================================================== 3. 健康建议保存 */

    @Operation(summary = "保存团体报告健康建议（整组覆盖）")
    @PostMapping("/advice/save")
    @Transactional(rollbackFor = Exception.class)
    public R<?> saveAdvices(@RequestBody Map<String, Object> body) {
        long unitId = l(body.get("unitId"));
        long contractId = l(body.get("contractId"));
        if (unitId <= 0) return R.fail(BizCode.PARAM_ERROR, "缺少单位ID");
        Object raw = body.get("advices");
        if (!(raw instanceof List<?> list)) return R.fail(BizCode.PARAM_ERROR, "advices 需为数组");
        jdbc.update("DELETE FROM pe_group_report_advice WHERE unit_id=? AND contract_id=?", unitId, contractId);
        int no = 10;
        for (Object o : list) {
            String content = s(((Map<?, ?>) o).get("content")).trim();
            if (content.isEmpty()) { no += 10; continue; }
            jdbc.update("INSERT INTO pe_group_report_advice (unit_id, contract_id, sort_no, content, source, editor)"
                    + " VALUES (?,?,?,?,?,?)", unitId, contractId, no, content,
                    s(((Map<?, ?>) o).get("source")).isEmpty() ? "人工" : s(((Map<?, ?>) o).get("source")), operator());
            no += 10;
        }
        return R.ok(Map.of("unitId", unitId, "contractId", contractId, "count", list.size()));
    }

    /* ==================================================================== 4. 诊断排行排除 */

    @Operation(summary = "移除 / 恢复诊断排行中的误入项")
    @PostMapping("/rank/exclude")
    public R<?> exclude(@RequestBody Map<String, Object> body) {
        long unitId = l(body.get("unitId"));
        long contractId = l(body.get("contractId"));
        String diagName = s(body.get("diagName")).trim();
        boolean excluded = Boolean.parseBoolean(s(body.get("excluded")));
        if (unitId <= 0 || diagName.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "缺少单位或诊断名称");
        if (excluded) {
            jdbc.update("INSERT INTO pe_group_report_exclude (unit_id, contract_id, diag_name, creator) VALUES (?,?,?,?)"
                    + " ON DUPLICATE KEY UPDATE creator=VALUES(creator)", unitId, contractId, diagName, operator());
        } else {
            jdbc.update("DELETE FROM pe_group_report_exclude WHERE unit_id=? AND contract_id=? AND diag_name=?",
                    unitId, contractId, diagName);
        }
        return R.ok(Map.of("unitId", unitId, "diagName", diagName, "excluded", excluded));
    }

    /* ==================================================================== 5. 生成报告 */

    @Operation(summary = "生成团体报告（写入报告主表快照，重复生成覆盖同一条）")
    @PostMapping("/generate")
    @Transactional(rollbackFor = Exception.class)
    public R<?> generate(@RequestBody Map<String, Object> body) {
        long unitId = l(body.get("unitId"));
        long contractId = l(body.get("contractId"));
        if (unitId <= 0) return R.fail(BizCode.PARAM_ERROR, "缺少单位ID");
        Map<String, Object> unit = row1("SELECT name FROM organization_archives WHERE organization_archives_id=?", unitId);
        if (unit.isEmpty()) return R.fail(BizCode.PARAM_NOT_FOUND, "单位不存在：" + unitId);

        Map<String, Object> contract = contractOf(unitId, contractId);
        long cid = l(contract.get("contractId"));
        Map<String, Object> kpi = unitKpi(unitId);
        Map<String, Object> detail = null;
        List<Map<String, Object>> byAll = new ArrayList<>();
        try {
            R<?> r = detail(unitId, cid, i(body.get("baseYear"), 0));
            if (r.getData() instanceof Map<?, ?> dm) {
                detail = (Map<String, Object>) dm;
                Object ranks = detail.get("ranks");
                if (ranks instanceof Map<?, ?> rm && rm.get("all") instanceof List<?> al) {
                    for (Object o : al) byAll.add((Map<String, Object>) o);
                }
            }
        } catch (Exception e) { log.warn("生成报告时取明细失败: {}", e.getMessage()); }

        String conclusion = s(body.get("conclusion")).trim();
        if (conclusion.isEmpty()) conclusion = autoConclusion(kpi, byAll);
        String doctor = s(body.get("doctor")).trim();
        if (doctor.isEmpty()) doctor = operator();
        String auditor = s(body.get("auditor")).trim();
        String stamp = s(body.get("stamp")).trim();
        if (stamp.isEmpty()) stamp = s(unit.get("name")) + " 体检中心";
        int status = Math.max(1, Math.min(3, i(body.get("status"), 1)));

        List<Map<String, Object>> old = rows("SELECT report_id, report_no FROM pe_group_report"
                + " WHERE unit_id=? AND contract_id=? ORDER BY report_id DESC LIMIT 1", unitId, cid);
        long reportId;
        String reportNo;
        if (!old.isEmpty()) {
            reportId = l(old.get(0).get("report_id"));
            reportNo = s(old.get(0).get("report_no"));
            jdbc.update("UPDATE pe_group_report SET period_start=?, period_end=?, base_year=?, total_people=?,"
                    + " actual_people=?, uncheck_people=?, male_people=?, female_people=?, item_count=?, exam_rate=?,"
                    + " conclusion=?, doctor=?, auditor=?, stamp=?, status=?, template_code='GROUP-A-7', creator=?"
                    + " WHERE report_id=?",
                    contract.get("periodStart"), contract.get("periodEnd"), i(detail == null ? null : detail.get("baseYear"), 0),
                    kpi.get("total"), kpi.get("actual"), kpi.get("uncheck"), kpi.get("male"), kpi.get("female"),
                    kpi.get("items"), kpi.get("rate"), conclusion, doctor, auditor, stamp, status, operator(), reportId);
        } else {
            String day = new SimpleDateFormat("yyyyMMdd").format(new Date());
            String prefix = "GR" + day;
            Map<String, Object> c = row1("SELECT COUNT(*) AS c FROM pe_group_report WHERE report_no LIKE ?", prefix + "%");
            reportNo = prefix + String.format("%03d", i(c.get("c"), 0) + 1);
            jdbc.update("INSERT INTO pe_group_report (report_no, unit_id, contract_id, period_start, period_end, base_year,"
                    + " total_people, actual_people, uncheck_people, male_people, female_people, item_count, exam_rate,"
                    + " conclusion, doctor, auditor, stamp, status, template_code, creator)"
                    + " VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,'GROUP-A-7',?)",
                    reportNo, unitId, cid, contract.get("periodStart"), contract.get("periodEnd"),
                    i(detail == null ? null : detail.get("baseYear"), 0),
                    kpi.get("total"), kpi.get("actual"), kpi.get("uncheck"), kpi.get("male"), kpi.get("female"),
                    kpi.get("items"), kpi.get("rate"), conclusion, doctor, auditor, stamp, status, operator());
            reportId = l(row1("SELECT report_id FROM pe_group_report WHERE report_no=?", reportNo).get("report_id"));
        }

        Object adv = body.get("advices");
        if (adv instanceof List<?> list && !list.isEmpty()) {
            jdbc.update("DELETE FROM pe_group_report_advice WHERE unit_id=? AND contract_id=?", unitId, cid);
            int no = 10;
            for (Object o : list) {
                String content = s(((Map<?, ?>) o).get("content")).trim();
                if (content.isEmpty()) { no += 10; continue; }
                jdbc.update("INSERT INTO pe_group_report_advice (unit_id, contract_id, sort_no, content, source, editor)"
                        + " VALUES (?,?,?,?,?,?)", unitId, cid, no, content,
                        s(((Map<?, ?>) o).get("source")).isEmpty() ? "人工" : s(((Map<?, ?>) o).get("source")), operator());
                no += 10;
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("reportId", reportId);
        out.put("reportNo", reportNo);
        out.put("status", status);
        out.put("kpis", kpi);
        out.put("conclusion", conclusion);
        return R.ok(out);
    }

    /* ==================================================================== 6. CSV 导出 */

    @Operation(summary = "导出人员名单 / 诊断排行 CSV")
    @GetMapping("/export.csv")
    public void exportCsv(@RequestParam long unitId,
                          @RequestParam(defaultValue = "0") long contractId,
                          @RequestParam(defaultValue = "persons") String type,
                          HttpServletResponse resp) throws java.io.IOException {
        resp.setContentType("text/csv;charset=UTF-8");
        StringBuilder sb = new StringBuilder("\uFEFF");
        if ("diag".equalsIgnoreCase(type)) {
            resp.setHeader("Content-Disposition", "attachment; filename=group-report-diag.csv");
            sb.append("排名,诊断结果,所属科室,例数,占比%,男,女\n");
            R<?> r = detail(unitId, contractId, 0);
            Map<String, Object> data = (Map<String, Object>) r.getData();
            Map<String, Object> ranks = (Map<String, Object>) data.get("ranks");
            List<Map<String, Object>> all = (List<Map<String, Object>>) ranks.get("all");
            int no = 1;
            for (Map<String, Object> m : all) {
                sb.append(no++).append(',').append(csv(s(m.get("name")))).append(',')
                        .append(csv(s(m.get("dept")))).append(',').append(i(m.get("cnt"), 0)).append(',')
                        .append(s(m.get("rate"))).append(',').append(i(m.get("male"), 0)).append(',')
                        .append(i(m.get("female"), 0)).append('\n');
            }
        } else {
            resp.setHeader("Content-Disposition", "attachment; filename=group-report-persons.csv");
            sb.append("体检号,姓名,性别,年龄,状态,电话,套餐,科室,报告号,阳性结果摘要\n");
            for (Map<String, Object> p : rows("SELECT p.pe_no AS no, p.name,"
                    + " CASE p.sex_flag WHEN '2' THEN '女' ELSE '男' END AS sex, p.age, IFNULL(p.phone,'') AS phone,"
                    + " IFNULL(p.dept_name,'') AS dept, IFNULL(e.package_name,'') AS pkg, IFNULL(e.status,'') AS orderStatus,"
                    + " IFNULL(g.general_status,0) AS gs, IFNULL(r.report_no,'') AS reportNo"
                    + " FROM pe_person p"
                    + " LEFT JOIN pe_exam_order e ON e.order_id=(SELECT MAX(x.order_id) FROM pe_exam_order x WHERE x.person_id=p.person_id)"
                    + " LEFT JOIN general_check_record g ON g.visit_no=p.pe_no"
                    + " LEFT JOIN exam_report r ON r.id=(SELECT MAX(z.id) FROM exam_report z WHERE z.visit_no=p.pe_no)"
                    + " WHERE p.unit_id=? AND IFNULL(p.is_deleted,0)=0 ORDER BY p.person_id", unitId)) {
                int gs = i(p.get("gs"), 0);
                String st = gs == 30 ? "总检完成" : (gs == 20 ? "待总审" : ("2".equals(s(p.get("orderStatus"))) ? "已检" : "未检"));
                sb.append(csv(s(p.get("no")))).append(',').append(csv(s(p.get("name")))).append(',')
                        .append(csv(s(p.get("sex")))).append(',').append(s(p.get("age"))).append(',')
                        .append(st).append(',').append(csv(s(p.get("phone")))).append(',')
                        .append(csv(s(p.get("pkg")))).append(',').append(csv(s(p.get("dept")))).append(',')
                        .append(csv(s(p.get("reportNo")))).append(',').append(csv("")).append('\n');
            }
        }
        resp.getWriter().write(sb.toString());
    }

    private static String csv(String v) { return "\"" + v.replace("\"", "\"\"") + "\""; }

    /* ==================================================================== 7. 打印模板 */

    /** 健康团体报告 A · 7 节：A4 竖版打印模板（浏览器直接打开即可打印 / 另存 PDF）。 */
    @Operation(summary = "团体报告打印模板（A4 HTML）")
    @GetMapping(value = "/print", produces = "text/html;charset=UTF-8")
    public String print(@RequestParam long unitId,
                        @RequestParam(defaultValue = "0") long contractId,
                        @RequestParam(defaultValue = "0") int baseYear) {
        R<?> r = detail(unitId, contractId, baseYear);
        if (r.getData() == null) return "<html><body>单位不存在</body></html>";
        Map<String, Object> d = (Map<String, Object>) r.getData();
        return renderPrint(d);
    }

    @SuppressWarnings("unchecked")
    private String renderPrint(Map<String, Object> d) {
        Map<String, Object> ov = (Map<String, Object>) d.get("overview");
        Map<String, Object> kpi = (Map<String, Object>) d.get("kpis");
        Map<String, Object> persons = (Map<String, Object>) d.get("persons");
        Map<String, Object> ranks = (Map<String, Object>) d.get("ranks");
        List<Map<String, Object>> classes = (List<Map<String, Object>>) d.get("classes");
        List<Map<String, Object>> advices = (List<Map<String, Object>>) d.get("advices");
        Map<String, Object> compare = (Map<String, Object>) d.get("compare");
        Map<String, Object> sign = (Map<String, Object>) d.get("sign");
        List<Map<String, Object>> allRanks = (List<Map<String, Object>>) ranks.get("all");
        List<Map<String, Object>> maleRanks = (List<Map<String, Object>>) ranks.get("male");
        List<Map<String, Object>> femaleRanks = (List<Map<String, Object>>) ranks.get("female");
        List<Map<String, Object>> personRows = (List<Map<String, Object>>) persons.get("rows");

        StringBuilder h = new StringBuilder();
        h.append("<!DOCTYPE html><html lang=\"zh-CN\"><head><meta charset=\"UTF-8\">");
        h.append("<title>健康团体报告 · ").append(esc(s(ov.get("unitName")))).append("</title>");
        h.append("<style>@page{size:A4;margin:14mm 12mm}*{box-sizing:border-box}"
                + "body{margin:0;font:12px/1.7 'Microsoft YaHei',SimSun,sans-serif;color:#16211e;background:#fff}"
                + ".wrap{max-width:186mm;margin:0 auto}"
                + ".hd{display:flex;align-items:flex-start;gap:12px;border-bottom:2px solid #0d7c85;padding-bottom:10px;margin-bottom:14px}"
                + ".hd .t1{font:600 20px/1.3 'SimSun',serif;letter-spacing:1px}.hd .t2{font-size:11px;color:#77837e;letter-spacing:2px}"
                + ".hd .meta{margin-left:auto;text-align:right;font-size:11px;color:#3c4a46;line-height:1.6}"
                + "h2{font:600 14px/1.4 'SimSun',serif;margin:16px 0 8px;padding-left:8px;border-left:3px solid #0d7c85}"
                + "table{width:100%;border-collapse:collapse;font-size:11px;margin-bottom:6px}"
                + "th{background:#f7f4ed;text-align:left;font-weight:600;padding:5px 6px;border-bottom:1px solid #e4ded1}"
                + "td{padding:5px 6px;border-bottom:1px solid #efeadf;vertical-align:top}"
                + "td.n,th.n{text-align:right;font-variant-numeric:tabular-nums}"
                + "tr{page-break-inside:avoid}h2,h3{page-break-after:avoid}"
                + "@media print{.noprint{display:none}}"
                + ".kpi{display:grid;grid-template-columns:repeat(6,1fr);border:1px solid #e4ded1;border-radius:4px;overflow:hidden}"
                + ".kpi div{padding:7px 8px;border-right:1px solid #efeadf}.kpi div:last-child{border-right:0}"
                + ".kpi .k{font-size:10px;color:#77837e}.kpi .v{font:600 16px/1.2 'SimSun',serif}"
                + ".kv{display:grid;grid-template-columns:1fr 1fr;gap:0 18px}.kv p{margin:0;padding:3px 0;border-bottom:1px dashed #efeadf;font-size:11.5px}"
                + ".kv p b{display:inline-block;min-width:64px;color:#77837e;font-weight:400}"
                + ".qc{border-left:3px solid #0d7c85;background:#f7fbfb;padding:8px 10px;font-size:11.5px;margin:8px 0 0}"
                + ".three{display:grid;grid-template-columns:1fr 1fr 1fr;gap:10px}"
                + ".three h3{font:600 11.5px 'SimSun',serif;margin:0 0 4px;color:#075e66}"
                + ".sg{display:grid;grid-template-columns:1fr 1fr 1fr;gap:12px;margin-top:18px}"
                + ".sg div{border:1px dashed #c9c2b2;padding:8px 10px;font-size:11px;min-height:64px}"
                + ".ft{margin-top:14px;font-size:10px;color:#a9b2ad;text-align:center}"
                + ".pb{page-break-before:always}"
                + "@media print{.noprint{display:none}}</style></head><body><div class=\"wrap\">");

        h.append("<div class=\"hd\"><div><div class=\"t1\">健康团体报告</div><div class=\"t2\">GROUP HEALTH REPORT · GROUP-A-7</div></div>");
        h.append("<div class=\"meta\">报告编号：").append(esc(s(ov.get("reportNo")).isEmpty() ? "（未生成）" : s(ov.get("reportNo"))));
        h.append("<br>报告期间：").append(esc(s(ov.get("periodStart")))).append(" ~ ").append(esc(s(ov.get("periodEnd"))));
        h.append("<br>生成日期：").append(esc(s(ov.get("generatedAt")).isEmpty() ? s(sign.get("date")) : s(ov.get("generatedAt")))).append("</div></div>");

        h.append("<h2>01 单位与参检概况</h2>");
        h.append("<div class=\"kpi\">");
        h.append("<div><div class=\"k\">体检总人数</div><div class=\"v\">").append(i(kpi.get("total"), 0)).append(" 人</div></div>");
        h.append("<div><div class=\"k\">实际体检</div><div class=\"v\">").append(i(kpi.get("actual"), 0)).append(" 人</div></div>");
        h.append("<div><div class=\"k\">实际参检率</div><div class=\"v\">").append(s(kpi.get("rate"))).append("%</div></div>");
        h.append("<div><div class=\"k\">未检人数</div><div class=\"v\">").append(i(kpi.get("uncheck"), 0)).append(" 人</div></div>");
        h.append("<div><div class=\"k\">男性参检</div><div class=\"v\">").append(i(kpi.get("male"), 0)).append(" 人</div></div>");
        h.append("<div><div class=\"k\">女性参检</div><div class=\"v\">").append(i(kpi.get("female"), 0)).append(" 人</div></div>");
        h.append("</div>");
        h.append("<div class=\"kv\" style=\"margin-top:8px\">");
        h.append("<p><b>单位名称</b>").append(esc(s(ov.get("unitName")))).append("</p>");
        h.append("<p><b>单位编码</b>").append(esc(s(ov.get("code")))).append("</p>");
        h.append("<p><b>单位合同</b>").append(esc(s(ov.get("contractName")))).append("</p>");
        h.append("<p><b>合同编号</b>").append(esc(s(ov.get("contractNo")))).append("</p>");
        h.append("<p><b>地区 / 行业</b>").append(esc(s(ov.get("area")))).append(" · ").append(esc(s(ov.get("industry")))).append("</p>");
        h.append("<p><b>联系人</b>").append(esc(s(ov.get("contactName")))).append(" ").append(esc(s(ov.get("contactPhone")))).append("</p>");
        h.append("<p><b>单位地址</b>").append(esc(s(ov.get("address")))).append("</p>");
        h.append("<p><b>体检项目</b>").append(i(kpi.get("items"), 0)).append(" 项（明细去重）</p>");
        h.append("</div>");
        h.append("<div class=\"qc\"><b>单位体检结论：</b>").append(esc(s(ov.get("conclusion")))).append("</div>");

        h.append("<h2>02 参检人员</h2><table><tr><th>#</th><th>体检号</th><th>姓名</th><th>性别</th><th class=\"n\">年龄</th>"
                + "<th>状态</th><th>电话</th><th>阳性结果摘要</th></tr>");
        int no = 1;
        for (Map<String, Object> p : personRows) {
            if (!Boolean.TRUE.equals(p.get("examined"))) continue;
            h.append("<tr><td>").append(no++).append("</td><td>").append(esc(s(p.get("no")))).append("</td><td>")
                    .append(esc(s(p.get("name")))).append("</td><td>").append(esc(s(p.get("sex")))).append("</td><td class=\"n\">")
                    .append(s(p.get("age"))).append("</td><td>").append(esc(s(p.get("status")))).append("</td><td>")
                    .append(esc(s(p.get("phone")))).append("</td><td>").append(esc(s(p.get("summary")))).append("</td></tr>");
        }
        h.append("</table>");

        h.append("<h2 class=\"pb\">03 主要诊断排行</h2>");
        h.append("<div class=\"three\">");
        h.append(rankTable("总检出前十（按例数）", allRanks, "all", i(kpi.get("actual"), 0)));
        h.append(rankTable("男前十（按男性例数）", maleRanks, "male", i(kpi.get("male"), 0)));
        h.append(rankTable("女前十（按女性例数）", femaleRanks, "female", i(kpi.get("female"), 0)));
        h.append("</div>");

        h.append("<h2>04 疾病分类</h2><table><tr><th>#</th><th>疾病分类（诊断科室）</th><th>专家说明</th><th>专家提示</th>"
                + "<th class=\"n\">总检出</th><th class=\"n\">占比</th><th class=\"n\">男</th><th class=\"n\">女</th></tr>");
        int ci = 1;
        for (Map<String, Object> c : classes) {
            h.append("<tr><td>").append(ci++).append("</td><td>").append(esc(s(c.get("name")))).append("</td><td>")
                    .append(esc(s(c.get("desc")))).append("</td><td>").append(esc(s(c.get("tip")))).append("</td><td class=\"n\">")
                    .append(i(c.get("total"), 0)).append("</td><td class=\"n\">").append(s(c.get("rate"))).append("%</td><td class=\"n\">")
                    .append(i(c.get("male"), 0)).append("</td><td class=\"n\">").append(i(c.get("female"), 0)).append("</td></tr>");
        }
        h.append("</table>");

        h.append("<h2>05 健康建议</h2><ol style=\"margin:0;padding-left:18px;font-size:11.5px\">");
        for (Map<String, Object> a : advices) h.append("<li style=\"margin-bottom:5px\">").append(esc(s(a.get("content")))).append("</li>");
        h.append("</ol>");

        h.append("<h2>06 与往期对比（基准 ").append(s(compare.get("baseYear"))).append(" 年度）</h2>");
        h.append("<table><tr><th>指标</th><th class=\"n\">往期</th><th class=\"n\">本期</th><th class=\"n\">变化</th><th>趋势</th></tr>");
        for (Map<String, Object> row : (List<Map<String, Object>>) compare.get("rows")) {
            String dir = s(row.get("dir"));
            h.append("<tr><td>").append(esc(s(row.get("k")))).append("</td><td class=\"n\">").append(esc(s(row.get("prev"))))
                    .append("</td><td class=\"n\">").append(esc(s(row.get("cur")))).append("</td><td class=\"n\">")
                    .append(esc(s(row.get("diff")))).append("</td><td>")
                    .append("up".equals(dir) ? "↑ 上升" : ("down".equals(dir) ? "↓ 下降" : "→ 持平")).append("</td></tr>");
        }
        h.append("</table><div style=\"font-size:10.5px;color:#77837e\">").append(esc(s(compare.get("note")))).append("</div>");

        h.append("<h2>07 生成与签署</h2>");
        h.append("<div class=\"sg\">");
        h.append("<div>报告医师（签名）<div style=\"margin-top:26px;border-top:1px solid #a9b2ad;padding-top:4px\">")
                .append(esc(s(sign.get("doctor")))).append(" · ").append(esc(s(sign.get("date")))).append("</div></div>");
        h.append("<div>审核医师（签名）<div style=\"margin-top:26px;border-top:1px solid #a9b2ad;padding-top:4px\">")
                .append(esc(s(sign.get("auditor")).isEmpty() ? "待审核" : s(sign.get("auditor")))).append("</div></div>");
        h.append("<div>体检中心（盖章）<div style=\"margin-top:26px;border-top:1px solid #a9b2ad;padding-top:4px\">")
                .append(esc(s(sign.get("stamp")))).append("</div></div>");
        h.append("</div>");
        h.append("<div class=\"ft\">健康团体报告 A · 7 节 · 由体检健康管理系统生成</div>");
        h.append("<div class=\"noprint\" style=\"margin-top:12px;text-align:center\">"
                + "<button onclick=\"window.print()\" style=\"height:32px;padding:0 18px;border:1px solid #0d7c85;"
                + "background:#0d7c85;color:#fff;border-radius:6px;cursor:pointer\">打印 / 另存 PDF</button></div>");
        h.append("</div></body></html>");
        return h.toString();
    }

    private String rankTable(String title, List<Map<String, Object>> rows, String mode, int denom) {
        boolean male = "male".equals(mode), female = "female".equals(mode), gender = male || female;
        StringBuilder h = new StringBuilder();
        h.append("<div><h3>").append(esc(title)).append("</h3>");
        h.append("<table><tr><th>#</th><th>诊断结果</th><th class=\"n\">")
                .append(gender ? (male ? "男性例数" : "女性例数") : "例数").append("</th><th class=\"n\">占比</th>")
                .append(gender ? "<th class=\"n\">男/女</th>" : "").append("</tr>");
        int no = 1;
        for (Map<String, Object> m : rows) {
            if (no > 10) break;
            int v = gender ? (male ? i(m.get("male"), 0) : i(m.get("female"), 0)) : i(m.get("cnt"), 0);
            h.append("<tr><td>").append(no++).append("</td><td>").append(esc(s(m.get("name"))))
                    .append("<div style=\"font-size:9.5px;color:#77837e\">").append(esc(s(m.get("dept")))).append("</div></td>")
                    .append("<td class=\"n\">").append(v).append("</td><td class=\"n\">")
                    .append(pct(v, Math.max(denom, 1))).append("%</td>")
                    .append(gender ? "<td class=\"n\">" + i(m.get("male"), 0) + " / " + i(m.get("female"), 0) + "</td>" : "")
                    .append("</tr>");
        }
        if (rows.isEmpty()) h.append("<tr><td colspan=\"" + (gender ? 5 : 4) + "\" style=\"color:#77837e\">本期无符合条件的诊断</td></tr>");
        h.append("</table></div>");
        return h.toString();
    }

    private static String esc(String v) {
        if (v == null) return "";
        return v.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }
}
