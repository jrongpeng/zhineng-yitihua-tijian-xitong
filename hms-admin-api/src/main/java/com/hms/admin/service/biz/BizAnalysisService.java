package com.hms.admin.service.biz;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;

/**
 * 经营分析（P2-6）：套餐毛利 / 客户续约率 / 渠道 ROI / 检查项目盈亏。
 *
 * <p><b>成本口径（重要）</b>：库里没有任何「项目成本 / 耗材成本」字段，因此**不虚构成本**。
 * 成本一律按「收费额 × 科室成本率」估算，成本率来自可维护表 {@code biz_cost_rate}
 * （{@code rate_type = DEPT | CHANNEL | DEFAULT}），首次启动按科室写一套默认值并标
 * {@code source_flag = 9 默认值}，页面「成本率」抽屉可改，改成 {@code 1 手工维护}。
 * 任何结果都带 {@code costBasis} 说明，界面照实展示「估算」二字。</p>
 *
 * <p>收入口径：以 {@code pe_order_item.final_price * qty}（收费额 / 应收）为主，
 * 同时给出 {@code pe_exam_order.total_paid} 实收，避免单位订单「应收有、实收 0」被误读成毛利。</p>
 *
 * @author hms
 */
@Service
public class BizAnalysisService {

    private static final Logger log = LoggerFactory.getLogger(BizAnalysisService.class);

    private final JdbcTemplate jdbc;

    /** 成本率缓存（60 秒），避免每次请求都查表。 */
    private volatile Map<String, Double> rateCache = Collections.emptyMap();
    private volatile long rateCacheAt = 0L;

    public BizAnalysisService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /* ---------------------------------------------------------------- 成本率 */

    /** 默认成本率：按科室给一套可解释的初始值（真实耗材/人力成本需院内维护）。 */
    private static final Object[][] DEFAULT_DEPT_RATE = {
            {"检验科", 0.38d}, {"放射科", 0.45d}, {"胃肠镜", 0.42d}, {"B超", 0.35d},
            {"心电图", 0.25d}, {"心理科", 0.30d}, {"肺功能检测室", 0.30d}, {"耳鼻喉科", 0.25d},
            {"病理科", 0.40d}, {"其他", 0.30d}
    };

    private static final Object[][] DEFAULT_CHANNEL_RATE = {
            {"ONSITE", 0.02d}, {"UNIT", 0.08d}, {"SELF", 0.01d}
    };

    public void seedDefaultRates() {
        Integer cnt = jdbc.queryForObject("SELECT COUNT(*) FROM biz_cost_rate", Integer.class);
        if (cnt != null && cnt > 0) {
            return;
        }
        for (Object[] r : DEFAULT_DEPT_RATE) {
            insertRate("DEPT", String.valueOf(r[0]), (Double) r[1], "按科室默认成本率（估算用，可在页面改）", 9);
        }
        for (Object[] r : DEFAULT_CHANNEL_RATE) {
            insertRate("CHANNEL", String.valueOf(r[0]), (Double) r[1], "渠道获客成本率（占实收比，默认值）", 9);
        }
        insertRate("DEFAULT", "*", 0.32d, "未匹配科室时兜底成本率", 9);
        rateCacheAt = 0L;
        log.info("[BIZ-ANALYSIS] 成本率默认值已写入 {} 条", DEFAULT_DEPT_RATE.length + DEFAULT_CHANNEL_RATE.length + 1);
    }

    private void insertRate(String type, String key, Double rate, String remark, int source) {
        jdbc.update("INSERT INTO biz_cost_rate (rate_type, rate_key, rate_value, source_flag, remark, updated_by, updated_at)"
                + " VALUES (?,?,?,?,?,?,NOW())"
                + " ON DUPLICATE KEY UPDATE rate_value = VALUES(rate_value)", type, key, rate, source, remark, "system");
    }

    private Map<String, Double> rates() {
        long now = System.currentTimeMillis();
        if (now - rateCacheAt < 60_000L && !rateCache.isEmpty()) {
            return rateCache;
        }
        Map<String, Double> map = new HashMap<>();
        jdbc.queryForList("SELECT rate_type, rate_key, rate_value FROM biz_cost_rate")
                .forEach(r -> map.put(str(r.get("rate_type")) + "|" + str(r.get("rate_key")),
                        dbl(r.get("rate_value"), 0.32d)));
        rateCache = map;
        rateCacheAt = now;
        return map;
    }

