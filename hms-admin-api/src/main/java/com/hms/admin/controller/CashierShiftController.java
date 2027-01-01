package com.hms.admin.controller;

import com.hms.common.core.R;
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

/**
 * 班结日结与现金对账（P0-2）。
 *
 * <p>一次「开班 → 关班」= 一条 {@code pe_cashier_shift}。关班时按班次区间重算各渠道汇总与现金长短款：
 * 应有现金 = 备用金 + 现金收款 - 现金退款；长短款 = 实盘 - 应有。所有数字都由后端按流水算，
 * 不接受前端传的合计，避免「前端算错导致账对不上」。</p>
 *
 * <p>日结（按天、多班次汇总）用 {@code /daily}，直接对 {@code pe_payment} 按日期分组，
 * 与班结互为校验：两者差额应为 0（对账口径见方案 P0-2 验收标准）。</p>
 */
@RestController
@RequestMapping("/admin/v2/cashier/shift")
@Tag(name = "班结对账", description = "开班、关班、现金对账、日结汇总")
public class CashierShiftController {

    private static final Logger log = LoggerFactory.getLogger(CashierShiftController.class);

    /** 现金类渠道（关班时参与现金长短款计算） */
    private static final List<String> CASH_CHANNELS = List.of("现金", "POS");

    private final JdbcTemplate jdbc;

    public CashierShiftController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 当前进行中的班（按收银员，不传则取最新一个）。 */
    @GetMapping("/current")
    @Operation(summary = "当前进行中的班次")
    public R<Map<String, Object>> current(@RequestParam(required = false) String cashier) {
        List<Map<String, Object>> rows = has(cashier)
                ? jdbc.queryForList("SELECT * FROM pe_cashier_shift WHERE status = 'OPEN' AND cashier = ? ORDER BY id DESC LIMIT 1", cashier.trim())
                : jdbc.queryForList("SELECT * FROM pe_cashier_shift WHERE status = 'OPEN' ORDER BY id DESC LIMIT 1");
        if (rows.isEmpty()) return R.ok(null);
        return R.ok(detailOf(rows.get(0)));
    }

    /** 开班：同一收银员只能有一个进行中的班。 */
    @PostMapping("/open")
    @Transactional(rollbackFor = Exception.class)
    @Operation(summary = "开班")
    public R<Map<String, Object>> open(@RequestBody Map<String, Object> body) {
        String cashier = str(body.get("cashier"), "收费员").trim();
        Long exists = 0L;
        try {
            exists = jdbc.queryForObject("SELECT COUNT(*) FROM pe_cashier_shift WHERE status = 'OPEN' AND cashier = ?",
                    Long.class, cashier);
        } catch (Exception e) {
            log.warn("[SHIFT] 查询在班失败: {}", e.getMessage());
        }
        if (exists != null && exists > 0) {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT * FROM pe_cashier_shift WHERE status = 'OPEN' AND cashier = ? ORDER BY id DESC LIMIT 1", cashier);
            return R.fail("40900", "该收银员已有进行中的班次：" + str(rows.isEmpty() ? null : rows.get(0).get("shift_no"), ""));
        }
        String day = new SimpleDateFormat("yyyyMMdd").format(new Date());
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM pe_cashier_shift WHERE shift_no LIKE ?", Integer.class, "S" + day + "-%");
        String shiftNo = "S" + day + "-" + String.format("%03d", (n == null ? 0 : n) + 1);
        BigDecimal opening = money(body.get("openingCash"));
        jdbc.update("INSERT INTO pe_cashier_shift (shift_no, cashier, cashier_id, start_at, status, opening_cash, cash_should, institution_id)"
                        + " VALUES (?,?,?,NOW(),'OPEN',?,?,1)",
                shiftNo, cashier, longOf(body.get("cashierId")), opening, opening);
        Long id = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", id);
        out.put("shiftNo", shiftNo);
        out.put("openingCash", opening);
        return R.ok(out);
    }

