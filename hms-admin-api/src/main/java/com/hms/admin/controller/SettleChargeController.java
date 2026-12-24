package com.hms.admin.controller;

import com.hms.common.core.BizCode;
import com.hms.common.core.R;
import com.hms.service.v2.SysParamService;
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
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.*;

/**
 * 结算与收费模式（系统参数 settle.charge.mode）。
 *
 * <p>BOTH 结算+收费：现场登记「收费与打印」界面显示收费方式，点收费同时写
 * exam_settlement（结算表）与 pe_payment（收费表）。
 * SEPARATE 结算收费分开：该界面只做结算与开票（exam_settlement + pe_invoice_info），
 * 收费由收费台单独调 {@code /pay} 写 pe_payment。</p>
 *
 * <p>启动时幂等执行 settle-upgrade.sql（建 pe_invoice_info）。</p>
 */
@RestController
@RequestMapping("/admin/v2/settle-charge")
@Tag(name = "结算与收费", description = "结算收费模式参数、开票信息、单独收费")
public class SettleChargeController {

    private static final Logger log = LoggerFactory.getLogger(SettleChargeController.class);

    private final JdbcTemplate jdbc;
    private final SysParamService paramService;
    /** exam_settlement.id 非自增，统一由这里发号（与合同结算同口径：时间戳起步递增）。 */
    private final java.util.concurrent.atomic.AtomicLong idSeq =
            new java.util.concurrent.atomic.AtomicLong(System.currentTimeMillis() + 1_000_000L);

    public SettleChargeController(JdbcTemplate jdbc, SysParamService paramService) {
        this.jdbc = jdbc;
        this.paramService = paramService;
    }

