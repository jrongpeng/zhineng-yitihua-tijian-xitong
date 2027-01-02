package com.hms.admin.controller;

import com.hms.admin.service.DeptOrder;
import com.hms.common.core.BizCode;
import com.hms.common.core.R;
import com.hms.security.context.LoginUser;
import com.hms.security.context.LoginUserContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 在检管理1（人员列表 + 展开组合项目 / HIS 结算）页面的后端能力。
 *
 * <p>页面根元素：左侧人员表（体检号/姓名/性别/年龄/单位合同/套餐/总价/备注/指引单号）、
 * 展开区的组合项目明细与 HIS 结算、行操作（删除/详情/修改）、个人结算、HIS 收费/退费/反结算、单据打印。</p>
 *
 * <p>数据来源：pe_person + pe_exam_order + pe_order_item + pe_order_item_sub + pe_payment，
 * HIS 结算落新增表 pe_his_settlement。</p>
 *
 * @author hms
 */
@RestController
@RequestMapping("/admin/v2/inspect")
@Tag(name = "在检管理1", description = "在检人员列表、组合项目、个人结算、HIS 结算、单据打印")
public class InspectManageController {

    private static final Logger log = LoggerFactory.getLogger(InspectManageController.class);

    private final JdbcTemplate jdbc;
    private final AtomicLong idSeq = new AtomicLong(System.currentTimeMillis() + 3_000_000L);

    public InspectManageController(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    private List<Map<String, Object>> rows(String sql, Object... args) {
        try { return jdbc.queryForList(sql, args); } catch (Exception e) { log.warn("SQL 失败: {}", e.getMessage()); return new ArrayList<>(); }
    }
    private static String s(Object o) { return o == null ? "" : String.valueOf(o); }
    private static int i(Object o, int d) {
        if (o == null) return d;
        if (o instanceof Number n) return n.intValue();
        try { return new BigDecimal(String.valueOf(o).trim()).intValue(); } catch (Exception e) { return d; }
    }
    private static BigDecimal bd(Object o) {
        if (o == null) return BigDecimal.ZERO;
        try { return new BigDecimal(String.valueOf(o)); } catch (Exception e) { return BigDecimal.ZERO; }
    }
    private static BigDecimal money(BigDecimal v) { return v.setScale(2, RoundingMode.HALF_UP); }
    private String operator() {
        LoginUser u = LoginUserContext.get();
        return u == null || u.getUsername() == null ? "系统" : u.getUsername();
    }
    private String now() { return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new Date()); }

    /** 根列表：分页 + 列头筛选 + 底部男女/总价统计。 */
    @Operation(summary = "在检人员分页列表（含统计）")
    @GetMapping("/page")
    public R<?> page(@RequestParam(defaultValue = "") String keyword,
                     @RequestParam(defaultValue = "") String sex,
                     @RequestParam(defaultValue = "") String unit,
                     @RequestParam(defaultValue = "") String pkg,
                     @RequestParam(defaultValue = "") String settle,
                     @RequestParam(defaultValue = "1") int current,
                     @RequestParam(defaultValue = "20") int size) {
        StringBuilder where = new StringBuilder(" WHERE IFNULL(p.is_deleted,0)=0");
        List<Object> args = new ArrayList<>();
        if (!keyword.isBlank()) {
            where.append(" AND (p.pe_no LIKE ? OR p.name LIKE ? OR IFNULL(p.phone,'') LIKE ?)");
            String like = "%" + keyword.trim() + "%";
            args.add(like); args.add(like); args.add(like);
        }
        if ("男".equals(sex) || "女".equals(sex)) { where.append(" AND p.sex_flag=?"); args.add("女".equals(sex) ? "2" : "1"); }
        if (!unit.isBlank()) { where.append(" AND IFNULL(p.work_unit,'') LIKE ?"); args.add("%" + unit.trim() + "%"); }
        // 套餐名：先取订单上的套餐，订单还没出（单位名单刚导入/刚登记）就退到人员的单位套餐名，
        // 免得「单位登记1 已导入人员」里有套餐、这里却显示「—」两处对不上
        if (!pkg.isBlank()) {
            where.append(" AND (IFNULL(e.package_name,'') LIKE ? OR IFNULL(p.unit_package_name,'') LIKE ?)");
            args.add("%" + pkg.trim() + "%");
            args.add("%" + pkg.trim() + "%");
        }
        if ("待结算".equals(settle)) where.append(" AND IFNULL(e.total_receivable,0)>IFNULL(e.total_paid,0)");
        if ("已结清".equals(settle)) where.append(" AND IFNULL(e.total_receivable,0)<=IFNULL(e.total_paid,0)");

        String from = " FROM pe_person p"
                + " LEFT JOIN pe_exam_order e ON e.order_id=(SELECT MAX(x.order_id) FROM pe_exam_order x WHERE x.person_id=p.person_id)"
                + where;

        Long total = 0L;
        try { total = jdbc.queryForObject("SELECT COUNT(*)" + from, Long.class, args.toArray()); } catch (Exception ignored) { }

        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(Math.max(0, (current - 1) * size));
        pageArgs.add(Math.min(200, Math.max(1, size)));
        List<Map<String, Object>> records = rows("SELECT p.person_id AS personId, p.pe_no AS no, p.name,"
                + " CASE p.sex_flag WHEN '2' THEN '女' ELSE '男' END AS sex, p.age, IFNULL(p.work_unit,'') AS unit,"
                + " p.dept_name AS dept, IFNULL(p.remark,'') AS remark, IFNULL(p.guide_no,'') AS clinicNo,"
                + " p.user_level_flag AS userLevel, e.order_id AS orderId,"
                + " IFNULL(NULLIF(e.package_name,''), IFNULL(p.unit_package_name,'')) AS pkgName,"
                + " IFNULL(e.total_receivable,0) AS total, IFNULL(e.total_paid,0) AS paid,"
                + " IFNULL(e.total_origin,0) AS originalPrice, IFNULL(e.operator,'') AS operator,"
                + " p.archive_no AS archiveNo, p.id_card_no AS idCard, IFNULL(p.phone,'') AS phone,"
                + " p.person_status AS personStatus,"
                + " CASE WHEN p.person_status IS NULL OR p.person_status IN ('10','20') THEN '已登记'"
                + "   WHEN p.person_status IN ('30') THEN '在检' WHEN p.person_status IN ('40') THEN '预总检通过'"
                + "   WHEN p.person_status IN ('50','60') THEN '总检' WHEN p.person_status IN ('70') THEN '总审'"
                + "   WHEN p.person_status IN ('80','90') THEN '可发报告' WHEN p.person_status IN ('100','110') THEN '已发报告'"
                + "   ELSE '已登记' END AS statusText,"
                + " DATE_FORMAT(IFNULL(p.register_date, DATE(e.register_time)), '%Y-%m-%d') AS regDate,"
                + " DATE_FORMAT(p.exam_date, '%Y-%m-%d') AS examDate,"
                + " DATE_FORMAT(p.chief_date, '%Y-%m-%d') AS chiefDate,"
                + " DATE_FORMAT(p.audit_date, '%Y-%m-%d') AS auditDate,"
                + " DATE_FORMAT(COALESCE("
                + "   (SELECT MAX(t.print_time) FROM pe_print_task t WHERE t.exam_no = p.pe_no AND t.print_type = 5),"
                + "   (SELECT MAX(r.publish_time) FROM exam_report r WHERE r.visit_no = p.pe_no)"
                + " ), '%Y-%m-%d') AS reportPrintDate,"
                + " IFNULL((SELECT c.contract_name FROM grp_contract c WHERE c.is_deleted=0 AND c.company_id=p.unit_id"
                + "    ORDER BY c.start_date DESC LIMIT 1), IFNULL(p.contract_name,'')) AS contract,"
                + " (SELECT COUNT(*) FROM pe_order_item oi WHERE oi.order_id=e.order_id AND (oi.parent_item_id=0 OR oi.parent_item_id IS NULL)) AS comboCount"
                + from + " ORDER BY p.person_id DESC LIMIT ?,?", pageArgs.toArray());

        for (Map<String, Object> m : records) {
            BigDecimal t = bd(m.get("total"));
            BigDecimal paid = bd(m.get("paid"));
            boolean settled = t.signum() > 0 && paid.compareTo(t) >= 0;
            m.put("settled", settled ? "已结算" : "未结算");
            m.put("paidState", paid.signum() > 0 ? "已付费" : "未付费");
            m.put("vip", "3".equals(s(m.get("userLevel"))) || "VIP".equalsIgnoreCase(s(m.get("userLevel"))));
        }

        List<Map<String, Object>> st = rows("SELECT"
                + " SUM(CASE WHEN p.sex_flag='1' THEN 1 ELSE 0 END) male,"
                + " SUM(CASE WHEN p.sex_flag='2' THEN 1 ELSE 0 END) female,"
                + " COUNT(*) totalCount, IFNULL(SUM(IFNULL(e.total_receivable,0)),0) amountSum" + from);
        Map<String, Object> stats = st.isEmpty() ? new LinkedHashMap<>() : new LinkedHashMap<>(st.get(0));
        stats.putIfAbsent("male", 0); stats.putIfAbsent("female", 0); stats.putIfAbsent("totalCount", 0); stats.putIfAbsent("amountSum", 0);

        return R.ok(Map.of("records", records, "total", total == null ? 0 : total,
                "current", current, "size", size, "stats", stats));
    }

