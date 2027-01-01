package com.hms.admin.controller;

import com.hms.common.core.R;
import com.hms.service.v2.InvoiceGateway;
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
 * 发票台账与红冲（P0-2）。
 *
 * <p>{@code pe_invoice_info} 原来只是「开票抬头信息」（一个体检号一条，重存覆盖），这里把它正式启用成
 * 发票台账：补上票号、发票代码、开票时间、开票状态、开票通道、红冲信息，并保证
 * <b>一个体检号只有一条有效蓝票</b>（重开必须先红冲）。</p>
 *
 * <p>开票动作全部走 {@link InvoiceGateway}，本控制器只管状态机与落库：
 * WAIT 待开票 → ISSUED 已开票 → RED 已红冲；未接入的三方通道会明确返回失败，不产生假票号。</p>
 */
@RestController
@RequestMapping("/admin/v2/invoice")
@Tag(name = "发票管理", description = "待开票清单、开票、红冲、发票台账")
public class InvoiceController {

    private static final Logger log = LoggerFactory.getLogger(InvoiceController.class);

    private final JdbcTemplate jdbc;
    private final InvoiceGateway gateway;

    public InvoiceController(JdbcTemplate jdbc, InvoiceGateway gateway) {
        this.jdbc = jdbc;
        this.gateway = gateway;
    }

    /** 可用开票通道（含是否已接入）。 */
    @GetMapping("/providers")
    @Operation(summary = "开票通道列表")
    public R<List<Map<String, Object>>> providers() {
        return R.ok(gateway.providerOptions());
    }

