package com.hms.admin.controller;

import com.hms.common.core.R;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.PostConstruct;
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
 * 收费台（P0-2）：收 / 退 / 重打票据。
 *
 * <p>业务口径见 {@code docs/体检系统功能补全方案.md} 的 P0-2：
 * 收费写 {@code pe_payment}（正数），退费写 {@code pe_payment}（负数，refund_id 关联退费单），
 * 因此 {@code SUM(amount)} 天然就是净收款，{@code pe_exam_order.total_paid} 与
 * {@code exam_settlement.paid_amount} 都按净额回写，避免“收了又退”被算成两笔收入。</p>
 *
 * <p>退费三道闸：①已检项目不可退（{@code dept_result_record} 有该体检号该项目结果，
 * 或 {@code pe_order_item.exec_status='1'}）；②申请金额不得超过「已收 - 已退 - 审批中」；
 * ③必须审批通过才能执行退款，申请/审批/退款三步分别留痕。</p>
 *
 * <p>每笔收款与退款都挂到当班班次（{@code pe_cashier_shift}），收银员首次收款自动开班，
 * 关班由 {@link CashierShiftController} 完成，日结金额 = 班内流水，无需手工重算。</p>
 */
@RestController
@RequestMapping("/admin/v2/cashier")
@Tag(name = "收费台", description = "收费清单、单笔收费（多支付方式）、退费申请/审批/执行、票据重打数据")
public class CashierController {

    private static final Logger log = LoggerFactory.getLogger(CashierController.class);

    /** 支付渠道（收费台下拉与日结分组口径一致） */
    public static final List<String> CHANNELS = List.of("现金", "微信", "支付宝", "银行卡", "POS", "医保", "记账");

    private final JdbcTemplate jdbc;

    public CashierController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @PostConstruct
    public void bootstrap() {
        try {
            ClassPathResource res = new ClassPathResource("cashier-upgrade.sql");
            String text = new String(res.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            int ok = 0, total = 0;
            for (String st : text.split(";")) {
                String s = st.replaceAll("(?m)^\\s*--.*$", "").trim();
                if (s.isEmpty()) continue;
                total++;
                try { jdbc.execute(s); ok++; } catch (Exception e) { log.warn("[CASHIER-DDL] 跳过: {}", e.getMessage()); }
            }
            log.info("[CASHIER-DDL] 收费台表就绪，执行 {}/{} 条语句", ok, total);
        } catch (Exception e) {
            log.warn("[CASHIER-DDL] 自举失败（可手动执行 sql/cashier-shift-refund-invoice.sql）: {}", e.getMessage());
        }
        // pe_payment / pe_invoice_info 补字段：按库上实际列判断，幂等
        ensureColumn("pe_payment", "visit_no", "visit_no VARCHAR(64) NULL COMMENT '体检号（冗余，便于按体检号查流水）'");
        ensureColumn("pe_payment", "pay_channel", "pay_channel VARCHAR(32) NULL COMMENT '支付渠道：现金/微信/支付宝/银行卡/POS/医保/记账/退款'");
        ensureColumn("pe_payment", "trade_no", "trade_no VARCHAR(64) NULL COMMENT '第三方/票据流水号'");
        ensureColumn("pe_payment", "shift_id", "shift_id BIGINT NULL COMMENT '归属班次 pe_cashier_shift.id'");
        ensureColumn("pe_payment", "refund_id", "refund_id BIGINT NULL COMMENT '退款流水关联的退费单 pe_refund.id'");
        ensureColumn("pe_payment", "remark", "remark VARCHAR(255) NULL COMMENT '备注'");
        ensureColumn("pe_payment", "operator", "operator VARCHAR(64) NULL COMMENT '经办人（与 cashier 同口径）'");
        // pe_invoice_info 从「抬头信息」升级成发票台账：票号 / 状态 / 通道 / 红冲
        ensureColumn("pe_invoice_info", "status", "status VARCHAR(16) NOT NULL DEFAULT 'WAIT' COMMENT 'WAIT 待开票 / ISSUED 已开票 / RED 已红冲 / VOID 已作废'");
        ensureColumn("pe_invoice_info", "invoice_no", "invoice_no VARCHAR(64) NULL COMMENT '发票号码'");
        ensureColumn("pe_invoice_info", "invoice_code", "invoice_code VARCHAR(64) NULL COMMENT '发票代码 / 服务商标识'");
        ensureColumn("pe_invoice_info", "invoice_date", "invoice_date DATE NULL COMMENT '开票日期'");
        ensureColumn("pe_invoice_info", "invoice_kind", "invoice_kind VARCHAR(16) NULL COMMENT '电子 / 纸质'");
        ensureColumn("pe_invoice_info", "provider", "provider VARCHAR(32) NULL COMMENT '开票通道 LOCAL/MANUAL/NUONUO/AISINO/BAIWANG'");
        ensureColumn("pe_invoice_info", "pdf_url", "pdf_url VARCHAR(500) NULL COMMENT '电子发票 PDF 地址'");
        ensureColumn("pe_invoice_info", "issued_by", "issued_by VARCHAR(64) NULL COMMENT '开票人'");
        ensureColumn("pe_invoice_info", "issued_at", "issued_at DATETIME NULL COMMENT '开票时间'");
        ensureColumn("pe_invoice_info", "red_at", "red_at DATETIME NULL COMMENT '红冲时间'");
        ensureColumn("pe_invoice_info", "red_by", "red_by VARCHAR(64) NULL COMMENT '红冲人'");
        ensureColumn("pe_invoice_info", "red_reason", "red_reason VARCHAR(255) NULL COMMENT '红冲原因'");
        ensureColumn("pe_invoice_info", "red_invoice_no", "red_invoice_no VARCHAR(64) NULL COMMENT '红字发票号码'");
    }

    private void ensureColumn(String table, String col, String ddl) {
        try {
            Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.COLUMNS "
                    + "WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ? AND COLUMN_NAME = ?", Integer.class, table, col);
            if (n != null && n > 0) return;
            jdbc.execute("ALTER TABLE " + table + " ADD COLUMN " + ddl);
            log.info("[CASHIER-DDL] {}.{} 已补齐", table, col);
        } catch (Exception e) {
            log.warn("[CASHIER-DDL] {}.{} 跳过: {}", table, col, e.getMessage());
        }
    }