    /** 展开区：组合项目明细 + 逐项 + HIS 结算。 */
    @Operation(summary = "在检人员明细（组合项目 / HIS 结算）")
    @GetMapping("/detail")
    public R<?> detail(@RequestParam String no) {
        List<Map<String, Object>> ps = rows("SELECT p.person_id AS personId, p.pe_no AS no, p.name,"
                + " CASE p.sex_flag WHEN '2' THEN '女' ELSE '男' END AS sex, p.age, p.work_unit AS unit,"
                + " p.dept_name AS dept, p.phone, p.remark, IFNULL(p.guide_no,'') AS clinicNo, p.exam_date"
                + " FROM pe_person p WHERE p.pe_no=? AND IFNULL(p.is_deleted,0)=0 ORDER BY p.person_id DESC LIMIT 1", no);
        if (ps.isEmpty()) return R.fail(BizCode.PARAM_NOT_FOUND, "未找到体检号：" + no);
        Map<String, Object> person = new LinkedHashMap<>(ps.get(0));

        List<Map<String, Object>> os = rows("SELECT order_id AS orderId, package_name AS pkgName,"
                + " total_origin, total_discount, total_receivable, total_paid, status,"
                + " DATE_FORMAT(register_time,'%Y-%m-%d') AS registerDate"
                + " FROM pe_exam_order WHERE person_id=? ORDER BY order_id DESC LIMIT 1", person.get("personId"));
        Map<String, Object> order = os.isEmpty() ? new LinkedHashMap<>() : new LinkedHashMap<>(os.get(0));
        person.put("order", order);

        Long orderId = order.get("orderId") == null ? null : ((Number) order.get("orderId")).longValue();
        List<Map<String, Object>> combos = new ArrayList<>();
        if (orderId != null) {
            combos = rows("SELECT oi.item_id AS itemId, oi.source_id AS code, oi.name_snapshot AS name,"
                    + " oi.dept_name_snapshot AS dept, oi.origin_price AS origin, oi.discount, oi.final_price AS final,"
                    + " oi.qty, oi.exec_status AS execStatus, oi.pay_status AS payStatus,"
                    + " IFNULL((SELECT pc.sort_no FROM pe_combo pc WHERE pc.combo_code = oi.source_id),9999) AS sortNo,"
                    + DeptOrder.deptSortSelect("oi.dept_name_snapshot")
                    + " FROM pe_order_item oi WHERE oi.order_id=? AND (oi.parent_item_id=0 OR oi.parent_item_id IS NULL)"
                    + " ORDER BY " + DeptOrder.deptSort("oi.dept_name_snapshot") + ", " + DeptOrder.deptName("oi.dept_name_snapshot")
                    + ", IFNULL((SELECT pc.sort_no FROM pe_combo pc WHERE pc.combo_code = oi.source_id),9999)"
                    + ", " + DeptOrder.comboName("oi.name_snapshot") + ", oi.item_id", orderId);
            for (Map<String, Object> c : combos) {
                BigDecimal disc = bd(c.get("discount"));
                c.put("disc", disc.multiply(BigDecimal.valueOf(100)).setScale(2, RoundingMode.HALF_UP));
                int es = i(c.get("execStatus"), 0);
                c.put("st", es == 2 ? "已检" : (es == 1 ? "在检" : "登记"));
                List<Map<String, Object>> subs = rows("SELECT sub_id AS subId, sub_name AS name, dept_name AS dept,"
                        + " price, barcode, exec_status AS execStatus FROM pe_order_item_sub WHERE item_id=? ORDER BY sort_no, sub_id",
                        c.get("itemId"));
                c.put("subs", subs);
            }
            person.put("combos", combos);
        } else {
            person.put("combos", combos);
        }

        List<Map<String, Object>> his = rows("SELECT id, settle_no AS settleNo, pay_no AS payNo, person_name AS personName,"
                + " settle_status AS settleStatus, pay_status AS payStatus, pay_way AS payWay, settle_way AS settleWay,"
                + " amount, reverse_flag AS reverseFlag, refund_flag AS refundFlag,"
                + " DATE_FORMAT(created_at,'%Y-%m-%d %H:%i') AS createdAt"
                + " FROM pe_his_settlement WHERE visit_no=? AND IFNULL(is_deleted,0)=0 ORDER BY id DESC", no);
        // 结算口径：存在未反结算、未退费的 HIS 结算单；付费口径：存在未反收款的收款记录。两者相互独立。
        boolean settled = his.stream().anyMatch(h -> !"1".equals(s(h.get("reverseFlag"))) && !"1".equals(s(h.get("refundFlag")))
                && !"已反结算".equals(s(h.get("settleStatus"))));
        List<Map<String, Object>> pays = rows("SELECT pay_id AS payId, pay_type AS payType, amount, cashier,"
                + " DATE_FORMAT(pay_time,'%Y-%m-%d %H:%i') AS payTime, reverse_flag AS reverseFlag"
                + " FROM pe_payment WHERE order_id=? ORDER BY pay_id DESC", orderId);
        boolean paid = pays.stream().anyMatch(p -> !"1".equals(s(p.get("reverseFlag"))));
        for (Map<String, Object> c : combos) {
            c.put("settle", settled ? "已结算" : "未结算");
            c.put("pay", paid ? "已付费" : "未付费");
        }
        person.put("his", his);
        person.put("pays", pays);
        return R.ok(person);
    }

