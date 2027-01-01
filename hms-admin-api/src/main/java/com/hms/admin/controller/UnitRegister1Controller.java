package com.hms.admin.controller;

import com.hms.admin.service.DeptOrder;
import com.hms.admin.service.BizCodeService;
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
import java.util.concurrent.atomic.AtomicLong;

/**
 * 单位登记1（主子表 + 右侧操作坞 + 四口径合同结算）页面的后端能力。
 *
 * <p>页面根元素：四格统计条、九列单位主表、展开子表（合同 / 人员名单 / 收款记录）、
 * 单位套餐、套餐分配、合同结算（按项目 / 按人员 / 按套餐 / 定额）、结算单、导出台账。</p>
 *
 * <p>复用既有表：organization_archives / grp_contract / pe_person / pe_exam_order /
 * pe_org_combo / pe_org_settlement。新增列由 sql/page-backend-upgrade.sql 幂等补齐。</p>
 *
 * @author hms
 */
@RestController
@RequestMapping("/admin/v2/unit1")
@Tag(name = "单位登记1", description = "单位主表、合同、名单、收款、四口径结算与台账导出")
public class UnitRegister1Controller {

    private static final Logger log = LoggerFactory.getLogger(UnitRegister1Controller.class);

    private final JdbcTemplate jdbc;
    private final BizCodeService codeService;
    private final AtomicLong idSeq = new AtomicLong(System.currentTimeMillis() + 2_000_000L);

