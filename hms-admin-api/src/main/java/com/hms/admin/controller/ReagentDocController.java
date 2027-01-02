package com.hms.admin.controller;

import com.hms.common.core.R;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * S3 / N2 试剂出入库单据化 + 批号-体检号追溯。
 *
 * <p>P1-8 只做到「台账 + 批号 + 流水」，没有单据，也就无法回答三件现实问题：
 * 这批试剂是谁、什么时候、从哪家、以什么单价进的（入库单）；发给哪个科室用了多少、
 * 报废了多少（出库单）；月底账面和实盘差在哪（盘点单）。再往下一层是召回：
 * 某个批号出问题时，要能立刻列出用过它的体检号 —— 由 {@code pe_reagent_usage} 承担。</p>
 *
 * <p>确认动作一律「过账」：确认入库才加库存并写 IN 流水，确认出库才扣库存并写 OUT 流水，
 * 确认盘点才按实盘调平并写 ADJUST 流水；草稿与作废不动库存。</p>
 */
@RestController
@RequestMapping("/admin/v2/reagent-doc")
@Tag(name = "试剂出入库", description = "入库单/出库单/盘点单 + 批号追溯")
public class ReagentDocController {

    private static final Logger log = LoggerFactory.getLogger(ReagentDocController.class);
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd");

    private final JdbcTemplate jdbc;

    public ReagentDocController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // ==================== 看板 ====================