    /**
     * 关班：按班次区间重算渠道汇总与现金，写实盘与长短款。
     *
     * <p>body：{@code id} 班次，{@code cashActual} 实盘现金，{@code remark} 长短款说明。</p>
     */
    @PostMapping("/close")
    @Transactional(rollbackFor = Exception.class)
    @Operation(summary = "关班（班结）")
    public R<Map<String, Object>> close(@RequestBody Map<String, Object> body) {
        Long id = longOf(body.get("id"));
        if (id == null) return R.fail("40000", "缺少班次ID");
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM pe_cashier_shift WHERE id = ?", id);
        if (rows.isEmpty()) return R.fail("40400", "班次不存在");
        Map<String, Object> sh = rows.get(0);
        if ("CLOSED".equals(str(sh.get("status"), "OPEN"))) return R.fail("40900", "该班次已关班，不能重复关");

        BigDecimal opening = bd(sh.get("opening_cash"));
        BigDecimal cashIn = sumIn(id, true);
        BigDecimal cashOut = sumOut(id, true);
        BigDecimal should = opening.add(cashIn).subtract(cashOut);
        BigDecimal actual = money(body.get("cashActual"));
        BigDecimal diff = actual.subtract(should);

        Map<String, Object> summary = new LinkedHashMap<>();
        List<Map<String, Object>> channels = new ArrayList<>();
        for (Map<String, Object> r : jdbc.queryForList(
                "SELECT IFNULL(NULLIF(pay_channel,''),'未标记') AS channel, SUM(amount) AS amount, COUNT(*) AS cnt "
                        + "FROM pe_payment WHERE shift_id = ? AND IFNULL(reverse_flag,0) = 0 "
                        + "GROUP BY IFNULL(NULLIF(pay_channel,''),'未标记') ORDER BY amount DESC", id)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("channel", str(r.get("channel"), "未标记"));
            m.put("amount", bd(r.get("amount")));
            m.put("count", intOf(r.get("cnt"), 0));
            channels.add(m);
        }
        summary.put("channels", channels);
        summary.put("cashIn", cashIn);
        summary.put("cashOut", cashOut);
        summary.put("openingCash", opening);
        summary.put("cashShould", should);
        summary.put("cashActual", actual);
        summary.put("diff", diff);

        int orderCount = 0, refundCount = 0, invoiceCount = 0;
        try {
            orderCount = count("SELECT COUNT(*) FROM pe_payment WHERE shift_id = ? AND amount > 0", id);
            refundCount = count("SELECT COUNT(*) FROM pe_payment WHERE shift_id = ? AND amount < 0", id);
            invoiceCount = count("SELECT COUNT(*) FROM pe_invoice_info WHERE issued_at >= "
                    + "(SELECT start_at FROM pe_cashier_shift WHERE id = " + id + ")");
        } catch (Exception e) {
            log.warn("[SHIFT] 统计笔数失败: {}", e.getMessage());
        }
        jdbc.update("UPDATE pe_cashier_shift SET status = 'CLOSED', end_at = NOW(), cash_in = ?, cash_out = ?, cash_should = ?,"
                        + " cash_actual = ?, diff_cash = ?, pay_summary = ?, order_count = ?, refund_count = ?, invoice_count = ?,"
                        + " closed_by = ?, remark = ? WHERE id = ?",
                cashIn, cashOut, should, actual, diff, jsonSummary(channels, should, actual, diff),
                orderCount, refundCount, invoiceCount, str(body.get("operator"), str(sh.get("cashier"), "")),
                str(body.get("remark"), null), id);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", id);
        out.put("shiftNo", str(sh.get("shift_no"), ""));
        out.put("cashIn", cashIn);
        out.put("cashOut", cashOut);
        out.put("openingCash", opening);
        out.put("cashShould", should);
        out.put("cashActual", actual);
        out.put("diff", diff);
        out.put("channels", channels);
        out.put("orderCount", orderCount);
        out.put("refundCount", refundCount);
        return R.ok(out);
    }