    private double deptRate(String dept) {
        Map<String, Double> m = rates();
        Double v = m.get("DEPT|" + (dept == null ? "" : dept.trim()));
        if (v == null) {
            v = m.getOrDefault("DEFAULT|*", 0.32d);
        }
        return v;
    }

    private double channelRate(String channel) {
        Map<String, Double> m = rates();
        return m.getOrDefault("CHANNEL|" + str(channel), 0.02d);
    }

    /** 供成本模型（N9）复用的科室成本率读取：项目未维护单位成本时按它估算。 */
    public double deptRatePublic(String dept) {
        return deptRate(dept);
    }

    /* ---------------------------------------------------------------- 年度 */

    public List<Integer> years() {
        List<Integer> list = new ArrayList<>();
        jdbc.queryForList("SELECT DISTINCT YEAR(register_time) AS y FROM pe_exam_order WHERE register_time IS NOT NULL ORDER BY y DESC")
                .forEach(r -> {
                    Object y = r.get("y");
                    if (y != null) {
                        list.add(((Number) y).intValue());
                    }
                });
        return list;
    }

    private int resolveYear(String year) {
        Integer y = intOrNull(year);
        if (y != null && y > 1900) {
            return y;
        }
        // 默认落到「订单最多」的年度，避免刚跨年只剩 1 条记录时看板全 0
        try {
            Integer top = jdbc.queryForObject(
                    "SELECT YEAR(register_time) AS y FROM pe_exam_order WHERE register_time IS NOT NULL"
                            + " GROUP BY YEAR(register_time) ORDER BY COUNT(*) DESC LIMIT 1", Integer.class);
            if (top != null) {
                return top;
            }
        } catch (Exception ignore) {
            // 落到下面兜底
        }
        List<Integer> ys = years();
        return ys.isEmpty() ? Calendar.getInstance().get(Calendar.YEAR) : ys.get(0);
    }

    /* ---------------------------------------------------------------- 看板 */

