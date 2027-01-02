package com.hms.admin.controller;

import com.hms.common.core.R;
import com.hms.service.v2.SysParamService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * S3 / N5 医保结算与目录匹配（表 + 页面先行，接口留 adapter）。
 *
 * <p>公立医院体检中心的准入门槛是「能报盘、能对账、能解释拒付」，而当地医保接口规范
 * 往往要等项目进场才拿到。所以这一版先把**结构**建起来：目录映射（本地项目 → 医保编码
 * / 甲乙丙类 / 自付比例 / 限价）、结算单的医保区段（纳入范围 / 自付 / 统筹 / 个人账户 /
 * 现金）、拒付台账；上传动作统一走 {@link #upload}，由参数 {@code medicare.adapter}
 * 决定用哪条通道，未配置时明确返回「未就绪」，绝不假装成功。</p>
 *
 * <p>计算口径（简化，真实金额以回执为准）：甲类按限价纳入、乙类先按 self_ratio 自付
 * 再纳入、丙类与未匹配项目全额自付；统筹 = 纳入金额 × {@code medicare.fund.ratio}%，
 * 剩余计入个人自付。</p>
 */
@RestController
@RequestMapping("/admin/v2/medicare-settle")
@Tag(name = "医保结算", description = "医保目录映射 + 医保结算单 + 拒付台账")
public class MedicareSettleController {

    private static final Logger log = LoggerFactory.getLogger(MedicareSettleController.class);
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final DateTimeFormatter MINUTE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final JdbcTemplate jdbc;
    private final SysParamService params;

    public MedicareSettleController(JdbcTemplate jdbc, SysParamService params) {
        this.jdbc = jdbc;
        this.params = params;
    }

    // ==================== 看板 ====================

    @GetMapping("/summary")
    @Operation(summary = "医保看板")
    public R<Map<String, Object>> summary() {
        Map<String, Object> out = new LinkedHashMap<>();
        long inst = SysParamService.DEFAULT_INSTITUTION_ID;
        out.put("settleMonth", count("SELECT COUNT(*) FROM pe_medicare_settle WHERE status=1 "
                + "AND DATE_FORMAT(create_time,'%Y-%m')=DATE_FORMAT(CURDATE(),'%Y-%m')"));
        out.put("fundMonth", money("SELECT IFNULL(SUM(fund_amount),0) FROM pe_medicare_settle WHERE status=1 "
                + "AND DATE_FORMAT(create_time,'%Y-%m')=DATE_FORMAT(CURDATE(),'%Y-%m')"));
        out.put("selfMonth", money("SELECT IFNULL(SUM(self_amount),0) FROM pe_medicare_settle WHERE status=1 "
                + "AND DATE_FORMAT(create_time,'%Y-%m')=DATE_FORMAT(CURDATE(),'%Y-%m')"));
        out.put("unupload", count("SELECT COUNT(*) FROM pe_medicare_settle WHERE status=1 AND upload_status IN (0,1)"));
        out.put("rejectOpen", count("SELECT COUNT(*) FROM pe_medicare_reject WHERE handle_status=0"));
        out.put("catalogCount", count("SELECT COUNT(*) FROM pe_medicare_catalog WHERE status=1"));
        out.put("adapter", nz(params.get(inst, SysParamService.KEY_MEDICARE_ADAPTER)));
        out.put("fundRatio", nz(params.get(inst, SysParamService.KEY_MEDICARE_FUND_RATIO)));
        return R.ok(out);
    }

    // ==================== 目录映射 ====================

    @GetMapping("/catalog/list")
    @Operation(summary = "医保目录映射清单")
    public R<Map<String, Object>> catalogList(@RequestParam(required = false) String type,
                                              @RequestParam(required = false) String keyword,
                                              @RequestParam(required = false) Integer status,
                                              @RequestParam(defaultValue = "1") int page,
                                              @RequestParam(defaultValue = "20") int size) {
        List<Object> args = new ArrayList<>();
        StringBuilder where = new StringBuilder(" WHERE 1=1");
        if (notEmpty(type)) { where.append(" AND catalog_type=?"); args.add(type); }
        if (status != null) { where.append(" AND status=?"); args.add(status); }
        if (notEmpty(keyword)) {
            where.append(" AND (item_code LIKE ? OR item_name LIKE ? OR yb_code LIKE ? OR yb_name LIKE ?)");
            String k = like(keyword);
            args.add(k); args.add(k); args.add(k); args.add(k);
        }
        Integer total = jdbc.queryForObject("SELECT COUNT(*) FROM pe_medicare_catalog" + where, Integer.class, args.toArray());
        args.add((Math.max(page, 1) - 1) * size);
        args.add(size);
        List<Map<String, Object>> list = jdbc.queryForList(
                "SELECT id, catalog_type AS catalogType, item_code AS itemCode, item_name AS itemName, "
                        + "yb_code AS ybCode, yb_name AS ybName, yb_category AS ybCategory, self_ratio AS selfRatio, "
                        + "limit_price AS limitPrice, status, remark, "
                        + "DATE_FORMAT(create_time,'%Y-%m-%d %H:%i') AS createTime "
                        + "FROM pe_medicare_catalog" + where + " ORDER BY id DESC LIMIT ?,?", args.toArray());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("list", list);
        out.put("total", total == null ? 0 : total);
        out.put("page", page);
        out.put("size", size);
        return R.ok(out);
    }

    @GetMapping("/catalog/options")
    @Operation(summary = "本地项目下拉（含是否已建医保映射）")
    public R<List<Map<String, Object>>> catalogOptions(@RequestParam(required = false) String keyword,
                                                       @RequestParam(defaultValue = "80") int size) {
        List<Object> args = new ArrayList<>();
        StringBuilder sql = new StringBuilder(
                "SELECT i.item_code AS itemCode, i.item_name AS itemName, i.dept_name AS deptName, i.price, "
                        + "c.id AS catalogId, c.yb_code AS ybCode, c.yb_category AS ybCategory "
                        + "FROM pe_exam_item i LEFT JOIN pe_medicare_catalog c "
                        + "ON c.catalog_type='ITEM' AND c.item_code=i.item_code AND c.status=1 WHERE i.status_flag=1");
        if (notEmpty(keyword)) {
            sql.append(" AND (i.item_code LIKE ? OR i.item_name LIKE ? OR i.pinyin_code LIKE ?)");
            String k = like(keyword);
            args.add(k); args.add(k); args.add(k);
        }
        sql.append(" ORDER BY c.id IS NULL DESC, i.item_code LIMIT ?");
        args.add(Math.min(Math.max(size, 1), 300));
        return R.ok(jdbc.queryForList(sql.toString(), args.toArray()));
    }

    @PostMapping("/catalog/save")
    @Operation(summary = "保存医保目录映射")
    public R<Map<String, Object>> catalogSave(@RequestBody Map<String, Object> body) {
        Long id = longOf(body.get("id"));
        String itemCode = str(body.get("itemCode"));
        String itemName = str(body.get("itemName"));
        if (itemCode.isEmpty()) return R.fail("40000", "请选择本地项目");
        if (itemName.isEmpty()) {
            List<Map<String, Object>> it = jdbc.queryForList(
                    "SELECT item_name FROM pe_exam_item WHERE item_code=? LIMIT 1", itemCode);
            itemName = it.isEmpty() ? itemCode : str(it.get(0).get("item_name"));
        }
        String type = nz(str(body.get("catalogType"))).isEmpty() ? "ITEM" : str(body.get("catalogType"));
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("catalogType", type);
        row.put("itemCode", itemCode);
        row.put("itemName", itemName);
        row.put("ybCode", str(body.get("ybCode")));
        row.put("ybName", str(body.get("ybName")));
        row.put("ybCategory", nz(str(body.get("ybCategory"))).isEmpty() ? "乙" : str(body.get("ybCategory")));
        row.put("selfRatio", dec(body.get("selfRatio")));
        row.put("limitPrice", dec(body.get("limitPrice")));
        row.put("status", body.get("status") == null ? 1 : (int) num(body.get("status")));
        row.put("remark", str(body.get("remark")));
        row.put("creator", str(body.get("operator")));
        try {
            if (id == null) {
                jdbc.update("INSERT INTO pe_medicare_catalog (catalog_type,item_code,item_name,yb_code,yb_name,"
                                + "yb_category,self_ratio,limit_price,status,remark,creator) VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                        row.get("catalogType"), row.get("itemCode"), row.get("itemName"), row.get("ybCode"),
                        row.get("ybName"), row.get("ybCategory"), row.get("selfRatio"), row.get("limitPrice"),
                        row.get("status"), row.get("remark"), row.get("creator"));
                id = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
            } else {
                jdbc.update("UPDATE pe_medicare_catalog SET item_code=?, item_name=?, yb_code=?, yb_name=?, "
                                + "yb_category=?, self_ratio=?, limit_price=?, status=?, remark=? WHERE id=?",
                        row.get("itemCode"), row.get("itemName"), row.get("ybCode"), row.get("ybName"),
                        row.get("ybCategory"), row.get("selfRatio"), row.get("limitPrice"), row.get("status"),
                        row.get("remark"), id);
            }
        } catch (Exception e) {
            String m = e.getMessage() == null ? "" : e.getMessage();
            if (m.contains("uk_yb_catalog") || m.contains("Duplicate")) {
                return R.fail("40000", "该项目已有医保映射，请直接修改已有映射");
            }
            throw e;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", id);
        return R.ok(out);
    }

    @PostMapping("/catalog/delete")
    @Operation(summary = "删除医保目录映射")
    public R<Map<String, Object>> catalogDelete(@RequestBody Map<String, Object> body) {
        Long id = longOf(body.get("id"));
        if (id == null) return R.fail("40000", "缺少 id");
        jdbc.update("DELETE FROM pe_medicare_catalog WHERE id=?", id);
        return R.ok(new LinkedHashMap<>());
    }

    @GetMapping("/catalog/unmatched")
    @Operation(summary = "未建映射的本地项目（按项目数估算缺口）")
    public R<Map<String, Object>> unmatched(@RequestParam(defaultValue = "1") int page,
                                            @RequestParam(defaultValue = "20") int size) {
        Integer total = jdbc.queryForObject("SELECT COUNT(*) FROM pe_exam_item i WHERE i.status_flag=1 "
                + "AND NOT EXISTS (SELECT 1 FROM pe_medicare_catalog c WHERE c.catalog_type='ITEM' "
                + "AND c.item_code=i.item_code AND c.status=1)", Integer.class);
        List<Map<String, Object>> list = jdbc.queryForList(
                "SELECT i.item_code AS itemCode, i.item_name AS itemName, i.dept_name AS deptName "
                        + "FROM pe_exam_item i WHERE i.status_flag=1 "
                        + "AND NOT EXISTS (SELECT 1 FROM pe_medicare_catalog c WHERE c.catalog_type='ITEM' "
                        + "AND c.item_code=i.item_code AND c.status=1) ORDER BY i.item_code LIMIT ?,?",
                (Math.max(page, 1) - 1) * size, size);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("list", list);
        out.put("total", total == null ? 0 : total);
        return R.ok(out);
    }

    // ==================== 结算单 ====================

    @GetMapping("/settle/list")
    @Operation(summary = "医保结算单清单")
    public R<Map<String, Object>> settleList(@RequestParam(required = false) Integer uploadStatus,
                                             @RequestParam(required = false) Integer status,
                                             @RequestParam(required = false) String keyword,
                                             @RequestParam(defaultValue = "1") int page,
                                             @RequestParam(defaultValue = "20") int size) {
        List<Object> args = new ArrayList<>();
        StringBuilder where = new StringBuilder(" WHERE 1=1");
        if (uploadStatus != null) { where.append(" AND upload_status=?"); args.add(uploadStatus); }
        if (status != null) { where.append(" AND status=?"); args.add(status); }
        if (notEmpty(keyword)) {
            where.append(" AND (settle_no LIKE ? OR settlement_no LIKE ? OR visit_no LIKE ? OR pe_no LIKE ? OR person_name LIKE ?)");
            String k = like(keyword);
            for (int i = 0; i < 5; i++) args.add(k);
        }
        Integer total = jdbc.queryForObject("SELECT COUNT(*) FROM pe_medicare_settle" + where, Integer.class, args.toArray());
        args.add((Math.max(page, 1) - 1) * size);
        args.add(size);
        List<Map<String, Object>> list = jdbc.queryForList(
                "SELECT id, settle_no AS settleNo, settlement_no AS settlementNo, visit_no AS visitNo, pe_no AS peNo, "
                        + "person_name AS personName, insurance_type AS insuranceType, insurance_no AS insuranceNo, "
                        + "total_amount AS totalAmount, yb_amount AS ybAmount, self_amount AS selfAmount, "
                        + "fund_amount AS fundAmount, account_amount AS accountAmount, cash_amount AS cashAmount, "
                        + "fund_ratio AS fundRatio, upload_status AS uploadStatus, receipt_no AS receiptNo, "
                        + "DATE_FORMAT(upload_time,'%Y-%m-%d %H:%i') AS uploadTime, adapter_code AS adapterCode, "
                        + "error_msg AS errorMsg, status, void_reason AS voidReason, operator, "
                        + "DATE_FORMAT(create_time,'%Y-%m-%d %H:%i') AS createTime "
                        + "FROM pe_medicare_settle" + where + " ORDER BY id DESC LIMIT ?,?", args.toArray());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("list", list);
        out.put("total", total == null ? 0 : total);
        out.put("page", page);
        out.put("size", size);
        return R.ok(out);
    }

    @GetMapping("/settle/detail")
    @Operation(summary = "医保结算单详情（含明细）")
    public R<Map<String, Object>> settleDetail(@RequestParam Long id) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, settle_no AS settleNo, settlement_id AS settlementId, settlement_no AS settlementNo, "
                        + "visit_no AS visitNo, pe_no AS peNo, person_name AS personName, id_card_no AS idCardNo, "
                        + "insurance_type AS insuranceType, insurance_no AS insuranceNo, total_amount AS totalAmount, "
                        + "yb_amount AS ybAmount, self_amount AS selfAmount, fund_amount AS fundAmount, "
                        + "account_amount AS accountAmount, cash_amount AS cashAmount, fund_ratio AS fundRatio, "
                        + "upload_status AS uploadStatus, receipt_no AS receiptNo, adapter_code AS adapterCode, "
                        + "DATE_FORMAT(upload_time,'%Y-%m-%d %H:%i') AS uploadTime, error_msg AS errorMsg, "
                        + "status, void_reason AS voidReason, operator, remark, "
                        + "DATE_FORMAT(create_time,'%Y-%m-%d %H:%i') AS createTime "
                        + "FROM pe_medicare_settle WHERE id=?", id);
        if (rows.isEmpty()) return R.fail("40400", "医保结算单不存在");
        Map<String, Object> head = rows.get(0);
        head.put("items", jdbc.queryForList(
                "SELECT id, item_code AS itemCode, item_name AS itemName, yb_code AS ybCode, yb_category AS ybCategory, "
                        + "self_ratio AS selfRatio, amount, yb_amount AS ybAmount, self_amount AS selfAmount, "
                        + "fund_amount AS fundAmount, matched, remark "
                        + "FROM pe_medicare_settle_item WHERE settle_id=? ORDER BY id", id));
        return R.ok(head);
    }

    @PostMapping("/settle/preview")
    @Operation(summary = "医保试算（不落库）")
    public R<Map<String, Object>> settlePreview(@RequestBody Map<String, Object> body) {
        long inst = SysParamService.DEFAULT_INSTITUTION_ID;
        BigDecimal ratio = dec(body.get("fundRatio"));
        if (ratio == null) {
            String p = nz(params.get(inst, SysParamService.KEY_MEDICARE_FUND_RATIO));
            ratio = p.isEmpty() ? new BigDecimal("70") : dec(p);
        }
        return R.ok(calc(maps(body.get("items")), ratio));
    }

    @PostMapping("/settle/save")
    @Operation(summary = "保存医保结算单")
    public R<Map<String, Object>> settleSave(@RequestBody Map<String, Object> body) {
        Long id = longOf(body.get("id"));
        String visitNo = str(body.get("visitNo"));
        if (visitNo.isEmpty()) return R.fail("40000", "请填写就诊号");
        List<Map<String, Object>> items = maps(body.get("items"));
        if (items.isEmpty()) return R.fail("40000", "请至少添加一行结算明细");
        long inst = SysParamService.DEFAULT_INSTITUTION_ID;
        BigDecimal ratio = dec(body.get("fundRatio"));
        if (ratio == null) {
            String p = nz(params.get(inst, SysParamService.KEY_MEDICARE_FUND_RATIO));
            ratio = p.isEmpty() ? new BigDecimal("70") : dec(p);
        }
        Map<String, Object> calc = calc(items, ratio);
        BigDecimal total = dec(calc.get("totalAmount"));
        BigDecimal fund = dec(calc.get("fundAmount"));
        BigDecimal self = dec(calc.get("selfAmount"));
        BigDecimal account = dec(body.get("accountAmount"));
        if (account == null) {
            boolean useAccount = "true".equalsIgnoreCase(nz(params.get(inst, SysParamService.KEY_MEDICARE_ACCOUNT_DEFAULT)));
            account = useAccount ? self : BigDecimal.ZERO;
        }
        if (account.compareTo(self) > 0) account = self;
        BigDecimal cash = self.subtract(account);
        String settleNo = str(body.get("settleNo"));
        if (id == null) {
            settleNo = nextNo("YB", "pe_medicare_settle");
        } else {
            // 改单不动单号：以库里的号为准
            List<Map<String, Object>> noRow = jdbc.queryForList(
                    "SELECT settle_no FROM pe_medicare_settle WHERE id=?", id);
            if (!noRow.isEmpty()) settleNo = str(noRow.get(0).get("settle_no"));
        }

        Integer uploadStatus = 0;
        if (id != null) {
            List<Map<String, Object>> old = jdbc.queryForList(
                    "SELECT upload_status FROM pe_medicare_settle WHERE id=?", id);
            if (!old.isEmpty()) uploadStatus = (int) num(old.get(0).get("upload_status"));
            if (uploadStatus == 2) return R.fail("40000", "该结算单已上传成功，不能修改；如需调整请作废后重开");
            jdbc.update("UPDATE pe_medicare_settle SET settlement_id=?, settlement_no=?, visit_no=?, pe_no=?, "
                            + "person_name=?, id_card_no=?, insurance_type=?, insurance_no=?, total_amount=?, "
                            + "yb_amount=?, self_amount=?, fund_amount=?, account_amount=?, cash_amount=?, "
                            + "fund_ratio=?, operator=?, remark=? WHERE id=?",
                    longOf(body.get("settlementId")), str(body.get("settlementNo")), visitNo,
                    str(body.get("peNo")), str(body.get("personName")), str(body.get("idCardNo")),
                    nz(str(body.get("insuranceType"))).isEmpty() ? "EMPLOYEE" : str(body.get("insuranceType")),
                    str(body.get("insuranceNo")), total, dec(calc.get("ybAmount")), self, fund, account, cash,
                    ratio, str(body.get("operator")), str(body.get("remark")), id);
            jdbc.update("DELETE FROM pe_medicare_settle_item WHERE settle_id=?", id);
        } else {
            jdbc.update("INSERT INTO pe_medicare_settle (settle_no, settlement_id, settlement_no, visit_no, pe_no, "
                            + "person_name, id_card_no, insurance_type, insurance_no, total_amount, yb_amount, self_amount, "
                            + "fund_amount, account_amount, cash_amount, fund_ratio, upload_status, status, operator, remark) "
                            + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,0,1,?,?)",
                    settleNo, longOf(body.get("settlementId")), str(body.get("settlementNo")), visitNo,
                    str(body.get("peNo")), str(body.get("personName")), str(body.get("idCardNo")),
                    nz(str(body.get("insuranceType"))).isEmpty() ? "EMPLOYEE" : str(body.get("insuranceType")),
                    str(body.get("insuranceNo")), total, dec(calc.get("ybAmount")), self, fund, account, cash,
                    ratio, str(body.get("operator")), str(body.get("remark")));
            id = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
        }
        List<Map<String, Object>> rows = maps(calc.get("items"));
        for (Map<String, Object> it : rows) {
            jdbc.update("INSERT INTO pe_medicare_settle_item (settle_id, item_code, item_name, yb_code, yb_category, "
                            + "self_ratio, amount, yb_amount, self_amount, fund_amount, matched, remark) "
                            + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",
                    id, it.get("itemCode"), it.get("itemName"), it.get("ybCode"), it.get("ybCategory"),
                    it.get("selfRatio"), it.get("amount"), it.get("ybAmount"), it.get("selfAmount"),
                    it.get("fundAmount"), it.get("matched"), it.get("remark"));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", id);
        out.put("settleNo", settleNo);
        out.putAll(calc);
        return R.ok(out);
    }

    @PostMapping("/settle/upload")
    @Operation(summary = "上传医保（按 medicare.adapter 选择通道）")
    public R<Map<String, Object>> settleUpload(@RequestBody Map<String, Object> body) {
        Long id = longOf(body.get("settleId"));
        if (id == null) return R.fail("40000", "缺少 settleId");
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, settle_no, visit_no, total_amount, fund_amount, upload_status, status "
                        + "FROM pe_medicare_settle WHERE id=?", id);
        if (rows.isEmpty()) return R.fail("40400", "医保结算单不存在");
        Map<String, Object> s = rows.get(0);
        if (num(s.get("status")) != 1) return R.fail("40000", "已作废的结算单不能上传");
        if (num(s.get("upload_status")) == 2) return R.fail("40000", "该结算单已上传成功，无需重复上传");
        long inst = SysParamService.DEFAULT_INSTITUTION_ID;
        String adapter = nz(params.get(inst, SysParamService.KEY_MEDICARE_ADAPTER));
        if (adapter.isEmpty()) adapter = SysParamService.DEFAULT_MEDICARE_ADAPTER;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("adapter", adapter);
        if ("NONE".equalsIgnoreCase(adapter)) {
            jdbc.update("UPDATE pe_medicare_settle SET adapter_code='NONE', "
                    + "error_msg='医保上传通道未配置（medicare.adapter=NONE）' WHERE id=?", id);
            return R.fail("40000", "医保上传通道未配置（系统参数 medicare.adapter=NONE）：本次只保留本地台账，"
                    + "拿到当地接口规范后配置通道再上传");
        }
        if ("HIS".equalsIgnoreCase(adapter)) {
            jdbc.update("UPDATE pe_medicare_settle SET adapter_code='HIS', "
                    + "error_msg='HIS 通道未接入' WHERE id=?", id);
            return R.fail("40000", "HIS/医保前置机通道尚未接入：请先提供服务地址、机构编码与报盘格式");
        }
        // MOCK：本地生成回执号，仅用于演示与回归，不代表真实报盘
        String receipt = "MOCK" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMddHHmmss")) + id;
        jdbc.update("UPDATE pe_medicare_settle SET upload_status=2, receipt_no=?, upload_time=NOW(), "
                + "adapter_code='MOCK', error_msg=NULL WHERE id=?", receipt, id);
        out.put("receiptNo", receipt);
        out.put("uploadStatus", 2);
        out.put("mock", true);
        log.info("医保结算单 {} 走 MOCK 通道上传，回执 {}", s.get("settle_no"), receipt);
        return R.ok(out);
    }

    @PostMapping("/settle/cancel")
    @Operation(summary = "作废医保结算单")
    public R<Map<String, Object>> settleCancel(@RequestBody Map<String, Object> body) {
        Long id = longOf(body.get("id"));
        String reason = str(body.get("reason"));
        if (id == null) return R.fail("40000", "缺少 id");
        if (reason.isEmpty()) return R.fail("40000", "请填写作废原因");
        jdbc.update("UPDATE pe_medicare_settle SET status=2, void_reason=? WHERE id=?", reason, id);
        return R.ok(new LinkedHashMap<>());
    }

    // ==================== 拒付台账 ====================

    @GetMapping("/reject/list")
    @Operation(summary = "拒付台账")
    public R<Map<String, Object>> rejectList(@RequestParam(required = false) Integer handleStatus,
                                             @RequestParam(required = false) String keyword,
                                             @RequestParam(defaultValue = "1") int page,
                                             @RequestParam(defaultValue = "20") int size) {
        List<Object> args = new ArrayList<>();
        StringBuilder where = new StringBuilder(" WHERE 1=1");
        if (handleStatus != null) { where.append(" AND handle_status=?"); args.add(handleStatus); }
        if (notEmpty(keyword)) {
            where.append(" AND (settle_no LIKE ? OR visit_no LIKE ? OR pe_no LIKE ? OR reject_reason LIKE ?)");
            String k = like(keyword);
            for (int i = 0; i < 4; i++) args.add(k);
        }
        Integer total = jdbc.queryForObject("SELECT COUNT(*) FROM pe_medicare_reject" + where, Integer.class, args.toArray());
        args.add((Math.max(page, 1) - 1) * size);
        args.add(size);
        List<Map<String, Object>> list = jdbc.queryForList(
                "SELECT id, settle_id AS settleId, settle_no AS settleNo, visit_no AS visitNo, pe_no AS peNo, "
                        + "reject_code AS rejectCode, reject_reason AS rejectReason, reject_amount AS rejectAmount, "
                        + "handle_status AS handleStatus, handler, "
                        + "DATE_FORMAT(handle_time,'%Y-%m-%d %H:%i') AS handleTime, handle_note AS handleNote, operator, "
                        + "DATE_FORMAT(create_time,'%Y-%m-%d %H:%i') AS createTime "
                        + "FROM pe_medicare_reject" + where + " ORDER BY id DESC LIMIT ?,?", args.toArray());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("list", list);
        out.put("total", total == null ? 0 : total);
        out.put("page", page);
        out.put("size", size);
        return R.ok(out);
    }

    @PostMapping("/reject/save")
    @Operation(summary = "登记拒付")
    public R<Map<String, Object>> rejectSave(@RequestBody Map<String, Object> body) {
        String reason = str(body.get("rejectReason"));
        if (reason.isEmpty()) return R.fail("40000", "请填写拒付原因");
        BigDecimal amount = dec(body.get("rejectAmount"));
        if (amount == null) amount = BigDecimal.ZERO;
        Long settleId = longOf(body.get("settleId"));
        String settleNo = str(body.get("settleNo"));
        String visitNo = str(body.get("visitNo"));
        String peNo = str(body.get("peNo"));
        if (settleId != null) {
            List<Map<String, Object>> s = jdbc.queryForList(
                    "SELECT settle_no, visit_no, pe_no FROM pe_medicare_settle WHERE id=?", settleId);
            if (!s.isEmpty()) {
                settleNo = str(s.get(0).get("settle_no"));
                visitNo = str(s.get(0).get("visit_no"));
                peNo = str(s.get(0).get("pe_no"));
                jdbc.update("UPDATE pe_medicare_settle SET upload_status=3, error_msg=? WHERE id=?",
                        "拒付：" + reason, settleId);
            }
        }
        jdbc.update("INSERT INTO pe_medicare_reject (settle_id, settle_no, visit_no, pe_no, reject_code, "
                        + "reject_reason, reject_amount, handle_status, operator) VALUES (?,?,?,?,?,?,?,0,?)",
                settleId, settleNo, visitNo, peNo, str(body.get("rejectCode")), reason, amount,
                str(body.get("operator")));
        Long id = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", id);
        return R.ok(out);
    }

    @PostMapping("/reject/handle")
    @Operation(summary = "处理拒付（整改/申诉/放弃）")
    public R<Map<String, Object>> rejectHandle(@RequestBody Map<String, Object> body) {
        Long id = longOf(body.get("id"));
        Integer status = body.get("handleStatus") == null ? null : (int) num(body.get("handleStatus"));
        if (id == null) return R.fail("40000", "缺少 id");
        if (status == null || status < 1 || status > 3) return R.fail("40000", "处理结果只能是 1 已整改 / 2 已申诉 / 3 放弃");
        jdbc.update("UPDATE pe_medicare_reject SET handle_status=?, handler=?, handle_time=NOW(), handle_note=? WHERE id=?",
                status, str(body.get("handler")), str(body.get("handleNote")), id);
        return R.ok(new LinkedHashMap<>());
    }

    // ==================== 计算与工具 ====================

    /**
     * 医保区段试算：逐行按目录匹配（甲/乙/丙 + 限价 + 先行自付）算纳入范围，再按统筹比例拆分。
     */
    private Map<String, Object> calc(List<Map<String, Object>> items, BigDecimal fundRatio) {
        BigDecimal total = BigDecimal.ZERO;
        BigDecimal ybSum = BigDecimal.ZERO;
        BigDecimal selfSum = BigDecimal.ZERO;
        BigDecimal fundSum = BigDecimal.ZERO;
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Map<String, Object> it : items) {
            String itemCode = str(it.get("itemCode"));
            String itemName = str(it.get("itemName"));
            BigDecimal amount = dec(it.get("amount"));
            if (amount == null) amount = BigDecimal.ZERO;
            Map<String, Object> cat = null;
            if (!itemCode.isEmpty()) {
                List<Map<String, Object>> cs = jdbc.queryForList(
                        "SELECT yb_code, yb_name, yb_category, self_ratio, limit_price FROM pe_medicare_catalog "
                                + "WHERE catalog_type='ITEM' AND item_code=? AND status=1 LIMIT 1", itemCode);
                if (!cs.isEmpty()) cat = cs.get(0);
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("itemCode", itemCode);
            row.put("itemName", itemName);
            row.put("amount", amount.setScale(2, RoundingMode.HALF_UP));
            row.put("remark", str(it.get("remark")));
            if (cat == null) {
                // 未匹配目录：全额自付
                row.put("matched", 0);
                row.put("ybCode", "");
                row.put("ybCategory", "");
                row.put("selfRatio", BigDecimal.ZERO);
                row.put("ybAmount", BigDecimal.ZERO.setScale(2));
                row.put("selfAmount", amount.setScale(2, RoundingMode.HALF_UP));
                row.put("fundAmount", BigDecimal.ZERO.setScale(2));
            } else {
                String category = nz(str(cat.get("yb_category")));
                BigDecimal ratio = dec(cat.get("self_ratio"));
                if (ratio == null) ratio = BigDecimal.ZERO;
                BigDecimal limit = dec(cat.get("limit_price"));
                BigDecimal ybBase = amount;
                if (limit != null && limit.compareTo(BigDecimal.ZERO) > 0 && amount.compareTo(limit) > 0) {
                    ybBase = limit;  // 超出限价部分自付
                }
                BigDecimal fund;
                BigDecimal ybAmount;
                if ("丙".equals(category)) {
                    ybAmount = BigDecimal.ZERO;
                    fund = BigDecimal.ZERO;
                } else if ("乙".equals(category)) {
                    BigDecimal preSelf = ybBase.multiply(ratio).divide(new BigDecimal("100"), 2, RoundingMode.HALF_UP);
                    ybAmount = ybBase.subtract(preSelf);
                    fund = ybAmount.multiply(fundRatio).divide(new BigDecimal("100"), 2, RoundingMode.HALF_UP);
                } else {
                    ybAmount = ybBase;
                    fund = ybBase.multiply(fundRatio).divide(new BigDecimal("100"), 2, RoundingMode.HALF_UP);
                }
                row.put("matched", 1);
                row.put("ybCode", str(cat.get("yb_code")));
                row.put("ybCategory", category);
                row.put("selfRatio", ratio);
                row.put("ybAmount", ybAmount.setScale(2, RoundingMode.HALF_UP));
                row.put("fundAmount", fund.setScale(2, RoundingMode.HALF_UP));
                row.put("selfAmount", amount.subtract(fund).setScale(2, RoundingMode.HALF_UP));
            }
            total = total.add(amount);
            ybSum = ybSum.add(dec(row.get("ybAmount")));
            selfSum = selfSum.add(dec(row.get("selfAmount")));
            fundSum = fundSum.add(dec(row.get("fundAmount")));
            rows.add(row);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("totalAmount", total.setScale(2, RoundingMode.HALF_UP));
        out.put("ybAmount", ybSum.setScale(2, RoundingMode.HALF_UP));
        out.put("selfAmount", selfSum.setScale(2, RoundingMode.HALF_UP));
        out.put("fundAmount", fundSum.setScale(2, RoundingMode.HALF_UP));
        out.put("fundRatio", fundRatio);
        out.put("items", rows);
        return out;
    }

    /** 单号生成：前缀-日期-四位流水（当天）。 */
    private String nextNo(String prefix, String table) {
        String day = LocalDate.now().format(DateTimeFormatter.ofPattern("yyyyMMdd"));
        String like = prefix + "-" + day + "-%";
        List<String> nos = jdbc.queryForList(
                "SELECT " + ("pe_medicare_settle".equals(table) ? "settle_no" : "settle_no")
                        + " FROM " + table + " WHERE settle_no LIKE ? ORDER BY id DESC LIMIT 1", String.class, like);
        int seq = 1;
        if (!nos.isEmpty() && nos.get(0) != null && nos.get(0).length() >= 4) {
            String s = nos.get(0);
            try {
                seq = Integer.parseInt(s.substring(s.length() - 4)) + 1;
            } catch (Exception ignore) {
                seq = 1;
            }
        }
        return prefix + "-" + day + "-" + String.format("%04d", seq);
    }

    private Integer count(String sql) {
        Integer n = jdbc.queryForObject(sql, Integer.class);
        return n == null ? 0 : n;
    }

    private BigDecimal money(String sql) {
        BigDecimal n = jdbc.queryForObject(sql, BigDecimal.class);
        return n == null ? BigDecimal.ZERO.setScale(2) : n;
    }

    private static String like(String s) {
        return "%" + (s == null ? "" : s.trim()) + "%";
    }

    private static boolean notEmpty(String s) {
        return s != null && !s.trim().isEmpty();
    }

    private static String nz(String s) {
        return s == null ? "" : s.trim();
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }

    private static BigDecimal dec(Object o) {
        if (o == null) return null;
        if (o instanceof BigDecimal) return (BigDecimal) o;
        String s = String.valueOf(o).trim();
        if (s.isEmpty()) return null;
        try {
            return new BigDecimal(s);
        } catch (Exception e) {
            return null;
        }
    }

    private static long num(Object o) {
        if (o == null) return 0L;
        if (o instanceof Number) return ((Number) o).longValue();
        try {
            return Long.parseLong(String.valueOf(o).trim());
        } catch (Exception e) {
            return 0L;
        }
    }

    private static Long longOf(Object o) {
        if (o == null) return null;
        String s = String.valueOf(o).trim();
        if (s.isEmpty() || "null".equalsIgnoreCase(s)) return null;
        try {
            return Long.parseLong(s);
        } catch (Exception e) {
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> maps(Object o) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (o instanceof List) {
            for (Object it : (List<Object>) o) {
                if (it instanceof Map) out.add((Map<String, Object>) it);
            }
        }
        return out;
    }
}