    /** 班次列表：按开班时间倒序。 */
    @GetMapping("/list")
    @Operation(summary = "班次列表（分页）")
    public R<Map<String, Object>> list(@RequestParam(required = false) String cashier,
                                       @RequestParam(required = false) String dateFrom,
                                       @RequestParam(required = false) String dateTo,
                                       @RequestParam(required = false) String status,
                                       @RequestParam(defaultValue = "1") Integer pageNum,
                                       @RequestParam(defaultValue = "20") Integer pageSize) {
        int page = Math.max(pageNum == null ? 1 : pageNum, 1);
        int size = Math.min(Math.max(pageSize == null ? 20 : pageSize, 1), 200);
        StringBuilder where = new StringBuilder(" WHERE 1 = 1 ");
        List<Object> args = new ArrayList<>();
        if (has(cashier)) { where.append(" AND cashier LIKE ? "); args.add("%" + cashier.trim() + "%"); }
        if (has(status)) { where.append(" AND status = ? "); args.add(status.trim().toUpperCase()); }
        if (has(dateFrom)) { where.append(" AND start_at >= ? "); args.add(dateFrom.trim() + " 00:00:00"); }
        if (has(dateTo)) { where.append(" AND start_at <= ? "); args.add(dateTo.trim() + " 23:59:59"); }
        int total = 0;
        try {
            Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM pe_cashier_shift" + where, Integer.class, args.toArray());
            total = n == null ? 0 : n;
        } catch (Exception e) {
            log.warn("[SHIFT] 统计班次失败: {}", e.getMessage());
        }
        List<Map<String, Object>> list = new ArrayList<>();
        try {
            List<Object> pageArgs = new ArrayList<>(args);
            pageArgs.add(size);
            pageArgs.add((page - 1) * size);
            for (Map<String, Object> r : jdbc.queryForList("SELECT * FROM pe_cashier_shift" + where
                    + " ORDER BY id DESC LIMIT ? OFFSET ?", pageArgs.toArray())) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", longOf(r.get("id")));
                m.put("shiftNo", str(r.get("shift_no"), ""));
                m.put("cashier", str(r.get("cashier"), ""));
                m.put("startAt", fmt(r.get("start_at")));
                m.put("endAt", fmt(r.get("end_at")));
                m.put("status", str(r.get("status"), "OPEN"));
                m.put("statusText", "CLOSED".equals(str(r.get("status"), "")) ? "已关班" : "进行中");
                m.put("openingCash", bd(r.get("opening_cash")));
                m.put("cashIn", bd(r.get("cash_in")));
                m.put("cashOut", bd(r.get("cash_out")));
                m.put("cashShould", bd(r.get("cash_should")));
                m.put("cashActual", r.get("cash_actual") == null ? null : bd(r.get("cash_actual")));
                m.put("diff", r.get("diff_cash") == null ? null : bd(r.get("diff_cash")));
                m.put("orderCount", intOf(r.get("order_count"), 0));
                m.put("refundCount", intOf(r.get("refund_count"), 0));
                m.put("remark", str(r.get("remark"), ""));
                list.add(m);
            }
        } catch (Exception e) {
            log.warn("[SHIFT] 查询班次失败: {}", e.getMessage());
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("list", list);
        out.put("total", total);
        out.put("pageNum", page);
        out.put("pageSize", size);
        return R.ok(out);
    }