    public Map<String, Object> overview(String year) {
        int y = resolveYear(year);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("year", y);
        out.put("years", years());

        Map<String, Object> order = jdbc.queryForMap(
                "SELECT COUNT(*) AS orderCnt,"
                        + " COALESCE(SUM(total_receivable),0) AS receivable,"
                        + " COALESCE(SUM(total_paid),0) AS paid,"
                        + " COUNT(DISTINCT person_id) AS persons"
                        + " FROM pe_exam_order WHERE YEAR(register_time) = ?", y);

        List<Map<String, Object>> deptAmt = jdbc.queryForList(
                "SELECT oi.dept_name_snapshot AS deptName, COALESCE(SUM(oi.final_price * oi.qty),0) AS amt"
                        + " FROM pe_order_item oi JOIN pe_exam_order o ON o.order_id = oi.order_id"
                        + " WHERE oi.discard_flag = 0 AND YEAR(o.register_time) = ?"
                        + " GROUP BY oi.dept_name_snapshot", y);
        double revenue = 0d;
        double cost = 0d;
        List<Map<String, Object>> deptRows = new ArrayList<>();
        for (Map<String, Object> r : deptAmt) {
            String dept = str(r.get("deptName"));
            double amt = dbl(r.get("amt"), 0d);
            double rate = deptRate(dept);
            double c = amt * rate;
            revenue += amt;
            cost += c;
            Map<String, Object> one = new LinkedHashMap<>();
            one.put("deptName", dept.isEmpty() ? "未归属科室" : dept);
            one.put("amount", money(amt));
            one.put("costRate", pct(rate));
            one.put("cost", money(c));
            one.put("gross", money(amt - c));
            one.put("grossRate", pct(amt <= 0 ? 0d : (amt - c) / amt));
            deptRows.add(one);
        }
        deptRows.sort((a, b) -> Double.compare(dbl(b.get("amount"), 0d), dbl(a.get("amount"), 0d)));

        Map<String, Object> pkg = jdbc.queryForMap(
                "SELECT COUNT(DISTINCT package_code) AS pkgCnt,"
                        + " SUM(CASE WHEN package_code IS NOT NULL AND package_code <> '' THEN 1 ELSE 0 END) AS pkgOrders"
                        + " FROM pe_exam_order WHERE YEAR(register_time) = ?", y);
        Map<String, Object> contract = jdbc.queryForMap(
                "SELECT COUNT(*) AS cnt, COALESCE(SUM(contract_amount),0) AS amount,"
                        + " COALESCE(SUM(received_amount),0) AS received"
                        + " FROM grp_contract WHERE is_deleted = 0 AND YEAR(start_date) = ?", y);
        Map<String, Object> renew = renewalStat(y);

        List<Map<String, Object>> channelRows = jdbc.queryForList(
                "SELECT source_channel AS ch, COUNT(*) AS cnt, COALESCE(SUM(total_paid),0) AS paid"
                        + " FROM pe_exam_order WHERE YEAR(register_time) = ? GROUP BY source_channel", y);

        out.put("orderCnt", num(order.get("orderCnt")));
        out.put("persons", num(order.get("persons")));
        out.put("receivable", money(dbl(order.get("receivable"), 0d)));
        out.put("paid", money(dbl(order.get("paid"), 0d)));
        out.put("revenue", money(revenue));
        out.put("cost", money(cost));
        out.put("gross", money(revenue - cost));
        out.put("grossRate", pct(revenue <= 0 ? 0d : (revenue - cost) / revenue));
        out.put("avgPrice", money(dbl(order.get("persons"), 0d) <= 0 ? 0d : revenue / dbl(order.get("persons"), 1d)));
        out.put("pkgCnt", num(pkg.get("pkgCnt")));
        out.put("pkgOrders", num(pkg.get("pkgOrders")));
        out.put("contractCnt", num(contract.get("cnt")));
        out.put("contractAmount", money(dbl(contract.get("amount"), 0d)));
        out.put("contractReceived", money(dbl(contract.get("received"), 0d)));
        out.put("renewRate", renew.get("rate"));
        out.put("renewDetail", renew);
        out.put("channelCnt", channelRows.size());
        out.put("depts", deptRows);
        out.put("costBasis", "成本按「科室收费额 × 科室成本率」估算；成本率来自 biz_cost_rate（可在页面维护），"
                + "院内未维护前一律为默认值，因此毛利率是估算值而非财务口径。");
        return out;
    }

    /* ---------------------------------------------------------------- 套餐毛利 */

    public Map<String, Object> packages(String year, String keyword, Integer limit) {
        int y = resolveYear(year);
        int size = limit == null || limit <= 0 ? 40 : Math.min(limit, 200);
        StringBuilder sql = new StringBuilder()
                .append("SELECT o.order_id AS oid, o.package_code AS pkgCode, o.package_name AS pkgName,"
                        + " o.person_id AS pid, o.total_receivable AS recv, o.total_paid AS paid,"
                        + " COALESCE(SUM(oi.final_price * oi.qty"
                        + "   * COALESCE(r.rate_value, d.rate_value, 0.32)),0) AS cost,"
                        + " SUM(CASE WHEN oi.item_id IS NULL THEN 0 ELSE 1 END) AS itemCnt")
                .append(" FROM pe_exam_order o")
                .append(" LEFT JOIN pe_order_item oi ON oi.order_id = o.order_id AND oi.discard_flag = 0")
                .append(" LEFT JOIN biz_cost_rate r ON r.rate_type = 'DEPT' AND r.rate_key = oi.dept_name_snapshot")
                .append(" LEFT JOIN biz_cost_rate d ON d.rate_type = 'DEFAULT' AND d.rate_key = '*'")
                .append(" WHERE YEAR(o.register_time) = ? AND o.package_code IS NOT NULL AND o.package_code <> ''");
        List<Object> args = new ArrayList<>();
        args.add(y);
        if (keyword != null && !keyword.trim().isEmpty()) {
            sql.append(" AND (o.package_name LIKE ? OR o.package_code LIKE ?)");
            args.add("%" + keyword.trim() + "%");
            args.add("%" + keyword.trim() + "%");
        }
        sql.append(" GROUP BY o.order_id, o.package_code, o.package_name, o.person_id,"
                + " o.total_receivable, o.total_paid");

        Map<String, Map<String, Object>> agg = new LinkedHashMap<>();
        for (Map<String, Object> r : jdbc.queryForList(sql.toString(), args.toArray())) {
            String code = str(r.get("pkgCode"));
            Map<String, Object> a = agg.computeIfAbsent(code, k -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("pkgCode", k);
                m.put("pkgName", "");
                m.put("orderCnt", 0L);
                m.put("personSet", new HashSet<String>());
                m.put("recv", 0d);
                m.put("paid", 0d);
                m.put("cost", 0d);
                m.put("costKnown", 0);
                return m;
            });
            if (str(a.get("pkgName")).isEmpty()) {
                a.put("pkgName", str(r.get("pkgName")));
            }
            a.put("orderCnt", (long) a.get("orderCnt") + 1);
            @SuppressWarnings("unchecked")
            Set<String> pset = (Set<String>) a.get("personSet");
            pset.add(str(r.get("pid")));
            a.put("recv", (double) a.get("recv") + dbl(r.get("recv"), 0d));
            a.put("paid", (double) a.get("paid") + dbl(r.get("paid"), 0d));
            double c = dbl(r.get("cost"), 0d);
            a.put("cost", (double) a.get("cost") + c);
            if (num(r.get("itemCnt")) > 0 && c > 0) {
                a.put("costKnown", 1);
            }
        }