    /** 发票台账统计。 */
    @GetMapping("/summary")
    @Operation(summary = "发票台账统计")
    public R<Map<String, Object>> summary() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("issued", count("SELECT COUNT(*) FROM pe_invoice_info WHERE status = 'ISSUED'"));
        out.put("red", count("SELECT COUNT(*) FROM pe_invoice_info WHERE status = 'RED'"));
        out.put("wait", count("SELECT COUNT(*) FROM pe_invoice_info WHERE IFNULL(status,'WAIT') = 'WAIT'"));
        BigDecimal todayAmount = dec("SELECT IFNULL(SUM(amount),0) FROM pe_invoice_info WHERE status = 'ISSUED' AND DATE(issued_at) = CURDATE()");
        out.put("todayAmount", todayAmount);
        out.put("todayCount", count("SELECT COUNT(*) FROM pe_invoice_info WHERE status = 'ISSUED' AND DATE(issued_at) = CURDATE()"));
        out.put("pendingCount", count("SELECT COUNT(*) FROM ("
                + " SELECT o.order_id FROM pe_exam_order o"
                + " LEFT JOIN (SELECT order_id, SUM(amount) paid FROM pe_payment WHERE IFNULL(reverse_flag,0) = 0 GROUP BY order_id) pm"
                + "   ON pm.order_id = o.order_id"
                + " LEFT JOIN pe_invoice_info i ON i.visit_no = o.pe_no"
                + " WHERE IFNULL(pm.paid,0) > 0 AND (i.id IS NULL OR IFNULL(i.status,'WAIT') = 'WAIT')) t"));
        return R.ok(out);
    }

    /**
     * 待开票清单：已收费但还没有有效发票的体检号（财务月底催票就靠这张表）。
     */
    @GetMapping("/pending")
    @Operation(summary = "待开票清单（分页）")
    public R<Map<String, Object>> pending(@RequestParam(required = false) String keyword,
                                          @RequestParam(defaultValue = "1") Integer pageNum,
                                          @RequestParam(defaultValue = "20") Integer pageSize) {
        int page = Math.max(pageNum == null ? 1 : pageNum, 1);
        int size = Math.min(Math.max(pageSize == null ? 20 : pageSize, 1), 200);
        StringBuilder where = new StringBuilder(" WHERE IFNULL(pm.paid,0) > 0 AND (i.id IS NULL OR IFNULL(i.status,'WAIT') = 'WAIT') ");
        List<Object> args = new ArrayList<>();
        if (has(keyword)) {
            where.append(" AND (o.pe_no LIKE ? OR p.name LIKE ?) ");
            String k = "%" + keyword.trim() + "%";
            args.add(k);
            args.add(k);
        }
        String from = " FROM pe_exam_order o"
                + " LEFT JOIN pe_person p ON p.person_id = o.person_id"
                + " LEFT JOIN (SELECT order_id, SUM(amount) paid FROM pe_payment WHERE IFNULL(reverse_flag,0) = 0 GROUP BY order_id) pm"
                + "   ON pm.order_id = o.order_id"
                + " LEFT JOIN pe_invoice_info i ON i.visit_no = o.pe_no";
        int total = 0;
        try {
            Integer n = jdbc.queryForObject("SELECT COUNT(*)" + from + where, Integer.class, args.toArray());
            total = n == null ? 0 : n;
        } catch (Exception e) {
            log.warn("[INVOICE] 统计待开票失败: {}", e.getMessage());
        }
        List<Map<String, Object>> list = new ArrayList<>();
        try {
            List<Object> pageArgs = new ArrayList<>(args);
            pageArgs.add(size);
            pageArgs.add((page - 1) * size);
            for (Map<String, Object> r : jdbc.queryForList(
                    "SELECT o.pe_no, p.name, p.work_unit, IFNULL(NULLIF(p.unit_package_name,''), o.package_name) AS pkg_name,"
                            + " o.total_receivable, IFNULL(pm.paid,0) AS paid, IFNULL(i.invoice_type,'个人') AS invoice_type,"
                            + " IFNULL(i.title,'') AS title, IFNULL(i.tax_no,'') AS tax_no, IFNULL(i.email,'') AS email"
                            + from + where + " ORDER BY o.register_time DESC LIMIT ? OFFSET ?", pageArgs.toArray())) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("no", str(r.get("pe_no"), ""));
                m.put("name", str(r.get("name"), ""));
                m.put("unit", str(r.get("work_unit"), ""));
                m.put("pkgName", str(r.get("pkg_name"), ""));
                m.put("receivable", bd(r.get("total_receivable")));
                m.put("paid", bd(r.get("paid")));
                m.put("invoiceType", str(r.get("invoice_type"), "个人"));
                m.put("title", str(r.get("title"), ""));
                m.put("taxNo", str(r.get("tax_no"), ""));
                m.put("email", str(r.get("email"), ""));
                list.add(m);
            }
        } catch (Exception e) {
            log.warn("[INVOICE] 查询待开票失败: {}", e.getMessage());
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("list", list);
        out.put("total", total);
        out.put("pageNum", page);
        out.put("pageSize", size);
        return R.ok(out);
    }

    /** 发票台账（已开票 + 已红冲）。 */
    @GetMapping("/list")
    @Operation(summary = "发票台账（分页）")
    public R<Map<String, Object>> list(@RequestParam(required = false) String keyword,
                                       @RequestParam(required = false) String status,
                                       @RequestParam(required = false) String dateFrom,
                                       @RequestParam(required = false) String dateTo,
                                       @RequestParam(defaultValue = "1") Integer pageNum,
                                       @RequestParam(defaultValue = "20") Integer pageSize) {
        int page = Math.max(pageNum == null ? 1 : pageNum, 1);
        int size = Math.min(Math.max(pageSize == null ? 20 : pageSize, 1), 200);
        StringBuilder where = new StringBuilder(" WHERE 1 = 1 ");
        List<Object> args = new ArrayList<>();
        if (has(keyword)) {
            where.append(" AND (i.visit_no LIKE ? OR i.title LIKE ? OR i.invoice_no LIKE ? OR p.name LIKE ?) ");
            String k = "%" + keyword.trim() + "%";
            args.add(k); args.add(k); args.add(k); args.add(k);
        }
        if (has(status)) { where.append(" AND i.status = ? "); args.add(status.trim().toUpperCase()); }
        if (has(dateFrom)) { where.append(" AND DATE(i.issued_at) >= ? "); args.add(dateFrom.trim()); }
        if (has(dateTo)) { where.append(" AND DATE(i.issued_at) <= ? "); args.add(dateTo.trim()); }
        String from = " FROM pe_invoice_info i LEFT JOIN pe_person p ON p.pe_no = i.visit_no";
        int total = 0;
        try {
            Integer n = jdbc.queryForObject("SELECT COUNT(*)" + from + where, Integer.class, args.toArray());
            total = n == null ? 0 : n;
        } catch (Exception e) {
            log.warn("[INVOICE] 统计台账失败: {}", e.getMessage());
        }
        List<Map<String, Object>> list = new ArrayList<>();
        try {
            List<Object> pageArgs = new ArrayList<>(args);
            pageArgs.add(size);
            pageArgs.add((page - 1) * size);
            for (Map<String, Object> r : jdbc.queryForList("SELECT i.*, p.name" + from + where
                    + " ORDER BY i.id DESC LIMIT ? OFFSET ?", pageArgs.toArray())) {
                list.add(vo(r));
            }
        } catch (Exception e) {
            log.warn("[INVOICE] 查询台账失败: {}", e.getMessage());
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("list", list);
        out.put("total", total);
        out.put("pageNum", page);
        out.put("pageSize", size);
        return R.ok(out);
    }

    /** 单个体检号的开票详情（含抬头、票号、红冲记录）。 */
    @GetMapping("/detail")
    @Operation(summary = "开票详情")
    public R<Map<String, Object>> detail(@RequestParam String no) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT i.*, p.name FROM pe_invoice_info i LEFT JOIN pe_person p ON p.pe_no = i.visit_no WHERE i.visit_no = ? LIMIT 1",
                no == null ? "" : no.trim());
        if (rows.isEmpty()) return R.ok(null);
        return R.ok(vo(rows.get(0)));
    }

    /**
     * 开票。
     *
     * <p>一个体检号只允许一张有效蓝票：已开票的必须先红冲才能重开。
     * 金额默认取该体检号当前净收款，允许手工改小（预收/抵扣场景），但不允许超过净收款。</p>
     */
    @PostMapping("/issue")
    @Transactional(rollbackFor = Exception.class)
    @Operation(summary = "开票")
    public R<Map<String, Object>> issue(@RequestBody Map<String, Object> body) {
        String visitNo = str(body.get("no"), "").trim();
        if (visitNo.isEmpty()) return R.fail("40000", "缺少体检号");
        String operator = str(body.get("operator"), "收费员");
        String provider = str(body.get("provider"), InvoiceGateway.P_LOCAL);
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT order_id, total_receivable FROM pe_exam_order WHERE pe_no = ? ORDER BY register_time DESC LIMIT 1", visitNo);
        if (rows.isEmpty()) return R.fail("40400", "未找到体检号对应订单：" + visitNo);
        long orderId = longOf(rows.get(0).get("order_id"));
        BigDecimal paid = dec("SELECT IFNULL(SUM(amount),0) FROM pe_payment WHERE order_id = ? AND IFNULL(reverse_flag,0) = 0", orderId);
        if (paid.compareTo(new BigDecimal("0.01")) < 0) return R.fail("40900", "该体检号还没有收款，不能开票");

        List<Map<String, Object>> exist = jdbc.queryForList("SELECT * FROM pe_invoice_info WHERE visit_no = ? LIMIT 1", visitNo);
        if (!exist.isEmpty()) {
            String st = str(exist.get(0).get("status"), "WAIT");
            if ("ISSUED".equals(st)) return R.fail("40900", "该体检号已于 " + fmt(exist.get(0).get("issued_at"))
                    + " 开票（票号 " + str(exist.get(0).get("invoice_no"), "") + "），重开请先红冲");
        }
        BigDecimal amount = body.get("amount") == null ? paid : money(body.get("amount"));
        if (amount.compareTo(BigDecimal.ZERO) <= 0) amount = paid;
        if (amount.compareTo(paid) > 0) return R.fail("40000", "开票金额 " + amount + " 超过实收 " + paid);

        String title = str(body.get("title"), "");
        String taxNo = str(body.get("taxNo"), "");
        String email = str(body.get("email"), "");
        String type = str(body.get("invoiceType"), title.isEmpty() ? "个人" : "单位");
        String kind = str(body.get("invoiceKind"), "电子");
        saveHead(visitNo, orderId, type, title, taxNo, email, body, operator);

        int seq = count("SELECT COUNT(*) FROM pe_invoice_info WHERE status = 'ISSUED' AND DATE(issued_at) = CURDATE()") + 1;
        Map<String, Object> req = new LinkedHashMap<>(body);
        req.put("buyerTitle", title);
        req.put("buyerTaxNo", taxNo);
        req.put("amount", amount);
        Map<String, Object> r = gateway.issue(provider, req, seq);
        if (!Boolean.TRUE.equals(r.get("ok"))) {
            return R.fail("40900", str(r.get("message"), "开票失败：通道未接入"));
        }
        jdbc.update("UPDATE pe_invoice_info SET status = 'ISSUED', invoice_no = ?, invoice_code = ?, invoice_date = ?,"
                        + " provider = ?, invoice_kind = ?, pdf_url = ?, issued_by = ?, issued_at = NOW(), amount = ?,"
                        + " red_at = NULL, red_by = NULL, red_reason = NULL, red_invoice_no = NULL WHERE visit_no = ?",
                str(r.get("invoiceNo"), ""), str(r.get("invoiceCode"), ""), str(r.get("invoiceDate"), ""),
                provider, kind, str(r.get("pdfUrl"), ""), operator, amount, visitNo);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("no", visitNo);
        out.put("invoiceNo", str(r.get("invoiceNo"), ""));
        out.put("invoiceCode", str(r.get("invoiceCode"), ""));
        out.put("provider", provider);
        out.put("amount", amount);
        out.put("message", str(r.get("message"), ""));
        return R.ok(out);
    }

    /** 红冲：蓝票作废，保留原票号与红冲原因，票状态转 RED。 */
    @PostMapping("/red")
    @Transactional(rollbackFor = Exception.class)
    @Operation(summary = "发票红冲")
    public R<Map<String, Object>> red(@RequestBody Map<String, Object> body) {
        String visitNo = str(body.get("no"), "").trim();
        String invoiceNo = str(body.get("invoiceNo"), "").trim();
        List<Map<String, Object>> rows;
        if (!visitNo.isEmpty()) {
            rows = jdbc.queryForList("SELECT * FROM pe_invoice_info WHERE visit_no = ? LIMIT 1", visitNo);
        } else if (!invoiceNo.isEmpty()) {
            rows = jdbc.queryForList("SELECT * FROM pe_invoice_info WHERE invoice_no = ? LIMIT 1", invoiceNo);
        } else {
            return R.fail("40000", "请传体检号或发票号");
        }
        if (rows.isEmpty()) return R.fail("40400", "未找到发票记录");
        Map<String, Object> r = rows.get(0);
        if (!"ISSUED".equals(str(r.get("status"), ""))) {
            return R.fail("40900", "只有已开票的蓝票才能红冲，当前状态：" + invoiceStatusText(str(r.get("status"), "WAIT")));
        }
        String reason = str(body.get("reason"), "").trim();
        if (reason.isEmpty()) return R.fail("40000", "红冲原因必填");
        String operator = str(body.get("operator"), "收费员");
        String provider = str(r.get("provider"), InvoiceGateway.P_LOCAL);
        int seq = count("SELECT COUNT(*) FROM pe_invoice_info WHERE status = 'RED' AND DATE(red_at) = CURDATE()") + 1;
        Map<String, Object> rr = gateway.red(provider, str(r.get("invoice_no"), ""), reason, seq);
        if (!Boolean.TRUE.equals(rr.get("ok"))) return R.fail("40900", str(rr.get("message"), "红冲失败"));
        jdbc.update("UPDATE pe_invoice_info SET status = 'RED', red_at = NOW(), red_by = ?, red_reason = ?,"
                + " red_invoice_no = ? WHERE id = ?", operator, reason, str(rr.get("redInvoiceNo"), ""), longOf(r.get("id")));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("no", str(r.get("visit_no"), ""));
        out.put("invoiceNo", str(r.get("invoice_no"), ""));
        out.put("redInvoiceNo", str(rr.get("redInvoiceNo"), ""));
        out.put("message", str(rr.get("message"), ""));
        return R.ok(out);
    }

    // ==================== 内部方法 ====================

    /** 抬头信息落库（一个体检号一条，未开票前可反复改）。 */
    private void saveHead(String visitNo, long orderId, String type, String title, String taxNo, String email,
                          Map<String, Object> body, String operator) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM pe_invoice_info WHERE visit_no = ?", Integer.class, visitNo);
        String tel = str(body.get("tel"), "");
        String addr = str(body.get("addr"), "");
        String bank = str(body.get("bank"), "");
        String acct = str(body.get("acct"), "");
        if (n != null && n > 0) {
            jdbc.update("UPDATE pe_invoice_info SET order_id = ?, invoice_type = ?, title = ?, tax_no = ?, tel = ?, addr = ?,"
                            + " bank = ?, acct = ?, email = ?, creator = ?, updated_at = NOW() WHERE visit_no = ?",
                    orderId, type, title, taxNo, tel, addr, bank, acct, email, operator, visitNo);
        } else {
            jdbc.update("INSERT INTO pe_invoice_info (visit_no, order_id, invoice_type, title, tax_no, tel, addr, bank, acct,"
                            + " email, amount, status, creator) VALUES (?,?,?,?,?,?,?,?,?,?,0,'WAIT',?)",
                    visitNo, orderId, type, title, taxNo, tel, addr, bank, acct, email, operator);
        }
    }

    private Map<String, Object> vo(Map<String, Object> r) {
        BigDecimal amount = bd(r.get("amount"));
        BigDecimal paid = dec("SELECT IFNULL(SUM(amount),0) FROM pe_payment WHERE order_id = ? AND IFNULL(reverse_flag,0) = 0",
                longOf(r.get("order_id")));
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", longOf(r.get("id")));
        m.put("no", str(r.get("visit_no"), ""));
        m.put("name", str(r.get("name"), ""));
        m.put("invoiceType", str(r.get("invoice_type"), "个人"));
        m.put("title", str(r.get("title"), ""));
        m.put("taxNo", str(r.get("tax_no"), ""));
        m.put("tel", str(r.get("tel"), ""));
        m.put("addr", str(r.get("addr"), ""));
        m.put("bank", str(r.get("bank"), ""));
        m.put("acct", str(r.get("acct"), ""));
        m.put("email", str(r.get("email"), ""));
        m.put("amount", amount);
        m.put("paid", paid);
        m.put("status", str(r.get("status"), "WAIT"));
        m.put("statusText", invoiceStatusText(str(r.get("status"), "WAIT")));
        m.put("invoiceNo", str(r.get("invoice_no"), ""));
        m.put("invoiceCode", str(r.get("invoice_code"), ""));
        m.put("invoiceDate", fmt(r.get("invoice_date")));
        m.put("invoiceKind", str(r.get("invoice_kind"), "电子"));
        m.put("provider", str(r.get("provider"), ""));
        m.put("pdfUrl", str(r.get("pdf_url"), ""));
        m.put("issuedBy", str(r.get("issued_by"), ""));
        m.put("issuedAt", fmt(r.get("issued_at")));
        m.put("redAt", fmt(r.get("red_at")));
        m.put("redBy", str(r.get("red_by"), ""));
        m.put("redReason", str(r.get("red_reason"), ""));
        m.put("redInvoiceNo", str(r.get("red_invoice_no"), ""));
        return m;
    }

    private static String invoiceStatusText(String s) {
        switch (s == null ? "" : s) {
            case "ISSUED": return "已开票";
            case "RED": return "已红冲";
            case "VOID": return "已作废";
            default: return "待开票";
        }
    }

    private BigDecimal dec(String sql, Object... args) {
        try {
            BigDecimal v = jdbc.queryForObject(sql, BigDecimal.class, args);
            return v == null ? BigDecimal.ZERO : v;
        } catch (Exception e) {
            return BigDecimal.ZERO;
        }
    }

    private int count(String sql) {
        try {
            Integer n = jdbc.queryForObject(sql, Integer.class);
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
}