    @PostConstruct
    public void bootstrap() {
        try {
            ClassPathResource res = new ClassPathResource("settle-upgrade.sql");
            String text = new String(res.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            int ok = 0, total = 0;
            for (String st : text.split(";")) {
                String s = st.replaceAll("(?m)^\\s*--.*$", "").trim();
                if (s.isEmpty()) continue;
                total++;
                try { jdbc.execute(s); ok++; } catch (Exception e) { log.warn("[SETTLE-DDL] 跳过: {}", e.getMessage()); }
            }
            log.info("[SETTLE-DDL] 开票信息表就绪，执行 {}/{} 条语句", ok, total);
        } catch (Exception e) {
            log.warn("[SETTLE-DDL] 自举失败（可手动执行 sql）: {}", e.getMessage());
        }
    }

    private static String s(Object v) { return v == null ? "" : String.valueOf(v); }

    /** 结算单主键（exam_settlement.id 无自增）。 */
    long nextId() { return idSeq.incrementAndGet(); }

    private static BigDecimal bd(Object v) {
        try { return new BigDecimal(s(v).isEmpty() ? "0" : s(v)); } catch (Exception e) { return BigDecimal.ZERO; }
    }

    /** 当前生效的结算收费模式。 */
    private String currentMode() {
        String m = paramService.get(SysParamService.DEFAULT_INSTITUTION_ID, SysParamService.KEY_SETTLE_CHARGE_MODE);
        if (m == null || m.isBlank()) m = SysParamService.DEFAULT_SETTLE_CHARGE_MODE;
        return SysParamService.SETTLE_CHARGE_MODES.contains(m) ? m : SysParamService.DEFAULT_SETTLE_CHARGE_MODE;
    }

    @Operation(summary = "读取结算收费模式（BOTH 结算+收费 / SEPARATE 结算收费分开）")
    @GetMapping("/mode")
    public R<Map<String, Object>> mode() {
        String mode = currentMode();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("mode", mode);
        out.put("modeName", "BOTH".equals(mode) ? "结算+收费" : "结算收费分开");
        out.put("paramKey", SysParamService.KEY_SETTLE_CHARGE_MODE);
        out.put("defaultMode", SysParamService.DEFAULT_SETTLE_CHARGE_MODE);
        out.put("modes", List.of(
                Map.of("value", "BOTH", "label", "结算+收费"),
                Map.of("value", "SEPARATE", "label", "结算收费分开")));
        return R.ok(out);
    }

    @Operation(summary = "读取开票信息")
    @GetMapping("/invoice")
    public R<Map<String, Object>> invoice(@RequestParam String no) {
        List<Map<String, Object>> rs = jdbc.queryForList(
                "SELECT visit_no AS no, invoice_type AS invoiceType, title, tax_no AS taxNo, tel, addr, bank,"
                        + " acct, email, amount, remark FROM pe_invoice_info WHERE visit_no=? LIMIT 1", no);
        return R.ok(rs.isEmpty() ? new LinkedHashMap<>() : rs.get(0));
    }

    @Operation(summary = "保存开票信息（同一体检号覆盖）")
    @PostMapping("/invoice")
    @Transactional(rollbackFor = Exception.class)
    public R<?> saveInvoice(@RequestBody Map<String, Object> body) {
        String no = s(body.get("no"));
        if (no.isBlank()) return R.fail(BizCode.PARAM_ERROR, "缺少体检号");
        upsertInvoice(no, body, s(body.get("userName")));
        return R.ok(Map.of("no", no));
    }

    /** 开票信息写入（现场登记保存时也会调用）。 */
    void upsertInvoice(String no, Map<String, Object> body, String operator) {
        Map<String, Object> inv = body.get("invoice") instanceof Map<?, ?> m
                ? (Map<String, Object>) m : body;
        String title = s(inv.get("title"));
        String taxNo = s(inv.get("taxNo"));
        String tel = s(inv.get("tel"));
        String addr = s(inv.get("addr"));
        String bank = s(inv.get("bank"));
        String acct = s(inv.get("acct"));
        String email = s(inv.get("email"));
        if (title.isBlank() && taxNo.isBlank() && addr.isBlank() && email.isBlank()
                && bank.isBlank() && acct.isBlank() && tel.isBlank()) return;   // 未填开票信息不落空行
        BigDecimal amount = bd(inv.get("amount"));
        String type = s(inv.get("invoiceType"));
        if (type.isBlank()) type = title.isBlank() ? "个人" : "单位";
        Long exists = jdbc.queryForObject("SELECT COUNT(*) FROM pe_invoice_info WHERE visit_no=?", Long.class, no);
        if (exists != null && exists > 0) {
            jdbc.update("UPDATE pe_invoice_info SET invoice_type=?, title=?, tax_no=?, tel=?, addr=?, bank=?, acct=?,"
                            + " email=?, amount=?, remark=?, creator=?, updated_at=NOW() WHERE visit_no=?",
                    type, title, taxNo, tel, addr, bank, acct, email, amount, s(inv.get("remark")), operator, no);
        } else {
            jdbc.update("INSERT INTO pe_invoice_info (visit_no, invoice_type, title, tax_no, tel, addr, bank, acct, email,"
                            + " amount, remark, creator) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",
                    no, type, title, taxNo, tel, addr, bank, acct, email, amount, s(inv.get("remark")), operator);
        }
    }

    /**
     * 收费台单独收费（分开模式用）：只写收费表 pe_payment，不重复写结算。
     */
    @Operation(summary = "收费（写 pe_payment，返回实收合计）")
    @PostMapping("/pay")
    @Transactional(rollbackFor = Exception.class)
    public R<?> pay(@RequestBody Map<String, Object> body) {
        String no = s(body.get("no"));
        if (no.isBlank()) return R.fail(BizCode.PARAM_ERROR, "缺少体检号");
        List<Map<String, Object>> orders = jdbc.queryForList(
                "SELECT order_id, total_receivable FROM pe_exam_order WHERE pe_no=? ORDER BY register_time DESC, order_id DESC LIMIT 1", no);
        if (orders.isEmpty()) return R.fail(BizCode.PARAM_NOT_FOUND, "未找到体检号对应订单：" + no);
        long orderId = ((Number) orders.get(0).get("order_id")).longValue();
        BigDecimal receivable = bd(orders.get(0).get("total_receivable"));
        BigDecimal paid = jdbc.queryForObject(
                "SELECT IFNULL(SUM(amount),0) FROM pe_payment WHERE order_id=? AND IFNULL(reverse_flag,0)=0", BigDecimal.class, orderId);
        BigDecimal remain = receivable.subtract(paid == null ? BigDecimal.ZERO : paid).max(BigDecimal.ZERO);
        BigDecimal amt = bd(body.get("amount"));
        if (amt.compareTo(BigDecimal.ZERO) <= 0) amt = remain;
        amt = amt.min(remain);
        if (amt.compareTo(BigDecimal.ZERO) <= 0) return R.fail(BizCode.BIZ_ERROR, "该体检号已收满，无需再收费");
        String payType = s(body.get("payType"));
        jdbc.update("INSERT INTO pe_payment (order_id, pay_type, amount, cashier, reverse_flag) VALUES (?,?,?,?,0)",
                orderId, payType.isBlank() ? "1" : payType, amt,
                s(body.get("userName")).isBlank() ? "系统管理员" : s(body.get("userName")));
        jdbc.update("UPDATE pe_exam_order SET total_paid=(SELECT IFNULL(SUM(amount),0) FROM pe_payment"
                + " WHERE order_id=? AND IFNULL(reverse_flag,0)=0) WHERE order_id=?", orderId, orderId);
        BigDecimal sum = jdbc.queryForObject(
                "SELECT IFNULL(SUM(amount),0) FROM pe_payment WHERE order_id=? AND IFNULL(reverse_flag,0)=0", BigDecimal.class, orderId);
        // 结算单已收金额与收款方式同步（分开模式下收费台收款后回写）
        jdbc.update("UPDATE exam_settlement SET paid_amount=?, pay_method=?, updated_at=NOW() WHERE visit_no=? AND IFNULL(is_deleted,0)=0",
                sum == null ? BigDecimal.ZERO : sum, payType.isBlank() ? null : payType, no);
        return R.ok(Map.of("no", no, "paid", amt, "totalPaid", sum == null ? BigDecimal.ZERO : sum));
    }

    /** 结算单号：JS + 时间戳 + 体检号（与合同结算口径一致） */
    String nextSettlementNo(String visitNo) {
        String base = "JS" + new SimpleDateFormat("yyyyMMddHHmmss").format(new Date()) + "-" + visitNo;
        String no = base;
        for (int i = 0; i < 20; i++) {
            Long cnt = jdbc.queryForObject("SELECT COUNT(*) FROM exam_settlement WHERE settlement_no=?", Long.class, no);
            if (cnt == null || cnt == 0) return no;
            no = base + "-" + (i + 2);
        }
        return base;
    }
}