        List<Map<String, Object>> rows = new ArrayList<>();
        double totalRev = 0d;
        double totalCost = 0d;
        for (Map<String, Object> a : agg.values()) {
            long cnt = (long) a.get("orderCnt");
            double recv = (double) a.get("recv");
            double cost = (double) a.get("cost");
            totalRev += recv;
            totalCost += cost;
            Map<String, Object> one = new LinkedHashMap<>();
            one.put("pkgCode", a.get("pkgCode"));
            one.put("pkgName", a.get("pkgName"));
            one.put("orderCnt", cnt);
            one.put("personCnt", ((Set<?>) a.get("personSet")).size());
            one.put("receivable", money(recv));
            one.put("paid", money((double) a.get("paid")));
            one.put("avgPrice", money(cnt <= 0 ? 0d : recv / cnt));
            one.put("cost", money(cost));
            one.put("gross", money(recv - cost));
            one.put("grossRate", pct(recv <= 0 ? 0d : (recv - cost) / recv));
            one.put("costKnown", num(a.get("costKnown")) == 1);
            rows.add(one);
        }
        rows.sort((x, y2) -> {
            int c = Long.compare((long) y2.get("orderCnt"), (long) x.get("orderCnt"));
            return c != 0 ? c : Double.compare((double) y2.get("receivable"), (double) x.get("receivable"));
        });
        if (rows.size() > size) {
            rows = new ArrayList<>(rows.subList(0, size));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("year", y);
        out.put("rows", rows);
        out.put("total", agg.size());
        out.put("totalRevenue", money(totalRev));
        out.put("totalCost", money(totalCost));
        out.put("totalGross", money(totalRev - totalCost));
        out.put("grossRate", pct(totalRev <= 0 ? 0d : (totalRev - totalCost) / totalRev));
        out.put("costBasis", "套餐成本 = 该套餐每笔订单内各检查项目的收费额 × 所属科室成本率后求和（订单实际明细，"
                + "不是套餐标准价推算）；「成本」为 0 且标「无明细」表示该套餐订单没有任何项目明细，毛利不可算。");
        return out;
    }

    /* ---------------------------------------------------------------- 续约率 */

