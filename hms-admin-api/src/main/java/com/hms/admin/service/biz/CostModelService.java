package com.hms.admin.service.biz;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;

/**
 * 经营分析成本模型（N9）：把「成本率估算」升级为「项目单位成本实算 + 估算回退」。
 *
 * <p><b>为什么要升级</b>：{@code biz_cost_rate} 只有「科室收费额 × 一个比例」，
 * 无法回答「这个项目的成本到底多少」「套餐里哪一项在亏」。本轮补两张表：</p>
 * <ul>
 *   <li>{@code biz_cost_category}：成本项字典（人力 / 耗材 / 设备折旧 / 场地 / 其他）；</li>
 *   <li>{@code biz_cost_item}：检查项目的单位成本，一个项目可拆多条成本项；</li>
 *   <li>{@code biz_contract_intent}：合同续签意向（手工录入，解决续约率恒为 0 的问题）。</li>
 * </ul>
 *
 * <p><b>诚实口径（不可妥协）</b>：毛利一律带 {@code costSource}——
 * {@code ITEM} 表示该项目已维护单位成本、属于实算；{@code RATE} 表示回退科室成本率、属于估算。
 * 套餐毛利逐行给出「实算项目数 / 估算项目数」，界面据此标注，绝不用实算的样子展示估算结果。</p>
 *
 * @author hms
 */
@Service
public class CostModelService {

    private static final Logger log = LoggerFactory.getLogger(CostModelService.class);

    private final JdbcTemplate jdbc;
    private final BizAnalysisService analysis;

    public CostModelService(JdbcTemplate jdbc, BizAnalysisService analysis) {
        this.jdbc = jdbc;
        this.analysis = analysis;
    }

    /* ------------------------------------------------------------ 成本项字典 */

