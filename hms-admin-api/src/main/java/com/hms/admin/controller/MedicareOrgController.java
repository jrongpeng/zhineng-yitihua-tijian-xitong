package com.hms.admin.controller;

import com.hms.common.core.R;
import com.hms.security.context.LoginUser;
import com.hms.security.context.LoginUserContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.time.LocalDate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * 单位业务扩展接口：名单导入 / 单位套餐 / 套餐分配 / 单位结算（P10-P13）。
 *
 * @author hms
 */
@RestController
@RequestMapping("/api/medicare")
@Tag(name = "单位业务", description = "名单导入 / 单位套餐 / 分配 / 结算")
public class MedicareOrgController {

    private final JdbcTemplate jdbc;
    private final AtomicLong idSeq = new AtomicLong(System.currentTimeMillis() + 1_000_000L);

    public MedicareOrgController(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    private static String s(Object o, String d) { return o == null ? d : String.valueOf(o); }
    private static Object nullIfEmpty(String v) { return v == null || v.isEmpty() ? null : v; }
    private static int i(Object o, int d) { return o == null ? d : ((Number) o).intValue(); }
    private static BigDecimal bd(Object o) {
        if (o == null) return BigDecimal.ZERO;
        return new BigDecimal(String.valueOf(o));
    }
    private static Map<String, Object> m(Object... kv) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int k = 0; k < kv.length; k += 2) map.put(String.valueOf(kv[k]), kv[k + 1]);
        return map;
    }
    private long nextId() { return idSeq.incrementAndGet(); }
    private String operator() {
        LoginUser u = LoginUserContext.get();
        return u == null || u.getUsername() == null ? "系统" : u.getUsername();
    }
    private String now() { return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new Date()); }

    /** 体检号生成（对齐现场登记规则）：体检类型序号 + yyyyMMdd + 4 位流水，默认健康体检序号 1。 */
    private String genVisitNo(String examType, java.util.Set<String> used) {
        String seq = "1";
        if (examType != null) {
            String t = examType.toUpperCase();
            if (t.startsWith("OCCUP")) seq = "2";
            else if (t.startsWith("CERT")) seq = "3";
            else if (t.startsWith("STUDENT")) seq = "4";
        }
        String day = new SimpleDateFormat("yyyyMMdd").format(new Date());
        String prefix = seq + day;
        int next = -1;
        try {
            for (String no : jdbc.queryForList("SELECT visit_no FROM visit_register WHERE visit_no LIKE ?", String.class, prefix + "____")) {
                next = Math.max(next, tailSeq(no, prefix));
            }
        } catch (Exception ignored) { }
        try {
            for (String no : jdbc.queryForList("SELECT pe_no FROM pe_exam_order WHERE pe_no LIKE ?", String.class, prefix + "____")) {
                next = Math.max(next, tailSeq(no, prefix));
            }
        } catch (Exception ignored) { }
        for (String no : used) next = Math.max(next, tailSeq(no, prefix));
        next++;
        if (next > 9999) throw new IllegalStateException("当日体检号流水已用尽（0000-9999）");
        String code = prefix + String.format("%04d", next);
        used.add(code);
        return code;
    }
    private static int tailSeq(String no, String prefix) {
        if (no == null || !no.startsWith(prefix) || no.length() != prefix.length() + 4) return -1;
        try { return Integer.parseInt(no.substring(prefix.length())); } catch (Exception e) { return -1; }
    }

    private List<Map<String, Object>> rows(String sql, Object... a) {
        try { return jdbc.queryForList(sql, a); } catch (Exception e) { return new ArrayList<>(); }
    }
    private static String toCamel(String s) {
        StringBuilder b = new StringBuilder(); boolean up = false;
        for (char c : s.toCharArray()) {
            if (c == '_') { up = true; continue; }
            b.append(up ? Character.toUpperCase(c) : c); up = false;
        }
        return b.toString();
    }
    private List<Map<String, Object>> mapRows(List<Map<String, Object>> src) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : src) {
            Map<String, Object> mm = new LinkedHashMap<>();
            r.forEach((k, v) -> mm.put(toCamel(k), v));
            out.add(mm);
        }
        return out;
    }
    private Map<String, Object> page(List<Map<String, Object>> all, int current, int size) {
        int total = all.size();
        int from = Math.max(0, (current - 1) * size), to = Math.min(total, from + size);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("records", mapRows(from <= to ? all.subList(from, to) : Collections.emptyList()));
        out.put("total", total); out.put("current", current); out.put("size", size);
        return out;
    }

    // ==================== 选项接口 ====================

    @GetMapping("/org/options")
    @Operation(summary = "单位下拉选项")
    public R<List<Map<String, Object>>> orgOptions(@RequestParam(required = false) String keyword) {
        StringBuilder sql = new StringBuilder("SELECT organization_archives_id AS value, name AS label " +
                "FROM organization_archives WHERE hide_flag=0 ");
        List<Object> a = new ArrayList<>();
        if (keyword != null && !keyword.isBlank()) {
            sql.append("AND (name LIKE ? OR alphabet LIKE ?) ");
            a.add("%" + keyword + "%"); a.add("%" + keyword.toUpperCase() + "%");
        }
        sql.append("ORDER BY name LIMIT 200");
        return R.ok(mapRows(jdbc.queryForList(sql.toString(), a.toArray())));
    }

    @GetMapping("/orgCombo/options")
    @Operation(summary = "基础套餐下拉（从 pe_package）")
    public R<List<Map<String, Object>>> comboOptions(@RequestParam(required = false) String keyword) {
        StringBuilder sql = new StringBuilder("SELECT package_code AS value, package_name AS label, package_price AS price " +
                "FROM pe_package WHERE 1=1 ");
        List<Object> a = new ArrayList<>();
        if (keyword != null && !keyword.isBlank()) {
            sql.append("AND (package_name LIKE ? OR package_code LIKE ?) ");
            a.add("%" + keyword + "%"); a.add("%" + keyword + "%");
        }
        sql.append("ORDER BY package_name LIMIT 200");
        return R.ok(mapRows(jdbc.queryForList(sql.toString(), a.toArray())));
    }

    // ==================== P10 单位名单导入 ====================

    /** 名单导入：接收 JSON 行（前端 xlsx 解析后提交），后端校验+落库。 */
    @PostMapping("/orgRoster/import")
    @Operation(summary = "名单导入（JSON 行）")
    public R<Map<String, Object>> rosterImport(@RequestBody Map<String, Object> body) {
        String orgId = s(body.get("orgId"), "");
        String orgName = s(body.get("orgName"), "");
        String batchName = s(body.get("batchName"), "");
        Object contractIdRaw = body.get("contractId");
        Long contractId = contractIdRaw == null || s(contractIdRaw, "").isEmpty() ? null : safeLong(s(contractIdRaw, ""));
        String contractName = s(body.get("contractName"), "");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> list = (List<Map<String, Object>>) body.get("rows");
        if (orgId.isBlank()) return R.fail("400", "请选择单位");
        if (list == null || list.isEmpty()) return R.fail("400", "无有效数据行");
        String batchNo = "MD" + new SimpleDateFormat("yyyyMMddHHmmss").format(new Date())
                + String.format("%03d", Math.abs((int) (idSeq.get() % 1000)));
        long batchId = nextId();
        int success = 0, fail = 0;
        List<Map<String, Object>> failRows = new ArrayList<>();
        List<Object[]> batchRows = new ArrayList<>();
        java.util.Set<String> idSet = new java.util.HashSet<>();
        java.util.Set<String> visitNoSet = new java.util.HashSet<>();
        String examType = s(body.get("examType"), "HEALTH");
        for (Map<String, Object> row : list) {
            String name = s(row.get("personName") != null ? row.get("personName") : row.get("name"), "").trim();
            String idCard = s(row.get("idCard"), "").trim();
            String phone = s(row.get("phone"), "").trim();
            String dept = s(row.get("department"), "").trim();
            String reason = "";
            if (name.isEmpty()) reason = "姓名必填";
            else if (!idCard.isEmpty() && !validIdCard(idCard)) reason = "身份证号格式错误";
            else if (!phone.isEmpty() && !phone.matches("1\\d{10}")) reason = "手机号格式错误";
            else if (!idCard.isEmpty() && !idSet.add(idCard)) reason = "批次内身份证重复";
            if (!reason.isEmpty()) {
                fail++;
                Map<String, Object> fr = new LinkedHashMap<>(row);
                fr.put("failReason", reason);
                failRows.add(fr);
                continue;
            }
            Integer sex = parseSex(s(row.get("sex"), ""), idCard);
            String birthday = s(row.get("birthday"), "").trim();
            String examNo = s(row.get("examNo"), "").trim();
            if (examNo.isEmpty()) {
                try { examNo = genVisitNo(examType, visitNoSet); }
                catch (Exception e) { reason = e.getMessage(); }
            } else {
                visitNoSet.add(examNo);
            }
            if (!reason.isEmpty()) {
                fail++;
                Map<String, Object> fr = new LinkedHashMap<>(row);
                fr.put("failReason", reason);
                failRows.add(fr);
                continue;
            }
            batchRows.add(new Object[]{nextId(), batchId, orgId, orgName, dept, name, sex,
                    idCard.isEmpty() ? null : idCard, phone.isEmpty() ? null : phone,
                    birthday.isEmpty() ? null : birthday,
                    0, s(row.get("comboName"), ""), examNo.isEmpty() ? null : examNo,
                    null, "待登记", now(), contractId, contractName});
            success++;
        }
        int status = success == 0 ? 3 : (fail == 0 ? 1 : 2);
        jdbc.update("INSERT INTO pe_org_roster_batch (batch_id,batch_no,org_id,org_name,batch_name,total_count," +
                        "success_count,fail_count,import_status,import_status_name,operator_name,create_time," +
                        "contract_id,contract_name) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                batchId, batchNo, orgId, orgName, batchName, list.size(), success, fail,
                status, statusName(status), operator(), now(), contractId, contractName);
        for (Object[] r : batchRows) {
            jdbc.update("INSERT INTO pe_org_roster (roster_id,batch_id,org_id,org_name,department,person_name,sex," +
                            "id_card,phone,birthday,marital_status,combo_name,exam_no,register_time,roster_status_name," +
                            "create_time,contract_id,contract_name) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)", r);
        }
        return R.ok(m("batchId", batchId, "batchNo", batchNo, "total", list.size(),
                "success", success, "fail", fail, "failRows", failRows));
    }

    @GetMapping("/orgRoster/batch/page")
    @Operation(summary = "导入批次分页")
    public R<Map<String, Object>> batchPage(@RequestParam(defaultValue = "1") int current,
                                            @RequestParam(defaultValue = "20") int size,
                                            @RequestParam(required = false) String orgId) {
        String where = orgId == null || orgId.isBlank() ? "" : "WHERE org_id=?";
        Object[] a = where.isEmpty() ? new Object[0] : new Object[]{orgId};
        List<Map<String, Object>> all = rows("SELECT * FROM pe_org_roster_batch " + where + " ORDER BY create_time DESC", a);
        return R.ok(page(all, current, size));
    }

    @GetMapping("/orgRoster/page")
    @Operation(summary = "名单分页")
    public R<Map<String, Object>> rosterPage(@RequestParam(defaultValue = "1") int current,
                                             @RequestParam(defaultValue = "20") int size,
                                             @RequestParam(required = false) String batchId,
                                             @RequestParam(required = false) String orgId,
                                             @RequestParam(required = false) String contractId,
                                             @RequestParam(required = false) String keyword,
                                             @RequestParam(required = false) String personName,
                                             @RequestParam(required = false) String idCard,
                                             @RequestParam(required = false) String sex,
                                             @RequestParam(required = false) String phone,
                                             @RequestParam(required = false) String department,
                                             @RequestParam(required = false) String comboName,
                                             @RequestParam(required = false) String examNo,
                                             @RequestParam(required = false) String rosterStatusName) {
        StringBuilder sql = new StringBuilder("SELECT r.*, IFNULL(p.person_status,'10') AS person_status, "
                + "IFNULL(d.status_color,'#86909C') AS status_color, IFNULL(d.status_name,'登记') AS status_name "
                + "FROM pe_org_roster r LEFT JOIN pe_person p ON p.id_card_no=r.id_card "
                + "LEFT JOIN pe_person_status_dict d ON d.status_code=IFNULL(p.person_status,'10') WHERE 1=1 ");
        List<Object> a = new ArrayList<>();
        if (batchId != null && !batchId.isBlank()) { sql.append("AND r.batch_id=? "); a.add(batchId); }
        if (orgId != null && !orgId.isBlank()) { sql.append("AND r.org_id=? "); a.add(orgId); }
        if (contractId != null && !contractId.isBlank()) { sql.append("AND r.contract_id=? "); a.add(safeLong(contractId)); }
        if (keyword != null && !keyword.isBlank()) {
            sql.append("AND (r.person_name LIKE ? OR r.id_card LIKE ?) ");
            a.add("%" + keyword + "%"); a.add("%" + keyword + "%");
        }
        appendLike(sql, a, "r.person_name", personName);
        appendLike(sql, a, "r.id_card", idCard);
        appendLike(sql, a, "CAST(r.sex AS CHAR)", sex);
        appendLike(sql, a, "r.phone", phone);
        appendLike(sql, a, "r.department", department);
        appendLike(sql, a, "r.combo_name", comboName);
        appendLike(sql, a, "r.exam_no", examNo);
        appendLike(sql, a, "r.roster_status_name", rosterStatusName);
        sql.append("ORDER BY r.create_time DESC, r.roster_id DESC");
        return R.ok(page(rows(sql.toString(), a.toArray()), current, size));
    }

    @PostMapping("/orgRoster/void")
    @Operation(summary = "名单作废")
    public R<?> rosterVoid(@RequestBody Map<String, Object> body) {
        long id = Long.parseLong(s(body.get("rosterId"), "0"));
        jdbc.update("UPDATE pe_org_roster SET roster_status=9, roster_status_name='已作废', " +
                "fail_reason=? WHERE roster_id=?", s(body.get("reason"), "作废"), id);
        return R.ok(m("rosterId", id));
    }

    // ==================== P11 单位套餐 ====================

    @GetMapping("/orgCombo/page")
    @Operation(summary = "单位套餐分页")
    public R<Map<String, Object>> orgComboPage(@RequestParam(defaultValue = "1") int current,
                                               @RequestParam(defaultValue = "20") int size,
                                               @RequestParam(required = false) String orgId) {
        String where = orgId == null || orgId.isBlank() ? "" : "WHERE org_id=?";
        Object[] a = where.isEmpty() ? new Object[0] : new Object[]{orgId};
        return R.ok(page(rows("SELECT * FROM pe_org_combo " + where + " ORDER BY create_time DESC", a), current, size));
    }

    @GetMapping("/orgCombo/{id}")
    @Operation(summary = "单位套餐详情（含明细）")
    public R<Map<String, Object>> orgComboDetail(@PathVariable String id) {
        List<Map<String, Object>> master = rows("SELECT * FROM pe_org_combo WHERE org_combo_id=?", id);
        List<Map<String, Object>> items = rows("SELECT * FROM pe_org_combo_item WHERE org_combo_id=? ORDER BY sort, org_combo_item_id", id);
        Map<String, Object> out = m("master", mapRows(master.isEmpty() ? Collections.emptyList() : master).get(0),
                "items", mapRows(items));
        return R.ok(out);
    }

    /** 全部组合项目选项（供单位套餐「组合项目」按钮弹窗多选）。 */
    @GetMapping("/orgCombo/combo-options")
    @Operation(summary = "全部组合项目选项")
    public R<List<Map<String, Object>>> allComboOptions(@RequestParam(required = false) String keyword) {
        StringBuilder sql = new StringBuilder("SELECT combo_code, combo_name, pinyin_code, short_code, exec_dept_name, combo_price AS price "
                + "FROM pe_combo WHERE status_flag=1 ");
        List<Object> a = new ArrayList<>();
        if (keyword != null && !keyword.isBlank()) {
            sql.append("AND (combo_name LIKE ? OR combo_code LIKE ? OR pinyin_code LIKE ? OR short_code LIKE ? OR exec_dept_name LIKE ?) ");
            for (int k = 0; k < 5; k++) a.add("%" + keyword.trim() + "%");
        }
        sql.append("ORDER BY exec_dept_name, sort_no, id LIMIT 500");
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows(sql.toString(), a.toArray())) {
            out.add(m("comboCode", s(r.get("combo_code"), ""), "comboName", s(r.get("combo_name"), ""),
                    "pinyinCode", s(r.get("pinyin_code"), ""), "deptName", s(r.get("exec_dept_name"), ""),
                    "price", bd(r.get("price"))));
        }
        return R.ok(out);
    }

    /** 从基础套餐带入明细。 */
    @GetMapping("/orgCombo/baseItems")
    @Operation(summary = "从基础套餐带入明细")
    public R<List<Map<String, Object>>> baseItems(@RequestParam String packageCode) {
        List<Map<String, Object>> out = new ArrayList<>();
        // 套餐->组合项目->体检项目
        for (Map<String, Object> r : rows("SELECT c.combo_code, c.combo_name, c.combo_price AS price FROM pe_package_combo pc " +
                "JOIN pe_combo c ON c.combo_code=pc.combo_code WHERE pc.package_code=? ORDER BY c.sort_no", packageCode)) {
            out.add(m("itemType", 1, "refId", s(r.get("combo_code"), ""), "refCode", s(r.get("combo_code"), ""),
                    "refName", s(r.get("combo_name"), ""), "price", bd(r.get("price")), "requiredFlag", 1));
            for (Map<String, Object> it : rows("SELECT i.item_code, i.item_name, i.price FROM pe_combo_item ci " +
                    "JOIN pe_exam_item i ON i.item_code=ci.item_code WHERE ci.combo_code=? ORDER BY i.sort_no",
                    s(r.get("combo_code"), ""))) {
                out.add(m("itemType", 2, "refId", s(it.get("item_code"), ""), "refCode", s(it.get("item_code"), ""),
                        "refName", s(it.get("item_name"), ""), "price", bd(it.get("price")), "requiredFlag", 1));
            }
        }
        if (out.isEmpty()) {
            for (Map<String, Object> r : rows("SELECT item_code, item_name, price FROM pe_exam_item WHERE status_flag=1 ORDER BY sort_no LIMIT 50")) {
                out.add(m("itemType", 2, "refId", s(r.get("item_code"), ""), "refCode", s(r.get("item_code"), ""),
                        "refName", s(r.get("item_name"), ""), "price", bd(r.get("price")), "requiredFlag", 1));
            }
        }
        return R.ok(out);
    }

    @PostMapping("/orgCombo/save")
    @Operation(summary = "单位套餐保存（含明细，事务）")
    public R<Map<String, Object>> orgComboSave(@RequestBody Map<String, Object> body) {
        @SuppressWarnings("unchecked")
        Map<String, Object> master = (Map<String, Object>) body.get("master");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) body.get("items");
        if (master == null) return R.fail("400", "缺少套餐信息");
        String id = s(master.get("orgComboId"), "");
        long cid = id.isEmpty() ? nextId() : Long.parseLong(id);
        BigDecimal discount = bd(master.get("discount"));
        if (discount.compareTo(BigDecimal.ZERO) <= 0 || discount.compareTo(BigDecimal.ONE) > 0)
            discount = BigDecimal.ONE;
        BigDecimal original = bd(master.get("originalPrice"));
        BigDecimal agreement = master.get("agreementPrice") == null
                ? original.multiply(discount).setScale(2, RoundingMode.HALF_UP) : bd(master.get("agreementPrice"));
        // 兼容新套餐页：未指定基础套餐时，用 TC 单位套餐编码作为组合标识，避免 (org_id,combo_id) 唯一键冲突
        if (s(master.get("comboId"), "").isEmpty()) {
            master.put("comboId", s(master.get("unitPackageCode"), "").isEmpty()
                    ? s(master.get("comboCode"), "") : s(master.get("unitPackageCode"), ""));
        }
        if (id.isEmpty()) {
            jdbc.update("INSERT INTO pe_org_combo (org_combo_id,org_id,org_name,combo_id,combo_code,combo_name," +
                            "original_price,agreement_price,discount,effective_date,expire_date,person_limit,active_flag," +
                            "active_flag_name,memo,create_time,unit_package_code,package_type) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    cid, s(master.get("orgId"), ""), s(master.get("orgName"), ""),
                    s(master.get("comboId"), ""), s(master.get("comboCode"), ""), s(master.get("comboName"), ""),
                    original, agreement, discount, emptyToNull(s(master.get("effectiveDate"), "")),
                    emptyToNull(s(master.get("expireDate"), "")), master.get("personLimit") == null ? null : i(master.get("personLimit"), 0),
                    i(master.get("activeFlag"), 1), i(master.get("activeFlag"), 1) == 1 ? "启用" : "停用",
                    s(master.get("memo"), ""), now(),
                    s(master.get("unitPackageCode"), ""), s(master.get("packageType"), "unit"));
        } else {
            jdbc.update("UPDATE pe_org_combo SET org_name=?,combo_code=?,combo_name=?,original_price=?,agreement_price=?, " +
                            "discount=?,effective_date=?,expire_date=?,person_limit=?,active_flag=?,active_flag_name=?,memo=?,update_time=NOW(), " +
                            "unit_package_code=?,package_type=? WHERE org_combo_id=?",
                    s(master.get("orgName"), ""), s(master.get("comboCode"), ""), s(master.get("comboName"), ""),
                    original, agreement, discount, emptyToNull(s(master.get("effectiveDate"), "")),
                    emptyToNull(s(master.get("expireDate"), "")), master.get("personLimit") == null ? null : i(master.get("personLimit"), 0),
                    i(master.get("activeFlag"), 1), i(master.get("activeFlag"), 1) == 1 ? "启用" : "停用",
                    s(master.get("memo"), ""),
                    s(master.get("unitPackageCode"), ""), s(master.get("packageType"), "unit"), cid);
            jdbc.update("DELETE FROM pe_org_combo_item WHERE org_combo_id=?", cid);
        }
        int sort = 0;
        if (items != null) for (Map<String, Object> it : items) {
            jdbc.update("INSERT INTO pe_org_combo_item (org_combo_item_id,org_combo_id,item_type,ref_id,ref_code,ref_name," +
                            "price,discount,required_flag,sort,create_time) VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                    nextId(), cid, i(it.get("itemType"), 2), s(it.get("refId"), ""), s(it.get("refCode"), ""),
                    s(it.get("refName"), ""), bd(it.get("price")), bd(it.get("discount")),
                    i(it.get("requiredFlag"), 1), sort++, now());
        }
        return R.ok(m("orgComboId", cid));
    }

    @PostMapping("/orgCombo/delete/{id}")
    @Operation(summary = "单位套餐删除（引用保护）")
    public R<?> orgComboDelete(@PathVariable String id) {
        Long used = jdbc.queryForObject("SELECT COUNT(*) FROM pe_org_combo_assign WHERE org_combo_id=?", Long.class, id);
        if (used != null && used > 0) return R.fail("409", "该套餐已被分配引用，请先删除分配记录");
        jdbc.update("DELETE FROM pe_org_combo_item WHERE org_combo_id=?", id);
        jdbc.update("DELETE FROM pe_org_combo WHERE org_combo_id=?", id);
        return R.ok();
    }

    // ==================== P12 套餐分配 ====================

    @GetMapping("/orgComboAssign/page")
    @Operation(summary = "套餐分配分页")
    public R<Map<String, Object>> assignPage(@RequestParam(defaultValue = "1") int current,
                                             @RequestParam(defaultValue = "20") int size,
                                             @RequestParam(required = false) String orgId) {
        String where = orgId == null || orgId.isBlank() ? "" : "WHERE org_id=?";
        Object[] a = where.isEmpty() ? new Object[0] : new Object[]{orgId};
        return R.ok(page(rows("SELECT * FROM pe_org_combo_assign " + where + " ORDER BY create_time DESC", a), current, size));
    }

    @PostMapping("/orgCombo/assign")
    @Operation(summary = "套餐分配（可批量写回名单）")
    public R<Map<String, Object>> assign(@RequestBody Map<String, Object> body) {
        String orgId = s(body.get("orgId"), "");
        String dept = s(body.get("department"), "");
        String cid = s(body.get("orgComboId"), "");
        String comboName = s(body.get("comboName"), "");
        @SuppressWarnings("unchecked")
        List<Object> rosterIds = (List<Object>) body.get("rosterIds");
        long aid = nextId();
        jdbc.update("INSERT INTO pe_org_combo_assign (assign_id,org_id,org_name,department,org_combo_id,combo_name," +
                        "person_count,effective_date,expire_date,active_flag,memo,create_time) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",
                aid, orgId, s(body.get("orgName"), ""), dept, Long.parseLong(cid.isEmpty() ? "0" : cid),
                comboName, rosterIds == null ? null : rosterIds.size(),
                emptyToNull(s(body.get("effectiveDate"), "")), emptyToNull(s(body.get("expireDate"), "")),
                i(body.get("activeFlag"), 1), s(body.get("memo"), ""), now());
        int updated = 0;
        // 分配套餐当天即登记日期：写回名单时同步 register_time=NOW()
        String today = new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new java.util.Date());
        if (rosterIds != null) for (Object rid : rosterIds) {
            updated += jdbc.update("UPDATE pe_org_roster SET org_combo_id=?, combo_name=?, register_time=? WHERE roster_id=?",
                    cid, comboName, today, rid);
        }
        // 已分配人数据实回填（按名单实际持有该套餐的人数统计）
        if (!cid.isEmpty() && !"0".equals(cid)) {
            jdbc.update("UPDATE pe_org_combo SET used_count=(SELECT COUNT(*) FROM pe_org_roster WHERE org_combo_id=?) "
                    + "WHERE org_combo_id=?", cid, Long.parseLong(cid));
        }
        return R.ok(m("assignId", aid, "rosterUpdated", updated));
    }

    // ==================== P13 单位结算 ====================

    /** 勾选同一单位下若干合同后，汇总这些合同周期内的已确认体检人员。 */
    @PostMapping("/orgSettlement/contract-persons")
    @Operation(summary = "按所选合同查询结算人员")
    @SuppressWarnings("unchecked")
    public R<List<Map<String, Object>>> settlementContractPersons(@RequestBody Map<String, Object> body) {
        String orgId = s(body.get("orgId"), "").trim();
        List<String> contractIds = new ArrayList<>();
        Object rawIds = body.get("contractIds");
        if (rawIds instanceof List<?>) {
            for (Object o : (List<?>) rawIds) {
                String v = s(o, "").trim();
                if (!v.isEmpty() && !"0".equals(v)) contractIds.add(v);
            }
        }
        if (orgId.isEmpty()) return R.fail("400", "请先选择受检单位");
        if (contractIds.isEmpty()) return R.fail("400", "请至少勾选一份合同");

        StringBuilder in = new StringBuilder();
        List<Object> args = new ArrayList<>();
        for (String cid : contractIds) {
            if (in.length() > 0) in.append(',');
            in.append('?');
            args.add(safeLong(cid));
        }
        List<Map<String, Object>> cs = rows("SELECT id,contract_no,contract_name,start_date,end_date FROM grp_contract "
                + "WHERE is_deleted=0 AND id IN (" + in + ") ORDER BY start_date", args.toArray());
        if (cs.isEmpty()) return R.ok(new ArrayList<>());

        StringBuilder inIds = new StringBuilder();
        List<Object> rangeArgs = new ArrayList<>();
        rangeArgs.add(orgId);
        for (String cid : contractIds) {
            if (inIds.length() > 0) inIds.append(',');
            inIds.append('?');
            rangeArgs.add(safeLong(cid));
        }
        // 名单驱动 + 左连接：单位名单导入的人员常处于「待登记」（尚无 pe_person / pe_exam_order），
        // 原内连接会将其全部过滤，导致合同结算人员为空。这里以名单为准，有订单取订单金额，
        // 无订单则回退单位套餐的原价/协议价，保证名单人员可见且可结算。
        String sql = "SELECT DISTINCT r.exam_no, r.person_name, r.sex AS roster_sex, IFNULL(p.sex_flag,'') sex_flag, "
                + "IFNULL(o.package_name, r.combo_name) package_name, "
                + "IFNULL(o.total_origin, oc.original_price) total_origin, "
                + "IFNULL(o.total_receivable, oc.agreement_price) total_receivable, "
                + "DATE_FORMAT(IFNULL(p.exam_date, r.register_time),'%Y-%m-%d') exam_date, "
                + "r.contract_id, r.contract_name, "
                + "IFNULL(ip.paid_flag,0) paid_flag, IFNULL(ip.paid_amount,0) paid_amount, "
                + "IFNULL(ip.settle_mode,'package') settle_mode, "
                + "(SELECT st.settlement_no FROM exam_settlement st WHERE st.visit_no=r.exam_no AND st.is_deleted=0 "
                + " ORDER BY st.created_at DESC, st.id DESC LIMIT 1) settlement_no, "
                + "(SELECT st.created_at FROM exam_settlement st WHERE st.visit_no=r.exam_no AND st.is_deleted=0 "
                + " ORDER BY st.created_at DESC, st.id DESC LIMIT 1) settle_time, "
                + "IFNULL(ip.settle_status,'未结算') settle_status "
                + "FROM pe_org_roster r "
                + "LEFT JOIN pe_person p ON p.id_card_no=r.id_card "
                + "LEFT JOIN pe_exam_order o ON o.pe_no=r.exam_no "
                + "  AND o.order_id=(SELECT o2.order_id FROM pe_exam_order o2 WHERE o2.pe_no=r.exam_no "
                + "       ORDER BY o2.register_time DESC, o2.order_id DESC LIMIT 1) "
                + "LEFT JOIN pe_org_combo oc ON CAST(oc.org_combo_id AS CHAR)=r.org_combo_id "
                + "LEFT JOIN pe_org_settlement_item ip ON ip.exam_no=r.exam_no AND ip.settle_status='已结算' "
                + "WHERE r.org_id=? AND r.contract_id IN (" + inIds + ") "
                + "ORDER BY r.contract_id, exam_date, r.exam_no";
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : mapRows(rows(sql.toString(), rangeArgs.toArray()))) {
            String sex = s(r.get("sexFlag"), "");
            if (sex.isEmpty()) sex = s(r.get("rosterSex"), ""); // 名单性别为 tinyint 1/2
            r.put("gender", "1".equals(sex) ? "男" : "2".equals(sex) ? "女" : "");
            r.put("visitNo", s(r.get("examNo"), ""));
            r.put("personName", s(r.get("personName"), ""));
            r.put("packageName", s(r.get("packageName"), ""));
            r.put("originalPrice", bd(r.get("totalOrigin")));
            r.put("agreementPrice", bd(r.get("totalReceivable")));
            r.put("settleStatus", s(r.get("settleStatus"), "未结算"));
            out.add(r);
        }
        return R.ok(out);
    }

    /** 结算人员展开明细：按套餐展示组合项目，按项目展示体检小项。 */
    @GetMapping("/orgSettlement/person-details")
    @Operation(summary = "结算人员明细（套餐/项目）")
    public R<List<Map<String, Object>>> settlementPersonDetails(@RequestParam String visitNo,
                                                                @RequestParam(defaultValue = "package") String mode) {
        if (visitNo == null || visitNo.isBlank()) return R.ok(new ArrayList<>());
        try {
            List<Map<String, Object>> orderRows = rows("SELECT order_id FROM pe_exam_order WHERE pe_no=? "
                    + "ORDER BY register_time DESC, order_id DESC LIMIT 1", visitNo);
            Long orderId = orderRows.isEmpty() ? null : ((Number) orderRows.get(0).get("order_id")).longValue();
            if (orderId == null) {
                // 名单导入的待登记人员无订单：回退展示其单位套餐的组合项目 / 小项明细
                // 取名单里首个 org_combo_id，避免名单重复行放大明细
                List<Map<String, Object>> ocRows = rows("SELECT org_combo_id FROM pe_org_roster "
                        + "WHERE exam_no=? AND org_combo_id IS NOT NULL AND org_combo_id<>'' LIMIT 1", visitNo);
                if (ocRows.isEmpty()) return R.ok(new ArrayList<>());
                Object comboId = ocRows.get(0).get("org_combo_id");
                String ocId = s(comboId, "");
                if ("item".equals(mode)) {
                    List<Map<String, Object>> subs = rows("SELECT ref_code,ref_name,price FROM pe_org_combo_item "
                            + "WHERE org_combo_id=? AND item_type=2 ORDER BY sort", safeLong(ocId));
                    List<Map<String, Object>> detail = new ArrayList<>();
                    for (Map<String, Object> sb : subs) {
                        Map<String, Object> sm = new LinkedHashMap<>();
                        sm.put("subId", s(sb.get("ref_code"), ""));
                        sm.put("subName", s(sb.get("ref_name"), ""));
                        sm.put("deptName", "");
                        sm.put("price", bd(sb.get("price")));
                        sm.put("barcode", "待生成");
                        sm.put("execStatus", "未执行");
                        sm.put("comboName", "");
                        detail.add(sm);
                    }
                    return R.ok(mapRows(detail));
                }
                List<Map<String, Object>> combo = rows("SELECT ref_code,ref_name,price,discount,MIN(sort) AS sort_no "
                        + "FROM pe_org_combo_item WHERE org_combo_id=? AND item_type=1 "
                        + "GROUP BY ref_code,ref_name,price,discount ORDER BY sort_no", safeLong(ocId));
                List<Map<String, Object>> detail = new ArrayList<>();
                for (Map<String, Object> ci : combo) {
                    Map<String, Object> d = new LinkedHashMap<>();
                    d.put("itemId", s(ci.get("ref_code"), ""));
                    d.put("sourceId", s(ci.get("ref_code"), ""));
                    d.put("nameSnapshot", s(ci.get("ref_name"), ""));
                    d.put("originPrice", bd(ci.get("price")));
                    d.put("unitPrice", bd(ci.get("price")));
                    d.put("discount", bd(ci.get("discount")));
                    d.put("finalPrice", bd(ci.get("price")));
                    d.put("qty", 1);
                    detail.add(d);
                }
                return R.ok(mapRows(detail));
            }
            if ("item".equals(mode)) {
                return R.ok(mapRows(jdbc.queryForList(
                        "SELECT s.sub_id,s.sub_name,s.dept_name,s.price,s.barcode,s.exec_status,"
                                + "p.name_snapshot combo_name,p.origin_price combo_origin_price "
                                + "FROM pe_order_item_sub s JOIN pe_order_item p ON p.item_id=s.item_id "
                                + "WHERE p.order_id=? AND p.item_type='2' "
                                + "ORDER BY p.sort_no,s.sort_no,s.sub_id", orderId)));
            }
            return R.ok(mapRows(jdbc.queryForList(
                    "SELECT item_id,source_id,name_snapshot,origin_price,unit_price,discount,final_price,qty,exec_status "
                            + "FROM pe_order_item WHERE order_id=? AND item_type='2' AND discard_flag=0 "
                            + "ORDER BY sort_no,item_id", orderId)));
        } catch (Exception e) {
            return R.ok(new ArrayList<>());
        }
    }

    /** 合同结算：对单个人员结算，支持按套餐/按项目两种口径。 */
    @PostMapping("/orgSettlement/person-settle")
    @Operation(summary = "合同人员结算")
    public R<Map<String, Object>> settlementPersonSettle(@RequestBody Map<String, Object> body) {
        String visitNo = s(body.get("visitNo"), "").trim();
        if (visitNo.isEmpty()) return R.fail("400", "缺少体检号");
        String mode = s(body.get("mode"), "package");
        List<Map<String, Object>> orders = rows("SELECT o.order_id,o.total_origin,o.total_receivable,p.person_id "
                + "FROM pe_exam_order o JOIN pe_person p ON p.person_id=o.person_id "
                + "WHERE o.pe_no=? ORDER BY o.register_time DESC,o.order_id DESC LIMIT 1", visitNo);
        BigDecimal origin, agreement;
        if (!orders.isEmpty()) {
            Map<String, Object> o = orders.get(0);
            origin = bd(o.get("total_origin"));
            agreement = bd(o.get("total_receivable"));
        } else {
            // 名单导入的待登记人员尚无订单：回退按名单关联单位套餐的原价/协议价结算
            List<Map<String, Object>> roster = rows("SELECT oc.original_price,oc.agreement_price,r.person_name,r.combo_name "
                    + "FROM pe_org_roster r LEFT JOIN pe_org_combo oc ON CAST(oc.org_combo_id AS CHAR)=r.org_combo_id "
                    + "WHERE r.exam_no=? ORDER BY r.roster_id DESC LIMIT 1", visitNo);
            if (roster.isEmpty()) return R.fail("404", "未找到体检号对应的订单或名单");
            Map<String, Object> rr = roster.get(0);
            origin = bd(rr.get("original_price"));
            agreement = bd(rr.get("agreement_price"));
            if (s(body.get("personName"), "").isEmpty()) body.put("personName", s(rr.get("person_name"), ""));
            if (s(body.get("packageName"), "").isEmpty()) body.put("packageName", s(rr.get("combo_name"), ""));
        }
        String no = "JS" + new SimpleDateFormat("yyyyMMddHHmmss").format(new Date()) + "-" + visitNo;
        long itemId = nextId();
        jdbc.update("INSERT INTO pe_org_settlement_item (settlement_item_id,settlement_id,exam_no,person_name,combo_name," +
                        "amount,exam_date,paid_flag,paid_amount,settle_status,settle_mode,settlement_no,settle_time," +
                        "original_price,agreement_price,create_time) "
                        + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,NOW())",
                itemId, 0L, visitNo, s(body.get("personName"), ""), s(body.get("packageName"), ""), agreement, null,
                1, agreement, "已结算", mode, no, now(), origin, agreement);
        Long exists = jdbc.queryForObject("SELECT COUNT(*) FROM exam_settlement WHERE settlement_no=?", Long.class, no);
        if (exists == null || exists == 0) {
            jdbc.update("INSERT INTO exam_settlement (id,settlement_no,visit_no,original_amount,payable_amount," +
                            "paid_amount,status,pay_method,oper_user_name,page_code,button_code,created_at) "
                            + "VALUES (?,?,?,?,?,?,?,?,?,?,?,NOW())",
                    nextId(), no, visitNo, origin, agreement, agreement, 1, mode, operator(), "org-settlement", "personSettle");
        }
        return R.ok(m("settlementNo", no, "settleTime", now(), "amount", agreement));
    }

    /** 合同结算反操作：恢复未结算，并记录反向标记与时间。 */
    @PostMapping("/orgSettlement/person-reverse")
    @Operation(summary = "合同人员反结算")
    public R<?> settlementPersonReverse(@RequestBody Map<String, Object> body) {
        String visitNo = s(body.get("visitNo"), "").trim();
        if (visitNo.isEmpty()) return R.fail("400", "缺少体检号");
        jdbc.update("UPDATE pe_org_settlement_item SET paid_flag=0,paid_amount=0,settle_status='未结算'," +
                "reverse_flag=1,reverse_time=NOW(),settlement_no='',settle_time=NULL WHERE exam_no=? AND settle_status='已结算'", visitNo);
        jdbc.update("UPDATE exam_settlement SET status=0,updated_at=NOW() WHERE visit_no=? AND is_deleted=0", visitNo);
        logActionSafe("org-settlement", "settlement.personReverse", "反结算：" + visitNo);
        return R.ok();
    }

    private void appendLike(StringBuilder sql, List<Object> args, String column, String value) {
        if (value == null || value.isBlank()) return;
        sql.append("AND ").append(column).append(" LIKE ? ");
        args.add("%" + value.trim() + "%");
    }

    private void logActionSafe(String page, String code, String text) {
        try { jdbc.update("INSERT INTO oper_log(page,action_code,content,operator,create_time) VALUES (?,?,?,?,NOW())",
                page, code, text, operator()); } catch (Exception ignore) { /* 日志表缺失不阻断业务 */ }
    }

    @GetMapping("/orgSettlement/page")
    @Operation(summary = "结算单分页")
    public R<Map<String, Object>> settlementPage(@RequestParam(defaultValue = "1") int current,
                                                 @RequestParam(defaultValue = "20") int size,
                                                 @RequestParam(required = false) String orgId,
                                                 @RequestParam(required = false) Integer settleStatus) {
        StringBuilder sql = new StringBuilder("SELECT * FROM pe_org_settlement WHERE 1=1 ");
        List<Object> a = new ArrayList<>();
        if (orgId != null && !orgId.isBlank()) { sql.append("AND r.org_id=? "); a.add(orgId); }
        if (settleStatus != null) { sql.append("AND settle_status=? "); a.add(settleStatus); }
        sql.append("ORDER BY create_time DESC");
        return R.ok(page(rows(sql.toString(), a.toArray()), current, size));
    }

    @GetMapping("/orgSettlement/{id}/items")
    @Operation(summary = "结算单明细")
    public R<List<Map<String, Object>>> settlementItems(@PathVariable String id) {
        return R.ok(mapRows(rows("SELECT * FROM pe_org_settlement_item WHERE settlement_id=? ORDER BY exam_no", id)));
    }

    /** 生成结算单：汇总单位在周期内的体检人员（幂等：同单位同周期未作废则拒绝）。 */
    @PostMapping("/orgSettlement/create")
    @Operation(summary = "生成结算单")
    public R<Map<String, Object>> settlementCreate(@RequestBody Map<String, Object> body) {
        String orgId = s(body.get("orgId"), "");
        String start = s(body.get("periodStart"), "");
        String end = s(body.get("periodEnd"), "");
        if (orgId.isEmpty() || start.isEmpty() || end.isEmpty()) return R.fail("400", "单位与结算周期必填");
        Long exists = jdbc.queryForObject("SELECT COUNT(*) FROM pe_org_settlement WHERE org_id=? AND period_start=? " +
                "AND period_end=? AND settle_status<>3", Long.class, orgId, start, end);
        if (exists != null && exists > 0) return R.fail("409", "该单位此周期已存在结算单，请勿重复生成");
        // 汇总该单位周期内状态>=30（科室结束）的订单
        List<Map<String, Object>> orders = rows("SELECT o.pe_no, p.name, p.sex_flag, p.dept_name, o.package_name, o.register_time, " +
                        "p.exam_date, o.total_origin, o.total_receivable, " +
                        "(SELECT st.settlement_no FROM exam_settlement st WHERE st.visit_no=o.pe_no AND st.is_deleted=0 " +
                        " ORDER BY st.created_at DESC, st.id DESC LIMIT 1) settlement_no, " +
                        "(SELECT st.created_at FROM exam_settlement st WHERE st.visit_no=o.pe_no AND st.is_deleted=0 " +
                        " ORDER BY st.created_at DESC, st.id DESC LIMIT 1) settle_time, " +
                        "(SELECT CASE st.status WHEN 0 THEN '待结算' WHEN 1 THEN '已结算' WHEN 2 THEN '已作废' " +
                        " ELSE '待结算' END FROM exam_settlement st WHERE st.visit_no=o.pe_no AND st.is_deleted=0 " +
                        " ORDER BY st.created_at DESC, st.id DESC LIMIT 1) settle_status " +
                        "FROM pe_exam_order o " +
                        "LEFT JOIN pe_person p ON CAST(p.person_id AS CHAR)=CAST(o.person_id AS CHAR) " +
                        "WHERE p.unit_id=? AND p.exam_date BETWEEN ? AND ? AND o.status>=30 ORDER BY p.exam_date, o.pe_no",
                orgId, start, end);
        BigDecimal total = BigDecimal.ZERO;
        for (Map<String, Object> o : orders) total = total.add(bd(o.get("total_receivable")));
        String no = "JS" + new SimpleDateFormat("yyyyMMddHHmmss").format(new Date());
        long sid = nextId();
        String contractIds = String.valueOf(body.getOrDefault("contractIds", ""));
        String contractNames = String.valueOf(body.getOrDefault("contractNames", ""));
        jdbc.update("INSERT INTO pe_org_settlement (settlement_id,settlement_no,org_id,org_name,period_start,period_end," +
                        "person_count,total_amount,discount_amount,receivable_amount,received_amount,unpaid_amount," +
                        "settle_status,settle_status_name,operator_name,create_time,contract_ids,contract_names) " +
                        "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                sid, no, orgId, s(body.get("orgName"), ""), start, end, orders.size(), total,
                BigDecimal.ZERO, total, BigDecimal.ZERO, total, 0, "待结算", operator(), now(),
                contractIds, contractNames);
        for (Map<String, Object> o : orders) {
            String sex = s(o.get("sex_flag"), "");
            jdbc.update("INSERT INTO pe_org_settlement_item (settlement_item_id,settlement_id,exam_no,person_name," +
                            "gender,department,combo_name,amount,exam_date,settlement_no,settle_time," +
                            "original_price,agreement_price,settle_status,create_time) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    nextId(), sid, s(o.get("pe_no"), ""), s(o.get("name"), ""),
                    "1".equals(sex) ? "男" : "2".equals(sex) ? "女" : "",
                    s(o.get("dept_name"), ""), s(o.get("package_name"), ""), bd(o.get("total_receivable")),
                    nullIfEmpty(s(o.get("exam_date"), "")), nullIfEmpty(s(o.get("settlement_no"), "")),
                    nullIfEmpty(s(o.get("settle_time"), "")), bd(o.get("total_origin")), bd(o.get("total_receivable")),
                    s(o.get("settle_status"), "未结算"), now());
        }
        return R.ok(m("settlementId", sid, "settlementNo", no, "personCount", orders.size(), "totalAmount", total));
    }

    @PostMapping("/orgSettlement/receive")
    @Operation(summary = "收款")
    public R<Map<String, Object>> settlementReceive(@RequestBody Map<String, Object> body) {
        long id = Long.parseLong(s(body.get("settlementId"), "0"));
        BigDecimal amount = bd(body.get("amount"));
        if (amount.compareTo(BigDecimal.ZERO) <= 0) return R.fail("400", "收款金额必须大于0");
        List<Map<String, Object>> cur = rows("SELECT receivable_amount, received_amount FROM pe_org_settlement WHERE settlement_id=?", id);
        if (cur.isEmpty()) return R.fail("404", "结算单不存在");
        BigDecimal received = bd(cur.get(0).get("received_amount")).add(amount);
        BigDecimal receivable = bd(cur.get(0).get("receivable_amount"));
        BigDecimal unpaid = receivable.subtract(received).max(BigDecimal.ZERO);
        int status = unpaid.compareTo(BigDecimal.ZERO) == 0 ? 2 : 1;
        jdbc.update("UPDATE pe_org_settlement SET received_amount=?, unpaid_amount=?, settle_status=?, " +
                        "settle_status_name=?, settle_method=?, settle_time=?, operator_name=?, update_time=NOW() WHERE settlement_id=?",
                received, unpaid, status, status == 2 ? "已结算" : "部分结算",
                body.get("settleMethod") == null ? null : i(body.get("settleMethod"), 0),
                now(), operator(), id);
        return R.ok(m("settlementId", id, "received", received, "unpaid", unpaid, "status", status));
    }

    @PostMapping("/orgSettlement/void")
    @Operation(summary = "结算单作废")
    public R<?> settlementVoid(@RequestBody Map<String, Object> body) {
        long id = Long.parseLong(s(body.get("settlementId"), "0"));
        List<Map<String, Object>> cur = rows("SELECT received_amount FROM pe_org_settlement WHERE settlement_id=?", id);
        if (!cur.isEmpty() && bd(cur.get(0).get("received_amount")).compareTo(BigDecimal.ZERO) > 0)
            return R.fail("409", "已收款结算单不可作废");
        jdbc.update("UPDATE pe_org_settlement SET settle_status=3, settle_status_name='已作废', memo=?, update_time=NOW() " +
                "WHERE settlement_id=?", s(body.get("reason"), "作废"), id);
        return R.ok();
    }

    // ==================== 工具 ====================

    // ==================== 单位登记工作台：合同子表格 / 套餐 TC 编码 / 人员套餐明细 ====================

    /** 单位合同子表格：按单位取合同信息 + 本次体检人数统计（男/女），无合同时按单位信息演示生成一行。 */
    @GetMapping("/orgUnit/contracts")
    @Operation(summary = "单位合同信息（含体检人数统计）")
    public R<List<Map<String, Object>>> unitContracts(@RequestParam String unitId) {
        String unitName = "";
        List<Map<String, Object>> us = rows("SELECT name FROM organization_archives WHERE organization_archives_id=?", unitId);
        if (!us.isEmpty()) unitName = s(us.get(0).get("name"), "");
        List<Map<String, Object>> cs = rows("SELECT c.* FROM grp_contract c WHERE c.is_deleted=0 AND ("
                + "c.company_id=? OR c.company_id IN (SELECT id FROM ent_company WHERE company_name=?) "
                + "OR c.contract_name LIKE ? OR c.contract_no LIKE ?) ORDER BY c.start_date DESC, c.id DESC",
                safeLong(unitId), unitName, "%" + unitName + "%", "%" + unitName + "%");
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> c : cs) {
            Map<String, Object> r = mapRows(List.of(c)).get(0);
            r.put("contractId", s(r.get("id"), "0"));
            r.put("contractName", s(r.get("contractName"), unitName + "年度体检合同"));
            fillContractCounts(r, unitId);
            out.add(r);
        }
        if (out.isEmpty()) {
            Map<String, Object> r = new LinkedHashMap<>();
            String year = new SimpleDateFormat("yyyy").format(new Date());
            r.put("id", 0);
            r.put("contractId", "0");
            r.put("contractNo", "HT-" + year + "-" + unitId);
            r.put("contractName", unitName + year + "年度体检");
            r.put("startDate", year + "-01-01");
            r.put("endDate", year + "-12-31");
            r.put("status", 1);
            r.put("examTypeName", "健康体检");
            r.put("contactName", "");
            r.put("contactPhone", "");
            fillContractCounts(r, unitId);
            out.add(r);
        }
        return R.ok(out);
    }

    /** 新增/修改单位合同。 */
    @PostMapping("/orgUnit/contract/save")
    @Operation(summary = "保存单位合同")
    public R<Map<String, Object>> saveUnitContract(@RequestBody Map<String, Object> body) {
        String unitId = s(body.get("unitId"), "").trim();
        String unitName = s(body.get("unitName"), "");
        String contractId = s(body.get("contractId"), "").trim();
        String name = s(body.get("contractName"), unitName + "年度体检合同").trim();
        String no = s(body.get("contractNo"), "").trim();
        if (no.isEmpty()) no = "HT-" + new SimpleDateFormat("yyyyMMddHHmmss").format(new Date()) + "-" + unitId;
        String start = s(body.get("startDate"), "");
        String end = s(body.get("endDate"), "");
        java.sql.Date sd = start.isEmpty() ? java.sql.Date.valueOf(LocalDate.now().withDayOfYear(1))
                : java.sql.Date.valueOf(start);
        java.sql.Date ed = end.isEmpty() ? java.sql.Date.valueOf(LocalDate.now().withMonth(12).withDayOfMonth(31))
                : java.sql.Date.valueOf(end);
        if (!contractId.isEmpty()) {
            jdbc.update("UPDATE grp_contract SET contract_no=?,contract_name=?,start_date=?,end_date=?,contact_name=?,"
                            + "contact_phone=?,remark=?,updated_by=?,updated_at=NOW() WHERE id=?",
                    no, name, sd, ed, s(body.get("contactName"), ""), s(body.get("contactPhone"), ""),
                    s(body.get("remark"), ""), safeLong(s(body.get("userId"), "0")), Long.parseLong(contractId));
            return R.ok(m("contractId", contractId, "contractNo", no));
        }
        long cid = nextId();
        jdbc.update("INSERT INTO grp_contract (id,institution_id,company_id,contract_no,contract_name,start_date,end_date,"
                        + "status,exam_type,contact_name,contact_phone,contact_person,remark,created_by)"
                        + " VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                cid, 0L, safeLong(unitId), no, name, sd, ed, 1, s(body.get("examTypeName"), "健康体检"),
                s(body.get("contactName"), ""), s(body.get("contactPhone"), ""),
                s(body.get("contactName"), ""), s(body.get("remark"), ""), safeLong(s(body.get("userId"), "0")));
        return R.ok(m("contractId", cid, "contractNo", no));
    }

    /** 删除单位合同（逻辑删除）。 */
    @PostMapping("/orgUnit/contract/delete")
    @Operation(summary = "删除单位合同")
    public R<?> deleteUnitContract(@RequestBody Map<String, Object> body) {
        long id = Long.parseLong(s(body.get("contractId"), "0"));
        jdbc.update("UPDATE grp_contract SET is_deleted=1 WHERE id=?", id);
        return R.ok(m("deleted", 1));
    }

    /** 单位合同联系人维护：无合同则按单位自动生成一份年度体检合同后写入联系人。 */
    @PostMapping("/orgUnit/contact/save")
    @Operation(summary = "保存单位合同联系人与手机号")
    public R<Map<String, Object>> saveUnitContact(@RequestBody Map<String, Object> body) {
        String unitId = s(body.get("unitId"), "").trim();
        if (unitId.isEmpty()) return R.fail("400", "单位不能为空");
        String unitName = s(body.get("unitName"), "");
        String contactName = s(body.get("contactName"), "");
        String contactPhone = s(body.get("contactPhone"), "");
        String year = new SimpleDateFormat("yyyy").format(new Date());
        String contractNo = "HT-" + year + "-" + unitId;
        List<Map<String, Object>> old = rows("SELECT id FROM grp_contract WHERE contract_no=?", contractNo);
        if (old.isEmpty()) {
            long cid = nextId();
            jdbc.update("INSERT INTO grp_contract (id,institution_id,company_id,contract_no,contract_name,start_date,end_date,"
                            + "status,created_by,contact_name,contact_phone,contact_person) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",
                    cid, 0L, safeLong(unitId), contractNo, unitName + year + "年度体检",
                    java.sql.Date.valueOf(year + "-01-01"), java.sql.Date.valueOf(year + "-12-31"),
                    1, safeLong(s(body.get("userId"), "0")), contactName, contactPhone, contactName);
            return R.ok(m("contractId", cid, "contractNo", contractNo));
        }
        long cid = Long.parseLong(String.valueOf(old.get(0).get("id")));
        jdbc.update("UPDATE grp_contract SET contact_name=?,contact_phone=?,contact_person=? WHERE id=?",
                contactName, contactPhone, contactName, cid);
        return R.ok(m("contractId", cid, "contractNo", contractNo));
    }

    private static long safeLong(String v) {
        try { return Long.parseLong(v); } catch (Exception e) { return 0L; }
    }

    private void fillContractCounts(Map<String, Object> r, String unitId) {
        List<Map<String, Object>> st = rows("SELECT COUNT(*) cnt, "
                + "SUM(CASE WHEN sex=1 OR sex='1' OR sex='男' THEN 1 ELSE 0 END) male, "
                + "SUM(CASE WHEN sex=2 OR sex='2' OR sex='女' THEN 1 ELSE 0 END) female "
                + "FROM pe_org_roster WHERE org_id=?", unitId);
        int total = st.isEmpty() ? 0 : i(st.get(0).get("cnt"), 0);
        int male = st.isEmpty() ? 0 : i(st.get(0).get("male"), 0);
        int female = st.isEmpty() ? 0 : i(st.get(0).get("female"), 0);
        if (total == 0) {
            List<Map<String, Object>> p = rows("SELECT COUNT(*) cnt, "
                    + "SUM(CASE WHEN sex_flag='1' THEN 1 ELSE 0 END) male, "
                    + "SUM(CASE WHEN sex_flag='2' THEN 1 ELSE 0 END) female "
                    + "FROM pe_person WHERE unit_id=? OR unit_code=?", unitId, unitId);
            if (!p.isEmpty()) { total = i(p.get(0).get("cnt"), 0); male = i(p.get(0).get("male"), 0); female = i(p.get(0).get("female"), 0); }
        }
        r.put("examTotalCount", total);
        r.put("maleCount", male);
        r.put("femaleCount", female);
        r.put("contactName", s(r.get("contactName"), s(r.get("contactPerson"), "")));
    }

    /** 单位套餐编码：TC5 + 5 位流水（TC500000 以下留给个人套餐）。 */
    @GetMapping("/orgCombo/next-code")
    @Operation(summary = "生成单位套餐编码 TC5xxxxx")
    public R<Map<String, Object>> nextUnitPackageCode() {
        List<Map<String, Object>> rs = rows("SELECT MAX(CAST(SUBSTRING(unit_package_code,4) AS UNSIGNED)) mx "
                + "FROM pe_org_combo WHERE unit_package_code LIKE 'TC5%'");
        long max = rs.isEmpty() || rs.get(0).get("mx") == null ? 0 : Long.parseLong(String.valueOf(rs.get(0).get("mx")));
        String code = String.format("TC5%05d", Math.max(1, max + 1));
        return R.ok(m("packageCode", code, "rule", "TC5 + 5 位流水；TC500000 以下为个人套餐"));
    }

    /** 导入人员行的套餐组合项目明细（单位套餐 → 基础套餐 → 组合项目）。 */
    @GetMapping("/orgRoster/comboItems")
    @Operation(summary = "体检人员套餐的组合项目明细")
    public R<List<Map<String, Object>>> rosterComboItems(@RequestParam(required = false) String rosterId,
                                                         @RequestParam(required = false) String comboName) {
        String target = s(comboName, "");
        if (rosterId != null && !rosterId.isBlank()) {
            List<Map<String, Object>> rs = rows("SELECT combo_name FROM pe_org_roster WHERE roster_id=?", rosterId);
            if (!rs.isEmpty()) target = s(rs.get(0).get("combo_name"), target);
        }
        if (target.isBlank()) return R.ok(new ArrayList<>());
        List<Map<String, Object>> rs = rows("SELECT i.ref_code comboCode,i.ref_name comboName,i.price,i.discount,i.required_flag requiredFlag "
                + "FROM pe_org_combo c JOIN pe_org_combo_item i ON i.org_combo_id=c.org_combo_id "
                + "WHERE c.combo_name=? OR c.unit_package_code=? ORDER BY i.sort", target, target);
        if (rs.isEmpty()) {
            rs = rows("SELECT pc.combo_code comboCode,c.combo_name comboName,pc.unit_price price,1.00 discount,pc.optional_flag requiredFlag "
                    + "FROM pe_package_combo pc JOIN pe_combo c ON c.combo_code=pc.combo_code "
                    + "WHERE pc.package_code IN (SELECT package_code FROM pe_package WHERE package_name=?) "
                    + "ORDER BY pc.sort_no", target);
        }
        return R.ok(mapRows(rs));
    }

    private static Object emptyToNull(String s) { return s == null || s.isEmpty() ? null : s; }
    private static String statusName(int s) {
        switch (s) { case 1: return "全部成功"; case 2: return "部分失败"; case 3: return "失败"; default: return "处理中"; }
    }
    private static boolean validIdCard(String id) {
        if (!id.matches("\\d{17}[\\dXx]")) return false;
        try {
            String body = id.substring(0, 17).toUpperCase();
            int[] w = {7,9,10,5,8,4,2,1,6,3,7,9,10,5,8,4,2};
            char[] c = "10X98765432".toCharArray();
            int sum = 0;
            for (int k = 0; k < 17; k++) sum += (body.charAt(k) - '0') * w[k];
            return c[sum % 11] == id.charAt(17);
        } catch (Exception e) { return false; }
    }
    private static Integer parseSex(String sex, String idCard) {
        if ("男".equals(sex) || "1".equals(sex)) return 1;
        if ("女".equals(sex) || "2".equals(sex)) return 2;
        if (idCard != null && idCard.length() >= 17) {
            int g = idCard.charAt(16) - '0';
            return g % 2 == 1 ? 1 : 2;
        }
        return null;
    }
}