    /** 行操作：删除（软删）。 */
    @Operation(summary = "删除在检人员（软删）")
    @PostMapping("/delete")
    @Transactional(rollbackFor = Exception.class)
    public R<?> delete(@RequestBody Map<String, Object> body) {
        String no = s(body.get("no"));
        if (no.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "缺少体检号");
        int n = jdbc.update("UPDATE pe_person SET is_deleted=1 WHERE pe_no=?", no);
        if (n == 0) return R.fail(BizCode.PARAM_NOT_FOUND, "体检号不存在：" + no);
        jdbc.update("UPDATE pe_exam_order SET status='9' WHERE person_id IN (SELECT person_id FROM (SELECT person_id FROM pe_person WHERE pe_no=?) t)", no);
        return R.ok(Map.of("no", no, "deleted", n));
    }

    /** 行操作：修改人员信息（含套餐名称）。 */
    @Operation(summary = "修改在检人员信息")
    @PostMapping("/update")
    @Transactional(rollbackFor = Exception.class)
    public R<?> update(@RequestBody Map<String, Object> body) {
        String no = s(body.get("no"));
        String name = s(body.get("name")).trim();
        if (no.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "缺少体检号");
        if (name.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "姓名不能为空");
        List<Map<String, Object>> ps = rows("SELECT person_id FROM pe_person WHERE pe_no=? ORDER BY person_id DESC LIMIT 1", no);
        if (ps.isEmpty()) return R.fail(BizCode.PARAM_NOT_FOUND, "体检号不存在：" + no);
        Long personId = ((Number) ps.get(0).get("person_id")).longValue();

        String sexFlag = "女".equals(s(body.get("sex"))) ? "2" : "1";
        jdbc.update("UPDATE pe_person SET name=?, sex_flag=?, age=?, phone=?, work_unit=?, remark=? WHERE person_id=?",
                name, sexFlag,
                body.get("age") == null ? null : i(body.get("age"), 0),
                s(body.get("phone")), s(body.get("unit")), s(body.get("remark")), personId);

        if (body.get("pkgName") != null && !s(body.get("pkgName")).isBlank()) {
            jdbc.update("UPDATE pe_exam_order SET package_name=? WHERE order_id=(SELECT order_id FROM"
                    + " (SELECT MAX(order_id) order_id FROM pe_exam_order WHERE person_id=?) t)", s(body.get("pkgName")), personId);
        }
        return R.ok(Map.of("no", no, "name", name));
    }