    public UnitRegister1Controller(JdbcTemplate jdbc, BizCodeService codeService) {
        this.jdbc = jdbc;
        this.codeService = codeService;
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
                try { jdbc.execute(stmt); ok++; } catch (Exception e) { log.warn("[PAGE-DDL] 跳过: {}", e.getMessage()); }
            }
            log.info("[PAGE-DDL] 页面后端表结构就绪，执行 {}/{} 条语句", ok, stmts.size());
        } catch (Exception e) {
            log.warn("[PAGE-DDL] 自举失败（可手动执行 sql/page-backend-upgrade.sql）: {}", e.getMessage());
        }
    }

    private List<Map<String, Object>> rows(String sql, Object... args) {
        try { return jdbc.queryForList(sql, args); } catch (Exception e) { log.warn("SQL 失败: {}", e.getMessage()); return new ArrayList<>(); }
    }
    private static String s(Object o) { return o == null ? "" : String.valueOf(o); }
    private static int i(Object o, int d) { return o == null ? d : ((Number) o).intValue(); }
    private static BigDecimal bd(Object o) {
        if (o == null) return BigDecimal.ZERO;
        try { return new BigDecimal(String.valueOf(o)); } catch (Exception e) { return BigDecimal.ZERO; }
    }
    private static BigDecimal money(BigDecimal v) { return v.setScale(2, RoundingMode.HALF_UP); }
    private String operator() {
        LoginUser u = LoginUserContext.get();
        return u == null || u.getUsername() == null ? "系统" : u.getUsername();
    }
    private String today() { return new SimpleDateFormat("yyyy-MM-dd").format(new Date()); }

    /** 单位主表 + 四格统计。 */
    @Operation(summary = "单位主表分页 + 顶部四格统计")
    @GetMapping("/overview")
    public R<?> overview(@RequestParam(defaultValue = "") String keyword,
                         @RequestParam(defaultValue = "") String type,
                         @RequestParam(defaultValue = "") String settle,
                         @RequestParam(defaultValue = "false") boolean showHidden,
                         @RequestParam(defaultValue = "1") int current,
                         @RequestParam(defaultValue = "50") int size) {
        StringBuilder where = new StringBuilder(" WHERE 1=1");
        List<Object> args = new ArrayList<>();
        if (!showHidden) where.append(" AND a.hide_flag=0");
        if (!keyword.isBlank()) {
            where.append(" AND (a.name LIKE ? OR a.organization_code LIKE ? OR IFNULL(a.contact_name,'') LIKE ?)");
            String like = "%" + keyword.trim() + "%";
            args.add(like); args.add(like); args.add(like);
        }
        if (!type.isBlank()) { where.append(" AND a.organization_type_name=?"); args.add(type); }

        // 单位人数/已检：统一从 pe_person 统计（合并后人员主表），避免导入后单位仍显示 0 人
        String joins = " FROM organization_archives a"
                + " LEFT JOIN (SELECT p.unit_id, COUNT(*) people,"
                + "     SUM(CASE WHEN EXISTS(SELECT 1 FROM pe_exam_order e WHERE e.person_id=p.person_id AND e.status='2') THEN 1 ELSE 0 END) examined"
                + "     FROM pe_person p WHERE IFNULL(p.is_deleted,0)=0 GROUP BY p.unit_id"
                + " ) r ON r.unit_id=a.organization_archives_id"
                + " LEFT JOIN (SELECT company_id, COUNT(*) cnt, SUM(CASE WHEN status=1 THEN 1 ELSE 0 END) active"
                + "   FROM grp_contract WHERE is_deleted=0 GROUP BY company_id) c ON c.company_id=a.organization_archives_id"
                + " LEFT JOIN (SELECT p.unit_id, SUM(IFNULL(e.total_receivable,0)) amount,"
                + "   SUM(GREATEST(IFNULL(e.total_receivable,0)-IFNULL(e.total_paid,0),0)) pending"
                + "   FROM pe_person p JOIN pe_exam_order e ON e.person_id=p.person_id"
                + "   WHERE IFNULL(p.is_deleted,0)=0 GROUP BY p.unit_id) o ON o.unit_id=a.organization_archives_id";

        // 结算状态过滤放在派生列上，用 HAVING 处理
        String having = "";
        if ("待结算".equals(settle)) having = " HAVING IFNULL(o.pending,0)>0";
        else if ("已结清".equals(settle)) having = " HAVING IFNULL(o.pending,0)=0";

        String base = "SELECT a.organization_archives_id AS unitId, a.organization_code AS code, a.name,"
                + " a.organization_type_name AS type, a.area, a.area_code AS areaCode,"
                + " a.contact_name AS contactName, a.introducer, a.introducer_phone AS introducerPhone,"
                + " a.contact_phone AS contactPhone, a.customer_manager AS customerManager,"
                + " a.legal_person AS legal, a.organization_structure_code AS orgCode,"
                + " a.industry_category AS industry, a.economic_type AS economicType,"
                + " a.enterprise_scale AS scale, a.post_code AS postCode, a.email, a.fax,"
                + " a.address AS addr, a.credit_code AS credit, a.remark,"
                + " a.legal_person_certificate_no AS legalIdCard, IF(a.hide_flag=1,'隐藏','非隐藏') AS hideFlagName,"
                + " a.report_identify_no AS reportNo,"
                + " a.customer_level AS customerLevel, a.hide_flag AS hideFlag, a.submit_flag AS submitFlag,"
                + " DATE_FORMAT(a.create_time,'%Y-%m-%d') AS created,"
                + " IFNULL(r.people,0) AS people, IFNULL(r.examined,0) AS examined,"
                + " IFNULL(c.cnt,0) AS contractCount, IFNULL(c.active,0) AS activeContracts,"
                + " IFNULL(o.amount,0) AS contractAmount, IFNULL(o.pending,0) AS pending"
                + joins + where + having;

        List<Object> countArgs = new ArrayList<>(args);
        Long total = 0L;
        try {
            total = jdbc.queryForObject("SELECT COUNT(*) FROM (" + base + ") t", Long.class, countArgs.toArray());
        } catch (Exception e) { log.warn("统计单位数量失败: {}", e.getMessage()); }

        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(Math.max(0, (current - 1) * size));
        pageArgs.add(Math.min(500, Math.max(1, size)));
        List<Map<String, Object>> records = rows(base + " ORDER BY a.organization_archives_id DESC LIMIT ?,?", pageArgs.toArray());

        Map<String, Object> stats = new LinkedHashMap<>();
        List<Map<String, Object>> st = rows("SELECT COUNT(*) units, IFNULL(SUM(IFNULL(r.people,0)),0) people,"
                + " IFNULL(SUM(IFNULL(r.examined,0)),0) examined, IFNULL(SUM(IFNULL(o.pending,0)),0) pending,"
                + " IFNULL(SUM(IFNULL(c.cnt,0)),0) contracts,"
                + " SUM(CASE WHEN a.submit_flag=0 THEN 1 ELSE 0 END) drafts"
                + joins + " WHERE a.hide_flag=0");
        if (!st.isEmpty()) stats.putAll(st.get(0));
        else { stats.put("units", 0); stats.put("people", 0); stats.put("examined", 0); stats.put("pending", 0); stats.put("contracts", 0); stats.put("drafts", 0); }
        stats.put("finishRate", percent(bd(stats.get("examined")), bd(stats.get("people"))));

        return R.ok(Map.of("records", records, "total", total == null ? 0 : total, "current", current, "size", size, "stats", stats));
    }

    private static String percent(BigDecimal a, BigDecimal b) {
        if (b.compareTo(BigDecimal.ZERO) <= 0) return "0.0";
        return a.multiply(BigDecimal.valueOf(100)).divide(b, 1, RoundingMode.HALF_UP).toPlainString();
    }

    /** 子表：合同列表。 */
    @Operation(summary = "单位合同列表")
    @GetMapping("/contracts")
    public R<?> contracts(@RequestParam String unitId) {
        // 人数按「该合同名下的导入名单人数」统计（导入时选哪份合同就挂哪份），没有名单时退回合同上手工维护的人数
        List<Map<String, Object>> list = rows("SELECT c.id AS contractId, c.contract_no AS contractNo,"
                + " c.contract_name AS contractName, c.exam_type AS examType,"
                + " DATE_FORMAT(c.start_date,'%Y-%m-%d') AS startDate, DATE_FORMAT(c.end_date,'%Y-%m-%d') AS endDate,"
                + " c.status, IFNULL(c.contract_amount,0) AS amount, IFNULL(c.contract_people,0) AS contractPeople,"
                + " (SELECT COUNT(*) FROM pe_person p WHERE p.contract_id=c.id AND IFNULL(p.is_deleted,0)=0 AND IFNULL(p.roster_status,0)<>-1) AS rosterPeople,"
                + " IFNULL(c.received_amount,0) AS received, c.contact_name AS contactName, c.contact_phone AS contactPhone,"
                + " c.remark, IFNULL(c.is_employer,1) AS isEmployer, IFNULL(c.pay_after,0) AS payAfter,"
                + " IFNULL(c.active_monitor,0) AS activeMonitor, IFNULL(c.quota_settle,0) AS quotaSettle,"
                + " IFNULL(c.radio_exam,0) AS radioExam,"
                + " IFNULL(c.intent_amount,0) AS intentAmount, IFNULL(c.prepay_amount,0) AS prepayAmount,"
                + " IFNULL(c.over_rate,0) AS overRate,"
                + " IFNULL(c.staff_total,0) AS staffTotal, IFNULL(c.staff_female,0) AS staffFemale,"
                + " IFNULL(c.produce_total,0) AS produceTotal, IFNULL(c.produce_female,0) AS produceFemale,"
                + " IFNULL(c.hazard_total,0) AS hazardTotal, IFNULL(c.hazard_female,0) AS hazardFemale,"
                + " IFNULL(c.outsource_count,0) AS outsourceCount,"
                + " c.bank_card AS bankCard, c.bank_name AS bankName, c.special_req AS specialReq"
                + " FROM grp_contract c WHERE c.is_deleted=0 AND c.company_id=?"
                + " ORDER BY c.start_date DESC, c.id DESC", unitId);
        for (Map<String, Object> m : list) {
            int rosterPeople = i(m.get("rosterPeople"), 0);
            int contractPeople = i(m.get("contractPeople"), 0);
            m.put("people", rosterPeople > 0 ? rosterPeople : contractPeople);
            m.put("statusName", i(m.get("status"), 1) == 1 ? "执行中" : (i(m.get("status"), 1) == 2 ? "已结束" : "已作废"));
            m.put("examined", examinedOf(unitId));
        }
        return R.ok(list);
    }

    private long examinedOf(String unitId) {
        try {
            Long n = jdbc.queryForObject("SELECT COUNT(*) FROM pe_person p WHERE p.unit_id=? AND IFNULL(p.is_deleted,0)=0"
                    + " AND EXISTS(SELECT 1 FROM pe_exam_order e WHERE e.person_id=p.person_id AND e.status='2')", Long.class, unitId);
            return n == null ? 0 : n;
        } catch (Exception e) { return 0; }
    }

    /** 子表：人员名单（导入名单 ∪ 已建档人员）。 */
    @Operation(summary = "单位人员名单分页")
    @GetMapping("/roster")
    public R<?> roster(@RequestParam String unitId,
                       @RequestParam(defaultValue = "1") int current,
                       @RequestParam(defaultValue = "20") int size) {
        List<Map<String, Object>> all = new ArrayList<>();
        // 合并后人员统一在 pe_person（名册来源 + 现场登记），按单位直查
        all.addAll(rows("SELECT p.person_id AS personId, p.person_id AS rosterId, p.pe_no AS no, p.name,"
                + " p.id_card_no AS idCard,"
                + " CASE p.sex_flag WHEN '2' THEN '女' ELSE '男' END AS sex, p.age, p.dept_name AS dept, p.phone,"
                + " IFNULL(p.unit_package_name, (SELECT e.package_name FROM pe_exam_order e WHERE e.person_id=p.person_id ORDER BY e.order_id DESC LIMIT 1)) AS pkgName,"
                + " IFNULL(p.contract_id, (SELECT c.id FROM grp_contract c WHERE c.company_id=p.unit_id AND c.is_deleted=0 ORDER BY c.start_date DESC, c.id DESC LIMIT 1)) AS contractId,"
                + " IFNULL(p.contract_name, (SELECT c.contract_name FROM grp_contract c WHERE c.company_id=p.unit_id AND c.is_deleted=0 ORDER BY c.start_date DESC, c.id DESC LIMIT 1)) AS contractName,"
                + " IFNULL(p.contract_code, (SELECT c.contract_no FROM grp_contract c WHERE c.company_id=p.unit_id AND c.is_deleted=0 ORDER BY c.start_date DESC, c.id DESC LIMIT 1)) AS contractNo,"
                // 状态优先取人员档案状态（登记/在检/已检…），无档案时回退名单状态（登记/待检/已检）
                + " IFNULL(pd.status_name, CASE IFNULL(p.roster_status,0) WHEN 2 THEN '已检' WHEN 1 THEN '登记' ELSE '待检' END) AS examStatus,"
                + " (CASE WHEN EXISTS(SELECT 1 FROM pe_exam_order e2 WHERE e2.person_id=p.person_id) THEN 1 ELSE 0 END) AS hasOrder"
                + " FROM pe_person p LEFT JOIN pe_person_status_dict pd ON pd.status_code=p.person_status"
                + " WHERE p.unit_id=? AND IFNULL(p.is_deleted,0)=0 AND IFNULL(p.roster_status,0) NOT IN (-1,9) ORDER BY p.person_id DESC", unitId));
        int from = Math.max(0, (current - 1) * size);
        int to = Math.min(all.size(), from + Math.min(200, Math.max(1, size)));
        List<Map<String, Object>> page = from >= all.size() ? new ArrayList<>() : all.subList(from, to);
        return R.ok(Map.of("records", page, "total", all.size(), "current", current, "size", size));
    }

    /** 子表：收款记录（结算单实收 + 个人收费）。 */
    @Operation(summary = "单位收款记录")
    @GetMapping("/receipts")
    public R<?> receipts(@RequestParam String unitId) {
        List<Map<String, Object>> list = rows("SELECT DATE_FORMAT(s.settle_time,'%Y-%m-%d') AS date, s.settlement_no AS no,"
                + " IFNULL(s.settle_method_name,'转账') AS way, s.received_amount AS amount, s.operator_name AS op,"
                + " CONCAT('结算单 ', s.settle_status_name) AS note"
                + " FROM pe_org_settlement s WHERE s.org_id=? AND IFNULL(s.received_amount,0)>0"
                + " ORDER BY s.settle_time DESC", unitId);
        List<Map<String, Object>> pays = rows("SELECT DATE_FORMAT(pm.pay_time,'%Y-%m-%d') AS date,"
                + " CONCAT('PAY', pm.pay_id) AS no, '现金/扫码' AS way, pm.amount, pm.cashier AS op, '个人收费' AS note"
                + " FROM pe_payment pm JOIN pe_exam_order e ON e.order_id=pm.order_id"
                + " JOIN pe_person p ON p.person_id=e.person_id"
                + " WHERE p.unit_id=? AND pm.reverse_flag=0 ORDER BY pm.pay_time DESC LIMIT 50", unitId);
        list.addAll(pays);
        return R.ok(list);
    }

    /** 可选单位套餐（按套餐结算口径）。 */
    @Operation(summary = "单位套餐选项")
    @GetMapping("/combo-options")
    public R<?> comboOptions(@RequestParam String unitId) {
        List<Map<String, Object>> combos = rows("SELECT org_combo_id AS comboId, combo_code AS code, combo_name AS name,"
                + " original_price AS originalPrice, agreement_price AS price, discount,"
                + " IFNULL(used_count,0) AS usedCount, active_flag AS activeFlag,"
                + " (SELECT COUNT(*) FROM pe_org_combo_item i WHERE i.org_combo_id=pe_org_combo.org_combo_id) AS itemCount,"
                + " (SELECT GROUP_CONCAT(i.ref_name ORDER BY i.sort, i.org_combo_item_id) FROM pe_org_combo_item i WHERE i.org_combo_id=pe_org_combo.org_combo_id) AS itemNames"
                + " FROM pe_org_combo WHERE org_id=? ORDER BY org_combo_id", unitId);
        // 套餐里的项目明细（ref_code/ref_name/单价/行类型），供「编辑套餐」回显与结算核对
        // item_type 1=组合项目 2=体检项目：组合行名称/科室取组合项目表 pe_combo
        List<Map<String, Object>> its = rows("SELECT i.org_combo_id AS comboId, i.ref_code AS code, i.ref_name AS name,"
                + " IFNULL(i.item_type,2) AS itemType,"
                + " IFNULL(NULLIF(i.price,0), IFNULL(e.price,0)) AS price,"
                + " IFNULL(NULLIF(e.dept_name,''), IFNULL(cb.exec_dept_name,'')) AS dept,"
                + " IFNULL((SELECT pc.sort_no FROM pe_combo pc WHERE pc.combo_code = i.ref_code),"
                + "        IFNULL((SELECT pe.sort_no FROM pe_exam_item pe WHERE pe.item_code = i.ref_code),9999)) AS sortNo"
                + " FROM pe_org_combo_item i JOIN pe_org_combo c ON c.org_combo_id=i.org_combo_id"
                + " LEFT JOIN pe_exam_item e ON e.item_code=i.ref_code"
                + " LEFT JOIN pe_combo cb ON cb.combo_code=i.ref_code"
                + " WHERE c.org_id=? ORDER BY i.org_combo_id,"
                + " " + DeptOrder.deptSort("IFNULL(NULLIF(e.dept_name,''), IFNULL(cb.exec_dept_name,''))")
                + ", " + DeptOrder.deptName("IFNULL(NULLIF(e.dept_name,''), IFNULL(cb.exec_dept_name,''))")
                + ", IFNULL((SELECT pc2.sort_no FROM pe_combo pc2 WHERE pc2.combo_code = i.ref_code),"
                + "   IFNULL((SELECT pe2.sort_no FROM pe_exam_item pe2 WHERE pe2.item_code = i.ref_code),9999))"
                + ", " + DeptOrder.comboName("i.ref_name") + ", i.sort, i.org_combo_item_id", unitId);
        Map<String, List<Map<String, Object>>> byCombo = new LinkedHashMap<>();
        for (Map<String, Object> it : its) byCombo.computeIfAbsent(s(it.get("comboId")), k -> new ArrayList<>()).add(it);
        for (Map<String, Object> c : combos) c.put("itemList", byCombo.getOrDefault(s(c.get("comboId")), new ArrayList<>()));
        return R.ok(combos);
    }

    /** 体检项目库选项：真实 pe_exam_item，供单位套餐「包含项目」与结算明细使用。 */
    @Operation(summary = "体检项目选项")
    @GetMapping("/item-options")
    public R<?> itemOptions(@RequestParam(defaultValue = "") String keyword,
                            @RequestParam(defaultValue = "300") int limit) {
        StringBuilder sql = new StringBuilder("SELECT item_code AS code, item_name AS name,"
                + " IFNULL(dept_name,'其他') AS dept, IFNULL(price,0) AS price,"
                + " IFNULL(sort_no,9999) AS sortNo, " + DeptOrder.deptSortSelect("dept_name")
                + " FROM pe_exam_item WHERE IFNULL(status_flag,1)=1");
        List<Object> args = new ArrayList<>();
        if (keyword != null && !keyword.isBlank()) {
            sql.append(" AND (item_name LIKE ? OR item_code LIKE ? OR IFNULL(pinyin_code,'') LIKE ?)");
            String like = "%" + keyword.trim() + "%";
            args.add(like); args.add(like); args.add(like);
        }
        sql.append(" ORDER BY ").append(DeptOrder.deptSort("dept_name")).append(", ").append(DeptOrder.deptName("dept_name"))
                .append(", ").append(DeptOrder.comboSort("sort_no")).append(", ").append(DeptOrder.comboName("item_name"))
                .append(", item_code LIMIT ").append(Math.min(2000, Math.max(20, limit)));
        return R.ok(rows(sql.toString(), args.toArray()));
    }

    /** 按项目结算明细：该合同人员已分配套餐里的明细 × 该合同人数（组合行按组合项目计一次，单价取套餐项目价，0 则回退组合价）。 */
    @Operation(summary = "合同按项目结算明细")
    @GetMapping("/settle/items")
    public R<?> settleItems(@RequestParam String unitId,
                            @RequestParam(defaultValue = "") String contractId) {
        boolean byContract = contractId != null && !contractId.isBlank();
        List<Object> args = new ArrayList<>();
        args.add(unitId);
        String sql = "SELECT i.ref_code AS code, i.ref_name AS name, IFNULL(i.item_type,2) AS itemType,"
                + " IFNULL(NULLIF(i.price,0), IFNULL(NULLIF(e.price,0), IFNULL(cb.combo_price,0))) AS price,"
                + " IFNULL(NULLIF(e.dept_name,''), IFNULL(cb.exec_dept_name,'')) AS dept, COUNT(DISTINCT p.person_id) AS cnt"
                + " FROM pe_person p"
                + " JOIN pe_org_combo c ON c.org_id=p.unit_id AND IFNULL(c.active_flag,1)=1 AND c.combo_name=p.unit_package_name"
                + " JOIN pe_org_combo_item i ON i.org_combo_id=c.org_combo_id"
                + " LEFT JOIN pe_exam_item e ON e.item_code=i.ref_code"
                + " LEFT JOIN pe_combo cb ON cb.combo_code=i.ref_code"
                + " WHERE p.unit_id=? AND IFNULL(p.roster_status,0)<>-1 AND IFNULL(p.is_deleted,0)=0";
        if (byContract) { sql += " AND p.contract_id=?"; args.add(contractId); }
        sql += " GROUP BY i.ref_code, i.ref_name, itemType, price, dept ORDER BY MIN(i.sort), i.ref_name";
        List<Map<String, Object>> raw = rows(sql, args.toArray());
        List<Map<String, Object>> items = new ArrayList<>();
        BigDecimal total = BigDecimal.ZERO;
        for (Map<String, Object> m : raw) {
            BigDecimal price = bd(m.get("price"));
            int cnt = i(m.get("cnt"), 0);
            BigDecimal amount = money(price.multiply(BigDecimal.valueOf(cnt)));
            total = total.add(amount);
            m.put("price", money(price));
            m.put("count", cnt);
            m.put("amount", amount);
            items.add(m);
        }
        Object[] countArgs = byContract ? new Object[]{unitId, contractId} : new Object[]{unitId};
        String cntWhere = " FROM pe_person WHERE unit_id=? AND IFNULL(roster_status,0)<>-1 AND IFNULL(is_deleted,0)=0"
                + (byContract ? " AND contract_id=?" : "");
        int contractPeople = 0;
        int pkgPeople = 0;
        try {
            Integer a = jdbc.queryForObject("SELECT COUNT(*)" + cntWhere, Integer.class, countArgs);
            Integer b = jdbc.queryForObject("SELECT COUNT(*)" + cntWhere + " AND IFNULL(unit_package_name,'')<>''", Integer.class, countArgs);
            contractPeople = a == null ? 0 : a;
            pkgPeople = b == null ? 0 : b;
        } catch (Exception e) { log.warn("结算人数统计失败: {}", e.getMessage()); }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("items", items);
        out.put("total", money(total));
        out.put("personCount", contractPeople);
        out.put("pkgPeople", pkgPeople);
        return R.ok(out);
    }

    /**
     * 合同结算预览：四种口径统一入口。
     * <p>body: unitId, contractId, mode(ITEM/PERSON/COMBO/FIXED), personCount,
     * contractAmount, items[{name,price,count}], combos[{comboId,count}], fixedPrice, fixedPeople, adjust</p>
     */
    @Operation(summary = "合同结算预览（按项目/按人员/按套餐/定额）")
    @PostMapping("/settle/preview")
    public R<?> settlePreview(@RequestBody Map<String, Object> body) {
        String unitId = s(body.get("unitId"));
        String mode = s(body.get("mode"));
        if (unitId.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "缺少单位ID");
        if (mode.isEmpty()) mode = "ITEM";
        int personCount = countPeople(unitId);
        if (body.get("personCount") != null) personCount = i(body.get("personCount"), personCount);
        BigDecimal contractAmount = contractAmount(unitId, s(body.get("contractId")));
        if (body.get("contractAmount") != null) contractAmount = bd(body.get("contractAmount"));

        List<Map<String, Object>> items = new ArrayList<>();
        BigDecimal total = BigDecimal.ZERO;

        switch (mode) {
            case "ITEM" -> {
                List<Map<String, Object>> src = listOfMaps(body.get("items"));
                if (src.isEmpty()) {
                    src = rows("SELECT i.ref_name AS name, i.ref_code AS code, i.price, 1 AS cnt"
                            + " FROM pe_org_combo_item i JOIN pe_org_combo c ON c.org_combo_id=i.org_combo_id"
                            + " WHERE c.org_id=? AND c.active_flag=1 ORDER BY i.sort", unitId);
                }
                for (Map<String, Object> it : src) {
                    BigDecimal price = bd(it.get("price"));
                    int cnt = it.get("count") == null ? i(it.get("cnt"), 1) : i(it.get("count"), 1);
                    BigDecimal amount = money(price.multiply(BigDecimal.valueOf(cnt)));
                    total = total.add(amount);
                    items.add(modeItem(s(it.get("code")), s(it.get("name")), price, cnt, amount));
                }
            }
            case "PERSON" -> {
                BigDecimal unitPrice = personCount > 0
                        ? contractAmount.divide(BigDecimal.valueOf(personCount), 2, RoundingMode.HALF_UP)
                        : BigDecimal.ZERO;
                total = money(unitPrice.multiply(BigDecimal.valueOf(personCount)));
                items.add(modeItem("", "人均单价 × 计费人数（" + personCount + " 人）", unitPrice, personCount, total));
            }
            case "COMBO" -> {
                for (Map<String, Object> cb : listOfMaps(body.get("combos"))) {
                    String comboId = s(cb.get("comboId"));
                    List<Map<String, Object>> cs = rows("SELECT combo_code AS code, combo_name AS name, agreement_price AS price,"
                            + " original_price AS originalPrice FROM pe_org_combo WHERE org_combo_id=?", comboId);
                    if (cs.isEmpty()) continue;
                    Map<String, Object> c = cs.get(0);
                    int cnt = i(cb.get("count"), 0);
                    BigDecimal price = bd(c.get("price"));
                    BigDecimal amount = money(price.multiply(BigDecimal.valueOf(cnt)));
                    total = total.add(amount);
                    items.add(modeItem(s(c.get("code")), s(c.get("name")), price, cnt, amount));
                }
            }
            case "FIXED" -> {
                BigDecimal price = bd(body.get("fixedPrice"));
                int people = i(body.get("fixedPeople"), personCount);
                BigDecimal adjust = bd(body.get("adjust"));
                BigDecimal base = price.multiply(BigDecimal.valueOf(people));
                total = money(base.add(adjust));
                items.add(modeItem("", "人均定额 ¥" + money(price) + " × " + people + " 人" + (adjust.signum() == 0 ? "" : " ＋ 调整 " + money(adjust)), price, people, total));
            }
            default -> { return R.fail(BizCode.PARAM_ERROR, "未知结算口径：" + mode); }
        }

        // 折扣（几折，可空）与手填应付金额（可空）：四种口径通用，手填金额优先于折扣
        BigDecimal gross = money(total);
        BigDecimal discount = BigDecimal.TEN;
        if (body.get("discount") != null && !s(body.get("discount")).isBlank()) {
            discount = bd(body.get("discount"));
            if (discount.signum() <= 0) discount = BigDecimal.TEN;
            if (discount.compareTo(BigDecimal.TEN) > 0) discount = BigDecimal.TEN;
            total = money(total.multiply(discount).divide(BigDecimal.TEN, 2, RoundingMode.HALF_UP));
        }
        if (body.get("finalAmount") != null && !s(body.get("finalAmount")).isBlank()) {
            BigDecimal manual = bd(body.get("finalAmount"));
            if (manual.signum() >= 0) total = money(manual);
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("mode", mode);
        out.put("modeName", modeName(mode));
        out.put("items", items);
        out.put("personCount", personCount);
        out.put("gross", gross);
        out.put("discount", discount.setScale(2, RoundingMode.HALF_UP));
        out.put("total", money(total));
        out.put("contractAmount", money(contractAmount));
        out.put("diff", money(total.subtract(contractAmount)));
        out.put("discountText", discountText(contractAmount, total));
        return R.ok(out);
    }

    private static Map<String, Object> modeItem(String code, String name, BigDecimal price, int count, BigDecimal amount) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("code", code); m.put("name", name); m.put("price", money(price)); m.put("count", count); m.put("amount", money(amount));
        return m;
    }

    private static String modeName(String mode) {
        return switch (mode) {
            case "PERSON" -> "按人员结算";
            case "COMBO" -> "按套餐结算";
            case "FIXED" -> "定额结算";
            default -> "按项目结算";
        };
    }

    private static String discountText(BigDecimal contractAmount, BigDecimal total) {
        if (total.compareTo(BigDecimal.ZERO) <= 0 || contractAmount.compareTo(BigDecimal.ZERO) <= 0) return "不折算（按协议价）";
        return contractAmount.multiply(BigDecimal.TEN).divide(total, 2, RoundingMode.HALF_UP).toPlainString() + " 折";
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> listOfMaps(Object o) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (o instanceof List<?> list) {
            for (Object x : list) if (x instanceof Map<?, ?> m) out.add((Map<String, Object>) m);
        }
        return out;
    }

    private int countPeople(String unitId) {
        try {
            Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM pe_person WHERE unit_id=? AND IFNULL(is_deleted,0)=0", Integer.class, unitId);
            return n == null ? 0 : n;
        } catch (Exception e) { return 0; }
    }

    private BigDecimal contractAmount(String unitId, String contractId) {
        try {
            if (!contractId.isBlank() && !"0".equals(contractId)) {
                List<Map<String, Object>> rs = rows("SELECT contract_amount FROM grp_contract WHERE id=?", contractId);
                if (!rs.isEmpty() && bd(rs.get(0).get("contract_amount")).signum() > 0) return bd(rs.get(0).get("contract_amount"));
            }
            List<Map<String, Object>> rs = rows("SELECT contract_amount FROM grp_contract WHERE company_id=? AND is_deleted=0"
                    + " ORDER BY start_date DESC LIMIT 1", unitId);
            return rs.isEmpty() ? BigDecimal.ZERO : bd(rs.get(0).get("contract_amount"));
        } catch (Exception e) { return BigDecimal.ZERO; }
    }

    /** 生成结算单（落 pe_org_settlement + 明细）。 */
    @Operation(summary = "生成结算单")
    @PostMapping("/settle/create")
    @Transactional(rollbackFor = Exception.class)
    public R<?> settleCreate(@RequestBody Map<String, Object> body) {
        String unitId = s(body.get("unitId"));
        if (unitId.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "缺少单位ID");
        R<?> previewR = settlePreview(body);
        if (!"0".equals(previewR.getCode())) return previewR;
        @SuppressWarnings("unchecked")
        Map<String, Object> pv = (Map<String, Object>) previewR.getData();
        BigDecimal total = bd(pv.get("total"));
        if (total.compareTo(BigDecimal.ZERO) <= 0) return R.fail(BizCode.BIZ_ERROR, "本次结算金额为 0，无法生成结算单");
        BigDecimal gross = bd(pv.get("gross"));
        if (gross.compareTo(total) < 0) gross = total;
        BigDecimal discountAmount = money(gross.subtract(total));

        String unitName = "";
        List<Map<String, Object>> us = rows("SELECT name FROM organization_archives WHERE organization_archives_id=?", unitId);
        if (!us.isEmpty()) unitName = s(us.get(0).get("name"));

        String mode = s(body.get("mode"));
        String no = nextSettlementNo();
        long id = idSeq.incrementAndGet();
        String periodStart = body.get("periodStart") == null ? today() : s(body.get("periodStart"));
        String periodEnd = body.get("periodEnd") == null ? today() : s(body.get("periodEnd"));
        int personCount = i(pv.get("personCount"), 0);

        jdbc.update("INSERT INTO pe_org_settlement (settlement_id, settlement_no, org_id, org_name, period_start, period_end,"
                        + " person_count, total_amount, discount_amount, receivable_amount, received_amount, unpaid_amount,"
                        + " settle_status, settle_status_name, settle_mode, contract_id, contract_amount, fixed_price, fixed_people,"
                        + " adjust_amount, mode_detail, memo, operator_name)"
                        + " VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                id, no, unitId, unitName, periodStart, periodEnd,
                personCount, total, discountAmount, total, BigDecimal.ZERO, total,
                0, "待结算", mode, s(body.get("contractId")), bd(pv.get("contractAmount")),
                body.get("fixedPrice") == null ? null : bd(body.get("fixedPrice")),
                body.get("fixedPeople") == null ? null : i(body.get("fixedPeople"), 0),
                bd(body.get("adjust")), toJson(pv.get("items")), s(body.get("memo")), operator());

        // 明细：按在册人员均摊本次结算金额，便于后续按人核销
        List<Map<String, Object>> persons = rows("SELECT pe_no, name, work_unit FROM pe_person"
                + " WHERE unit_id=? AND IFNULL(is_deleted,0)=0 ORDER BY person_id LIMIT 2000", unitId);
        if (!persons.isEmpty()) {
            BigDecimal each = total.divide(BigDecimal.valueOf(persons.size()), 2, RoundingMode.HALF_UP);
            long itemId = idSeq.incrementAndGet();
            for (Map<String, Object> p : persons) {
                jdbc.update("INSERT INTO pe_org_settlement_item (settlement_item_id, settlement_id, exam_no, person_name,"
                                + " department, combo_name, amount, paid_flag, paid_amount, exam_date)"
                                + " VALUES (?,?,?,?,?,?,?,?,?,?)",
                        itemId++, id, s(p.get("pe_no")), s(p.get("name")), "", "", each, 0, BigDecimal.ZERO, null);
            }
        }

        return R.ok(Map.of("settlementId", String.valueOf(id), "settlementNo", no, "total", money(total),
                "mode", mode, "personCount", personCount));
    }

    private String nextSettlementNo() {
        String day = new SimpleDateFormat("yyyyMMdd").format(new Date());
        String prefix = "JS" + day;
        int max = 0;
        List<String> nos = rows("SELECT settlement_no FROM pe_org_settlement WHERE settlement_no LIKE ?", prefix + "%")
                .stream().map(x -> s(x.get("settlement_no"))).toList();
        for (String n : nos) {
            if (n.length() == prefix.length() + 4) {
                try { max = Math.max(max, Integer.parseInt(n.substring(prefix.length()))); } catch (Exception ignored) { }
            }
        }
        return prefix + String.format("%04d", max + 1);
    }

    private String toJson(Object o) {
        try { return new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(o); }
        catch (Exception e) { return "[]"; }
    }

    /** 合同保存（含金额、约定人数、联系人）。 */
    @Operation(summary = "新增/修改单位合同")
    @PostMapping("/contract/save")
    @Transactional(rollbackFor = Exception.class)
    public R<?> contractSave(@RequestBody Map<String, Object> body) {
        String unitId = s(body.get("unitId"));
        String name = s(body.get("contractName")).trim();
        if (unitId.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "缺少单位ID");
        if (name.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "合同名称不能为空");
        String unitName = "";
        List<Map<String, Object>> us = rows("SELECT name FROM organization_archives WHERE organization_archives_id=?", unitId);
        if (!us.isEmpty()) unitName = s(us.get(0).get("name"));

        String id = s(body.get("contractId"));
        String no = s(body.get("contractNo")).trim();
        if (no.isEmpty()) {
            // 规则：HT + 年份后两位 + 4 位流水，例如 HT260001
            no = codeService.nextContractNo();
        }
        String start = body.get("startDate") == null ? today() : s(body.get("startDate"));
        String end = body.get("endDate") == null ? today() : s(body.get("endDate"));
        BigDecimal amount = bd(body.get("contractAmount"));
        int people = i(body.get("contractPeople"), 0);
        String contact = s(body.get("contactName"));
        String phone = s(body.get("contactPhone"));
        String examType = s(body.get("examType"));
        // 合同主体四段式字段（是否用工单位 / 付费后体检 / 主动监测 / 定额结算 / 放射体检）
        int isEmployer = body.get("isEmployer") == null ? 1 : i(body.get("isEmployer"), 1);
        int payAfter = i(body.get("payAfter"), 0);
        int activeMonitor = i(body.get("activeMonitor"), 0);
        int quotaSettle = i(body.get("quotaSettle"), 0);
        int radioExam = i(body.get("radioExam"), 0);
        // 金额：意向总价 / 预付额 / 超额比例
        BigDecimal intentAmount = bd(body.get("intentAmount"));
        BigDecimal prepayAmount = bd(body.get("prepayAmount"));
        BigDecimal overRate = bd(body.get("overRate"));
        // 人数统计七项
        int staffTotal = i(body.get("staffTotal"), 0);
        int staffFemale = i(body.get("staffFemale"), 0);
        int produceTotal = i(body.get("produceTotal"), 0);
        int produceFemale = i(body.get("produceFemale"), 0);
        int hazardTotal = i(body.get("hazardTotal"), 0);
        int hazardFemale = i(body.get("hazardFemale"), 0);
        int outsourceCount = i(body.get("outsourceCount"), 0);
        // 银行信息与备注
        String bankCard = s(body.get("bankCard"));
        String bankName = s(body.get("bankName"));
        String specialReq = s(body.get("specialReq"));
        String remark = s(body.get("remark"));

        if (id.isBlank() || "0".equals(id)) {
            long pk = idSeq.incrementAndGet();
            jdbc.update("INSERT INTO grp_contract (id, institution_id, company_id, contract_no, contract_name, start_date, end_date,"
                            + " status, exam_type, contract_amount, contract_people, contact_name, contact_phone,"
                            + " is_employer, pay_after, active_monitor, quota_settle, radio_exam,"
                            + " intent_amount, prepay_amount, over_rate,"
                            + " staff_total, staff_female, produce_total, produce_female, hazard_total, hazard_female, outsource_count,"
                            + " bank_card, bank_name, special_req, remark, created_by)"
                            + " VALUES (?,0,?,?,?,?,?,1,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,0)",
                    pk, unitId, no, name, start, end, examType, amount, people, contact, phone,
                    isEmployer, payAfter, activeMonitor, quotaSettle, radioExam,
                    intentAmount, prepayAmount, overRate,
                    staffTotal, staffFemale, produceTotal, produceFemale, hazardTotal, hazardFemale, outsourceCount,
                    bankCard, bankName, specialReq, remark);
            jdbc.update("UPDATE organization_archives SET submit_flag=1 WHERE organization_archives_id=?", unitId);
            return R.ok(Map.of("contractId", String.valueOf(pk), "contractNo", no));
        }
        jdbc.update("UPDATE grp_contract SET contract_name=?, start_date=?, end_date=?, exam_type=?,"
                        + " contract_amount=?, contract_people=?, contact_name=?, contact_phone=?,"
                        + " is_employer=?, pay_after=?, active_monitor=?, quota_settle=?, radio_exam=?,"
                        + " intent_amount=?, prepay_amount=?, over_rate=?,"
                        + " staff_total=?, staff_female=?, produce_total=?, produce_female=?,"
                        + " hazard_total=?, hazard_female=?, outsource_count=?,"
                        + " bank_card=?, bank_name=?, special_req=?, remark=? WHERE id=?",
                name, start, end, examType, amount, people, contact, phone,
                isEmployer, payAfter, activeMonitor, quotaSettle, radioExam,
                intentAmount, prepayAmount, overRate,
                staffTotal, staffFemale, produceTotal, produceFemale, hazardTotal, hazardFemale, outsourceCount,
                bankCard, bankName, specialReq, remark, id);
        return R.ok(Map.of("contractId", id, "contractNo", no));
    }

    /** 新增 / 修改单位（页面主表 + 单位抽屉的全部字段）。 */
    @Operation(summary = "新增 / 修改单位档案")
    @PostMapping("/unit/save")
    @Transactional(rollbackFor = Exception.class)
    public R<?> unitSave(@RequestBody Map<String, Object> body) {
        String id = s(body.get("unitId"));
        String name = s(body.get("name")).trim();
        if (name.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "单位名称不能为空");

        String type = s(body.get("type"));
        String area = s(body.get("area"));
        String areaCode = s(body.get("areaCode"));
        String industry = s(body.get("industry"));
        String scale = s(body.get("scale"));
        String economicType = s(body.get("economicType"));
        String orgCode = s(body.get("orgCode"));
        String credit = s(body.get("credit"));
        String legal = s(body.get("legal"));
        String contact = s(body.get("contact"));
        String phone = s(body.get("phone"));
        String introducer = s(body.get("introducer"));
        String introducerPhone = s(body.get("introducerPhone"));
        String email = s(body.get("email"));
        String fax = s(body.get("fax"));
        String postCode = s(body.get("postCode"));
        String manager = s(body.get("manager"));
        String level = s(body.get("level"));
        String addr = s(body.get("addr"));
        String remark = s(body.get("remark"));
        // 单位窗体（按老系统字段表）：法人证件号 / 是否隐藏 / 报告识别号
        String legalIdCard = s(body.get("legalIdCard"));
        int hideFlag = i(body.get("hideFlag"), 0);
        String hideFlagName = hideFlag == 1 ? "隐藏" : "非隐藏";
        String reportNo = s(body.get("reportNo"));

        if (id.isBlank() || "0".equals(id)) {
            List<Map<String, Object>> dup = rows("SELECT organization_archives_id FROM organization_archives WHERE name=?", name);
            if (!dup.isEmpty()) return R.fail(BizCode.CONFLICT, "单位名称已存在：" + name);
            // 规则：DW + 6 位流水（统一走 sys_no_seq 流水表，避免按条数生成撞号）
            String code = codeService.nextUnitCode();
            long pk = idSeq.incrementAndGet();
            jdbc.update("INSERT INTO organization_archives (organization_archives_id, organization_code, name,"
                            + " organization_type_name, area, area_code, industry_category, enterprise_scale,"
                            + " economic_type, organization_structure_code, credit_code, legal_person,"
                            + " legal_person_certificate_no, hide_flag, hide_flag_name, report_identify_no,"
                            + " contact_name, contact_phone, introducer, introducer_phone, email, fax, post_code,"
                            + " customer_manager, customer_level, address, remark, submit_flag)"
                            // area 列为 NOT NULL（无默认值），空值要落 ''，不能落 NULL
                            + " VALUES (?,?,?,?,?,NULLIF(?,''),NULLIF(?,''),NULLIF(?,''),NULLIF(?,''),"
                            + " NULLIF(?,''),NULLIF(?,''),NULLIF(?,''),NULLIF(?,''),?,?,NULLIF(?,''),"
                            + " NULLIF(?,''),NULLIF(?,''),NULLIF(?,''),NULLIF(?,''),NULLIF(?,''),NULLIF(?,''),"
                            + " NULLIF(?,''),NULLIF(?,''),NULLIF(?,''),NULLIF(?,''),NULLIF(?,''),0)",
                    pk, code, name, type, area, areaCode, industry, scale,
                    economicType, orgCode, credit, legal,
                    legalIdCard, hideFlag, hideFlagName, reportNo,
                    contact, phone, introducer, introducerPhone, email, fax, postCode,
                    manager, level, addr, remark);
            return R.ok(Map.of("unitId", String.valueOf(pk), "code", code, "name", name));
        }
        List<Map<String, Object>> old = rows("SELECT organization_code, legal_person_certificate_no AS legalIdCard,"
                + " IFNULL(hide_flag,0) AS hideFlag, report_identify_no AS reportNo"
                + " FROM organization_archives WHERE organization_archives_id=?", id);
        if (old.isEmpty()) return R.fail(BizCode.PARAM_NOT_FOUND, "单位不存在：" + id);
        // 合同抽屉里的「单位信息」只提交单位部分字段，没带过来的扩展字段沿用库里原值，避免被清空
        if (!body.containsKey("legalIdCard")) legalIdCard = s(old.get(0).get("legalIdCard"));
        if (!body.containsKey("reportNo")) reportNo = s(old.get(0).get("reportNo"));
        if (!body.containsKey("hideFlag")) {
            hideFlag = i(old.get(0).get("hideFlag"), 0);
            hideFlagName = hideFlag == 1 ? "隐藏" : "非隐藏";
        }
        jdbc.update("UPDATE organization_archives SET name=?, organization_type_name=?, area=?, area_code=NULLIF(?,''),"
                        + " industry_category=NULLIF(?,''), enterprise_scale=NULLIF(?,''), economic_type=NULLIF(?,''), organization_structure_code=NULLIF(?,''),"
                        + " credit_code=NULLIF(?,''), legal_person=NULLIF(?,''), legal_person_certificate_no=NULLIF(?,''),"
                        + " hide_flag=?, hide_flag_name=?, report_identify_no=NULLIF(?,''),"
                        + " contact_name=NULLIF(?,''), contact_phone=NULLIF(?,''), introducer=NULLIF(?,''),"
                        + " introducer_phone=NULLIF(?,''), email=NULLIF(?,''), fax=NULLIF(?,''), post_code=NULLIF(?,''),"
                        + " customer_manager=NULLIF(?,''), customer_level=NULLIF(?,''), address=NULLIF(?,''), remark=NULLIF(?,'') WHERE organization_archives_id=?",
                name, type, area, areaCode, industry, scale, economicType, orgCode,
                credit, legal, legalIdCard,
                hideFlag, hideFlagName, reportNo,
                contact, phone, introducer, introducerPhone, email, fax, postCode,
                manager, level, addr, remark, id);
        return R.ok(Map.of("unitId", id, "code", s(old.get(0).get("organization_code")), "name", name));
    }

    /** 合同结算单：当前单位的收款/结算记录。 */
    @Operation(summary = "合同结算单列表")
    @GetMapping("/settle/list")
    public R<?> settleList(@RequestParam String unitId) {
        return R.ok(rows("SELECT s.settlement_id AS settleId, s.settlement_no AS settleNo, s.contract_id AS contractId,"
                + " s.settle_mode AS mode, s.total_amount AS amount, s.receivable_amount AS receivable,"
                + " s.received_amount AS received, s.unpaid_amount AS unpaid, s.person_count AS personCount,"
                + " IFNULL(s.settle_status_name, s.settle_status) AS status,"
                + " DATE_FORMAT(IFNULL(s.settle_time, s.create_time),'%Y-%m-%d') AS created"
                + " FROM pe_org_settlement s WHERE s.org_id=? ORDER BY s.settlement_id DESC LIMIT 200", unitId));
    }

    /** 设置单位隐藏 / 显示。 */
    @Operation(summary = "单位隐藏 / 显示")
    @PostMapping("/unit/hide")
    @Transactional(rollbackFor = Exception.class)
    public R<?> unitHide(@RequestBody Map<String, Object> body) {
        String id = s(body.get("unitId"));
        int hide = i(body.get("hideFlag"), 0);
        if (id.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "缺少单位ID");
        int n = jdbc.update("UPDATE organization_archives SET hide_flag=?, hide_flag_name=? WHERE organization_archives_id=?",
                hide, hide == 1 ? "隐藏" : "非隐藏", id);
        if (n == 0) return R.fail(BizCode.PARAM_NOT_FOUND, "单位不存在：" + id);
        return R.ok(Map.of("unitId", id, "hideFlag", hide));
    }

    /** 社会信用代码查重：单位窗体信用代码后的「查询」按钮，返回已使用该代码的单位（可一键带入）。 */
    @Operation(summary = "按社会信用代码查重")
    @GetMapping("/unit/credit-check")
    public R<?> creditCheck(@RequestParam(required = false) String credit) {
        String c = s(credit).trim();
        if (c.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "请先填写社会信用代码");
        List<Map<String, Object>> list = rows("SELECT organization_archives_id AS unitId, organization_code AS code, name,"
                + " IFNULL(contact_name,'') AS contact, IFNULL(contact_phone,'') AS phone,"
                + " IFNULL(organization_type_name,'') AS type, IFNULL(area,'') AS area, IFNULL(area_code,'') AS areaCode"
                + " FROM organization_archives WHERE UPPER(IFNULL(credit_code,''))=UPPER(?) LIMIT 20", c);
        return R.ok(Map.of("records", list, "total", list.size()));
    }

    /** 删除单位合同（软删）。 */
    @Operation(summary = "删除单位合同")
    @PostMapping("/contract/delete")
    @Transactional(rollbackFor = Exception.class)
    public R<?> contractDelete(@RequestBody Map<String, Object> body) {
        String id = s(body.get("contractId"));
        if (id.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "缺少合同ID");
        int n = jdbc.update("UPDATE grp_contract SET is_deleted=1 WHERE id=?", id);
        if (n == 0) return R.fail(BizCode.PARAM_NOT_FOUND, "合同不存在：" + id);
        return R.ok(Map.of("contractId", id, "deleted", n));
    }

    /** 单位台账导出（CSV，带 BOM）。 */
    @Operation(summary = "导出单位台账 CSV")
    @GetMapping("/ledger.csv")
    public void ledger(HttpServletResponse resp) throws java.io.IOException {
        List<Map<String, Object>> list = rows("SELECT a.organization_code AS code, a.name, a.organization_type_name AS type,"
                + " a.area, IFNULL(a.contact_name,'') AS contact, IFNULL(a.contact_phone,'') AS phone,"
                + " (SELECT COUNT(*) FROM pe_person p WHERE p.unit_id=a.organization_archives_id AND IFNULL(p.is_deleted,0)=0) AS people,"
                + " (SELECT COUNT(*) FROM grp_contract c WHERE c.company_id=a.organization_archives_id AND c.is_deleted=0) AS contracts,"
                + " (SELECT IFNULL(SUM(e.total_receivable),0) FROM pe_person p JOIN pe_exam_order e ON e.person_id=p.person_id"
                + "    WHERE p.unit_id=a.organization_archives_id) AS amount,"
                + " (SELECT IFNULL(SUM(GREATEST(IFNULL(e.total_receivable,0)-IFNULL(e.total_paid,0),0)),0)"
                + "    FROM pe_person p JOIN pe_exam_order e ON e.person_id=p.person_id WHERE p.unit_id=a.organization_archives_id) AS pending"
                + " FROM organization_archives a WHERE a.hide_flag=0 ORDER BY a.organization_archives_id");
        resp.setContentType("text/csv;charset=UTF-8");
        resp.setHeader("Content-Disposition", "attachment; filename=unit-ledger.csv");
        StringBuilder sb = new StringBuilder("\uFEFF单位编码,单位名称,单位类型,地区,联系人,联系电话,在册人数,合同数,合同金额,待结算\n");
        for (Map<String, Object> m : list) {
            sb.append(String.join(",", csv(s(m.get("code"))), csv(s(m.get("name"))), csv(s(m.get("type"))),
                    csv(s(m.get("area"))), csv(s(m.get("contact"))), csv(s(m.get("phone"))),
                    s(m.get("people")), s(m.get("contracts")), s(m.get("amount")), s(m.get("pending")))).append('\n');
        }
        resp.getWriter().write(sb.toString());
    }

    private static String csv(String v) { return "\"" + v.replace("\"", "\"\"") + "\""; }
}