    /** 班次详情：渠道汇总 + 班内流水明细（重打票据从这里点）。 */
    @GetMapping("/detail")
    @Operation(summary = "班次详情与对账明细")
    public R<Map<String, Object>> detail(@RequestParam Long id) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM pe_cashier_shift WHERE id = ?", id);
        if (rows.isEmpty()) return R.fail("40400", "班次不存在");
        return R.ok(detailOf(rows.get(0)));
    }

    /** 日结：某一天所有班的汇总 + 与流水核对。 */
    @GetMapping("/daily")
    @Operation(summary = "日结汇总（按天）")
    public R<Map<String, Object>> daily(@RequestParam(required = false) String date) {
        String day = has(date) ? date.trim() : new SimpleDateFormat("yyyy-MM-dd").format(new Date());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("date", day);
        List<Map<String, Object>> channels = new ArrayList<>();
        BigDecimal income = BigDecimal.ZERO, refund = BigDecimal.ZERO;
        for (Map<String, Object> r : jdbc.queryForList(
                "SELECT IFNULL(NULLIF(pay_channel,''),'未标记') AS channel, SUM(amount) AS amount, COUNT(*) AS cnt "
                        + "FROM pe_payment WHERE DATE(pay_time) = ? AND IFNULL(reverse_flag,0) = 0 "
                        + "GROUP BY IFNULL(NULLIF(pay_channel,''),'未标记') ORDER BY amount DESC", day)) {
            Map<String, Object> m = new LinkedHashMap<>();
            BigDecimal amt = bd(r.get("amount"));
            m.put("channel", str(r.get("channel"), "未标记"));
            m.put("amount", amt);
            m.put("count", intOf(r.get("cnt"), 0));
            channels.add(m);
            if (amt.compareTo(BigDecimal.ZERO) >= 0) income = income.add(amt); else refund = refund.add(amt.negate());
        }
        out.put("channels", channels);
        out.put("income", income);
        out.put("refund", refund);
        out.put("net", income.subtract(refund));

        List<Map<String, Object>> shifts = new ArrayList<>();
        for (Map<String, Object> r : jdbc.queryForList(
                "SELECT * FROM pe_cashier_shift WHERE DATE(start_at) = ? ORDER BY id ASC", day)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", longOf(r.get("id")));
            m.put("shiftNo", str(r.get("shift_no"), ""));
            m.put("cashier", str(r.get("cashier"), ""));
            m.put("status", str(r.get("status"), "OPEN"));
            m.put("cashShould", bd(r.get("cash_should")));
            m.put("cashActual", r.get("cash_actual") == null ? null : bd(r.get("cash_actual")));
            m.put("diff", r.get("diff_cash") == null ? null : bd(r.get("diff_cash")));
            shifts.add(m);
        }
        out.put("shifts", shifts);
        BigDecimal shiftCash = BigDecimal.ZERO;
        for (Map<String, Object> m : shifts) {
            Object v = m.get("cashShould");
            if (v != null) shiftCash = shiftCash.add(bd(v));
        }
        BigDecimal flowCash = BigDecimal.ZERO;
        for (Map<String, Object> c : channels) {
            if (CASH_CHANNELS.contains(c.get("channel"))) flowCash = flowCash.add(bd(c.get("amount")));
        }
        // 班结口径与流水口径的现金差额：正常应为 0，非 0 说明有漏归班的流水（对账抓手）
        out.put("shiftCash", shiftCash);
        out.put("flowCash", flowCash);
        out.put("cashDiff", flowCash.subtract(shiftCash));
        return R.ok(out);
    }

    // ==================== 内部方法 ====================

    private Map<String, Object> detailOf(Map<String, Object> sh) {
        long id = longOf(sh.get("id"));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", id);
        out.put("shiftNo", str(sh.get("shift_no"), ""));
        out.put("cashier", str(sh.get("cashier"), ""));
        out.put("startAt", fmt(sh.get("start_at")));
        out.put("endAt", fmt(sh.get("end_at")));
        out.put("status", str(sh.get("status"), "OPEN"));
        out.put("statusText", "CLOSED".equals(str(sh.get("status"), "")) ? "已关班" : "进行中");
        out.put("openingCash", bd(sh.get("opening_cash")));
        out.put("cashIn", bd(sh.get("cash_in")));
        out.put("cashOut", bd(sh.get("cash_out")));
        out.put("cashShould", bd(sh.get("cash_should")));
        out.put("cashActual", sh.get("cash_actual") == null ? null : bd(sh.get("cash_actual")));
        out.put("diff", sh.get("diff_cash") == null ? null : bd(sh.get("diff_cash")));
        out.put("remark", str(sh.get("remark"), ""));
        out.put("orderCount", intOf(sh.get("order_count"), 0));
        out.put("refundCount", intOf(sh.get("refund_count"), 0));

        List<Map<String, Object>> channels = new ArrayList<>();
        List<Object> args = new ArrayList<>();
        args.add(id);
        // 进行中的班按实时流水算，已关班的班按关班时落库的汇总
        String sql = "SELECT IFNULL(NULLIF(pay_channel,''),'未标记') AS channel, SUM(amount) AS amount, COUNT(*) AS cnt "
                + "FROM pe_payment WHERE shift_id = ? AND IFNULL(reverse_flag,0) = 0 "
                + "GROUP BY IFNULL(NULLIF(pay_channel,''),'未标记') ORDER BY amount DESC";
        try {
            for (Map<String, Object> r : jdbc.queryForList(sql, args.toArray())) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("channel", str(r.get("channel"), "未标记"));
                m.put("amount", bd(r.get("amount")));
                m.put("count", intOf(r.get("cnt"), 0));
                channels.add(m);
            }
        } catch (Exception e) {
            log.warn("[SHIFT] 班次渠道汇总失败: {}", e.getMessage());
        }
        out.put("channelsLive", channels);

        List<Map<String, Object>> flow = new ArrayList<>();
        try {
            for (Map<String, Object> r : jdbc.queryForList(
                    "SELECT pay_id, visit_no, IFNULL(pay_channel,'') AS channel, amount, IFNULL(trade_no,'') AS trade_no,"
                            + " cashier, pay_time, IFNULL(refund_id,0) AS refund_id FROM pe_payment"
                            + " WHERE shift_id = ? ORDER BY pay_time DESC, pay_id DESC LIMIT 300", id)) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("payId", longOf(r.get("pay_id")));
                m.put("no", str(r.get("visit_no"), ""));
                m.put("channel", str(r.get("channel"), ""));
                m.put("amount", bd(r.get("amount")));
                m.put("isRefund", bd(r.get("amount")).compareTo(BigDecimal.ZERO) < 0);
                m.put("tradeNo", str(r.get("trade_no"), ""));
                m.put("cashier", str(r.get("cashier"), ""));
                m.put("payTime", fmt(r.get("pay_time")));
                flow.add(m);
            }
        } catch (Exception e) {
            log.warn("[SHIFT] 班次流水失败: {}", e.getMessage());
        }
        out.put("flows", flow);
        return out;
    }

    private BigDecimal sumIn(long shiftId, boolean cashOnly) {
        String sql = "SELECT IFNULL(SUM(amount),0) FROM pe_payment WHERE shift_id = ? AND amount > 0"
                + (cashOnly ? " AND IFNULL(pay_channel,'现金') IN ('现金','POS')" : "");
        return dec(sql, shiftId);
    }

    private BigDecimal sumOut(long shiftId, boolean cashOnly) {
        String sql = "SELECT IFNULL(SUM(-amount),0) FROM pe_payment WHERE shift_id = ? AND amount < 0"
                + (cashOnly ? " AND IFNULL(pay_channel,'现金') IN ('现金','POS','退款')" : "");
        return dec(sql, shiftId);
    }

    private String jsonSummary(List<Map<String, Object>> channels, BigDecimal should, BigDecimal actual, BigDecimal diff) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < channels.size(); i++) {
            Map<String, Object> c = channels.get(i);
            if (i > 0) sb.append(',');
            sb.append("{\"channel\":\"").append(c.get("channel")).append("\",\"amount\":").append(c.get("amount"))
                    .append(",\"count\":").append(c.get("count")).append('}');
        }
        sb.append("]");
        return sb.append("|should=").append(should).append("|actual=").append(actual).append("|diff=").append(diff).toString();
    }

    private BigDecimal dec(String sql, Object... args) {
        try {
            BigDecimal v = jdbc.queryForObject(sql, BigDecimal.class, args);
            return v == null ? BigDecimal.ZERO : v.setScale(2, RoundingMode.HALF_UP);
        } catch (Exception e) {
            return BigDecimal.ZERO;
        }
    }

    private int count(String sql, Object... args) {
        try {
            Integer n = jdbc.queryForObject(sql, Integer.class, args);
            return n == null ? 0 : n;
        } catch (Exception e) {
            return 0;
        }
    }

    private static BigDecimal money(Object v) {
        return bd(v).setScale(2, RoundingMode.HALF_UP);
    }

    private static BigDecimal bd(Object v) {
        if (v == null) return BigDecimal.ZERO;
        try { return new BigDecimal(String.valueOf(v).trim()); } catch (Exception e) { return BigDecimal.ZERO; }
    }

    private static boolean has(String v) { return v != null && !v.trim().isEmpty(); }

    private static String str(Object v, String def) {
        if (v == null) return def;
        String s = String.valueOf(v);
        return s.isEmpty() ? def : s;
    }

    private static String fmt(Object v) {
        if (v == null) return "";
        String s = String.valueOf(v).replace('T', ' ');
        return s.length() >= 19 ? s.substring(0, 19) : s;
    }

    private static Long longOf(Object v) {
        if (v == null) return null;
        try { return Long.parseLong(String.valueOf(v).trim()); } catch (Exception e) { return null; }
    }

    private static Integer intOf(Object v, Integer def) {
        if (v == null) return def;
        try { return (int) Double.parseDouble(String.valueOf(v).trim()); } catch (Exception e) { return def; }
    }
}