    // ==================== 收费清单 ====================

    /** 顶部 KPI：今日实收 / 退款 / 净收、待收费人数与金额、当班信息。 */
    @GetMapping("/summary")
    @Operation(summary = "收费台看板：今日收款、退款、渠道汇总、待收费")
    public R<Map<String, Object>> summary(@RequestParam(required = false) String cashier) {
        Map<String, Object> out = new LinkedHashMap<>();
        String today = new SimpleDateFormat("yyyy-MM-dd").format(new Date());
        BigDecimal income = dec("SELECT IFNULL(SUM(amount),0) FROM pe_payment "
                + "WHERE pay_time >= CURDATE() AND amount > 0 AND IFNULL(reverse_flag,0) = 0");
        BigDecimal refund = dec("SELECT IFNULL(SUM(-amount),0) FROM pe_payment "
                + "WHERE pay_time >= CURDATE() AND amount < 0 AND IFNULL(reverse_flag,0) = 0");
        int incomeCount = count("SELECT COUNT(*) FROM pe_payment "
                + "WHERE pay_time >= CURDATE() AND amount > 0 AND IFNULL(reverse_flag,0) = 0");
        int refundCount = count("SELECT COUNT(*) FROM pe_payment "
                + "WHERE pay_time >= CURDATE() AND amount < 0 AND IFNULL(reverse_flag,0) = 0");
        out.put("date", today);
        out.put("income", income);
        out.put("refund", refund);
        out.put("net", income.subtract(refund));
        out.put("incomeCount", incomeCount);
        out.put("refundCount", refundCount);

        List<Map<String, Object>> channels = new ArrayList<>();
        for (Map<String, Object> r : jdbc.queryForList(
                "SELECT IFNULL(NULLIF(pay_channel,''),'未标记') AS channel, SUM(amount) AS amount, COUNT(*) AS cnt "
                        + "FROM pe_payment WHERE pay_time >= CURDATE() AND IFNULL(reverse_flag,0) = 0 "
                        + "GROUP BY IFNULL(NULLIF(pay_channel,''),'未标记') ORDER BY amount DESC")) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("channel", str(r.get("channel"), "未标记"));
            m.put("amount", bd(r.get("amount")));
            m.put("count", intOf(r.get("cnt"), 0));
            channels.add(m);
        }
        out.put("channels", channels);

        Map<String, Object> unpaid = jdbc.queryForMap(
                "SELECT COUNT(*) AS cnt, IFNULL(SUM(remain),0) AS amount FROM ("
                        + " SELECT GREATEST(o.total_receivable - IFNULL(pm.paid,0), 0) AS remain"
                        + " FROM pe_exam_order o LEFT JOIN (SELECT order_id, SUM(amount) paid FROM pe_payment"
                        + " WHERE IFNULL(reverse_flag,0) = 0 GROUP BY order_id) pm ON pm.order_id = o.order_id"
                        + " WHERE o.total_receivable > 0) t WHERE t.remain > 0");
        out.put("unpaidCount", intOf(unpaid.get("cnt"), 0));
        out.put("unpaidAmount", bd(unpaid.get("amount")));

        List<Map<String, Object>> pending = jdbc.queryForList(
                "SELECT id, refund_no AS refundNo, visit_no AS visitNo, amount, status, apply_user AS applyUser, apply_at AS applyAt "
                        + "FROM pe_refund WHERE is_deleted = 0 AND status IN ('APPLY','APPROVED') ORDER BY id DESC LIMIT 5");
        out.put("pendingRefunds", pending);