    @GetMapping("/summary")
    @Operation(summary = "试剂单据看板")
    public R<Map<String, Object>> summary() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("inMonth", count("SELECT COUNT(*) FROM pe_reagent_in_order WHERE status='CONFIRMED' "
                + "AND DATE_FORMAT(confirm_time,'%Y-%m')=DATE_FORMAT(CURDATE(),'%Y-%m')"));
        out.put("inDraft", count("SELECT COUNT(*) FROM pe_reagent_in_order WHERE status='DRAFT'"));
        out.put("outMonth", count("SELECT COUNT(*) FROM pe_reagent_out_order WHERE status='CONFIRMED' "
                + "AND DATE_FORMAT(confirm_time,'%Y-%m')=DATE_FORMAT(CURDATE(),'%Y-%m')"));
        out.put("outDraft", count("SELECT COUNT(*) FROM pe_reagent_out_order WHERE status='DRAFT'"));
        out.put("takeDraft", count("SELECT COUNT(*) FROM pe_reagent_take_order WHERE status='DRAFT'"));
        out.put("nearExpire", count("SELECT COUNT(*) FROM pe_reagent_batch WHERE qty>0 AND status=1 "
                + "AND expire_date<=DATE_ADD(CURDATE(), INTERVAL 30 DAY)"));
        out.put("usageMonth", count("SELECT COUNT(*) FROM pe_reagent_usage "
                + "WHERE DATE_FORMAT(use_time,'%Y-%m')=DATE_FORMAT(CURDATE(),'%Y-%m')"));
        return R.ok(out);
    }

    // ==================== 入库单 ====================

    @GetMapping("/in/list")
    @Operation(summary = "入库单清单")
    public R<Map<String, Object>> inList(@RequestParam(required = false) String status,
                                         @RequestParam(required = false) String keyword,
                                         @RequestParam(defaultValue = "1") int page,
                                         @RequestParam(defaultValue = "20") int size) {
        List<Object> args = new ArrayList<>();
        StringBuilder where = new StringBuilder(" WHERE 1=1");
        if (notEmpty(status)) { where.append(" AND o.status=?"); args.add(status); }
        if (notEmpty(keyword)) {
            where.append(" AND (o.order_no LIKE ? OR o.supplier LIKE ? OR o.invoice_no LIKE ?)");
            String k = like(keyword);
            args.add(k); args.add(k); args.add(k);
        }
        Integer total = jdbc.queryForObject("SELECT COUNT(*) FROM pe_reagent_in_order o" + where, Integer.class, args.toArray());
        args.add((Math.max(page, 1) - 1) * size); args.add(size);
        List<Map<String, Object>> list = jdbc.queryForList(
                "SELECT o.order_id AS orderId, o.order_no AS orderNo, o.in_type AS inType, o.supplier, "
                        + "o.invoice_no AS invoiceNo, o.total_qty AS totalQty, o.total_amount AS totalAmount, o.status, "
                        + "o.operator, o.confirm_by AS confirmBy, DATE_FORMAT(o.confirm_time,'%Y-%m-%d %H:%i') AS confirmTime, "
                        + "o.remark, DATE_FORMAT(o.create_time,'%Y-%m-%d %H:%i') AS createTime, "
                        + "(SELECT COUNT(*) FROM pe_reagent_in_item i WHERE i.order_id=o.order_id) AS itemCount "
                        + "FROM pe_reagent_in_order o" + where + " ORDER BY o.order_id DESC LIMIT ?,?", args.toArray());
        return R.ok(page(list, total, page, size));
    }

    @GetMapping("/in/detail")
    @Operation(summary = "入库单详情（含明细）")
    public R<Map<String, Object>> inDetail(@RequestParam Long id) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT order_id AS orderId, order_no AS orderNo, in_type AS inType, supplier, invoice_no AS invoiceNo, "
                        + "total_qty AS totalQty, total_amount AS totalAmount, status, operator, confirm_by AS confirmBy, "
                        + "DATE_FORMAT(confirm_time,'%Y-%m-%d %H:%i') AS confirmTime, remark, "
                        + "DATE_FORMAT(create_time,'%Y-%m-%d %H:%i') AS createTime FROM pe_reagent_in_order WHERE order_id=?", id);
        if (rows.isEmpty()) return R.fail("40400", "入库单不存在");
        Map<String, Object> head = rows.get(0);
        head.put("items", jdbc.queryForList(
                "SELECT item_id AS itemId, reagent_id AS reagentId, reagent_code AS reagentCode, reagent_name AS reagentName, "
                        + "batch_id AS batchId, batch_no AS batchNo, DATE_FORMAT(production_date,'%Y-%m-%d') AS productionDate, "
                        + "DATE_FORMAT(expire_date,'%Y-%m-%d') AS expireDate, qty, unit_price AS unitPrice, amount, remark "
                        + "FROM pe_reagent_in_item WHERE order_id=? ORDER BY item_id", id));
        return R.ok(head);
    }

    @PostMapping("/in/save")
    @Operation(summary = "保存入库单（草稿）")
    public R<Map<String, Object>> inSave(@RequestBody Map<String, Object> body) {
        Long id = longOf(body.get("orderId"));
        String supplier = str(body.get("supplier"));
        if (supplier.isEmpty()) return R.fail("40000", "请填写供应商");
        List<Map<String, Object>> items = maps(body.get("items"));
        if (items.isEmpty()) return R.fail("40000", "请至少添加一行入库明细");
        BigDecimal totalQty = BigDecimal.ZERO;
        BigDecimal totalAmount = BigDecimal.ZERO;
        for (int i = 0; i < items.size(); i++) {
            Map<String, Object> it = items.get(i);
            if (longOf(it.get("reagentId")) == null) return R.fail("40000", "第 " + (i + 1) + " 行未选择试剂");
            if (str(it.get("batchNo")).isEmpty()) return R.fail("40000", "第 " + (i + 1) + " 行未填写批号");
            if (str(it.get("expireDate")).isEmpty()) return R.fail("40000", "第 " + (i + 1) + " 行未填写失效日期");
            BigDecimal q = num(it.get("qty"));
            if (q == null || q.compareTo(BigDecimal.ZERO) <= 0) return R.fail("40000", "第 " + (i + 1) + " 行数量必须大于 0");
            BigDecimal p = num(it.get("unitPrice"));
            if (p == null) p = BigDecimal.ZERO;
            totalQty = totalQty.add(q);
            totalAmount = totalAmount.add(q.multiply(p));
        }
        if (id == null) {
            String no = nextNo("pe_reagent_in_order", "RK", "order_no");
            jdbc.update("INSERT INTO pe_reagent_in_order (order_no, in_type, supplier, invoice_no, total_qty, total_amount, "
                            + "status, operator, remark) VALUES (?,?,?,?,?,?,'DRAFT',?,?)",
                    no, or(str(body.get("inType")), "PURCHASE"), supplier, str(body.get("invoiceNo")),
                    totalQty, totalAmount, str(body.get("operator")), str(body.get("remark")));
            id = jdbc.queryForObject("SELECT order_id FROM pe_reagent_in_order WHERE order_no=?", Long.class, no);
        } else {
            Map<String, Object> head = headOf("pe_reagent_in_order", "order_id", id);
            if (head == null) return R.fail("40400", "入库单不存在");
            if (!"DRAFT".equals(str(head.get("status")))) return R.fail("40000", "只有草稿状态的入库单可以修改");
            jdbc.update("UPDATE pe_reagent_in_order SET in_type=?, supplier=?, invoice_no=?, total_qty=?, total_amount=?, "
                            + "operator=?, remark=? WHERE order_id=?",
                    or(str(body.get("inType")), "PURCHASE"), supplier, str(body.get("invoiceNo")),
                    totalQty, totalAmount, str(body.get("operator")), str(body.get("remark")), id);
            jdbc.update("DELETE FROM pe_reagent_in_item WHERE order_id=?", id);
        }
        for (Map<String, Object> it : items) {
            Long rid = longOf(it.get("reagentId"));
            Map<String, Object> re = reagent(rid);
            BigDecimal q = num(it.get("qty"));
            BigDecimal p = num(it.get("unitPrice"));
            if (p == null) p = BigDecimal.ZERO;
            jdbc.update("INSERT INTO pe_reagent_in_item (order_id, reagent_id, reagent_code, reagent_name, batch_no, "
                            + "production_date, expire_date, qty, unit_price, amount, remark) VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                    id, rid, re == null ? "" : str(re.get("reagent_code")), re == null ? "" : str(re.get("reagent_name")),
                    str(it.get("batchNo")), emptyToNull(str(it.get("productionDate"))),
                    str(it.get("expireDate")), q, p, q.multiply(p), str(it.get("remark")));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("orderId", id);
        out.put("orderNo", jdbc.queryForObject("SELECT order_no FROM pe_reagent_in_order WHERE order_id=?", String.class, id));
        return R.ok(out);
    }

    @PostMapping("/in/confirm")
    @Operation(summary = "确认入库：新建/累加批号 + 写 IN 流水")
    public R<Map<String, Object>> inConfirm(@RequestBody Map<String, Object> body) {
        Long id = longOf(body.get("orderId"));
        if (id == null) return R.fail("40000", "缺少 orderId");
        Map<String, Object> head = headOf("pe_reagent_in_order", "order_id", id);
        if (head == null) return R.fail("40400", "入库单不存在");
        if (!"DRAFT".equals(str(head.get("status")))) return R.fail("40000", "该入库单不是草稿状态，不能重复确认");
        List<Map<String, Object>> items = jdbc.queryForList("SELECT * FROM pe_reagent_in_item WHERE order_id=? ORDER BY item_id", id);
        if (items.isEmpty()) return R.fail("40000", "入库单没有明细");
        String operator = or(str(body.get("operator")), str(head.get("operator")));
        int batches = 0;
        for (Map<String, Object> it : items) {
            Long rid = lngVal(it.get("reagent_id"));
            String batchNo = str(it.get("batch_no"));
            BigDecimal qty = decimal(it.get("qty"));
            String expire = str(it.get("expire_date"));
            List<Long> exists = jdbc.queryForList("SELECT batch_id FROM pe_reagent_batch WHERE reagent_id=? AND batch_no=?",
                    Long.class, rid, batchNo);
            Long batchId;
            if (exists.isEmpty()) {
                jdbc.update("INSERT INTO pe_reagent_batch (reagent_id, batch_no, production_date, expire_date, qty, in_qty, "
                                + "out_qty, status, remark) VALUES (?,?,?,?,?,?,0,1,?)",
                        rid, batchNo, emptyToNull(str(it.get("production_date"))), expire, qty, qty,
                        "入库单 " + str(head.get("order_no")));
                batchId = jdbc.queryForObject("SELECT batch_id FROM pe_reagent_batch WHERE reagent_id=? AND batch_no=?",
                        Long.class, rid, batchNo);
                batches++;
            } else {
                batchId = exists.get(0);
                jdbc.update("UPDATE pe_reagent_batch SET qty=qty+?, in_qty=in_qty+?, update_time=NOW() WHERE batch_id=?",
                        qty, qty, batchId);
            }
            jdbc.update("UPDATE pe_reagent_in_item SET batch_id=? WHERE item_id=?", batchId, lngVal(it.get("item_id")));
            jdbc.update("INSERT INTO pe_reagent_flow (batch_id, reagent_id, flow_type, qty, flow_date, target, operator, remark) "
                            + "VALUES (?,?,'IN',?,?,?,?,?)",
                    batchId, rid, qty, LocalDate.now().format(DAY), str(head.get("supplier")), operator,
                    "入库单 " + str(head.get("order_no")));
        }
        jdbc.update("UPDATE pe_reagent_in_order SET status='CONFIRMED', confirm_by=?, confirm_time=NOW() WHERE order_id=?",
                operator, id);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("items", items.size());
        out.put("newBatches", batches);
        return R.ok(out);
    }

    @PostMapping("/in/cancel")
    @Operation(summary = "作废入库单（仅草稿）")
    public R<Map<String, Object>> inCancel(@RequestBody Map<String, Object> body) {
        Long id = longOf(body.get("orderId"));
        if (id == null) return R.fail("40000", "缺少 orderId");
        Map<String, Object> head = headOf("pe_reagent_in_order", "order_id", id);
        if (head == null) return R.fail("40400", "入库单不存在");
        if ("CONFIRMED".equals(str(head.get("status")))) return R.fail("40000", "已确认入库的单据不能作废，请走退货入库");
        if ("CANCELLED".equals(str(head.get("status")))) return R.fail("40000", "该入库单已作废");
        jdbc.update("UPDATE pe_reagent_in_order SET status='CANCELLED', remark=CONCAT(IFNULL(remark,''),' [作废]',?) WHERE order_id=?",
                str(body.get("remark")), id);
        return R.ok(Map.of("cancelled", 1));
    }

    // ==================== 出库单 ====================

    @GetMapping("/out/list")
    @Operation(summary = "出库单清单")
    public R<Map<String, Object>> outList(@RequestParam(required = false) String status,
                                          @RequestParam(required = false) String keyword,
                                          @RequestParam(defaultValue = "1") int page,
                                          @RequestParam(defaultValue = "20") int size) {
        List<Object> args = new ArrayList<>();
        StringBuilder where = new StringBuilder(" WHERE 1=1");
        if (notEmpty(status)) { where.append(" AND o.status=?"); args.add(status); }
        if (notEmpty(keyword)) {
            where.append(" AND (o.order_no LIKE ? OR o.dept_name LIKE ? OR o.purpose LIKE ?)");
            String k = like(keyword);
            args.add(k); args.add(k); args.add(k);
        }
        Integer total = jdbc.queryForObject("SELECT COUNT(*) FROM pe_reagent_out_order o" + where, Integer.class, args.toArray());
        args.add((Math.max(page, 1) - 1) * size); args.add(size);
        List<Map<String, Object>> list = jdbc.queryForList(
                "SELECT o.order_id AS orderId, o.order_no AS orderNo, o.out_type AS outType, o.dept_name AS deptName, "
                        + "o.purpose, o.total_qty AS totalQty, o.status, o.operator, o.confirm_by AS confirmBy, "
                        + "DATE_FORMAT(o.confirm_time,'%Y-%m-%d %H:%i') AS confirmTime, o.remark, "
                        + "DATE_FORMAT(o.create_time,'%Y-%m-%d %H:%i') AS createTime, "
                        + "(SELECT COUNT(*) FROM pe_reagent_out_item i WHERE i.order_id=o.order_id) AS itemCount "
                        + "FROM pe_reagent_out_order o" + where + " ORDER BY o.order_id DESC LIMIT ?,?", args.toArray());
        return R.ok(page(list, total, page, size));
    }

    @GetMapping("/out/detail")
    @Operation(summary = "出库单详情（含明细）")
    public R<Map<String, Object>> outDetail(@RequestParam Long id) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT order_id AS orderId, order_no AS orderNo, out_type AS outType, dept_name AS deptName, purpose, "
                        + "total_qty AS totalQty, status, operator, confirm_by AS confirmBy, "
                        + "DATE_FORMAT(confirm_time,'%Y-%m-%d %H:%i') AS confirmTime, remark, "
                        + "DATE_FORMAT(create_time,'%Y-%m-%d %H:%i') AS createTime FROM pe_reagent_out_order WHERE order_id=?", id);
        if (rows.isEmpty()) return R.fail("40400", "出库单不存在");
        Map<String, Object> head = rows.get(0);
        head.put("items", jdbc.queryForList(
                "SELECT item_id AS itemId, reagent_id AS reagentId, reagent_code AS reagentCode, reagent_name AS reagentName, "
                        + "batch_id AS batchId, batch_no AS batchNo, DATE_FORMAT(expire_date,'%Y-%m-%d') AS expireDate, "
                        + "book_qty AS bookQty, qty, remark FROM pe_reagent_out_item WHERE order_id=? ORDER BY item_id", id));
        return R.ok(head);
    }

    @PostMapping("/out/save")
    @Operation(summary = "保存出库单（草稿）")
    public R<Map<String, Object>> outSave(@RequestBody Map<String, Object> body) {
        Long id = longOf(body.get("orderId"));
        List<Map<String, Object>> items = maps(body.get("items"));
        if (items.isEmpty()) return R.fail("40000", "请至少添加一行出库明细");
        BigDecimal totalQty = BigDecimal.ZERO;
        List<Long> batchIds = new ArrayList<>();
        for (int i = 0; i < items.size(); i++) {
            Map<String, Object> it = items.get(i);
            Long bid = longOf(it.get("batchId"));
            if (bid == null) return R.fail("40000", "第 " + (i + 1) + " 行未选择批号");
            BigDecimal q = num(it.get("qty"));
            if (q == null || q.compareTo(BigDecimal.ZERO) <= 0) return R.fail("40000", "第 " + (i + 1) + " 行数量必须大于 0");
            Map<String, Object> bt = batchOf(bid);
            if (bt == null) return R.fail("40400", "第 " + (i + 1) + " 行批号不存在");
            BigDecimal stock = decimal(bt.get("qty"));
            if (q.compareTo(stock) > 0) {
                return R.fail("40000", "第 " + (i + 1) + " 行超出库存：批号 " + str(bt.get("batch_no")) + " 现有 " + plain(stock));
            }
            batchIds.add(bid);
            totalQty = totalQty.add(q);
        }
        if (id == null) {
            String no = nextNo("pe_reagent_out_order", "CK", "order_no");
            jdbc.update("INSERT INTO pe_reagent_out_order (order_no, out_type, dept_name, purpose, total_qty, status, "
                            + "operator, remark) VALUES (?,?,?,?,?,'DRAFT',?,?)",
                    no, or(str(body.get("outType")), "USE"), str(body.get("deptName")), str(body.get("purpose")),
                    totalQty, str(body.get("operator")), str(body.get("remark")));
            id = jdbc.queryForObject("SELECT order_id FROM pe_reagent_out_order WHERE order_no=?", Long.class, no);
        } else {
            Map<String, Object> head = headOf("pe_reagent_out_order", "order_id", id);
            if (head == null) return R.fail("40400", "出库单不存在");
            if (!"DRAFT".equals(str(head.get("status")))) return R.fail("40000", "只有草稿状态的出库单可以修改");
            jdbc.update("UPDATE pe_reagent_out_order SET out_type=?, dept_name=?, purpose=?, total_qty=?, operator=?, remark=? "
                            + "WHERE order_id=?",
                    or(str(body.get("outType")), "USE"), str(body.get("deptName")), str(body.get("purpose")),
                    totalQty, str(body.get("operator")), str(body.get("remark")), id);
            jdbc.update("DELETE FROM pe_reagent_out_item WHERE order_id=?", id);
        }
        for (Map<String, Object> it : items) {
            Long bid = longOf(it.get("batchId"));
            Map<String, Object> bt = batchOf(bid);
            Long rid = lngVal(bt.get("reagent_id"));
            Map<String, Object> re = reagent(rid);
            BigDecimal q = num(it.get("qty"));
            jdbc.update("INSERT INTO pe_reagent_out_item (order_id, reagent_id, reagent_code, reagent_name, batch_id, "
                            + "batch_no, expire_date, book_qty, qty, remark) VALUES (?,?,?,?,?,?,?,?,?,?)",
                    id, rid, re == null ? "" : str(re.get("reagent_code")), re == null ? "" : str(re.get("reagent_name")),
                    bid, str(bt.get("batch_no")), str(bt.get("expire_date")), decimal(bt.get("qty")), q, str(it.get("remark")));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("orderId", id);
        out.put("orderNo", jdbc.queryForObject("SELECT order_no FROM pe_reagent_out_order WHERE order_id=?", String.class, id));
        return R.ok(out);
    }

    @PostMapping("/out/confirm")
    @Operation(summary = "确认出库：扣减批号 + 写 OUT 流水")
    public R<Map<String, Object>> outConfirm(@RequestBody Map<String, Object> body) {
        Long id = longOf(body.get("orderId"));
        if (id == null) return R.fail("40000", "缺少 orderId");
        Map<String, Object> head = headOf("pe_reagent_out_order", "order_id", id);
        if (head == null) return R.fail("40400", "出库单不存在");
        if (!"DRAFT".equals(str(head.get("status")))) return R.fail("40000", "该出库单不是草稿状态，不能重复确认");
        List<Map<String, Object>> items = jdbc.queryForList("SELECT * FROM pe_reagent_out_item WHERE order_id=? ORDER BY item_id", id);
        if (items.isEmpty()) return R.fail("40000", "出库单没有明细");
        String operator = or(str(body.get("operator")), str(head.get("operator")));
        String outType = str(head.get("out_type"));
        String flowType = "SCRAP".equals(outType) ? "SCRAP" : "RETURN".equals(outType) ? "RETURN" : "OUT";
        for (Map<String, Object> it : items) {
            Long bid = lngVal(it.get("batch_id"));
            BigDecimal q = decimal(it.get("qty"));
            Map<String, Object> bt = batchOf(bid);
            if (bt == null) return R.fail("40000", "批号不存在：item=" + lngVal(it.get("item_id")));
            BigDecimal stock = decimal(bt.get("qty"));
            if (q.compareTo(stock) > 0) {
                return R.fail("40000", "库存不足：批号 " + str(bt.get("batch_no")) + " 现有 " + plain(stock) + "，本次 " + plain(q));
            }
            jdbc.update("UPDATE pe_reagent_batch SET qty=qty-?, out_qty=out_qty+?, update_time=NOW() WHERE batch_id=?",
                    q, q, bid);
            jdbc.update("INSERT INTO pe_reagent_flow (batch_id, reagent_id, flow_type, qty, flow_date, target, operator, remark) "
                            + "VALUES (?,?,?,?,?,?,?,?)",
                    bid, lngVal(it.get("reagent_id")), flowType, q, LocalDate.now().format(DAY),
                    str(head.get("dept_name")), operator,
                    "出库单 " + str(head.get("order_no")) + (str(head.get("purpose")).isEmpty() ? "" : " · " + str(head.get("purpose"))));
        }
        jdbc.update("UPDATE pe_reagent_out_order SET status='CONFIRMED', confirm_by=?, confirm_time=NOW() WHERE order_id=?",
                operator, id);
        return R.ok(Map.of("items", items.size()));
    }

    @PostMapping("/out/cancel")
    @Operation(summary = "作废出库单（仅草稿）")
    public R<Map<String, Object>> outCancel(@RequestBody Map<String, Object> body) {
        Long id = longOf(body.get("orderId"));
        if (id == null) return R.fail("40000", "缺少 orderId");
        Map<String, Object> head = headOf("pe_reagent_out_order", "order_id", id);
        if (head == null) return R.fail("40400", "出库单不存在");
        if ("CONFIRMED".equals(str(head.get("status")))) return R.fail("40000", "已确认出库的单据不能作废");
        if ("CANCELLED".equals(str(head.get("status")))) return R.fail("40000", "该出库单已作废");
        jdbc.update("UPDATE pe_reagent_out_order SET status='CANCELLED' WHERE order_id=?", id);
        return R.ok(Map.of("cancelled", 1));
    }

    // ==================== 盘点单 ====================

    @GetMapping("/take/list")
    @Operation(summary = "盘点单清单")
    public R<Map<String, Object>> takeList(@RequestParam(required = false) String status,
                                           @RequestParam(required = false) String keyword,
                                           @RequestParam(defaultValue = "1") int page,
                                           @RequestParam(defaultValue = "20") int size) {
        List<Object> args = new ArrayList<>();
        StringBuilder where = new StringBuilder(" WHERE 1=1");
        if (notEmpty(status)) { where.append(" AND o.status=?"); args.add(status); }
        if (notEmpty(keyword)) {
            where.append(" AND (o.order_no LIKE ? OR o.dept_name LIKE ?)");
            String k = like(keyword);
            args.add(k); args.add(k);
        }
        Integer total = jdbc.queryForObject("SELECT COUNT(*) FROM pe_reagent_take_order o" + where, Integer.class, args.toArray());
        args.add((Math.max(page, 1) - 1) * size); args.add(size);
        List<Map<String, Object>> list = jdbc.queryForList(
                "SELECT o.order_id AS orderId, o.order_no AS orderNo, DATE_FORMAT(o.take_date,'%Y-%m-%d') AS takeDate, "
                        + "o.dept_name AS deptName, o.diff_count AS diffCount, o.status, o.operator, o.confirm_by AS confirmBy, "
                        + "DATE_FORMAT(o.confirm_time,'%Y-%m-%d %H:%i') AS confirmTime, o.remark, "
                        + "DATE_FORMAT(o.create_time,'%Y-%m-%d %H:%i') AS createTime, "
                        + "(SELECT COUNT(*) FROM pe_reagent_take_item i WHERE i.order_id=o.order_id) AS itemCount "
                        + "FROM pe_reagent_take_order o" + where + " ORDER BY o.order_id DESC LIMIT ?,?", args.toArray());
        return R.ok(page(list, total, page, size));
    }

    @GetMapping("/take/detail")
    @Operation(summary = "盘点单详情（含明细）")
    public R<Map<String, Object>> takeDetail(@RequestParam Long id) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT order_id AS orderId, order_no AS orderNo, DATE_FORMAT(take_date,'%Y-%m-%d') AS takeDate, "
                        + "dept_name AS deptName, diff_count AS diffCount, status, operator, confirm_by AS confirmBy, "
                        + "DATE_FORMAT(confirm_time,'%Y-%m-%d %H:%i') AS confirmTime, remark, "
                        + "DATE_FORMAT(create_time,'%Y-%m-%d %H:%i') AS createTime FROM pe_reagent_take_order WHERE order_id=?", id);
        if (rows.isEmpty()) return R.fail("40400", "盘点单不存在");
        Map<String, Object> head = rows.get(0);
        head.put("items", jdbc.queryForList(
                "SELECT item_id AS itemId, reagent_id AS reagentId, reagent_code AS reagentCode, reagent_name AS reagentName, "
                        + "batch_id AS batchId, batch_no AS batchNo, book_qty AS bookQty, real_qty AS realQty, "
                        + "diff_qty AS diffQty, remark FROM pe_reagent_take_item WHERE order_id=? ORDER BY item_id", id));
        return R.ok(head);
    }

    @PostMapping("/take/save")
    @Operation(summary = "保存盘点单（可 auto=true 按在库批次自动建明细）")
    public R<Map<String, Object>> takeSave(@RequestBody Map<String, Object> body) {
        Long id = longOf(body.get("orderId"));
        List<Map<String, Object>> items = maps(body.get("items"));
        boolean auto = "true".equalsIgnoreCase(str(body.get("auto"))) || Boolean.TRUE.equals(body.get("auto")) || items.isEmpty();
        String takeDate = or(str(body.get("takeDate")), LocalDate.now().format(DAY));
        if (auto) {
            items = new ArrayList<>();
            for (Map<String, Object> b : jdbc.queryForList(
                    "SELECT batch_id AS batchId, reagent_id AS reagentId, batch_no AS batchNo, qty FROM pe_reagent_batch "
                            + "WHERE status=1 AND qty>0 ORDER BY reagent_id, expire_date")) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("batchId", lngVal(b.get("batchId")));
                row.put("realQty", decimal(b.get("qty")));
                row.put("remark", "");
                items.add(row);
            }
            if (items.isEmpty()) return R.fail("40000", "当前没有在库批次可盘点");
        }
        int diffCount = 0;
        for (Map<String, Object> it : items) {
            Long bid = longOf(it.get("batchId"));
            if (bid == null) return R.fail("40000", "盘点明细缺少批号");
            Map<String, Object> bt = batchOf(bid);
            if (bt == null) return R.fail("40400", "批号不存在：" + bid);
            BigDecimal real = num(it.get("realQty"));
            if (real == null) real = decimal(bt.get("qty"));
            if (real.compareTo(BigDecimal.ZERO) < 0) return R.fail("40000", "实盘数量不能为负");
            if (real.compareTo(decimal(bt.get("qty"))) != 0) diffCount++;
        }
        if (id == null) {
            String no = nextNo("pe_reagent_take_order", "PD", "order_no");
            jdbc.update("INSERT INTO pe_reagent_take_order (order_no, take_date, dept_name, diff_count, status, operator, remark) "
                            + "VALUES (?,?,?,?,'DRAFT',?,?)",
                    no, takeDate, str(body.get("deptName")), diffCount, str(body.get("operator")), str(body.get("remark")));
            id = jdbc.queryForObject("SELECT order_id FROM pe_reagent_take_order WHERE order_no=?", Long.class, no);
        } else {
            Map<String, Object> head = headOf("pe_reagent_take_order", "order_id", id);
            if (head == null) return R.fail("40400", "盘点单不存在");
            if (!"DRAFT".equals(str(head.get("status")))) return R.fail("40000", "只有草稿状态的盘点单可以修改");
            jdbc.update("UPDATE pe_reagent_take_order SET take_date=?, dept_name=?, diff_count=?, operator=?, remark=? "
                    + "WHERE order_id=?", takeDate, str(body.get("deptName")), diffCount, str(body.get("operator")),
                    str(body.get("remark")), id);
            jdbc.update("DELETE FROM pe_reagent_take_item WHERE order_id=?", id);
        }
        for (Map<String, Object> it : items) {
            Long bid = longOf(it.get("batchId"));
            Map<String, Object> bt = batchOf(bid);
            Long rid = lngVal(bt.get("reagent_id"));
            Map<String, Object> re = reagent(rid);
            BigDecimal book = decimal(bt.get("qty"));
            BigDecimal real = num(it.get("realQty"));
            if (real == null) real = book;
            jdbc.update("INSERT INTO pe_reagent_take_item (order_id, reagent_id, reagent_code, reagent_name, batch_id, "
                            + "batch_no, book_qty, real_qty, diff_qty, remark) VALUES (?,?,?,?,?,?,?,?,?,?)",
                    id, rid, re == null ? "" : str(re.get("reagent_code")), re == null ? "" : str(re.get("reagent_name")),
                    bid, str(bt.get("batch_no")), book, real, real.subtract(book), str(it.get("remark")));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("orderId", id);
        out.put("itemCount", items.size());
        out.put("diffCount", diffCount);
        out.put("orderNo", jdbc.queryForObject("SELECT order_no FROM pe_reagent_take_order WHERE order_id=?", String.class, id));
        return R.ok(out);
    }

    @PostMapping("/take/confirm")
    @Operation(summary = "确认盘点：按实盘调平批号 + 写 ADJUST 流水")
    public R<Map<String, Object>> takeConfirm(@RequestBody Map<String, Object> body) {
        Long id = longOf(body.get("orderId"));
        if (id == null) return R.fail("40000", "缺少 orderId");
        Map<String, Object> head = headOf("pe_reagent_take_order", "order_id", id);
        if (head == null) return R.fail("40400", "盘点单不存在");
        if (!"DRAFT".equals(str(head.get("status")))) return R.fail("40000", "该盘点单不是草稿状态，不能重复确认");
        List<Map<String, Object>> items = jdbc.queryForList("SELECT * FROM pe_reagent_take_item WHERE order_id=? ORDER BY item_id", id);
        if (items.isEmpty()) return R.fail("40000", "盘点单没有明细");
        String operator = or(str(body.get("operator")), str(head.get("operator")));
        int adjusted = 0;
        for (Map<String, Object> it : items) {
            Long bid = lngVal(it.get("batch_id"));
            BigDecimal real = decimal(it.get("real_qty"));
            BigDecimal diff = decimal(it.get("diff_qty"));
            jdbc.update("UPDATE pe_reagent_batch SET qty=?, update_time=NOW() WHERE batch_id=?", real, bid);
            if (diff.compareTo(BigDecimal.ZERO) != 0) {
                adjusted++;
                jdbc.update("INSERT INTO pe_reagent_flow (batch_id, reagent_id, flow_type, qty, flow_date, target, operator, remark) "
                                + "VALUES (?,?,'ADJUST',?,?,?,?,?)",
                        bid, lngVal(it.get("reagent_id")), diff, LocalDate.now().format(DAY), str(head.get("dept_name")),
                        operator, "盘点单 " + str(head.get("order_no")) + " 差异调整");
            }
        }
        jdbc.update("UPDATE pe_reagent_take_order SET status='CONFIRMED', confirm_by=?, confirm_time=NOW() WHERE order_id=?",
                operator, id);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("items", items.size());
        out.put("adjusted", adjusted);
        return R.ok(out);
    }

    @PostMapping("/take/cancel")
    @Operation(summary = "作废盘点单（仅草稿）")
    public R<Map<String, Object>> takeCancel(@RequestBody Map<String, Object> body) {
        Long id = longOf(body.get("orderId"));
        if (id == null) return R.fail("40000", "缺少 orderId");
        Map<String, Object> head = headOf("pe_reagent_take_order", "order_id", id);
        if (head == null) return R.fail("40400", "盘点单不存在");
        if ("CONFIRMED".equals(str(head.get("status")))) return R.fail("40000", "已确认的盘点单不能作废");
        if ("CANCELLED".equals(str(head.get("status")))) return R.fail("40000", "该盘点单已作废");
        jdbc.update("UPDATE pe_reagent_take_order SET status='CANCELLED' WHERE order_id=?", id);
        return R.ok(Map.of("cancelled", 1));
    }

    // ==================== 批号追溯 ====================

    @GetMapping("/usage/list")
    @Operation(summary = "批号-体检号使用记录")
    public R<Map<String, Object>> usageList(@RequestParam(required = false) String batchNo,
                                            @RequestParam(required = false) String peNo,
                                            @RequestParam(required = false) String keyword,
                                            @RequestParam(defaultValue = "1") int page,
                                            @RequestParam(defaultValue = "20") int size) {
        List<Object> args = new ArrayList<>();
        StringBuilder where = new StringBuilder(" WHERE 1=1");
        if (notEmpty(batchNo)) { where.append(" AND u.batch_no=?"); args.add(batchNo.trim()); }
        if (notEmpty(peNo)) { where.append(" AND u.pe_no LIKE ?"); args.add(like(peNo)); }
        if (notEmpty(keyword)) {
            where.append(" AND (u.reagent_name LIKE ? OR u.item_name LIKE ? OR u.device_code LIKE ?)");
            String k = like(keyword);
            args.add(k); args.add(k); args.add(k);
        }
        Integer total = jdbc.queryForObject("SELECT COUNT(*) FROM pe_reagent_usage u" + where, Integer.class, args.toArray());
        args.add((Math.max(page, 1) - 1) * size); args.add(size);
        List<Map<String, Object>> list = jdbc.queryForList(
                "SELECT u.usage_id AS usageId, u.batch_id AS batchId, u.batch_no AS batchNo, u.reagent_name AS reagentName, "
                        + "u.pe_no AS peNo, u.item_code AS itemCode, u.item_name AS itemName, u.qty, "
                        + "DATE_FORMAT(u.use_time,'%Y-%m-%d %H:%i') AS useTime, u.device_code AS deviceCode, "
                        + "u.operator, u.remark FROM pe_reagent_usage u" + where
                        + " ORDER BY u.usage_id DESC LIMIT ?,?", args.toArray());
        return R.ok(page(list, total, page, size));
    }

    @PostMapping("/usage/save")
    @Operation(summary = "登记批号-体检号使用（可批量）")
    public R<Map<String, Object>> usageSave(@RequestBody Map<String, Object> body) {
        List<Map<String, Object>> items = maps(body.get("items"));
        if (items.isEmpty()) {
            Map<String, Object> single = new LinkedHashMap<>();
            single.put("batchId", body.get("batchId"));
            single.put("peNo", body.get("peNo"));
            single.put("itemCode", body.get("itemCode"));
            single.put("itemName", body.get("itemName"));
            single.put("qty", body.get("qty"));
            single.put("deviceCode", body.get("deviceCode"));
            items = List.of(single);
        }
        Long bid0 = longOf(body.get("batchId"));
        int saved = 0;
        List<String> skipped = new ArrayList<>();
        for (Map<String, Object> it : items) {
            Long bid = longOf(it.get("batchId"));
            if (bid == null) bid = bid0;
            String peNo = str(it.get("peNo"));
            if (bid == null) return R.fail("40000", "缺少 batchId");
            if (peNo.isEmpty()) return R.fail("40000", "缺少体检号");
            Map<String, Object> bt = batchOf(bid);
            if (bt == null) return R.fail("40400", "批号不存在：" + bid);
            Long rid = lngVal(bt.get("reagent_id"));
            Map<String, Object> re = reagent(rid);
            try {
                jdbc.update("INSERT INTO pe_reagent_usage (batch_id, batch_no, reagent_id, reagent_name, pe_no, item_code, "
                                + "item_name, qty, use_time, device_code, operator, remark) VALUES (?,?,?,?,?,?,?,?,NOW(),?,?,?)",
                        bid, str(bt.get("batch_no")), rid, re == null ? "" : str(re.get("reagent_name")), peNo,
                        or(str(it.get("itemCode")), str(body.get("itemCode"))),
                        or(str(it.get("itemName")), str(body.get("itemName"))),
                        num(it.get("qty")) == null ? BigDecimal.ONE : num(it.get("qty")),
                        or(str(it.get("deviceCode")), str(body.get("deviceCode"))),
                        or(str(body.get("operator")), ""), or(str(it.get("remark")), str(body.get("remark"))));
                saved++;
            } catch (Exception e) {
                skipped.add(peNo);
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("saved", saved);
        out.put("skipped", skipped);
        return R.ok(out);
    }

    @GetMapping("/trace")
    @Operation(summary = "按批号追溯：批次信息 + 使用记录 + 受影响体检号")
    public R<Map<String, Object>> trace(@RequestParam String batchNo) {
        String no = batchNo.trim();
        List<Map<String, Object>> batchList = jdbc.queryForList(
                "SELECT b.batch_id AS batchId, b.batch_no AS batchNo, b.reagent_id AS reagentId, r.reagent_code AS reagentCode, "
                        + "r.reagent_name AS reagentName, r.supplier, r.manufacturer, b.qty, b.in_qty AS inQty, b.out_qty AS outQty, "
                        + "DATE_FORMAT(b.production_date,'%Y-%m-%d') AS productionDate, "
                        + "DATE_FORMAT(b.expire_date,'%Y-%m-%d') AS expireDate, b.status "
                        + "FROM pe_reagent_batch b LEFT JOIN pe_reagent r ON r.reagent_id=b.reagent_id "
                        + "WHERE b.batch_no=? ORDER BY b.batch_id", no);
        if (batchList.isEmpty()) return R.fail("40400", "批号不存在：" + no);
        Map<String, Object> head = new LinkedHashMap<>(batchList.get(0));
        List<Map<String, Object>> usages = jdbc.queryForList(
                "SELECT u.usage_id AS usageId, u.pe_no AS peNo, u.item_name AS itemName, u.qty, u.device_code AS deviceCode, "
                        + "DATE_FORMAT(u.use_time,'%Y-%m-%d %H:%i') AS useTime, u.operator "
                        + "FROM pe_reagent_usage u WHERE u.batch_no=? ORDER BY u.usage_id DESC LIMIT 500", no);
        List<String> peNos = new ArrayList<>();
        for (Map<String, Object> u : usages) {
            String p = str(u.get("peNo"));
            if (!p.isEmpty() && !peNos.contains(p)) peNos.add(p);
        }
        head.put("batchCount", batchList.size());
        head.put("usageCount", usages.size());
        head.put("affectedPeCount", peNos.size());
        head.put("affectedPeNos", peNos);
        head.put("usages", usages);
        return R.ok(head);
    }

    // ==================== 内部 ====================

    /** 单号：前缀 + 当天日期 + 当天最大序号 +1。 */
    private String nextNo(String table, String prefix, String col) {
        String head = prefix + "-" + LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE) + "-";
        List<String> rows = jdbc.queryForList("SELECT " + col + " FROM " + table + " WHERE " + col + " LIKE ? "
                + "ORDER BY " + col + " DESC LIMIT 1", String.class, head + "%");
        int seq = 1;
        if (!rows.isEmpty()) {
            String tail = rows.get(0).substring(head.length());
            try {
                seq = Integer.parseInt(tail) + 1;
            } catch (NumberFormatException ignore) {
                seq = 1;
            }
        }
        return head + String.format("%04d", seq);
    }

    private Map<String, Object> headOf(String table, String pk, Long id) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM " + table + " WHERE " + pk + "=?", id);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private Map<String, Object> batchOf(Long batchId) {
        if (batchId == null) return null;
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM pe_reagent_batch WHERE batch_id=?", batchId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private Map<String, Object> reagent(Long reagentId) {
        if (reagentId == null) return null;
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT reagent_code, reagent_name FROM pe_reagent WHERE reagent_id=?",
                reagentId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private static Map<String, Object> page(List<Map<String, Object>> list, Integer total, int page, int size) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("list", list);
        out.put("total", total == null ? 0 : total);
        out.put("page", Math.max(page, 1));
        out.put("size", size);
        return out;
    }

    private int count(String sql) {
        try {
            Integer n = jdbc.queryForObject(sql, Integer.class);
            return n == null ? 0 : n;
        } catch (Exception e) {
            log.warn("[REAGENT-DOC] 计数失败: {}", e.getMessage());
            return 0;
        }
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> maps(Object o) {
        if (o instanceof List<?> l) {
            List<Map<String, Object>> out = new ArrayList<>();
            for (Object x : l) {
                if (x instanceof Map<?, ?> m) out.add((Map<String, Object>) m);
            }
            return out;
        }
        return new ArrayList<>();
    }

    private static boolean notEmpty(String s) {
        return s != null && !s.trim().isEmpty();
    }

    private static String like(String s) {
        return "%" + s.trim() + "%";
    }

    private static String or(String a, String b) {
        return a == null || a.isEmpty() ? (b == null ? "" : b) : a;
    }

    private static String emptyToNull(String s) {
        return s == null || s.trim().isEmpty() ? null : s.trim();
    }

    private static String plain(BigDecimal d) {
        return d == null ? "0" : d.stripTrailingZeros().toPlainString();
    }

    private static BigDecimal decimal(Object o) {
        BigDecimal d = num(o);
        return d == null ? BigDecimal.ZERO : d;
    }

    private static BigDecimal num(Object o) {
        if (o == null) return null;
        if (o instanceof BigDecimal b) return b;
        if (o instanceof Number n) return BigDecimal.valueOf(n.doubleValue());
        String s = String.valueOf(o).trim();
        if (s.isEmpty()) return null;
        try {
            return new BigDecimal(s);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Long longOf(Object o) {
        if (o == null) return null;
        if (o instanceof Number n) return n.longValue();
        String s = String.valueOf(o).trim();
        if (s.isEmpty()) return null;
        try {
            return Long.valueOf(s);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Long lngVal(Object o) {
        return longOf(o);
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }
}