    public Map<String, Object> categories() {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Map<String, Object> r : jdbc.queryForList(
                "SELECT cat_code AS catCode, cat_name AS catName, sort_no AS sortNo, status_flag AS statusFlag,"
                        + " COALESCE(remark,'') AS remark FROM biz_cost_category ORDER BY sort_no, cat_code")) {
            Map<String, Object> one = new LinkedHashMap<>();
            one.put("catCode", str(r.get("catCode")));
            one.put("catName", str(r.get("catName")));
            one.put("sortNo", num(r.get("sortNo")));
            one.put("statusFlag", num(r.get("statusFlag")));
            one.put("remark", str(r.get("remark")));
            Integer used = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM biz_cost_item WHERE cat_code = ?", Integer.class, str(r.get("catCode")));
            one.put("itemCount", used == null ? 0 : used);
            rows.add(one);
        }
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("rows", rows);
        res.put("total", rows.size());
        res.put("note", "成本项用于拆分项目单位成本：一个项目可同时有人力、耗材、折旧等多条成本。"
                + "停用的成本项不再参与新录入，但已录入的数据仍参与计算。");
        return res;
    }

    public Map<String, Object> saveCategory(Map<String, Object> body) {
        String code = str(body.get("catCode")).toUpperCase();
        String name = str(body.get("catName"));
        if (code.isEmpty() || name.isEmpty()) {
            throw new IllegalArgumentException("成本项编码与名称不能为空");
        }
        if (!code.matches("[A-Z0-9_]{2,16}")) {
            throw new IllegalArgumentException("成本项编码只允许 2~16 位大写字母、数字或下划线");
        }
        int sort = (int) num(body.get("sortNo"));
        jdbc.update("INSERT INTO biz_cost_category (cat_code, cat_name, sort_no, status_flag, remark, updated_by)"
                        + " VALUES (?,?,?,?,?,?)"
                        + " ON DUPLICATE KEY UPDATE cat_name = VALUES(cat_name), sort_no = VALUES(sort_no),"
                        + " status_flag = VALUES(status_flag), remark = VALUES(remark), updated_by = VALUES(updated_by)",
                code, name, sort <= 0 ? 10 : sort, (int) num(body.get("statusFlag")) == 0 ? 0 : 1,
                str(body.get("remark")), str(body.get("operator")).isEmpty() ? "admin" : str(body.get("operator")));
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("catCode", code);
        res.put("catName", name);
        return res;
    }

    /* ------------------------------------------------------------ 项目成本 */

    private Map<String, Map<String, Double>> itemCostMap() {
        Map<String, Map<String, Double>> map = new HashMap<>();
        for (Map<String, Object> r : jdbc.queryForList(
                "SELECT item_code AS itemCode, cat_code AS catCode, unit_cost AS unitCost FROM biz_cost_item")) {
            map.computeIfAbsent(str(r.get("itemCode")), k -> new LinkedHashMap<>())
                    .merge(str(r.get("catCode")), dbl(r.get("unitCost"), 0d), Double::sum);
        }
        return map;
    }

    /** 项目成本清单：已维护的排前面，可只筛未维护（方便补录）。 */
    public Map<String, Object> items(String keyword, String filter, Integer limit) {
        int size = limit == null || limit <= 0 ? 60 : Math.min(limit, 300);
        StringBuilder sql = new StringBuilder(
                "SELECT i.item_code AS itemCode, i.item_name AS itemName, COALESCE(i.dept_name,'') AS deptName,"
                        + " i.price AS price,"
                        + " COALESCE(SUM(ci.unit_cost),0) AS unitCost, COUNT(ci.id) AS costRows"
                        + " FROM pe_exam_item i LEFT JOIN biz_cost_item ci ON ci.item_code = i.item_code"
                        + " WHERE i.status_flag = 1");
        List<Object> args = new ArrayList<>();
        if (keyword != null && !keyword.trim().isEmpty()) {
            sql.append(" AND (i.item_name LIKE ? OR i.item_code LIKE ? OR i.dept_name LIKE ?)");
            args.add("%" + keyword.trim() + "%");
            args.add("%" + keyword.trim() + "%");
            args.add("%" + keyword.trim() + "%");
        }
        sql.append(" GROUP BY i.item_code, i.item_name, i.dept_name, i.price");
        if ("done".equalsIgnoreCase(filter)) {
            sql.append(" HAVING COUNT(ci.id) > 0");
        } else if ("todo".equalsIgnoreCase(filter)) {
            sql.append(" HAVING COUNT(ci.id) = 0");
        }
        sql.append(" ORDER BY costRows DESC, i.sort_no, i.item_code");

        List<Map<String, Object>> all = jdbc.queryForList(sql.toString(), args.toArray());
        List<Map<String, Object>> rows = new ArrayList<>();
        int maintained = 0;
        for (Map<String, Object> r : all) {
            long costRows = num(r.get("costRows"));
            if (costRows > 0) {
                maintained++;
            }
            if (rows.size() >= size) {
                continue;
            }
            double unitCost = dbl(r.get("unitCost"), 0d);
            double price = dbl(r.get("price"), 0d);
            Map<String, Object> one = new LinkedHashMap<>();
            one.put("itemCode", str(r.get("itemCode")));
            one.put("itemName", str(r.get("itemName")));
            one.put("deptName", str(r.get("deptName")));
            one.put("price", money(price));
            one.put("unitCost", money(unitCost));
            one.put("costRows", costRows);
            one.put("maintained", costRows > 0);
            one.put("costSource", costRows > 0 ? "ITEM" : "RATE");
            one.put("gross", money(price - unitCost));
            one.put("grossRate", pct(price <= 0 ? 0d : (price - unitCost) / price));
            one.put("detail", detailOf(str(r.get("itemCode"))));
            rows.add(one);
        }
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("rows", rows);
        res.put("total", all.size());
        res.put("maintainedTotal", maintained);
        res.put("note", "单位成本 = 该项目所有成本项之和（实算）；未维护（成本 0 条）的项目回退「科室成本率估算」，"
                + "用于套餐毛利计算时逐行标注 costSource。");
        return res;
    }

    private List<Map<String, Object>> detailOf(String itemCode) {
        List<Map<String, Object>> list = new ArrayList<>();
        for (Map<String, Object> r : jdbc.queryForList(
                "SELECT ci.id AS id, ci.cat_code AS catCode, COALESCE(c.cat_name, ci.cat_code) AS catName,"
                        + " ci.unit_cost AS unitCost, COALESCE(ci.remark,'') AS remark,"
                        + " COALESCE(ci.updated_by,'') AS updatedBy, ci.updated_at AS updatedAt"
                        + " FROM biz_cost_item ci LEFT JOIN biz_cost_category c ON c.cat_code = ci.cat_code"
                        + " WHERE ci.item_code = ? ORDER BY c.sort_no, ci.cat_code", itemCode)) {
            Map<String, Object> one = new LinkedHashMap<>();
            one.put("id", num(r.get("id")));
            one.put("catCode", str(r.get("catCode")));
            one.put("catName", str(r.get("catName")));
            one.put("unitCost", money(dbl(r.get("unitCost"), 0d)));
            one.put("remark", str(r.get("remark")));
            one.put("updatedBy", str(r.get("updatedBy")));
            one.put("updatedAt", str(r.get("updatedAt")));
            list.add(one);
        }
        return list;
    }

    /** 保存某项目的成本明细（整组覆盖：先删该项目旧行，再插入本次行）。 */
    public Map<String, Object> saveItem(Map<String, Object> body) {
        String itemCode = str(body.get("itemCode"));
        if (itemCode.isEmpty()) {
            throw new IllegalArgumentException("itemCode 不能为空");
        }
        Map<String, Object> item = null;
        List<Map<String, Object>> found = jdbc.queryForList(
                "SELECT item_code AS itemCode, item_name AS itemName, COALESCE(dept_name,'') AS deptName"
                        + " FROM pe_exam_item WHERE item_code = ?", itemCode);
        if (!found.isEmpty()) {
            item = found.get(0);
        }
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = body.get("rows") instanceof List
                ? (List<Map<String, Object>>) body.get("rows") : Collections.emptyList();
        String operator = str(body.get("operator")).isEmpty() ? "admin" : str(body.get("operator"));
        int saved = 0;
        jdbc.update("DELETE FROM biz_cost_item WHERE item_code = ?", itemCode);
        for (Map<String, Object> r : rows) {
            String cat = str(r.get("catCode")).toUpperCase();
            double cost = dbl(r.get("unitCost"), -1d);
            if (cat.isEmpty() || cost < 0d) {
                continue;
            }
            jdbc.update("INSERT INTO biz_cost_item (item_code, item_name, dept_name, cat_code, unit_cost,"
                            + " source_flag, effective_date, remark, updated_by)"
                            + " VALUES (?,?,?,?,?,1,?,?,?)",
                    itemCode, item == null ? itemCode : str(item.get("itemName")),
                    item == null ? "" : str(item.get("deptName")), cat, cost,
                    str(r.get("effectiveDate")).isEmpty() ? null : str(r.get("effectiveDate")),
                    str(r.get("remark")), operator);
            saved++;
        }
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("itemCode", itemCode);
        res.put("savedRows", saved);
        return res;
    }

    public Map<String, Object> deleteItem(Map<String, Object> body) {
        String itemCode = str(body.get("itemCode"));
        Integer id = (int) num(body.get("id"));
        if (!itemCode.isEmpty() && id > 0) {
            jdbc.update("DELETE FROM biz_cost_item WHERE item_code = ? AND id = ?", itemCode, id);
        } else if (!itemCode.isEmpty()) {
            jdbc.update("DELETE FROM biz_cost_item WHERE item_code = ?", itemCode);
        } else {
            throw new IllegalArgumentException("itemCode 不能为空");
        }
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("ok", true);
        return res;
    }

    /* ------------------------------------------------------------ 概览 */

    public Map<String, Object> summary(String year) {
        Integer itemTotal = jdbc.queryForObject(
                "SELECT COUNT(*) FROM pe_exam_item WHERE status_flag = 1", Integer.class);
        Integer maintained = jdbc.queryForObject(
                "SELECT COUNT(DISTINCT item_code) FROM biz_cost_item", Integer.class);
        Map<String, Object> catSum = new LinkedHashMap<>();
        for (Map<String, Object> r : jdbc.queryForList(
                "SELECT ci.cat_code AS catCode, COALESCE(c.cat_name, ci.cat_code) AS catName,"
                        + " COUNT(*) AS itemCnt, COALESCE(SUM(ci.unit_cost),0) AS totalCost,"
                        + " COALESCE(AVG(ci.unit_cost),0) AS avgCost"
                        + " FROM biz_cost_item ci LEFT JOIN biz_cost_category c ON c.cat_code = ci.cat_code"
                        + " GROUP BY ci.cat_code, c.cat_name ORDER BY totalCost DESC")) {
            Map<String, Object> one = new LinkedHashMap<>();
            one.put("catCode", str(r.get("catCode")));
            one.put("catName", str(r.get("catName")));
            one.put("itemCnt", num(r.get("itemCnt")));
            one.put("totalCost", money(dbl(r.get("totalCost"), 0d)));
            one.put("avgCost", money(dbl(r.get("avgCost"), 0d)));
            catSum.put(str(r.get("catCode")), one);
        }
        int itemTotalN = itemTotal == null ? 0 : itemTotal;
        int maintainedN = maintained == null ? 0 : maintained;
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("year", year == null ? "" : year);
        res.put("itemTotal", itemTotalN);
        res.put("maintained", maintainedN);
        res.put("coverage", pct(itemTotalN <= 0 ? 0d : (double) maintainedN / itemTotalN));
        res.put("categories", new ArrayList<>(catSum.values()));
        res.put("categoryCount", catSum.size());
        res.put("intentCount", countOf("SELECT COUNT(*) FROM biz_contract_intent"));
        res.put("note", "覆盖率 = 已维护单位成本的项目数 ÷ 在用的检查项目数。覆盖率 100% 时套餐毛利全部为实算，"
                + "否则未维护项目按科室成本率估算并在明细里标明。");
        return res;
    }

    private long countOf(String sql) {
        Long n = jdbc.queryForObject(sql, Long.class);
        return n == null ? 0L : n;
    }

    /* ------------------------------------------------------------ 套餐成本（实算优先） */

    public Map<String, Object> packages(String year, String keyword, Integer limit) {
        String y = year == null || year.trim().isEmpty() ? "" : year.trim();
        int size = limit == null || limit <= 0 ? 40 : Math.min(limit, 200);
        // 订单项目明细 → 项目名 + 数量 + 收费额；用 item_name_snapshot 关联 pe_exam_item.item_name 取单位成本
        StringBuilder sql = new StringBuilder(
                "SELECT o.package_code AS pkgCode, o.package_name AS pkgName,"
                        + " oi.name_snapshot AS itemName, COALESCE(oi.dept_name_snapshot,'') AS deptName,"
                        + " COALESCE(SUM(oi.qty),0) AS qty,"
                        + " COALESCE(SUM(oi.final_price * oi.qty),0) AS amount,"
                        + " (SELECT COALESCE(SUM(bc.unit_cost),0) FROM pe_exam_item ie"
                        + "    JOIN biz_cost_item bc ON bc.item_code = ie.item_code"
                        + "    WHERE ie.item_name = oi.name_snapshot LIMIT 1) AS unitCost"
                        + " FROM pe_exam_order o JOIN pe_order_item oi ON oi.order_id = o.order_id"
                        + " WHERE oi.discard_flag = 0 AND o.package_code IS NOT NULL AND o.package_code <> ''");
        List<Object> args = new ArrayList<>();
        if (!y.isEmpty()) {
            sql.append(" AND YEAR(o.register_time) = ?");
            args.add(Integer.parseInt(y));
        }
        if (keyword != null && !keyword.trim().isEmpty()) {
            sql.append(" AND (o.package_name LIKE ? OR o.package_code LIKE ?)");
            args.add("%" + keyword.trim() + "%");
            args.add("%" + keyword.trim() + "%");
        }
        sql.append(" GROUP BY o.package_code, o.package_name, oi.name_snapshot, oi.dept_name_snapshot");

        Map<String, Map<String, Object>> agg = new LinkedHashMap<>();
        for (Map<String, Object> r : jdbc.queryForList(sql.toString(), args.toArray())) {
            String code = str(r.get("pkgCode"));
            Map<String, Object> a = agg.computeIfAbsent(code, k -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("pkgCode", k);
                m.put("pkgName", "");
                m.put("amount", 0d);
                m.put("cost", 0d);
                m.put("itemRows", 0);
                m.put("doneRows", 0);
                m.put("qty", 0d);
                return m;
            });
            if (str(a.get("pkgName")).isEmpty()) {
                a.put("pkgName", str(r.get("pkgName")));
            }
            double qty = dbl(r.get("qty"), 0d);
            double amount = dbl(r.get("amount"), 0d);
            double unit = dbl(r.get("unitCost"), 0d);
            double cost;
            if (unit > 0d) {
                cost = unit * qty;
                a.put("doneRows", (int) a.get("doneRows") + 1);
            } else {
                cost = amount * analysis.deptRatePublic(str(r.get("deptName")));
            }
            a.put("amount", (double) a.get("amount") + amount);
            a.put("cost", (double) a.get("cost") + cost);
            a.put("itemRows", (int) a.get("itemRows") + 1);
            a.put("qty", (double) a.get("qty") + qty);
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        double totRev = 0d;
        double totCost = 0d;
        for (Map<String, Object> a : agg.values()) {
            double amount = (double) a.get("amount");
            double cost = (double) a.get("cost");
            int itemRows = (int) a.get("itemRows");
            int doneRows = (int) a.get("doneRows");
            totRev += amount;
            totCost += cost;
            Map<String, Object> one = new LinkedHashMap<>();
            one.put("pkgCode", a.get("pkgCode"));
            one.put("pkgName", a.get("pkgName"));
            one.put("amount", money(amount));
            one.put("cost", money(cost));
            one.put("gross", money(amount - cost));
            one.put("grossRate", pct(amount <= 0 ? 0d : (amount - cost) / amount));
            one.put("itemRows", itemRows);
            one.put("doneRows", doneRows);
            one.put("costSource", doneRows >= itemRows && itemRows > 0 ? "ITEM" : (doneRows == 0 ? "RATE" : "MIXED"));
            rows.add(one);
        }
        rows.sort((x, z) -> Double.compare((double) z.get("amount"), (double) x.get("amount")));
        if (rows.size() > size) {
            rows = new ArrayList<>(rows.subList(0, size));
        }
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("rows", rows);
        res.put("total", agg.size());
        res.put("totalRevenue", money(totRev));
        res.put("totalCost", money(totCost));
        res.put("totalGross", money(totRev - totCost));
        res.put("grossRate", pct(totRev <= 0 ? 0d : (totRev - totCost) / totRev));
        res.put("costBasis", "套餐成本 = Σ（项目单位成本 × 数量）；项目未维护单位成本的，该项按「收费额 × 科室成本率」估算。"
                + "costSource：ITEM 全部实算 / MIXED 实算与估算混合 / RATE 全部估算。");
        return res;
    }

    /* ------------------------------------------------------------ 续签意向 */

    private static final Map<String, String> INTENT_NAME = Map.of(
            "RENEW", "续签", "DECLINE", "不续签", "PENDING", "待定");

    public Map<String, Object> intents(String year) {
        String y = year == null ? "" : year.trim();
        StringBuilder sql = new StringBuilder(
                "SELECT c.contract_no AS contractNo, COALESCE(c.contract_name,'') AS contractName,"
                        + " c.company_id AS companyId, COALESCE(e.company_name,'') AS companyName,"
                        + " c.start_date AS startDate, c.end_date AS endDate, c.contract_amount AS amount,"
                        + " c.contract_people AS people,"
                        + " it.intent AS intent, it.expect_amount AS expectAmount, it.expect_people AS expectPeople,"
                        + " COALESCE(it.note,'') AS note, COALESCE(it.recorded_by,'') AS recordedBy,"
                        + " it.recorded_at AS recordedAt"
                        + " FROM grp_contract c LEFT JOIN ent_company e ON e.id = c.company_id"
                        + " LEFT JOIN biz_contract_intent it ON it.contract_no = c.contract_no"
                        + " WHERE c.is_deleted = 0");
        List<Object> args = new ArrayList<>();
        if (!y.isEmpty()) {
            sql.append(" AND YEAR(c.end_date) = ?");
            args.add(Integer.parseInt(y));
        }
        sql.append(" ORDER BY c.end_date DESC");
        List<Map<String, Object>> rows = new ArrayList<>();
        int renew = 0;
        int decline = 0;
        int pending = 0;
        int recorded = 0;
        double expectAmount = 0d;
        for (Map<String, Object> r : jdbc.queryForList(sql.toString(), args.toArray())) {
            String intent = str(r.get("intent"));
            if (!intent.isEmpty()) {
                recorded++;
                if ("RENEW".equals(intent)) {
                    renew++;
                } else if ("DECLINE".equals(intent)) {
                    decline++;
                } else {
                    pending++;
                }
                expectAmount += dbl(r.get("expectAmount"), 0d);
            }
            Map<String, Object> one = new LinkedHashMap<>();
            one.put("contractNo", str(r.get("contractNo")));
            one.put("contractName", str(r.get("contractName")));
            one.put("companyName", str(r.get("companyName")));
            one.put("startDate", str(r.get("startDate")));
            one.put("endDate", str(r.get("endDate")));
            one.put("amount", money(dbl(r.get("amount"), 0d)));
            one.put("people", num(r.get("people")));
            one.put("intent", intent.isEmpty() ? "NONE" : intent);
            one.put("intentName", intent.isEmpty() ? "未录入" : INTENT_NAME.getOrDefault(intent, intent));
            one.put("expectAmount", money(dbl(r.get("expectAmount"), 0d)));
            one.put("expectPeople", num(r.get("expectPeople")));
            one.put("note", str(r.get("note")));
            one.put("recordedBy", str(r.get("recordedBy")));
            one.put("recordedAt", str(r.get("recordedAt")));
            rows.add(one);
        }
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("rows", rows);
        res.put("total", rows.size());
        res.put("recorded", recorded);
        res.put("renewCnt", renew);
        res.put("declineCnt", decline);
        res.put("pendingCnt", pending);
        res.put("intentRate", recorded <= 0 ? null : pct((double) renew / recorded));
        res.put("expectAmount", money(expectAmount));
        res.put("note", "意向续约率 = 意向为「续签」的合同数 ÷ 已录入意向的合同数，是销售判断、不是既成事实；"
                + "事实续约率请看「经营分析 → 客户续约率」（按是否另签新合同统计）。两个口径并列展示，不做互相替代。");
        return res;
    }

    public Map<String, Object> saveIntent(Map<String, Object> body) {
        String contractNo = str(body.get("contractNo"));
        if (contractNo.isEmpty()) {
            throw new IllegalArgumentException("contractNo 不能为空");
        }
        String intent = str(body.get("intent")).toUpperCase();
        if (!INTENT_NAME.containsKey(intent)) {
            throw new IllegalArgumentException("意向只能是 RENEW / DECLINE / PENDING");
        }
        List<Map<String, Object>> c = jdbc.queryForList(
                "SELECT c.company_id AS companyId, COALESCE(e.company_name,'') AS companyName"
                        + " FROM grp_contract c LEFT JOIN ent_company e ON e.id = c.company_id"
                        + " WHERE c.contract_no = ? AND c.is_deleted = 0", contractNo);
        jdbc.update("INSERT INTO biz_contract_intent (contract_no, company_id, company_name, intent,"
                        + " expect_amount, expect_people, note, recorded_by, recorded_at)"
                        + " VALUES (?,?,?,?,?,?,?,?,NOW())"
                        + " ON DUPLICATE KEY UPDATE intent = VALUES(intent), expect_amount = VALUES(expect_amount),"
                        + " expect_people = VALUES(expect_people), note = VALUES(note),"
                        + " recorded_by = VALUES(recorded_by), recorded_at = NOW()",
                contractNo, c.isEmpty() ? null : c.get(0).get("companyId"),
                c.isEmpty() ? "" : str(c.get(0).get("companyName")), intent,
                dbl(body.get("expectAmount"), 0d) <= 0d ? null : dbl(body.get("expectAmount"), 0d),
                (int) num(body.get("expectPeople")) <= 0 ? null : (int) num(body.get("expectPeople")),
                str(body.get("note")), str(body.get("operator")).isEmpty() ? "admin" : str(body.get("operator")));
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("contractNo", contractNo);
        res.put("intent", intent);
        res.put("intentName", INTENT_NAME.get(intent));
        return res;
    }

    /* ------------------------------------------------------------ 工具 */

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }

    private static double dbl(Object o, double def) {
        if (o == null) {
            return def;
        }
        if (o instanceof BigDecimal) {
            return ((BigDecimal) o).doubleValue();
        }
        if (o instanceof Number) {
            return ((Number) o).doubleValue();
        }
        try {
            return Double.parseDouble(String.valueOf(o));
        } catch (Exception e) {
            return def;
        }
    }

    private static long num(Object o) {
        return o == null ? 0L : (long) dbl(o, 0d);
    }

    private static double money(double v) {
        return BigDecimal.valueOf(v).setScale(2, RoundingMode.HALF_UP).doubleValue();
    }

    private static double pct(double v) {
        return BigDecimal.valueOf(v * 100d).setScale(2, RoundingMode.HALF_UP).doubleValue();
    }
}