    private Map<String, Object> renewalStat(int year) {
        List<Map<String, Object>> contracts = jdbc.queryForList(
                "SELECT c.id AS id, c.contract_no AS contractNo, c.contract_name AS contractName,"
                        + " c.company_id AS companyId, COALESCE(e.company_name,'') AS companyName,"
                        + " c.start_date AS startDate, c.end_date AS endDate, c.status AS status,"
                        + " c.contract_amount AS amount, c.contract_people AS people, c.received_amount AS received"
                        + " FROM grp_contract c LEFT JOIN ent_company e ON e.id = c.company_id"
                        + " WHERE c.is_deleted = 0 ORDER BY c.end_date DESC");
        Map<String, Object> out = new LinkedHashMap<>();
        int expired = 0;
        int renewed = 0;
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Map<String, Object> c : contracts) {
            String end = str(c.get("endDate"));
            boolean isExpired = end.compareTo(year + "-12-31") <= 0;
            Integer next = null;
            if (isExpired) {
                expired++;
                next = jdbc.queryForObject(
                        "SELECT COUNT(*) FROM grp_contract WHERE is_deleted = 0 AND company_id = ?"
                                + " AND start_date > ? AND id <> ?", Integer.class,
                        c.get("companyId"), c.get("endDate"), c.get("id"));
                if (next != null && next > 0) {
                    renewed++;
                }
            }
            Map<String, Object> one = new LinkedHashMap<>();
            one.put("contractNo", str(c.get("contractNo")));
            one.put("contractName", str(c.get("contractName")));
            one.put("companyName", str(c.get("companyName")));
            one.put("startDate", str(c.get("startDate")));
            one.put("endDate", end);
            one.put("amount", money(dbl(c.get("amount"), 0d)));
            one.put("people", num(c.get("people")));
            one.put("expired", isExpired);
            one.put("renewed", next != null && next > 0);
            rows.add(one);
        }
        out.put("contractTotal", contracts.size());
        out.put("expired", expired);
        out.put("renewed", renewed);
        out.put("rate", expired <= 0 ? null : pct((double) renewed / expired));
        out.put("rows", rows);
        return out;
    }

    public Map<String, Object> renewals(String year) {
        int y = resolveYear(year);
        Map<String, Object> out = renewalStat(y);
        out.put("year", y);
        // 单位年度参检延续：上年度有参检人员的单位，本年度是否还有参检
        List<Map<String, Object>> units = jdbc.queryForList(
                "SELECT unit_id AS uid, MAX(work_unit) AS unitName, YEAR(exam_date) AS y, COUNT(*) AS n"
                        + " FROM pe_person WHERE is_deleted = 0 AND exam_date IS NOT NULL"
                        + " GROUP BY unit_id, YEAR(exam_date)");
        Map<String, Set<Integer>> unitYears = new LinkedHashMap<>();
        Map<String, String> unitName = new HashMap<>();
        Map<String, Integer> unitCnt = new HashMap<>();
        for (Map<String, Object> r : units) {
            String uid = str(r.get("uid"));
            int yy = (int) num(r.get("y"));
            unitYears.computeIfAbsent(uid, k -> new HashSet<>()).add(yy);
            unitName.putIfAbsent(uid, str(r.get("unitName")));
            if (yy == y) {
                unitCnt.put(uid, (int) num(r.get("n")));
            }
        }
        int base = 0;
        int kept = 0;
        List<Map<String, Object>> unitRows = new ArrayList<>();
        for (Map.Entry<String, Set<Integer>> e : unitYears.entrySet()) {
            if (!e.getValue().contains(y)) {
                continue;
            }
            base++;
            boolean keep = e.getValue().stream().anyMatch(yy -> yy > y);
            if (keep) {
                kept++;
            }
            Map<String, Object> one = new LinkedHashMap<>();
            one.put("unitName", unitName.getOrDefault(e.getKey(), ""));
            one.put("personCnt", unitCnt.getOrDefault(e.getKey(), 0));
            one.put("nextYear", keep);
            one.put("kept", keep);
            unitRows.add(one);
        }
        unitRows.sort((a, b) -> Integer.compare((int) num(b.get("personCnt")), (int) num(a.get("personCnt"))));
        out.put("unitBase", base);
        out.put("unitKept", kept);
        out.put("unitRate", base <= 0 ? null : pct((double) kept / base));
        out.put("unitRows", unitRows);
        out.put("note", "合同续约率 = 同单位在本合同到期后另签新合同的份数 ÷ 已到期合同数；"
                + "单位延续率 = 本年度有参检人员的单位中，次年仍有参检记录的比例（按 pe_person.exam_date 年）。"
                + "样本量小的年份结果仅供参考，不做外推。");
        return out;
    }

    /* ---------------------------------------------------------------- 渠道 ROI */

    public Map<String, Object> channels(String year) {
        int y = resolveYear(year);
        List<Map<String, Object>> sales = jdbc.queryForList(
                "SELECT o.source_channel AS ch, COUNT(*) AS orderCnt, COUNT(DISTINCT o.person_id) AS personCnt,"
                        + " COALESCE(SUM(o.total_receivable),0) AS receivable,"
                        + " COALESCE(SUM(o.total_paid),0) AS paid"
                        + " FROM pe_exam_order o WHERE YEAR(o.register_time) = ?"
                        + " GROUP BY o.source_channel ORDER BY orderCnt DESC", y);
        // 每个渠道的分科室收费额，用于算服务成本
        List<Map<String, Object>> deptByCh = jdbc.queryForList(
                "SELECT o.source_channel AS ch, oi.dept_name_snapshot AS dept,"
                        + " COALESCE(SUM(oi.final_price * oi.qty),0) AS amt"
                        + " FROM pe_order_item oi JOIN pe_exam_order o ON o.order_id = oi.order_id"
                        + " WHERE oi.discard_flag = 0 AND YEAR(o.register_time) = ?"
                        + " GROUP BY o.source_channel, oi.dept_name_snapshot", y);
        Map<String, Double> serviceCost = new HashMap<>();
        for (Map<String, Object> r : deptByCh) {
            serviceCost.merge(str(r.get("ch")), dbl(r.get("amt"), 0d) * deptRate(str(r.get("dept"))), Double::sum);
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        double totRecv = 0d;
        double totCost = 0d;
        double totPaid = 0d;
        for (Map<String, Object> r : sales) {
            String ch = str(r.get("ch"));
            double recv = dbl(r.get("receivable"), 0d);
            double paid = dbl(r.get("paid"), 0d);
            double svc = serviceCost.getOrDefault(ch, recv * deptRate(null));
            double acqRate = channelRate(ch);
            double acq = paid * acqRate;
            double cost = svc * (recv <= 0 ? 0d : (paid <= 0 ? 1d : Math.min(1d, paid / recv)));
            double gross = paid - cost - acq;
            totRecv += recv;
            totPaid += paid;
            totCost += cost + acq;
            Map<String, Object> one = new LinkedHashMap<>();
            one.put("channel", ch);
            one.put("channelName", CHANNEL_NAME.getOrDefault(ch, ch));
            one.put("orderCnt", num(r.get("orderCnt")));
            one.put("personCnt", num(r.get("personCnt")));
            one.put("receivable", money(recv));
            one.put("paid", money(paid));
            one.put("collectRate", pct(recv <= 0 ? 0d : paid / recv));
            one.put("avgPrice", money(dbl(r.get("personCnt"), 0d) <= 0 ? 0d : paid / dbl(r.get("personCnt"), 1d)));
            one.put("serviceCost", money(cost));
            one.put("acqCost", money(acq));
            one.put("acqRate", pct(acqRate));
            one.put("gross", money(gross));
            one.put("roi", acq <= 0 ? null : (int) Math.round(gross / acq * 100) / 100d);
            rows.add(one);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("year", y);
        out.put("rows", rows);
        out.put("totalPaid", money(totPaid));
        out.put("totalCost", money(totCost));
        out.put("totalGross", money(totPaid - totCost));
        out.put("costBasis", "渠道成本 = 服务成本（按收费额×科室成本率，再按实收比例折算） + 获客成本（实收 × 渠道获客成本率，"
                + "在「成本率」里按 CHANNEL 维护，默认值很小）。获客成本率为 0 时 ROI 显示「未维护」。");
        return out;
    }

    private static final Map<String, String> CHANNEL_NAME = Map.of(
            "ONSITE", "现场登记", "UNIT", "单位团体", "SELF", "自助机 / 手机",
            "MANUAL", "手工补录", "API", "第三方对接");

    /* ---------------------------------------------------------------- 项目盈亏 */

    public Map<String, Object> items(String year, String keyword, String sort, Integer limit) {
        int y = resolveYear(year);
        int size = limit == null || limit <= 0 ? 60 : Math.min(limit, 300);
        StringBuilder sql = new StringBuilder()
                .append("SELECT oi.name_snapshot AS itemName, oi.dept_name_snapshot AS deptName,"
                        + " COUNT(*) AS execCnt, COALESCE(SUM(oi.qty),0) AS qty,"
                        + " COALESCE(SUM(oi.final_price * oi.qty),0) AS amount,"
                        + " COALESCE(SUM(oi.origin_price * oi.qty),0) AS originAmount")
                .append(" FROM pe_order_item oi JOIN pe_exam_order o ON o.order_id = oi.order_id")
                .append(" WHERE oi.discard_flag = 0 AND YEAR(o.register_time) = ?");
        List<Object> args = new ArrayList<>();
        args.add(y);
        if (keyword != null && !keyword.trim().isEmpty()) {
            sql.append(" AND (oi.name_snapshot LIKE ? OR oi.dept_name_snapshot LIKE ?)");
            args.add("%" + keyword.trim() + "%");
            args.add("%" + keyword.trim() + "%");
        }
        sql.append(" GROUP BY oi.name_snapshot, oi.dept_name_snapshot");
        List<Map<String, Object>> raw = jdbc.queryForList(sql.toString(), args.toArray());
        List<Map<String, Object>> rows = new ArrayList<>();
        double totRev = 0d;
        double totCost = 0d;
        int loss = 0;
        for (Map<String, Object> r : raw) {
            double amt = dbl(r.get("amount"), 0d);
            double rate = deptRate(str(r.get("deptName")));
            double cost = amt * rate;
            double gross = amt - cost;
            totRev += amt;
            totCost += cost;
            if (gross < 0) {
                loss++;
            }
            Map<String, Object> one = new LinkedHashMap<>();
            one.put("itemName", str(r.get("itemName")));
            one.put("deptName", str(r.get("deptName")).isEmpty() ? "未归属科室" : str(r.get("deptName")));
            one.put("execCnt", num(r.get("execCnt")));
            one.put("qty", num(r.get("qty")));
            one.put("amount", money(amt));
            one.put("originAmount", money(dbl(r.get("originAmount"), 0d)));
            one.put("discountLoss", money(dbl(r.get("originAmount"), 0d) - amt));
            one.put("unitPrice", money(dbl(r.get("qty"), 0d) <= 0 ? 0d : amt / dbl(r.get("qty"), 1d)));
            one.put("costRate", pct(rate));
            one.put("cost", money(cost));
            one.put("gross", money(gross));
            one.put("grossRate", pct(amt <= 0 ? 0d : gross / amt));
            one.put("loss", gross < 0);
            rows.add(one);
        }
        Comparator<Map<String, Object>> cmp = "gross".equalsIgnoreCase(sort)
                ? (a, b) -> Double.compare(dbl(b.get("gross"), 0d), dbl(a.get("gross"), 0d))
                : "loss".equalsIgnoreCase(sort)
                ? (a, b) -> Double.compare(dbl(a.get("grossRate"), 1e9), dbl(b.get("grossRate"), 1e9))
                : (a, b) -> Double.compare(dbl(b.get("amount"), 0d), dbl(a.get("amount"), 0d));
        rows.sort(cmp);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("year", y);
        out.put("total", rows.size());
        out.put("lossCnt", loss);
        out.put("rows", rows.subList(0, Math.min(size, rows.size())));
        out.put("totalRevenue", money(totRev));
        out.put("totalCost", money(totCost));
        out.put("totalGross", money(totRev - totCost));
        out.put("grossRate", pct(totRev <= 0 ? 0d : (totRev - totCost) / totRev));
        out.put("costBasis", "项目成本 = 该项目收费额 × 所属科室成本率；「让价」= 标准价 − 实收价，"
                + "让价大于成本即为负毛利（页面标红）。");
        return out;
    }

    /* ---------------------------------------------------------------- 成本率维护 */

    public Map<String, Object> costRates() {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT rate_id AS rateId, rate_type AS rateType, rate_key AS rateKey, rate_value AS rateValue,"
                        + " source_flag AS sourceFlag, remark, updated_by AS updatedBy, updated_at AS updatedAt"
                        + " FROM biz_cost_rate ORDER BY rate_type, rate_key");
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            Map<String, Object> one = new LinkedHashMap<>();
            one.put("rateId", num(r.get("rateId")));
            one.put("rateType", str(r.get("rateType")));
            one.put("rateTypeName", "DEPT".equals(str(r.get("rateType"))) ? "科室"
                    : "CHANNEL".equals(str(r.get("rateType"))) ? "渠道" : "兜底");
            one.put("rateKey", str(r.get("rateKey")));
            one.put("rateValue", dbl(r.get("rateValue"), 0d));
            one.put("ratePct", pct(dbl(r.get("rateValue"), 0d)));
            one.put("sourceFlag", num(r.get("sourceFlag")));
            one.put("sourceName", num(r.get("sourceFlag")) == 1 ? "手工维护" : "默认值");
            one.put("remark", str(r.get("remark")));
            one.put("updatedBy", str(r.get("updatedBy")));
            one.put("updatedAt", str(r.get("updatedAt")));
            out.add(one);
        }
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("rows", out);
        res.put("total", out.size());
        res.put("note", "成本率用于「估算」毛利：0.38 表示收费额的 38% 视为成本。院内维护真实耗材/人力成本后，"
                + "所有毛利、毛利率、盈亏都会按新值重算（60 秒内生效）。");
        return res;
    }

    public Map<String, Object> saveCostRate(Map<String, Object> body) {
        String type = str(body.get("rateType"));
        String key = str(body.get("rateKey"));
        if (type.isEmpty() || key.isEmpty()) {
            throw new IllegalArgumentException("rateType / rateKey 不能为空");
        }
        double value = dbl(body.get("rateValue"), -1d);
        if (value < 0d || value > 1d) {
            throw new IllegalArgumentException("成本率需在 0 ~ 1 之间");
        }
        String operator = str(body.get("operator"));
        jdbc.update("INSERT INTO biz_cost_rate (rate_type, rate_key, rate_value, source_flag, remark, updated_by, updated_at)"
                        + " VALUES (?,?,?,1,?,?,NOW())"
                        + " ON DUPLICATE KEY UPDATE rate_value = VALUES(rate_value), source_flag = 1,"
                        + " remark = VALUES(remark), updated_by = VALUES(updated_by), updated_at = NOW()",
                type, key, value, str(body.get("remark")), operator.isEmpty() ? "admin" : operator);
        rateCacheAt = 0L;
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("rateType", type);
        res.put("rateKey", key);
        res.put("rateValue", value);
        return res;
    }

    public Map<String, Object> resetCostRate(Map<String, Object> body) {
        String type = str(body.get("rateType"));
        String key = str(body.get("rateKey"));
        if (type.isEmpty() || key.isEmpty()) {
            throw new IllegalArgumentException("rateType / rateKey 不能为空");
        }
        Double def = null;
        if ("DEPT".equals(type)) {
            for (Object[] r : DEFAULT_DEPT_RATE) {
                if (String.valueOf(r[0]).equals(key)) {
                    def = (Double) r[1];
                }
            }
            if (def == null) {
                def = 0.32d;
            }
        } else if ("CHANNEL".equals(type)) {
            for (Object[] r : DEFAULT_CHANNEL_RATE) {
                if (String.valueOf(r[0]).equals(key)) {
                    def = (Double) r[1];
                }
            }
            if (def == null) {
                def = 0.02d;
            }
        } else {
            def = 0.32d;
        }
        jdbc.update("UPDATE biz_cost_rate SET rate_value = ?, source_flag = 9, updated_by = 'system', updated_at = NOW()"
                + " WHERE rate_type = ? AND rate_key = ?", def, type, key);
        rateCacheAt = 0L;
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("rateValue", def);
        return res;
    }

    /* ---------------------------------------------------------------- 工具 */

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

    private static Integer intOrNull(String s) {
        try {
            return s == null || s.trim().isEmpty() ? null : Integer.valueOf(s.trim());
        } catch (Exception e) {
            return null;
        }
    }

    private static double money(double v) {
        return BigDecimal.valueOf(v).setScale(2, RoundingMode.HALF_UP).doubleValue();
    }

    private static double pct(double v) {
        return BigDecimal.valueOf(v * 100d).setScale(2, RoundingMode.HALF_UP).doubleValue();
    }
}