        Map<String, Object> shift = null;
        try {
            List<Map<String, Object>> sh = has(cashier)
                    ? jdbc.queryForList("SELECT * FROM pe_cashier_shift WHERE status = 'OPEN' AND cashier = ? "
                            + "ORDER BY id DESC LIMIT 1", cashier.trim())
                    : jdbc.queryForList("SELECT * FROM pe_cashier_shift WHERE status = 'OPEN' ORDER BY id DESC LIMIT 1");
            if (!sh.isEmpty()) shift = shiftVO(sh.get(0));
        } catch (Exception e) {
            log.warn("[CASHIER] 查询当班失败: {}", e.getMessage());
        }
        out.put("shift", shift);
        out.put("channelsAll", CHANNELS);
        return R.ok(out);
    }

    /**
     * 收费清单：按订单维度列出应收 / 已收 / 待收。
     *
     * @param payStatus UNPAID 未收 / PART 部分收 / PAID 已收满 / 空=全部
     */
    @GetMapping("/list")
    @Operation(summary = "收费清单（分页）")
    public R<Map<String, Object>> list(@RequestParam(required = false) String keyword,
                                       @RequestParam(required = false) String payStatus,
                                       @RequestParam(required = false) String dateFrom,
                                       @RequestParam(required = false) String dateTo,
                                       @RequestParam(defaultValue = "1") Integer pageNum,
                                       @RequestParam(defaultValue = "20") Integer pageSize) {
        int page = Math.max(pageNum == null ? 1 : pageNum, 1);
        int size = Math.min(Math.max(pageSize == null ? 20 : pageSize, 1), 200);
        StringBuilder where = new StringBuilder(" WHERE o.total_receivable > 0 ");
        List<Object> args = new ArrayList<>();
        if (has(keyword)) {
            where.append(" AND (o.pe_no LIKE ? OR p.name LIKE ? OR p.phone LIKE ?) ");
            String k = "%" + keyword.trim() + "%";
            args.add(k);
            args.add(k);
            args.add(k);
        }
        if (has(dateFrom)) { where.append(" AND o.register_time >= ? "); args.add(dateFrom.trim() + " 00:00:00"); }
        if (has(dateTo)) { where.append(" AND o.register_time <= ? "); args.add(dateTo.trim() + " 23:59:59"); }

        String from = " FROM pe_exam_order o"
                + " LEFT JOIN pe_person p ON p.person_id = o.person_id"
                + " LEFT JOIN (SELECT order_id, SUM(amount) paid, MAX(pay_time) last_pay FROM pe_payment"
                + "            WHERE IFNULL(reverse_flag,0) = 0 GROUP BY order_id) pm ON pm.order_id = o.order_id";

        String ps = has(payStatus) ? payStatus.trim().toUpperCase() : "";
        String outerWhere;
        if ("UNPAID".equals(ps)) outerWhere = " WHERE t.remain >= t.total_receivable - 0.001 AND IFNULL(t.paid,0) = 0 ";
        else if ("PART".equals(ps)) outerWhere = " WHERE IFNULL(t.paid,0) > 0 AND t.remain > 0.001 ";
        else if ("PAID".equals(ps)) outerWhere = " WHERE t.remain <= 0.001 ";
        else outerWhere = " ";

        String inner = "SELECT o.order_id, o.pe_no, o.person_id, o.package_name, o.total_origin, o.total_discount,"
                + " o.total_receivable, IFNULL(pm.paid,0) AS paid, pm.last_pay, o.register_time, o.operator,"
                + " p.name, IFNULL(NULLIF(p.sex_name,''), p.sex_flag) AS sex, p.age, p.work_unit, p.phone,"
                + " IFNULL(NULLIF(p.unit_package_name,''), o.package_name) AS pkg_name,"
                + " GREATEST(o.total_receivable - IFNULL(pm.paid,0), 0) AS remain"
                + from + where;

        int total = 0;
        try {
            Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM (" + inner + ") t" + outerWhere, Integer.class, args.toArray());
            total = n == null ? 0 : n;
        } catch (Exception e) {
            log.warn("[CASHIER] 统计收费清单失败: {}", e.getMessage());
        }
        List<Map<String, Object>> list = new ArrayList<>();
        try {
            List<Object> pageArgs = new ArrayList<>(args);
            pageArgs.add(size);
            pageArgs.add((page - 1) * size);
            String sql = "SELECT * FROM (" + inner + ") t" + outerWhere + " ORDER BY t.register_time DESC, t.order_id DESC LIMIT ? OFFSET ?";
            for (Map<String, Object> r : jdbc.queryForList(sql, pageArgs.toArray())) {
                list.add(rowVO(r));
            }
        } catch (Exception e) {
            log.warn("[CASHIER] 查询收费清单失败: {}", e.getMessage());
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("list", list);
        out.put("total", total);
        out.put("pageNum", page);
        out.put("pageSize", size);
        return R.ok(out);
    }

    /** 单个体检号的收款面板：订单、受检者、可退项目、收款流水。 */
    @GetMapping("/order")
    @Operation(summary = "收费面板：应收/已收/待收 + 项目 + 流水")
    public R<Map<String, Object>> order(@RequestParam String no) {
        String visitNo = no == null ? "" : no.trim();
        if (visitNo.isEmpty()) return R.fail("40000", "缺少体检号");
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT o.*, p.name, IFNULL(NULLIF(p.sex_name,''), p.sex_flag) AS sex, p.age, p.work_unit, p.phone,"
                        + " IFNULL(NULLIF(p.unit_package_name,''), o.package_name) AS pkg_name"
                        + " FROM pe_exam_order o LEFT JOIN pe_person p ON p.person_id = o.person_id"
                        + " WHERE o.pe_no = ? ORDER BY o.register_time DESC, o.order_id DESC LIMIT 1", visitNo);
        if (rows.isEmpty()) return R.fail("40400", "未找到体检号：" + visitNo);
        Map<String, Object> o = rows.get(0);
        long orderId = longOf(o.get("order_id"));
        BigDecimal receivable = bd(o.get("total_receivable"));
        BigDecimal paid = dec("SELECT IFNULL(SUM(amount),0) FROM pe_payment WHERE order_id = ? AND IFNULL(reverse_flag,0) = 0", orderId);
        BigDecimal refunded = dec("SELECT IFNULL(SUM(amount),0) FROM pe_refund WHERE order_id = ? AND is_deleted = 0 AND status = 'DONE'", orderId);
        BigDecimal frozen = dec("SELECT IFNULL(SUM(amount),0) FROM pe_refund WHERE order_id = ? AND is_deleted = 0 "
                + "AND status IN ('APPLY','APPROVED')", orderId);

        Map<String, Object> head = new LinkedHashMap<>();
        head.put("orderId", orderId);
        head.put("no", visitNo);
        head.put("name", str(o.get("name"), ""));
        head.put("sex", str(o.get("sex"), ""));
        head.put("age", o.get("age") == null ? "" : String.valueOf(o.get("age")));
        head.put("unit", str(o.get("work_unit"), ""));
        head.put("pkgName", str(o.get("pkg_name"), ""));
        head.put("origin", bd(o.get("total_origin")));
        head.put("discount", bd(o.get("total_discount")));
        head.put("receivable", receivable);
        head.put("paid", paid);
        head.put("remain", receivable.subtract(paid).max(BigDecimal.ZERO));
        head.put("refunded", refunded);
        head.put("frozen", frozen);
        head.put("refundable", paid.subtract(refunded).subtract(frozen).max(BigDecimal.ZERO));
        head.put("registerTime", fmt(o.get("register_time")));
        head.put("operator", str(o.get("operator"), ""));

        List<Map<String, Object>> items = new ArrayList<>();
        try {
            for (Map<String, Object> r : jdbc.queryForList(
                    "SELECT oi.item_id, oi.item_type, oi.source_id, oi.name_snapshot, oi.dept_name_snapshot,"
                            + " oi.qty, oi.origin_price, oi.final_price, oi.exec_status, oi.pay_status,"
                            + " (SELECT COUNT(*) FROM dept_result_record d WHERE d.visit_no = ? AND d.item_name = oi.name_snapshot) AS res_cnt"
                            + " FROM pe_order_item oi WHERE oi.order_id = ? AND IFNULL(oi.discard_flag,0) = 0"
                            + " ORDER BY oi.sort_no, oi.item_id", visitNo, orderId)) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("itemId", longOf(r.get("item_id")));
                m.put("itemType", str(r.get("item_type"), ""));
                m.put("code", str(r.get("source_id"), ""));
                m.put("itemName", str(r.get("name_snapshot"), ""));
                m.put("deptName", str(r.get("dept_name_snapshot"), ""));
                m.put("qty", intOf(r.get("qty"), 1));
                m.put("price", bd(r.get("final_price")));
                m.put("amount", bd(r.get("final_price")).multiply(new BigDecimal(intOf(r.get("qty"), 1))));
                boolean examined = intOf(r.get("res_cnt"), 0) > 0 || "1".equals(str(r.get("exec_status"), ""));
                m.put("examined", examined);
                m.put("examinedText", examined ? "已检" : "未检");
                items.add(m);
            }
        } catch (Exception e) {
            log.warn("[CASHIER] 查询项目失败: {}", e.getMessage());
        }

        List<Map<String, Object>> payments = new ArrayList<>();
        try {
            for (Map<String, Object> r : jdbc.queryForList(
                    "SELECT pay_id, pay_type, IFNULL(pay_channel,'') AS channel, amount, IFNULL(trade_no,'') AS trade_no,"
                            + " cashier, pay_time, IFNULL(refund_id,0) AS refund_id, IFNULL(remark,'') AS remark"
                            + " FROM pe_payment WHERE order_id = ? ORDER BY pay_time DESC, pay_id DESC", orderId)) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("payId", longOf(r.get("pay_id")));
                BigDecimal amt = bd(r.get("amount"));
                m.put("amount", amt);
                m.put("isRefund", amt.compareTo(BigDecimal.ZERO) < 0);
                m.put("channel", str(r.get("channel"), str(r.get("pay_type"), "")));
                m.put("tradeNo", str(r.get("trade_no"), ""));
                m.put("cashier", str(r.get("cashier"), ""));
                m.put("payTime", fmt(r.get("pay_time")));
                m.put("refundId", longOf(r.get("refund_id")));
                m.put("remark", str(r.get("remark"), ""));
                payments.add(m);
            }
        } catch (Exception e) {
            log.warn("[CASHIER] 查询收款流水失败: {}", e.getMessage());
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("order", head);
        out.put("items", items);
        out.put("payments", payments);
        out.put("channels", CHANNELS);
        return R.ok(out);
    }

    // ==================== 收费 ====================

    /**
     * 收费：支持一次多支付方式（如现金 200 + 微信 174），每条流水各记一行。
     *
     * <p>body：{@code no} 体检号，{@code payments:[{channel, amount, tradeNo}]}，
     * 未传 payments 时按 {@code channel}/{@code amount} 单笔收。</p>
     */
    @PostMapping("/pay")
    @Transactional(rollbackFor = Exception.class,
            isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    @Operation(summary = "收费（支持多支付方式）")
    public R<Map<String, Object>> pay(@RequestBody Map<String, Object> body) {
        String visitNo = str(body.get("no"), "").trim();
        if (visitNo.isEmpty()) return R.fail("40000", "缺少体检号");
        String operator = str(body.get("operator"), "收费员");
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT order_id, total_receivable FROM pe_exam_order WHERE pe_no = ? "
                        + "ORDER BY register_time DESC, order_id DESC LIMIT 1", visitNo);
        if (rows.isEmpty()) return R.fail("40400", "未找到体检号对应订单：" + visitNo);
        long orderId = longOf(rows.get(0).get("order_id"));
        BigDecimal receivable = bd(rows.get(0).get("total_receivable"));
        // S2-P1-3 并发幂等：先对订单行加行锁（事务内），让同一订单的「已收/待收」计算串行化，
        // 双击提交时第二个请求会等第一个提交后再算，remain 已为 0 → 直接被「已收满」拦住，不会重复收。
        try {
            jdbc.queryForObject("SELECT order_id FROM pe_exam_order WHERE order_id = ? FOR UPDATE", Long.class, orderId);
        } catch (Exception e) {
            log.warn("[CASHIER] 订单行锁获取失败（继续按非锁方式处理）orderId={}: {}", orderId, e.getMessage());
        }
        BigDecimal paid = dec("SELECT IFNULL(SUM(amount),0) FROM pe_payment WHERE order_id = ? AND IFNULL(reverse_flag,0) = 0", orderId);
        BigDecimal remain = receivable.subtract(paid).max(BigDecimal.ZERO);
        if (remain.compareTo(new BigDecimal("0.01")) < 0) return R.fail("40900", "该体检号已收满（应收 " + receivable + "，已收 " + paid + "），无需再收费");

        List<Map<String, Object>> pays = new ArrayList<>();
        Object raw = body.get("payments");
        if (raw instanceof List<?> ls) {
            for (Object it : ls) {
                if (!(it instanceof Map<?, ?>)) continue;
                @SuppressWarnings("unchecked") Map<String, Object> m = (Map<String, Object>) it;
                pays.add(m);
            }
        }
        if (pays.isEmpty()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("channel", body.get("channel"));
            m.put("amount", body.get("amount"));
            m.put("tradeNo", body.get("tradeNo"));
            pays.add(m);
        }
        // 先校验，再落库：金额合计不能超待收，单笔必须为正
        BigDecimal total = BigDecimal.ZERO;
        for (Map<String, Object> p : pays) {
            BigDecimal amt = money(p.get("amount"));
            if (amt.compareTo(BigDecimal.ZERO) <= 0) return R.fail("40000", "收款金额必须大于 0");
            total = total.add(amt);
        }
        if (total.compareTo(remain.add(new BigDecimal("0.01"))) > 0) {
            return R.fail("40000", "本次收款 " + total + " 超过待收金额 " + remain);
        }

        long shiftId = currentShiftId(operator);
        List<Map<String, Object>> done = new ArrayList<>();
        for (Map<String, Object> p : pays) {
            BigDecimal amt = money(p.get("amount"));
            String channel = str(p.get("channel"), "现金");
            String tradeNo = str(p.get("tradeNo"), "");
            jdbc.update("INSERT INTO pe_payment (order_id, visit_no, pay_type, pay_channel, amount, trade_no, cashier, shift_id, remark, reverse_flag)"
                            + " VALUES (?,?,?,?,?,?,?,?,?,0)",
                    orderId, visitNo, legacyPayType(channel), channel, amt, tradeNo.isEmpty() ? null : tradeNo,
                    operator, shiftId, str(body.get("remark"), null));
            Long payId = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("payId", payId);
            m.put("channel", channel);
            m.put("amount", amt);
            done.add(m);
        }
        BigDecimal net = refreshPaid(orderId, visitNo);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("no", visitNo);
        out.put("paid", total);
        out.put("totalPaid", net);
        out.put("remain", receivable.subtract(net).max(BigDecimal.ZERO));
        out.put("shiftId", shiftId);
        out.put("payments", done);
        out.put("receiptNo", "SK" + new SimpleDateFormat("yyyyMMddHHmmss").format(new Date()) + "-" + orderId);
        return R.ok(out);
    }

    /** 票据重打数据：按流水号或体检号取最近一笔收款。 */
    @GetMapping("/receipt")
    @Operation(summary = "票据重打数据")
    public R<Map<String, Object>> receipt(@RequestParam(required = false) Long payId,
                                          @RequestParam(required = false) String no) {
        List<Map<String, Object>> rows;
        if (payId != null) {
            rows = jdbc.queryForList("SELECT * FROM pe_payment WHERE pay_id = ?", payId);
        } else if (has(no)) {
            rows = jdbc.queryForList("SELECT * FROM pe_payment WHERE visit_no = ? AND amount > 0 "
                    + "ORDER BY pay_time DESC, pay_id DESC LIMIT 1", no.trim());
        } else {
            return R.fail("40000", "请传 payId 或体检号");
        }
        if (rows.isEmpty()) return R.fail("40400", "未找到收款流水");
        Map<String, Object> r = rows.get(0);
        long orderId = longOf(r.get("order_id"));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("payId", longOf(r.get("pay_id")));
        out.put("channel", str(r.get("pay_channel"), str(r.get("pay_type"), "")));
        out.put("amount", bd(r.get("amount")));
        out.put("cashier", str(r.get("cashier"), ""));
        out.put("payTime", fmt(r.get("pay_time")));
        out.put("tradeNo", str(r.get("trade_no"), ""));
        out.put("orderId", orderId);
        try {
            Map<String, Object> o = jdbc.queryForMap(
                    "SELECT o.pe_no, o.total_origin, o.total_discount, o.total_receivable, o.package_name,"
                            + " p.name, IFNULL(NULLIF(p.unit_package_name,''), o.package_name) AS pkg_name, p.work_unit"
                            + " FROM pe_exam_order o LEFT JOIN pe_person p ON p.person_id = o.person_id WHERE o.order_id = ?", orderId);
            out.put("no", str(o.get("pe_no"), ""));
            out.put("name", str(o.get("name"), ""));
            out.put("unit", str(o.get("work_unit"), ""));
            out.put("pkgName", str(o.get("pkg_name"), ""));
            out.put("origin", bd(o.get("total_origin")));
            out.put("discount", bd(o.get("total_discount")));
            out.put("receivable", bd(o.get("total_receivable")));
            out.put("totalPaid", dec("SELECT IFNULL(SUM(amount),0) FROM pe_payment WHERE order_id = ? AND IFNULL(reverse_flag,0) = 0", orderId));
        } catch (Exception e) {
            log.warn("[CASHIER] 票据订单信息缺失: {}", e.getMessage());
        }
        return R.ok(out);
    }

    // ==================== 退费 ====================

    /** 退费申请：校验已检项目不可退、金额不超可退余额，状态 APPLY。 */
    @PostMapping("/refund/apply")
    @Transactional(rollbackFor = Exception.class)
    @Operation(summary = "退费申请")
    public R<Map<String, Object>> refundApply(@RequestBody Map<String, Object> body) {
        String visitNo = str(body.get("no"), "").trim();
        if (visitNo.isEmpty()) return R.fail("40000", "缺少体检号");
        String operator = str(body.get("operator"), "收费员");
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT order_id, total_receivable FROM pe_exam_order WHERE pe_no = ? "
                        + "ORDER BY register_time DESC, order_id DESC LIMIT 1", visitNo);
        if (rows.isEmpty()) return R.fail("40400", "未找到体检号对应订单：" + visitNo);
        long orderId = longOf(rows.get(0).get("order_id"));
        BigDecimal paid = dec("SELECT IFNULL(SUM(amount),0) FROM pe_payment WHERE order_id = ? AND IFNULL(reverse_flag,0) = 0", orderId);
        BigDecimal refunded = dec("SELECT IFNULL(SUM(amount),0) FROM pe_refund WHERE order_id = ? AND is_deleted = 0 AND status = 'DONE'", orderId);
        BigDecimal frozen = dec("SELECT IFNULL(SUM(amount),0) FROM pe_refund WHERE order_id = ? AND is_deleted = 0 "
                + "AND status IN ('APPLY','APPROVED')", orderId);
        BigDecimal available = paid.subtract(refunded).subtract(frozen).max(BigDecimal.ZERO);
        if (available.compareTo(new BigDecimal("0.01")) < 0) {
            return R.fail("40900", "该体检号可退金额为 0（已收 " + paid + "，已退 " + refunded + "，审批中 " + frozen + "）");
        }
        String type = str(body.get("refundType"), "PART").toUpperCase();
        BigDecimal amount = money(body.get("amount"));
        if ("ALL".equals(type)) amount = available;
        if (amount.compareTo(BigDecimal.ZERO) <= 0) return R.fail("40000", "退费金额必须大于 0");
        if (amount.compareTo(available) > 0) return R.fail("40000", "退费金额 " + amount + " 超过可退金额 " + available);

        String itemCodes = str(body.get("itemCodes"), "");
        if ("ITEM".equals(type) && itemCodes.isEmpty()) return R.fail("40000", "按项目退费必须选择退费项目");

        // 已检项目不可退：逐项校验（前端传「编码:名称」，只按名称判已检）
        List<String> examined = new ArrayList<>();
        if (!itemCodes.isEmpty()) {
            for (String one : itemCodes.split(",")) {
                String name = one.contains(":") ? one.substring(one.indexOf(':') + 1) : one;
                name = name.trim();
                if (name.isEmpty()) continue;
                Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM dept_result_record WHERE visit_no = ? AND item_name = ?",
                        Integer.class, visitNo, name);
                if (n != null && n > 0) examined.add(name);
            }
        }
        if (!examined.isEmpty()) {
            return R.fail("40900", "已检项目不可退：" + String.join("、", examined) + "（已有检查结果）");
        }

        String reason = str(body.get("reason"), "");
        String placeholder = "TMP" + System.currentTimeMillis() + (int) (Math.random() * 900 + 100);
        jdbc.update("INSERT INTO pe_refund (refund_no, visit_no, order_id, amount, refund_type, reason, item_codes, status,"
                        + " apply_user, apply_at, institution_id) VALUES (?,?,?,?,?,?,?,'APPLY',?,NOW(),1)",
                placeholder, visitNo, orderId, amount, type, reason.isEmpty() ? null : reason,
                itemCodes.isEmpty() ? null : itemCodes, operator);
        Long id = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
        String no = "RF" + new SimpleDateFormat("yyyyMMdd").format(new Date()) + String.format("%05d", id == null ? 0 : id);
        jdbc.update("UPDATE pe_refund SET refund_no = ? WHERE id = ?", no, id);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", id);
        out.put("refundNo", no);
        out.put("amount", amount);
        out.put("status", "APPLY");
        out.put("message", "退费申请已提交，审批通过后才能退款");
        return R.ok(out);
    }

    /** 退费审批：pass=true 通过（APPROVED，等退款），false 驳回（REJECTED）。 */
    @PostMapping("/refund/approve")
    @Transactional(rollbackFor = Exception.class)
    @Operation(summary = "退费审批")
    public R<Boolean> refundApprove(@RequestBody Map<String, Object> body) {
        Long id = longOf(body.get("id"));
        if (id == null) return R.fail("40000", "缺少退费单ID");
        String status = refundStatus(id);
        if (status == null) return R.fail("40400", "退费单不存在");
        if (!"APPLY".equals(status)) return R.fail("40900", "当前状态为「" + refundStatusText(status) + "」，不能再审批");
        boolean pass = !"false".equals(String.valueOf(body.get("pass")));
        String approver = str(body.get("operator"), "审批人");
        String opinion = str(body.get("opinion"), "");
        // S2-P1-3 幂等：带 status='APPLY' 条件的 CAS 更新，两个人同时点审批只有一个生效
        int hit = jdbc.update("UPDATE pe_refund SET status = ?, approver = ?, approve_at = NOW(), approve_opinion = ? "
                        + "WHERE id = ? AND status = 'APPLY' AND is_deleted = 0",
                pass ? "APPROVED" : "REJECTED", approver, opinion.isEmpty() ? null : opinion, id);
        if (hit == 0) {
            return R.fail("40900", "该退费单已被处理（可能重复提交），请刷新后查看最新状态");
        }
        return R.ok(true);
    }

    /** 执行退费：必须已审批通过；写负数流水、回写订单已收、退款单转 DONE。 */
    @PostMapping("/refund/execute")
    @Transactional(rollbackFor = Exception.class)
    @Operation(summary = "执行退款")
    public R<Map<String, Object>> refundExecute(@RequestBody Map<String, Object> body) {
        Long id = longOf(body.get("id"));
        if (id == null) return R.fail("40000", "缺少退费单ID");
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT * FROM pe_refund WHERE id = ? AND is_deleted = 0", id);
        if (rows.isEmpty()) return R.fail("40400", "退费单不存在");
        Map<String, Object> r = rows.get(0);
        String status = str(r.get("status"), "");
        if ("DONE".equals(status)) return R.fail("40900", "该退费单已退款完成，不要重复退");
        if (!"APPROVED".equals(status)) return R.fail("40900", "退费单状态为「" + refundStatusText(status) + "」，须审批通过后才能退款");
        long orderId = longOf(r.get("order_id"));
        String visitNo = str(r.get("visit_no"), "");
        BigDecimal amount = bd(r.get("amount"));
        String operator = str(body.get("operator"), "收费员");
        String channel = str(body.get("channel"), "退款");
        long shiftId = currentShiftId(operator);
        // S2-P1-3 幂等：先把它理解为「抢锁」——只有把 APPROVED 改成 DONE 的那个请求拿到 1 行，
        // 并发双击时其余请求 update 影响 0 行，直接返回「已处理」，不会重复写负数流水。
        int claimed = jdbc.update("UPDATE pe_refund SET status = 'DONE', done_at = NOW() "
                + "WHERE id = ? AND status = 'APPROVED' AND is_deleted = 0", id);
        if (claimed == 0) {
            return R.fail("40900", "该退费单已被处理（可能重复提交），请刷新后查看最新状态");
        }
        jdbc.update("INSERT INTO pe_payment (order_id, visit_no, pay_type, pay_channel, amount, trade_no, cashier, shift_id, refund_id, remark, reverse_flag)"
                        + " VALUES (?,?,?,?,?,?,?,?,?,?,0)",
                orderId, visitNo, legacyPayType(channel), channel.isEmpty() ? "退款" : channel,
                amount.negate(), str(body.get("tradeNo"), null), operator, shiftId, id,
                "退费 " + str(r.get("refund_no"), ""));
        revokeItemPay(visitNo, str(r.get("item_codes"), ""));
        BigDecimal net = refreshPaid(orderId, visitNo);
        jdbc.update("UPDATE pe_refund SET channel = ?, trade_no = ?, payer_name = ?,"
                        + " cashier = ?, shift_id = ? WHERE id = ?",
                channel, str(body.get("tradeNo"), null), str(body.get("payerName"), null), operator, shiftId, id);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", id);
        out.put("refundNo", str(r.get("refund_no"), ""));
        out.put("refunded", amount);
        out.put("totalPaid", net);
        out.put("shiftId", shiftId);
        return R.ok(out);
    }

    @GetMapping("/refund/list")
    @Operation(summary = "退费单列表（分页）")
    public R<Map<String, Object>> refundList(@RequestParam(required = false) String keyword,
                                             @RequestParam(required = false) String status,
                                             @RequestParam(defaultValue = "1") Integer pageNum,
                                             @RequestParam(defaultValue = "20") Integer pageSize) {
        int page = Math.max(pageNum == null ? 1 : pageNum, 1);
        int size = Math.min(Math.max(pageSize == null ? 20 : pageSize, 1), 200);
        StringBuilder where = new StringBuilder(" WHERE r.is_deleted = 0 ");
        List<Object> args = new ArrayList<>();
        if (has(keyword)) {
            where.append(" AND (r.visit_no LIKE ? OR r.refund_no LIKE ? OR p.name LIKE ?) ");
            String k = "%" + keyword.trim() + "%";
            args.add(k); args.add(k); args.add(k);
        }
        if (has(status)) { where.append(" AND r.status = ? "); args.add(status.trim().toUpperCase()); }
        String from = " FROM pe_refund r LEFT JOIN pe_person p ON p.pe_no = r.visit_no";
        int total = 0;
        try {
            Integer n = jdbc.queryForObject("SELECT COUNT(*)" + from + where, Integer.class, args.toArray());
            total = n == null ? 0 : n;
        } catch (Exception e) {
            log.warn("[CASHIER] 统计退费单失败: {}", e.getMessage());
        }
        List<Map<String, Object>> list = new ArrayList<>();
        try {
            List<Object> pageArgs = new ArrayList<>(args);
            pageArgs.add(size);
            pageArgs.add((page - 1) * size);
            for (Map<String, Object> r : jdbc.queryForList(
                    "SELECT r.*, p.name FROM pe_refund r LEFT JOIN pe_person p ON p.pe_no = r.visit_no" + where
                            + " ORDER BY r.id DESC LIMIT ? OFFSET ?", pageArgs.toArray())) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", longOf(r.get("id")));
                m.put("refundNo", str(r.get("refund_no"), ""));
                m.put("visitNo", str(r.get("visit_no"), ""));
                m.put("name", str(r.get("name"), ""));
                m.put("amount", bd(r.get("amount")));
                m.put("refundType", str(r.get("refund_type"), "PART"));
                m.put("typeText", refundTypeText(str(r.get("refund_type"), "PART")));
                m.put("reason", str(r.get("reason"), ""));
                m.put("itemCodes", str(r.get("item_codes"), ""));
                m.put("status", str(r.get("status"), "APPLY"));
                m.put("statusText", refundStatusText(str(r.get("status"), "APPLY")));
                m.put("applyUser", str(r.get("apply_user"), ""));
                m.put("applyAt", fmt(r.get("apply_at")));
                m.put("approver", str(r.get("approver"), ""));
                m.put("approveAt", fmt(r.get("approve_at")));
                m.put("approveOpinion", str(r.get("approve_opinion"), ""));
                m.put("channel", str(r.get("channel"), ""));
                m.put("cashier", str(r.get("cashier"), ""));
                m.put("doneAt", fmt(r.get("done_at")));
                list.add(m);
            }
        } catch (Exception e) {
            log.warn("[CASHIER] 查询退费单失败: {}", e.getMessage());
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("list", list);
        out.put("total", total);
        out.put("pageNum", page);
        out.put("pageSize", size);
        return R.ok(out);
    }

    // ==================== 内部方法 ====================

    /** 回写订单已收 + 结算单已收（都取净额 SUM(amount)，退款自动相抵）。 */
    BigDecimal refreshPaid(long orderId, String visitNo) {
        BigDecimal net = dec("SELECT IFNULL(SUM(amount),0) FROM pe_payment WHERE order_id = ? AND IFNULL(reverse_flag,0) = 0", orderId);
        jdbc.update("UPDATE pe_exam_order SET total_paid = ? WHERE order_id = ?", net, orderId);
        if (has(visitNo)) {
            String method = "";
            try {
                method = str(jdbc.queryForObject("SELECT pay_channel FROM pe_payment WHERE order_id = ? AND amount > 0 "
                        + "ORDER BY pay_time DESC, pay_id DESC LIMIT 1", String.class, orderId), "");
            } catch (Exception ignored) { }
            jdbc.update("UPDATE exam_settlement SET paid_amount = ?, pay_method = ?, updated_at = NOW() "
                    + "WHERE visit_no = ? AND IFNULL(is_deleted,0) = 0", net, method.isEmpty() ? null : method, visitNo);
        }
        return net;
    }

    /** 退费项目把订单项目标记为退款状态（pay_status='9'），不影响已出结果的历史数据。 */
    private void revokeItemPay(String visitNo, String itemCodes) {
        if (!has(itemCodes)) return;
        try {
            for (String one : itemCodes.split(",")) {
                String name = one.contains(":") ? one.substring(one.indexOf(':') + 1) : one;
                name = name.trim();
                if (name.isEmpty()) continue;
                jdbc.update("UPDATE pe_order_item SET pay_status = '9' WHERE order_id IN "
                        + "(SELECT order_id FROM pe_exam_order WHERE pe_no = ?) AND name_snapshot = ? "
                        + "AND IFNULL(pay_status,'0') <> '9'", visitNo, name);
            }
        } catch (Exception e) {
            log.warn("[CASHIER] 回写退款项目状态失败: {}", e.getMessage());
        }
    }

    /** 当前班次：收银员没有进行中的班就自动开一个，保证每笔流水都能归班。 */
    long currentShiftId(String cashier) {
        String who = has(cashier) ? cashier.trim() : "收费员";
        try {
            List<Map<String, Object>> open = jdbc.queryForList(
                    "SELECT id FROM pe_cashier_shift WHERE status = 'OPEN' AND cashier = ? ORDER BY id DESC LIMIT 1", who);
            if (!open.isEmpty()) return longOf(open.get(0).get("id"));
            String day = new SimpleDateFormat("yyyyMMdd").format(new Date());
            int seq = count("SELECT COUNT(*) FROM pe_cashier_shift WHERE shift_no LIKE 'S" + day + "-%'") + 1;
            String shiftNo = "S" + day + "-" + String.format("%03d", seq);
            jdbc.update("INSERT INTO pe_cashier_shift (shift_no, cashier, start_at, status, opening_cash, institution_id)"
                    + " VALUES (?,?,NOW(),'OPEN',0,1)", shiftNo, who);
            Long id = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
            log.info("[CASHIER] 自动开班 {} 收银员 {}", shiftNo, who);
            return id == null ? 0L : id;
        } catch (Exception e) {
            log.warn("[CASHIER] 取班次失败: {}", e.getMessage());
            return 0L;
        }
    }

    private Map<String, Object> shiftVO(Map<String, Object> r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", longOf(r.get("id")));
        m.put("shiftNo", str(r.get("shift_no"), ""));
        m.put("cashier", str(r.get("cashier"), ""));
        m.put("startAt", fmt(r.get("start_at")));
        m.put("status", str(r.get("status"), "OPEN"));
        m.put("openingCash", bd(r.get("opening_cash")));
        m.put("cashIn", bd(r.get("cash_in")));
        m.put("cashOut", bd(r.get("cash_out")));
        return m;
    }

    private String refundStatus(Long id) {
        try {
            return jdbc.queryForObject("SELECT status FROM pe_refund WHERE id = ? AND is_deleted = 0", String.class, id);
        } catch (Exception e) {
            return null;
        }
    }

    private Map<String, Object> rowVO(Map<String, Object> r) {
        BigDecimal receivable = bd(r.get("total_receivable"));
        BigDecimal paid = bd(r.get("paid"));
        BigDecimal remain = receivable.subtract(paid).max(BigDecimal.ZERO);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("orderId", longOf(r.get("order_id")));
        m.put("no", str(r.get("pe_no"), ""));
        m.put("name", str(r.get("name"), ""));
        m.put("sex", str(r.get("sex"), ""));
        m.put("age", r.get("age") == null ? "" : String.valueOf(r.get("age")));
        m.put("unit", str(r.get("work_unit"), ""));
        m.put("phone", str(r.get("phone"), ""));
        m.put("pkgName", str(r.get("pkg_name"), ""));
        m.put("origin", bd(r.get("total_origin")));
        m.put("discount", bd(r.get("total_discount")));
        m.put("receivable", receivable);
        m.put("paid", paid);
        m.put("remain", remain);
        m.put("registerTime", fmt(r.get("register_time")));
        m.put("lastPay", fmt(r.get("last_pay")));
        m.put("operator", str(r.get("operator"), ""));
        String payStatus = remain.compareTo(new BigDecimal("0.01")) <= 0 ? "PAID" : (paid.compareTo(BigDecimal.ZERO) > 0 ? "PART" : "UNPAID");
        m.put("payStatus", payStatus);
        m.put("payStatusText", "PAID".equals(payStatus) ? "已收满" : ("PART".equals(payStatus) ? "部分收" : "未收费"));
        return m;
    }

    /** 旧字段 pay_type 只有 2 位，继续写一个兼容值，新渠道统一落在 pay_channel。 */
    private static String legacyPayType(String channel) {
        if (channel == null) return "1";
        switch (channel) {
            case "现金": return "1";
            case "银行卡": return "2";
            case "POS": return "3";
            case "微信": return "4";
            case "支付宝": return "5";
            case "医保": return "6";
            case "记账": return "7";
            default: return "9";
        }
    }

    private static String refundTypeText(String t) {
        switch (t == null ? "" : t) {
            case "ALL": return "全额退";
            case "ITEM": return "按项目退";
            default: return "部分退";
        }
    }

    private static String refundStatusText(String s) {
        switch (s == null ? "" : s) {
            case "APPLY": return "待审批";
            case "APPROVED": return "已批准待退款";
            case "REJECTED": return "已驳回";
            case "DONE": return "已退款";
            default: return s;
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
        try {
            return new BigDecimal(String.valueOf(v).trim());
        } catch (Exception e) {
            return BigDecimal.ZERO;
        }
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