    /** 个人结算：收款。 */
    @Operation(summary = "个人结算收款")
    @PostMapping("/pay")
    @Transactional(rollbackFor = Exception.class)
    public R<?> pay(@RequestBody Map<String, Object> body) {
        String no = s(body.get("no"));
        BigDecimal amount = bd(body.get("amount"));
        if (no.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "缺少体检号");
        if (amount.signum() <= 0) return R.fail(BizCode.PARAM_ERROR, "收款金额必须大于 0");
        Long orderId = latestOrderId(no);
        if (orderId == null) return R.fail(BizCode.PARAM_NOT_FOUND, "该体检号没有登记单，无法收费");

        // 防重复收款：已收（未反结算）合计达到应收时不允许再收，避免一条流水叠加两次把实收翻倍
        BigDecimal receivable = jdbc.queryForObject(
                "SELECT IFNULL(total_receivable,0) FROM pe_exam_order WHERE order_id=?", BigDecimal.class, orderId);
        BigDecimal paid = jdbc.queryForObject(
                "SELECT IFNULL(SUM(amount),0) FROM pe_payment WHERE order_id=? AND IFNULL(reverse_flag,0)=0",
                BigDecimal.class, orderId);
        if (receivable == null) receivable = BigDecimal.ZERO;
        if (paid == null) paid = BigDecimal.ZERO;
        if (paid.compareTo(receivable) >= 0)
            return R.fail(BizCode.BIZ_ERROR, "该体检号已收款 " + paid.toPlainString()
                    + " 元，达到应收 " + receivable.toPlainString() + " 元，如需改价请先反结算");
        if (paid.add(money(amount)).compareTo(receivable) > 0)
            return R.fail(BizCode.BIZ_ERROR, "本次收款超出剩余应收 "
                    + receivable.subtract(paid).toPlainString() + " 元");

        long payId = idSeq.incrementAndGet();
        String payType = s(body.get("payType")).isEmpty() ? "1" : s(body.get("payType"));
        jdbc.update("INSERT INTO pe_payment (pay_id, order_id, pay_type, amount, cashier) VALUES (?,?,?,?,?)",
                payId, orderId, payType, money(amount), operator());
        // 累计实收按「未反结算的收款流水」重算，避免反结算后再收款出现重复累计
        jdbc.update("UPDATE pe_exam_order SET total_paid=(SELECT IFNULL(SUM(amount),0) FROM pe_payment"
                + " WHERE order_id=? AND IFNULL(reverse_flag,0)=0) WHERE order_id=?", orderId, orderId);
        // 明细付费状态：前端勾选了哪些项目就只标记哪些，未传则整单标记
        List<String> itemIds = new ArrayList<>();
        if (body.get("itemIds") instanceof List<?> l) for (Object x : l) { String v = s(x); if (!v.isEmpty()) itemIds.add(v); }
        int itemCount = 0;
        if (!itemIds.isEmpty()) {
            for (String iid : itemIds) {
                itemCount += jdbc.update("UPDATE pe_order_item SET pay_status='1' WHERE item_id=? AND order_id=?", iid, orderId);
            }
        } else {
            itemCount = jdbc.update("UPDATE pe_order_item SET pay_status='1' WHERE order_id=?"
                    + " AND parent_item_id=0 AND IFNULL(item_type,'2')<>'1'", orderId);
        }
        BigDecimal paidAfter = paidOf(orderId);
        // 个人结算同步生成/更新 HIS 结算子表记录，展开行「HIS 结算」不再是暂无数据
        String payWay = switch (payType) {
            case "2" -> "微信";
            case "3" -> "支付宝";
            case "4" -> "银行卡";
            case "5" -> "单位挂账";
            default -> "现金";
        };
        List<Map<String, Object>> old = rows("SELECT id, settle_no FROM pe_his_settlement WHERE visit_no=?"
                + " AND IFNULL(is_deleted,0)=0 ORDER BY id DESC LIMIT 1", no);
        String settleNo = old.isEmpty() || s(old.get(0).get("settle_no")).isEmpty()
                ? "JS" + new SimpleDateFormat("yyyyMMdd").format(new Date()) + String.format("%04d", payId % 10000)
                : s(old.get(0).get("settle_no"));
        if (old.isEmpty()) {
            jdbc.update("INSERT INTO pe_his_settlement (visit_no, order_id, pay_no, person_name, settle_no,"
                            + " settle_status, pay_status, pay_way, settle_way, amount, operator)"
                            + " VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                    no, orderId, no, nameOf(no), settleNo, "已结算", "已支付", payWay, "个人结算", money(paidAfter), operator());
        } else {
            jdbc.update("UPDATE pe_his_settlement SET amount=?, settle_status='已结算', pay_status='已支付',"
                    + " pay_way=?, settle_way='个人结算', reverse_flag=0, refund_flag=0 WHERE id=?",
                    money(paidAfter), payWay, old.get(0).get("id"));
        }
        return R.ok(Map.of("payId", String.valueOf(payId), "paid", money(paidAfter), "orderId", String.valueOf(orderId),
                "settleNo", settleNo, "payWay", payWay, "items", itemCount));
    }

    /** 个人结算：反结算（退费冲销）。 */
    @Operation(summary = "个人结算反结算")
    @PostMapping("/pay/reverse")
    @Transactional(rollbackFor = Exception.class)
    public R<?> payReverse(@RequestBody Map<String, Object> body) {
        String payId = s(body.get("payId"));
        if (payId.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "缺少收款记录ID");
        List<Map<String, Object>> ps = rows("SELECT order_id, amount, reverse_flag FROM pe_payment WHERE pay_id=?", payId);
        if (ps.isEmpty()) return R.fail(BizCode.PARAM_NOT_FOUND, "收款记录不存在：" + payId);
        if (i(ps.get(0).get("reverse_flag"), 0) == 1) return R.fail(BizCode.BIZ_ERROR, "该笔收款已反结算");
        Long orderId = ((Number) ps.get(0).get("order_id")).longValue();
        BigDecimal amount = bd(ps.get(0).get("amount"));
        jdbc.update("UPDATE pe_payment SET reverse_flag=1 WHERE pay_id=?", payId);
        jdbc.update("UPDATE pe_exam_order SET total_paid=GREATEST(IFNULL(total_paid,0)-?,0) WHERE order_id=?", money(amount), orderId);
        return R.ok(Map.of("payId", payId, "reversed", amount, "paid", money(paidOf(orderId))));
    }

    private Long latestOrderId(String no) {
        List<Map<String, Object>> os = rows("SELECT e.order_id FROM pe_exam_order e JOIN pe_person p ON p.person_id=e.person_id"
                + " WHERE p.pe_no=? AND IFNULL(p.is_deleted,0)=0 ORDER BY e.order_id DESC LIMIT 1", no);
        return os.isEmpty() ? null : ((Number) os.get(0).get("order_id")).longValue();
    }

    private BigDecimal paidOf(Long orderId) {
        List<Map<String, Object>> os = rows("SELECT IFNULL(total_paid,0) paid FROM pe_exam_order WHERE order_id=?", orderId);
        return os.isEmpty() ? BigDecimal.ZERO : bd(os.get(0).get("paid"));
    }

    /** HIS 结算：生成/更新结算单。 */
    @Operation(summary = "HIS 结算")
    @PostMapping("/his/settle")
    @Transactional(rollbackFor = Exception.class)
    public R<?> hisSettle(@RequestBody Map<String, Object> body) {
        String no = s(body.get("no"));
        if (no.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "缺少体检号");
        Long orderId = latestOrderId(no);
        BigDecimal amount = amountOf(orderId);
        if (amount.signum() <= 0) return R.fail(BizCode.BIZ_ERROR, "该体检号没有应收金额，无法结算");
        List<Map<String, Object>> old = rows("SELECT id FROM pe_his_settlement WHERE visit_no=? AND IFNULL(is_deleted,0)=0"
                + " ORDER BY id DESC LIMIT 1", no);
        String settleNo = "JS" + new SimpleDateFormat("yyyyMMdd").format(new Date()) + String.format("%04d", idSeq.incrementAndGet() % 10000);
        String way = s(body.get("way")).isEmpty() ? "HIS" : s(body.get("way"));
        if (old.isEmpty()) {
            jdbc.update("INSERT INTO pe_his_settlement (visit_no, order_id, pay_no, person_name, settle_no,"
                            + " settle_status, pay_status, pay_way, settle_way, amount, operator)"
                            + " VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                    no, orderId, no, nameOf(no), settleNo, "已结算", "已支付", way, way, money(amount), operator());
        } else {
            jdbc.update("UPDATE pe_his_settlement SET settle_no=?, settle_way=?, amount=?, settle_status='已结算',"
                    + " pay_status='已支付', reverse_flag=0, refund_flag=0 WHERE id=?", settleNo, way, money(amount), old.get(0).get("id"));
        }
        return R.ok(Map.of("no", no, "settleNo", settleNo, "amount", money(amount), "way", way));
    }

    /** HIS 收费 / 退费 / 反结算（反结算与退费同时回冲收款、恢复明细为未付费）。 */
    @Operation(summary = "HIS 收费 / 退费 / 反结算")
    @PostMapping("/his/operate")
    @Transactional(rollbackFor = Exception.class)
    public R<?> hisOperate(@RequestBody Map<String, Object> body) {
        String no = s(body.get("no"));
        String action = s(body.get("action"));
        if (no.isEmpty() || action.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "缺少体检号或操作类型");
        if (!"charge".equals(action) && !"refund".equals(action) && !"reverse".equals(action)) {
            return R.fail(BizCode.PARAM_ERROR, "未知操作：" + action);
        }
        Long orderId = latestOrderId(no);
        if (orderId == null) return R.fail(BizCode.PARAM_NOT_FOUND, "该体检号没有登记单");
        List<Map<String, Object>> rs = rows("SELECT id, amount FROM pe_his_settlement"
                + " WHERE visit_no=? AND IFNULL(is_deleted,0)=0 ORDER BY id DESC LIMIT 1", no);
        Long hsId = rs.isEmpty() ? null : ((Number) rs.get(0).get("id")).longValue();

        BigDecimal reversed = BigDecimal.ZERO;
        int itemCount = 0;
        if ("reverse".equals(action) || "refund".equals(action)) {
            // 回冲收款：已收的每笔 pe_payment 置反结算，同步扣减订单实收
            List<Map<String, Object>> pays = rows("SELECT pay_id, amount FROM pe_payment"
                    + " WHERE order_id=? AND IFNULL(reverse_flag,0)=0", orderId);
            for (Map<String, Object> p : pays) {
                BigDecimal amt = bd(p.get("amount"));
                jdbc.update("UPDATE pe_payment SET reverse_flag=1 WHERE pay_id=?", p.get("pay_id"));
                reversed = reversed.add(amt);
            }
            if (reversed.signum() > 0) {
                jdbc.update("UPDATE pe_exam_order SET total_paid=(SELECT IFNULL(SUM(amount),0) FROM pe_payment"
                        + " WHERE order_id=? AND IFNULL(reverse_flag,0)=0) WHERE order_id=?", orderId, orderId);
            }
            itemCount = jdbc.update("UPDATE pe_order_item SET pay_status='0' WHERE order_id=?"
                    + " AND parent_item_id=0 AND IFNULL(item_type,'2')<>'1'", orderId);
        }
        if (hsId == null) {
            if ("reverse".equals(action) || "refund".equals(action)) {
                if (reversed.signum() == 0 && itemCount == 0) return R.fail(BizCode.PARAM_NOT_FOUND, "该体检号没有可反结算的结算记录或收款");
                return R.ok(Map.of("no", no, "action", action, "reversed", money(reversed),
                        "items", itemCount, "settleNo", ""));
            }
            return R.fail(BizCode.PARAM_NOT_FOUND, "该体检号还没有 HIS 结算记录");
        }

        switch (action) {
            case "charge" -> {
                // 收费：把尚未收的差额补一笔现金收款，使「已结算/已支付」与金额、收款流水一致
                BigDecimal due = amountOf(orderId).subtract(paidOf(orderId));
                if (due.signum() > 0) {
                    long payId = idSeq.incrementAndGet();
                    jdbc.update("INSERT INTO pe_payment (pay_id, order_id, pay_type, amount, cashier) VALUES (?,?,?,?,?)",
                            payId, orderId, "1", money(due), operator());
                    jdbc.update("UPDATE pe_exam_order SET total_paid=(SELECT IFNULL(SUM(amount),0) FROM pe_payment"
                            + " WHERE order_id=? AND IFNULL(reverse_flag,0)=0) WHERE order_id=?", orderId, orderId);
                }
                jdbc.update("UPDATE pe_his_settlement SET settle_status='已结算', pay_status='已支付',"
                        + " amount=?, pay_way=CASE WHEN pay_way IS NULL OR pay_way='' THEN '现金' ELSE pay_way END,"
                        + " reverse_flag=0, refund_flag=0 WHERE id=?", money(paidOf(orderId)), hsId);
                itemCount = jdbc.update("UPDATE pe_order_item SET pay_status='1' WHERE order_id=?"
                        + " AND parent_item_id=0 AND IFNULL(item_type,'2')<>'1'", orderId);
            }
            case "refund" -> jdbc.update("UPDATE pe_his_settlement SET pay_status='已退费', refund_flag=1,"
                    + " settle_status='已结算', amount=? WHERE id=?", money(paidOf(orderId)), hsId);
            case "reverse" -> jdbc.update("UPDATE pe_his_settlement SET settle_status='已反结算', pay_status='未支付',"
                    + " amount=?, reverse_flag=1 WHERE id=?", money(paidOf(orderId)), hsId);
            default -> { }
        }
        BigDecimal paid = paidOf(orderId);
        return R.ok(Map.of("no", no, "action", action, "reversed", money(reversed),
                "items", itemCount, "paid", money(paid)));
    }

    private String nameOf(String no) {
        List<Map<String, Object>> ps = rows("SELECT name FROM pe_person WHERE pe_no=? ORDER BY person_id DESC LIMIT 1", no);
        return ps.isEmpty() ? "" : s(ps.get(0).get("name"));
    }
    private BigDecimal amountOf(Long orderId) {
        if (orderId == null) return BigDecimal.ZERO;
        List<Map<String, Object>> os = rows("SELECT IFNULL(total_receivable,0) v FROM pe_exam_order WHERE order_id=?", orderId);
        return os.isEmpty() ? BigDecimal.ZERO : bd(os.get(0).get("v"));
    }

    /** 单据打印：按类型写打印任务（导检单/条码单/检查单/缴费单）。 */
    @Operation(summary = "单据打印（写打印任务）")
    @PostMapping("/print")
    @Transactional(rollbackFor = Exception.class)
    public R<?> print(@RequestBody Map<String, Object> body) {
        String no = s(body.get("no"));
        List<String> kinds = new ArrayList<>();
        if (body.get("kinds") instanceof List<?> l) for (Object x : l) kinds.add(String.valueOf(x));
        if (no.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "缺少体检号");
        if (kinds.isEmpty()) kinds.add("导检单");
        Long personId = null;
        List<Map<String, Object>> ps = rows("SELECT person_id FROM pe_person WHERE pe_no=? ORDER BY person_id DESC LIMIT 1", no);
        if (!ps.isEmpty()) personId = ((Number) ps.get(0).get("person_id")).longValue();

        List<Map<String, Object>> tasks = new ArrayList<>();
        for (String k : kinds) {
            int type = switch (k) {
                case "条码单" -> 2;
                case "检查单" -> 4;
                // 缴费单单独一类；5 是「个人报告」，不能被别的单据占用，否则报告打印日期会被污染
                case "缴费单" -> 11;
                default -> 1;
            };
            long taskId = idSeq.incrementAndGet();
            Integer count = 1;
            try {
                count = jdbc.queryForObject("SELECT IFNULL(MAX(print_count),0)+1 FROM pe_print_task WHERE exam_no=? AND print_type=?",
                        Integer.class, no, type);
            } catch (Exception ignored) { }
            jdbc.update("INSERT INTO pe_print_task (print_task_id, print_type, print_type_name, person_id, exam_no, person_name,"
                            + " print_count, reprint_flag, print_status, print_status_name, operator_name, print_time)"
                            + " VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",
                    taskId, type, k, personId == null ? "" : String.valueOf(personId), no, nameOf(no),
                    count == null ? 1 : count, (count != null && count > 1) ? 1 : 0, 1, "已打印", operator(), now());
            tasks.add(Map.of("taskId", String.valueOf(taskId), "type", k, "printCount", count == null ? 1 : count));
        }
        return R.ok(Map.of("no", no, "tasks", tasks));
    }

    /** 项目修改 / 项目调换：项目库检索（读组合项目表 pe_combo，价格/执行科室取真实值）。 */
    @Operation(summary = "项目库检索（读 pe_combo 组合项目表）")
    @GetMapping("/item-lib")
    public R<?> itemLib(@RequestParam(defaultValue = "") String q,
                        @RequestParam(defaultValue = "") String dept,
                        @RequestParam(defaultValue = "200") int size) {
        StringBuilder where = new StringBuilder(" WHERE IFNULL(c.status_flag,1)=1");
        List<Object> args = new ArrayList<>();
        String kw = q == null ? "" : q.trim();
        if (!kw.isBlank()) {
            where.append(" AND (c.combo_name LIKE ? OR c.combo_code LIKE ? OR IFNULL(c.pinyin_code,'') LIKE ? OR IFNULL(c.short_code,'') LIKE ?)");
            for (int i = 0; i < 4; i++) args.add("%" + kw + "%");
        }
        if (dept != null && !dept.isBlank()) { where.append(" AND IFNULL(c.exec_dept_name,'')=?"); args.add(dept.trim()); }
        int limit = Math.min(800, Math.max(1, size));
        String base = " FROM pe_combo c" + where;
        Map<String, Object> totalRow = rows("SELECT COUNT(*) AS cnt" + base, args.toArray()).stream().findFirst().orElse(Collections.emptyMap());
        args.add(limit);
        List<Map<String, Object>> list = rows("SELECT c.combo_code AS code, c.combo_name AS name,"
                + " IFNULL(c.exec_dept_name,'') AS dept, IFNULL(c.exec_dept_id,'') AS deptId,"
                + " IFNULL(c.combo_price,0) AS price, IFNULL(c.pinyin_code,'') AS pinyin,"
                + " IFNULL(c.short_code,'') AS shortCode, IFNULL(c.category_name,'') AS category,"
                + " IFNULL(c.allow_discount,1) AS allowDiscount,"
                + " IFNULL(c.sort_no,9999) AS sortNo, " + DeptOrder.deptSortSelect("c.exec_dept_name")
                + base + " ORDER BY " + DeptOrder.deptSort("c.exec_dept_name") + ", " + DeptOrder.deptName("c.exec_dept_name")
                + ", " + DeptOrder.comboSort("c.sort_no") + ", " + DeptOrder.comboName("c.combo_name") + ", c.id LIMIT ?", args.toArray());
        List<Map<String, Object>> depts = rows("SELECT IFNULL(exec_dept_name,'') AS d, COUNT(*) AS c FROM pe_combo"
                + " WHERE IFNULL(status_flag,1)=1 AND IFNULL(exec_dept_name,'')<>'' GROUP BY exec_dept_name"
                + " ORDER BY " + DeptOrder.deptSort("exec_dept_name") + ", " + DeptOrder.deptName("exec_dept_name"));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("records", list);
        out.put("depts", depts.stream().map(m -> s(m.get("d"))).collect(java.util.stream.Collectors.toList()));
        out.put("deptCounts", depts);
        out.put("total", totalRow.getOrDefault("cnt", list.size()));
        out.put("source", "pe_combo");
        return R.ok(out);
    }

    /** 项目修改 / 项目调换：写回组合项目并重算登记单金额。 */
    @Operation(summary = "项目修改 / 项目调换（重算金额）")
    @PostMapping("/items/update")
    @Transactional(rollbackFor = Exception.class)
    public R<?> itemsUpdate(@RequestBody Map<String, Object> body) {
        String no = s(body.get("no"));
        if (no.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "缺少体检号");
        Long orderId = latestOrderId(no);
        Long personId = personIdOf(no);
        if (orderId == null && personId != null) {
            // 建档后未落登记单：项目修改时补建一张订单，保证后续收费/明细有单可挂
            Long maxId;
            try { maxId = jdbc.queryForObject("SELECT IFNULL(MAX(order_id),0) FROM pe_exam_order", Long.class); } catch (Exception e) { maxId = 4000000000000002000L; }
            orderId = (maxId == null ? 4000000000000002000L : maxId) + 1;
            Long campusId;
            try {
                campusId = jdbc.queryForObject("SELECT campus_id FROM pe_person WHERE person_id=?", Long.class, personId);
            } catch (Exception e) {
                campusId = null;
            }
            jdbc.update("INSERT INTO pe_exam_order (order_id, person_id, pe_no, package_name, total_origin, total_discount, total_receivable, total_paid, status, register_time, campus_id)"
                    + " VALUES (?,?,?, '现场自选项目', 0, 0, 0, 0, '1', NOW(), ?)",
                    orderId, personId, no, campusId);
        }
        if (orderId == null) return R.fail(BizCode.PARAM_NOT_FOUND, "该体检号没有登记单");

        List<String> removed = new ArrayList<>();
        if (body.get("removed") instanceof List<?> l) for (Object x : l) removed.add(String.valueOf(x));
        int removedCount = 0;
        for (String itemId : removed) {
            if (itemId.isEmpty()) continue;
            jdbc.update("DELETE FROM pe_order_item_sub WHERE item_id=?", itemId);
            removedCount += jdbc.update("DELETE FROM pe_order_item WHERE item_id=? AND order_id=?", itemId, orderId);
        }

        int addedCount = 0;
        List<?> added = body.get("added") instanceof List<?> l2 ? l2 : Collections.emptyList();
        Integer maxSort = 0;
        try { maxSort = jdbc.queryForObject("SELECT IFNULL(MAX(sort_no),0) FROM pe_order_item WHERE order_id=?", Integer.class, orderId); } catch (Exception ignored) { }
        int sort = maxSort == null ? 10 : maxSort;
        for (Object o : added) {
            if (!(o instanceof Map<?, ?> raw)) continue;
            @SuppressWarnings("unchecked") Map<String, Object> a = (Map<String, Object>) raw;
            String name = s(a.get("name")).trim();
            if (name.isEmpty()) continue;
            BigDecimal price = bd(a.get("price"));
            BigDecimal disc = bd(a.get("disc"));
            if (disc.signum() <= 0) disc = BigDecimal.ONE;
            if (disc.compareTo(BigDecimal.TEN) > 0) disc = disc.divide(BigDecimal.valueOf(100), 4, RoundingMode.HALF_UP);
            sort += 10;
            jdbc.update("INSERT INTO pe_order_item (order_id, parent_item_id, item_type, source_type, source_id,"
                            + " name_snapshot, dept_id, dept_name_snapshot, origin_price, unit_price, discount, final_price, qty,"
                            + " pay_status, exec_status, sort_no, remark, add_channel)"
                            + " VALUES (?,0,'2','1',?,?,?,?,?,?,?,?,1,'0','0',?,?,?)",
                    orderId, s(a.get("code")), name, s(a.get("deptId")), s(a.get("dept")),
                    money(price), money(price), disc, money(price.multiply(disc)), sort, "项目修改新增", "MANUAL");
            addedCount++;
        }

        List<Map<String, Object>> sum = rows("SELECT IFNULL(SUM(origin_price*qty),0) origin,"
                + " IFNULL(SUM(final_price),0) receivable FROM pe_order_item"
                + " WHERE order_id=? AND parent_item_id=0 AND IFNULL(item_type,'2')<>'1'", orderId);
        BigDecimal origin = sum.isEmpty() ? BigDecimal.ZERO : bd(sum.get(0).get("origin"));
        BigDecimal receivable = sum.isEmpty() ? BigDecimal.ZERO : bd(sum.get(0).get("receivable"));
        jdbc.update("UPDATE pe_exam_order SET total_origin=?, total_discount=?, total_receivable=? WHERE order_id=?",
                money(origin), money(origin.subtract(receivable)), money(receivable), orderId);

        return R.ok(Map.of("no", no, "removed", removedCount, "added", addedCount,
                "total", money(receivable), "discount", money(origin.subtract(receivable))));
    }

    /** 健康档案：疾病史 / 手术史 / 家族史 / 家属关系。 */
    @Operation(summary = "健康档案读取")
    @GetMapping("/health")
    public R<?> health(@RequestParam String no) {
        Long personId = personIdOf(no);
        if (personId == null) return R.fail(BizCode.PARAM_NOT_FOUND, "未找到体检号：" + no);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("disease", rows("SELECT id, disease_name AS n1, IFNULL(onset_date,'') AS n2, IFNULL(state,'') AS n3,"
                + " IFNULL(remark,'') AS n4 FROM pe_health_disease WHERE person_id=? AND is_deleted=0 ORDER BY id", personId));
        out.put("surgery", rows("SELECT id, surgery_name AS n1, IFNULL(surgery_date,'') AS n2, IFNULL(hospital,'') AS n3,"
                + " IFNULL(remark,'') AS n4 FROM pe_health_surgery WHERE person_id=? AND is_deleted=0 ORDER BY id", personId));
        out.put("family", rows("SELECT id, IFNULL(relation_name,'') AS n1, IFNULL(disease_name,'') AS n2,"
                + " IFNULL(alive_flag,'') AS n3, IFNULL(remark,'') AS n4 FROM pe_health_family WHERE person_id=? AND is_deleted=0 ORDER BY id", personId));
        out.put("relation", rows("SELECT id, IFNULL(relation_name,'') AS n1, IFNULL(member_name,'') AS n2,"
                + " IFNULL(phone,'') AS n3, IFNULL(remark,'') AS n4 FROM pe_health_relation WHERE person_id=? AND is_deleted=0 ORDER BY id", personId));
        return R.ok(out);
    }

    /** 健康档案：新增 / 修改一行。 */
    @Operation(summary = "健康档案保存")
    @PostMapping("/health/save")
    @Transactional(rollbackFor = Exception.class)
    public R<?> healthSave(@RequestBody Map<String, Object> body) {
        String no = s(body.get("no"));
        String key = s(body.get("key"));
        Long personId = personIdOf(no);
        if (personId == null) return R.fail(BizCode.PARAM_NOT_FOUND, "未找到体检号：" + no);
        List<?> vals = body.get("vals") instanceof List<?> l ? l : Collections.emptyList();
        String v1 = vals.size() > 0 ? s(vals.get(0)) : "", v2 = vals.size() > 1 ? s(vals.get(1)) : "";
        String v3 = vals.size() > 2 ? s(vals.get(2)) : "", v4 = vals.size() > 3 ? s(vals.get(3)) : "";
        if (v1.isBlank() && !"family".equals(key) && !"relation".equals(key)) return R.fail(BizCode.PARAM_ERROR, "首列不能为空");
        String id = s(body.get("id"));

        switch (key) {
            case "disease" -> {
                if (id.isEmpty()) jdbc.update("INSERT INTO pe_health_disease (person_id, pe_no, disease_name, onset_date, state, remark, operator)"
                        + " VALUES (?,?,?,?,?,?,?)", personId, no, v1, v2, v3, v4, operator());
                else jdbc.update("UPDATE pe_health_disease SET disease_name=?, onset_date=?, state=?, remark=? WHERE id=? AND person_id=?",
                        v1, v2, v3, v4, id, personId);
            }
            case "surgery" -> {
                if (id.isEmpty()) jdbc.update("INSERT INTO pe_health_surgery (person_id, pe_no, surgery_name, surgery_date, hospital, remark, operator)"
                        + " VALUES (?,?,?,?,?,?,?)", personId, no, v1, v2, v3, v4, operator());
                else jdbc.update("UPDATE pe_health_surgery SET surgery_name=?, surgery_date=?, hospital=?, remark=? WHERE id=? AND person_id=?",
                        v1, v2, v3, v4, id, personId);
            }
            case "family" -> {
                if (id.isEmpty()) jdbc.update("INSERT INTO pe_health_family (person_id, pe_no, relation_name, disease_name, alive_flag, remark, operator)"
                        + " VALUES (?,?,?,?,?,?,?)", personId, no, v1, v2, v3, v4, operator());
                else jdbc.update("UPDATE pe_health_family SET relation_name=?, disease_name=?, alive_flag=?, remark=? WHERE id=? AND person_id=?",
                        v1, v2, v3, v4, id, personId);
            }
            case "relation" -> {
                if (id.isEmpty()) jdbc.update("INSERT INTO pe_health_relation (person_id, pe_no, relation_name, member_name, phone, remark, operator)"
                        + " VALUES (?,?,?,?,?,?,?)", personId, no, v1, v2, v3, v4, operator());
                else jdbc.update("UPDATE pe_health_relation SET relation_name=?, member_name=?, phone=?, remark=? WHERE id=? AND person_id=?",
                        v1, v2, v3, v4, id, personId);
            }
            default -> { return R.fail(BizCode.PARAM_ERROR, "未知档案类型：" + key); }
        }
        return R.ok(Map.of("no", no, "key", key));
    }

    /** 健康档案：删除一行。 */
    @Operation(summary = "健康档案删除")
    @PostMapping("/health/delete")
    @Transactional(rollbackFor = Exception.class)
    public R<?> healthDelete(@RequestBody Map<String, Object> body) {
        String key = s(body.get("key"));
        String id = s(body.get("id"));
        if (id.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "缺少记录ID");
        String table = switch (key) {
            case "disease" -> "pe_health_disease";
            case "surgery" -> "pe_health_surgery";
            case "family" -> "pe_health_family";
            case "relation" -> "pe_health_relation";
            default -> "";
        };
        if (table.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "未知档案类型：" + key);
        int n = jdbc.update("UPDATE " + table + " SET is_deleted=1 WHERE id=?", id);
        if (n == 0) return R.fail(BizCode.PARAM_NOT_FOUND, "记录不存在：" + id);
        return R.ok(Map.of("key", key, "id", id));
    }

    /** 共识问卷：读取该体检号最近一次填写结果。 */
    @Operation(summary = "共识问卷读取")
    @GetMapping("/consensus")
    public R<?> consensus(@RequestParam String no) {
        List<Map<String, Object>> rs = rows("SELECT id, pe_no, person_name, answers, IFNULL(DATE_FORMAT(submit_time,'%Y-%m-%d %H:%i:%s'),'') AS submit_time"
                + " FROM pe_consensus_questionnaire WHERE pe_no=? ORDER BY id DESC LIMIT 1", no);
        return R.ok(rs.isEmpty() ? Map.of("peNo", no, "answers", "") : rs.get(0));
    }

    /** 共识问卷：提交（同一体检号每次提交追加一条，读取时取最新）。 */
    @Operation(summary = "共识问卷提交")
    @PostMapping("/consensus/save")
    public R<?> consensusSave(@RequestBody Map<String, Object> body) {
        String no = s(body.get("no"));
        if (no.isBlank()) return R.fail(BizCode.PARAM_ERROR, "体检号不能为空");
        String answers = s(body.get("answers"));
        if (answers.isBlank()) return R.fail(BizCode.PARAM_ERROR, "问卷答案不能为空");
        jdbc.update("INSERT INTO pe_consensus_questionnaire (pe_no, person_name, answers, submit_time, operator)"
                + " VALUES (?,?,?,NOW(),?)", no, s(body.get("name")), answers, operator());
        return R.ok(Map.of("peNo", no));
    }

    private Long personIdOf(String no) {
        List<Map<String, Object>> ps = rows("SELECT person_id FROM pe_person WHERE pe_no=? AND IFNULL(is_deleted,0)=0"
                + " ORDER BY person_id DESC LIMIT 1", no);
        return ps.isEmpty() ? null : ((Number) ps.get(0).get("person_id")).longValue();
    }
}




