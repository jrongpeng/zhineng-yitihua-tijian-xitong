package com.hms.admin.controller;

import com.hms.admin.service.DeptOrder;
import com.hms.admin.service.BizCodeService;
import com.hms.admin.service.OccRosterComboService;
import com.hms.common.core.R;
import com.hms.security.context.LoginUser;
import com.hms.security.context.LoginUserContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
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
import java.sql.Statement;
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
    private final BizCodeService codeService;
    private final OccRosterComboService occComboService;
    /** 数据权限：名单/登记落库写当前院区（S2-P1-4 第二批）。 */
    private final com.hms.admin.v2.DataScopeService dataScope;
    private final AtomicLong idSeq = new AtomicLong(System.currentTimeMillis() + 1_000_000L);
    private static final Logger log = LoggerFactory.getLogger(MedicareOrgController.class);

    public MedicareOrgController(JdbcTemplate jdbc, BizCodeService codeService,
                                 OccRosterComboService occComboService,
                                 com.hms.admin.v2.DataScopeService dataScope) {
        this.jdbc = jdbc;
        this.codeService = codeService;
        this.occComboService = occComboService;
        this.dataScope = dataScope;
    }

    private static String s(Object o, String d) { return o == null ? d : String.valueOf(o); }
    private static Object nullIfEmpty(String v) { return v == null || v.isEmpty() ? null : v; }
    private static int i(Object o, int d) { return o == null ? d : ((Number) o).intValue(); }
    /** 0/1、true/false、"1"/"Y" 都当布尔读（MySQL tinyint 取回是 Integer） */
    private static boolean flag(Object o) {
        if (o == null) return false;
        if (o instanceof Boolean b) return b;
        if (o instanceof Number n) return n.intValue() != 0;
        String v = String.valueOf(o).trim();
        return "1".equals(v) || "true".equalsIgnoreCase(v) || "Y".equalsIgnoreCase(v);
    }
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

    /**
     * 单位名单预分配体检号：TJ + yyyyMMdd + 4 位流水，与现场登记落库的体检号同一套规则。
     * 取号时避开体检单（pe_exam_order）、人员档案（pe_person）两处已占用的号，
     * 保证名单上先出现的体检号在真正办登记时不会再被重新分配。
     */
    private String nextRosterVisitNo(java.util.Set<String> used) {
        String prefix = "TJ" + new SimpleDateFormat("yyyyMMdd").format(new Date());
        int next = 0;
        int off = prefix.length() + 1;
        try {
            Integer m = jdbc.queryForObject("SELECT IFNULL(MAX(CAST(SUBSTRING(pe_no,?) AS UNSIGNED)),0)"
                    + " FROM pe_exam_order WHERE pe_no LIKE ?", Integer.class, off, prefix + "%");
            if (m != null) next = Math.max(next, m);
        } catch (Exception ignored) { }
        try {
            Integer m = jdbc.queryForObject("SELECT IFNULL(MAX(CAST(SUBSTRING(pe_no,?) AS UNSIGNED)),0)"
                    + " FROM pe_person WHERE pe_no LIKE ?", Integer.class, off, prefix + "%");
            if (m != null) next = Math.max(next, m);
        } catch (Exception ignored) { }
        for (int i = 0; i < 3000; i++) {
            next++;
            if (next > 9999) throw new IllegalStateException("当日体检号流水已用尽（0000-9999）");
            String code = prefix + String.format("%04d", next);
            if (used.contains(code)) continue;
            Integer cnt;
            try {
                cnt = jdbc.queryForObject("SELECT (SELECT COUNT(*) FROM pe_exam_order WHERE pe_no=?)"
                        + " + (SELECT COUNT(*) FROM pe_person WHERE pe_no=?)", Integer.class, code, code);
            } catch (Exception e) { cnt = 0; }
            if (cnt != null && cnt > 0) continue;
            used.add(code);
            return code;
        }
        throw new IllegalStateException("当日体检号流水已用尽（0000-9999）");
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

    /**
     * 职业病名单：导入前按「体检阶段 + 职业病危害因素」预匹配组合项目（只算不落库）。
     *
     * <p>前端预览表拿它显示每行会自动带上哪些组合项目，导入时后端用同一套逻辑真正落成单位套餐。</p>
     */
    @PostMapping("/orgRoster/occComboMatch")
    @Operation(summary = "职业病名单组合项目预匹配")
    public R<List<Map<String, Object>>> occComboMatch(@RequestBody Map<String, Object> body) {
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) body.get("rows");
        List<Map<String, Object>> out = new ArrayList<>();
        if (rows == null) return R.ok(out);
        for (Map<String, Object> r : rows) {
            OccRosterComboService.Match mc = occComboService.preview(
                    s(r.get("examStage"), ""), s(r.get("hazardFactors"), ""));
            int count = mc.codes == null || mc.codes.isEmpty() ? 0 : mc.codes.split(",").length;
            out.add(m("index", r.get("index"), "codes", mc.codes, "names", mc.names,
                    "count", count, "unmatched", mc.unmatchedFactors));
        }
        return R.ok(out);
    }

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
        // 人员名单必须跟随合同：合同必填、必须存在、必须属于该单位
        if (contractId == null || contractId == 0L) return R.fail("400", "请先选择单位合同，人员名单必须跟随合同导入");
        List<Map<String, Object>> cs = rows("SELECT id, contract_no, contract_name, company_id, exam_type FROM grp_contract "
                + "WHERE id=? AND is_deleted=0", contractId);
        if (cs.isEmpty()) return R.fail("400", "合同不存在或已删除");
        String contractNo = s(cs.get(0).get("contract_no"), "");
        if (contractName.isBlank()) contractName = s(cs.get(0).get("contract_name"), "");
        // 合同的体检类别决定名单的必填口径：职业病体检要工种 / 危害因素 / 接害工龄 / 体检阶段
        String contractExamType = s(cs.get(0).get("exam_type"), "");
        boolean occContract = isOccExamType(contractExamType);
        long contractUnit = safeLong(s(cs.get(0).get("company_id"), "0"));
        if (contractUnit == 0L) {
            // 历史合同可能没写单位归属，按当前单位回填，保证后续按单位过滤能命中
            jdbc.update("UPDATE grp_contract SET company_id=? WHERE id=?", safeLong(orgId), contractId);
        }
        if (list == null || list.isEmpty()) return R.fail("400", "无有效数据行");
        String batchNo = "MD" + new SimpleDateFormat("yyyyMMddHHmmss").format(new Date())
                + String.format("%03d", Math.abs((int) (idSeq.get() % 1000)));
        long batchId = nextId();
        int success = 0, fail = 0;
        int occMatched = 0, occNoCombo = 0;
        java.util.Set<String> unmatchedFactors = new java.util.LinkedHashSet<>();
        List<Map<String, Object>> failRows = new ArrayList<>();
        java.util.Set<String> idSet = new java.util.HashSet<>();
        java.util.Set<String> visitNoSet = new java.util.HashSet<>();
        String examType = s(body.get("examType"), "HEALTH");
        for (Map<String, Object> row : list) {
            String name = s(row.get("personName") != null ? row.get("personName") : row.get("name"), "").trim();
            String idCard = s(row.get("idCard"), "").trim();
            String phone = s(row.get("phone"), "").trim();
            String dept = s(row.get("department"), "").trim();
            // 职业病体检专用字段（健康体检合同允许放空）
            String workType = s(row.get("workType"), "").trim();
            String hazardFactors = s(row.get("hazardFactors"), "").trim();
            String exposureRaw = s(row.get("exposureYears"), "").trim();
            String examStage = s(row.get("examStage"), "").trim();
            String reason = "";
            if (name.isEmpty()) reason = "姓名必填";
            else if (occContract && workType.isEmpty()) reason = "职业病体检缺 工种";
            else if (occContract && hazardFactors.isEmpty()) reason = "职业病体检缺 职业病危害因素";
            else if (occContract && exposureRaw.isEmpty()) reason = "职业病体检缺 接害工龄(年)";
            else if (occContract && !exposureRaw.isEmpty() && parseYears(exposureRaw) == null)
                reason = "接害工龄(年)应为数字";
            else if (occContract && !EXAM_STAGES.contains(examStage))
                reason = "体检阶段应为 上岗前 / 在岗期间 / 离岗时 / 应急";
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
            // 出生日期缺失时用身份证号补，名单里的年龄就靠它算
            if (birthday.isEmpty() && !idCard.isEmpty()) birthday = birthFromIdCard(idCard);
            String examNo = s(row.get("examNo"), "").trim();
            if (examNo.isEmpty()) {
                try { examNo = nextRosterVisitNo(visitNoSet); }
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
            // 职业病体检：按「体检阶段 + 职业病危害因素」自动匹配组合项目，并落成可复用的单位套餐
            String autoComboId = null, autoComboName = null, autoComboCodes = null, autoComboNames = null;
            if (occContract) {
                try {
                    OccRosterComboService.Match mc = occComboService.assign(orgId, orgName, contractId, contractNo,
                            examStage, hazardFactors);
                    if (mc.hit()) {
                        autoComboId = mc.comboId;
                        autoComboName = mc.comboName;
                        autoComboCodes = mc.codes;
                        autoComboNames = mc.names;
                        occMatched++;
                    } else {
                        occNoCombo++;
                    }
                    unmatchedFactors.addAll(mc.unmatchedFactors);
                } catch (Exception e) {
                    log.warn("[OCC-AUTO] 名单自动匹配组合项目失败 org={} name={}: {}", orgId, name, e.toString());
                }
            }
            upsertOrgPerson(batchId, nextId(), orgId, orgName, dept, name, sex, idCard, phone, birthday,
                    examNo, contractId, contractNo, contractName, workType, hazardFactors,
                    exposureRaw.isEmpty() ? null : parseYears(exposureRaw),
                    examStage, autoComboId, autoComboName, autoComboCodes, autoComboNames, s(row.get("comboName"), ""));
            success++;
        }
        int status = success == 0 ? 3 : (fail == 0 ? 1 : 2);
        jdbc.update("INSERT INTO pe_org_roster_batch (batch_id,batch_no,org_id,org_name,batch_name,total_count," +
                        "success_count,fail_count,import_status,import_status_name,operator_name,create_time," +
                        "contract_id,contract_name,contract_no) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                batchId, batchNo, orgId, orgName, batchName, list.size(), success, fail,
                status, statusName(status), operator(), now(), contractId, contractName, contractNo);
        return R.ok(m("batchId", batchId, "batchNo", batchNo, "total", list.size(),
                "success", success, "fail", fail, "failRows", failRows,
                "occMatched", occMatched, "occNoCombo", occNoCombo,
                "unmatchedFactors", new ArrayList<>(unmatchedFactors)));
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
        StringBuilder sql = new StringBuilder("SELECT p.person_id AS roster_id, p.person_id, "
                + "p.name AS person_name, p.id_card_no AS id_card, CAST(p.sex_flag AS CHAR) AS sex, p.phone, "
                + "p.dept_name AS department, p.unit_package_name AS combo_name, p.pe_no AS exam_no, "
                + "p.work_type, p.hazard_factors, p.exposure_years, p.exam_stage, p.contract_id, p.contract_code AS contract_no, "
                + "p.roster_status, p.roster_status_name, p.create_time, p.batch_id, "
                + "IFNULL(p.person_status,'10') AS person_status, "
                + "IFNULL(d.status_color,'#86909C') AS status_color, IFNULL(d.status_name,'登记') AS status_name "
                + "FROM pe_person p "
                + "LEFT JOIN pe_person_status_dict d ON d.status_code=IFNULL(p.person_status,'10') "
                + "WHERE (p.roster_source_id IS NOT NULL OR p.data_source_flag='org') AND IFNULL(p.is_deleted,0)=0 ");
        List<Object> a = new ArrayList<>();
        if (batchId != null && !batchId.isBlank()) { sql.append("AND p.batch_id=? "); a.add(batchId); }
        if (orgId != null && !orgId.isBlank()) { sql.append("AND p.unit_id=? "); a.add(orgId); }
        if (contractId != null && !contractId.isBlank()) { sql.append("AND p.contract_id=? "); a.add(safeLong(contractId)); }
        if (keyword != null && !keyword.isBlank()) {
            sql.append("AND (p.name LIKE ? OR p.id_card_no LIKE ?) ");
            a.add("%" + keyword + "%"); a.add("%" + keyword + "%");
        }
        appendLike(sql, a, "p.name", personName);
        appendLike(sql, a, "p.id_card_no", idCard);
        appendLike(sql, a, "CAST(p.sex_flag AS CHAR)", sex);
        appendLike(sql, a, "p.phone", phone);
        appendLike(sql, a, "p.dept_name", department);
        appendLike(sql, a, "p.unit_package_name", comboName);
        appendLike(sql, a, "p.pe_no", examNo);
        appendLike(sql, a, "p.roster_status_name", rosterStatusName);
        sql.append("ORDER BY p.create_time DESC, p.person_id DESC");
        return R.ok(page(rows(sql.toString(), a.toArray()), current, size));
    }

    /**
     * 未自动分配套餐的名单人员 + 原因。
     *
     * <p>导入抽屉里单独列一张表：把这批「套餐为空」的人摊开，并按导入时同一套
     * 「体检阶段 + 危害因素」匹配逻辑写清为什么没匹配上（缺字段 / 阶段没配必检组合 /
     * 因素名对不上主数据 / 非职业病合同不做自动匹配），方便补主数据或直接去手工分配。</p>
     */
    @GetMapping("/orgRoster/unassigned")
    @Operation(summary = "未自动分配套餐的名单人员及原因")
    public R<Map<String, Object>> rosterUnassigned(@RequestParam(defaultValue = "1") int current,
                                                   @RequestParam(defaultValue = "20") int size,
                                                   @RequestParam(required = false) String orgId,
                                                   @RequestParam(required = false) String contractId,
                                                   @RequestParam(required = false) String keyword) {
        StringBuilder sql = new StringBuilder("SELECT p.person_id AS roster_id, p.name AS person_name, p.id_card_no AS id_card, "
                + "p.dept_name AS department, p.phone, p.work_type, p.hazard_factors, p.exposure_years, p.exam_stage, p.pe_no AS exam_no, "
                + "p.contract_id, p.contract_code AS contract_no, p.roster_status_name, p.create_time "
                + "FROM pe_person p WHERE (p.roster_source_id IS NOT NULL OR p.data_source_flag='org') "
                + "AND IFNULL(p.unit_package_name,'')='' AND IFNULL(p.roster_status,0)<>-1 AND IFNULL(p.is_deleted,0)=0 ");
        List<Object> a = new ArrayList<>();
        if (orgId != null && !orgId.isBlank()) { sql.append("AND p.unit_id=? "); a.add(orgId); }
        if (contractId != null && !contractId.isBlank()) { sql.append("AND p.contract_id=? "); a.add(safeLong(contractId)); }
        if (keyword != null && !keyword.isBlank()) {
            sql.append("AND (p.name LIKE ? OR p.id_card_no LIKE ?) ");
            a.add("%" + keyword + "%"); a.add("%" + keyword + "%");
        }
        sql.append("ORDER BY p.create_time DESC, p.person_id DESC");
        List<Map<String, Object>> list = rows(sql.toString(), a.toArray());
        boolean occContract = false;
        if (contractId != null && !contractId.isBlank()) {
            List<Map<String, Object>> cs = rows("SELECT exam_type FROM grp_contract WHERE id=? AND is_deleted=0",
                    safeLong(contractId));
            occContract = !cs.isEmpty() && isOccExamType(s(cs.get(0).get("exam_type"), ""));
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : list) {
            Map<String, Object> mm = new LinkedHashMap<>(r);
            mm.put("reason", occContract
                    ? occComboService.diagnose(s(r.get("exam_stage"), ""), s(r.get("hazard_factors"), ""))
                    : "本合同不是职业病体检，不自动匹配，请手工分配套餐");
            out.add(mm);
        }
        return R.ok(page(out, current, size));
    }

    // ==================== 导入字段映射（存 sys_import_mapping，可增删改） ====================

    @GetMapping("/orgRoster/mapping")
    @Operation(summary = "导入字段映射查询")
    public R<List<Map<String, Object>>> rosterMapping(@RequestParam(required = false) String bizCode) {
        String biz = bizCode == null || bizCode.isBlank() ? "unit_roster" : bizCode;
        List<Map<String, Object>> list = rows("SELECT id, biz_code, target_field, target_label, source_header," +
                " required_flag, auto_flag, rule_text, sort_no FROM sys_import_mapping" +
                " WHERE biz_code=? ORDER BY sort_no, id", biz);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : list) {
            Map<String, Object> mm = new LinkedHashMap<>();
            mm.put("id", r.get("id"));
            mm.put("bizCode", s(r.get("biz_code"), biz));
            mm.put("targetField", s(r.get("target_field"), ""));
            mm.put("targetLabel", s(r.get("target_label"), ""));
            mm.put("sourceHeader", s(r.get("source_header"), ""));
            mm.put("required", flag(r.get("required_flag")));
            mm.put("autoFlag", flag(r.get("auto_flag")));
            mm.put("ruleText", s(r.get("rule_text"), ""));
            mm.put("sortNo", r.get("sort_no") == null ? 0 : ((Number) r.get("sort_no")).intValue());
            out.add(mm);
        }
        return R.ok(out);
    }

    /** 整表保存：提交的行按 target_field 上插下改，库里多出来的映射删掉。 */
    @PostMapping("/orgRoster/mapping/save")
    @Operation(summary = "导入字段映射保存（整表）")
    public R<Map<String, Object>> rosterMappingSave(@RequestBody Map<String, Object> body) {
        String biz = s(body.get("bizCode"), "unit_roster");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> list = (List<Map<String, Object>>) body.get("rows");
        if (list == null) return R.fail("400", "缺少映射行");
        List<String> keep = new ArrayList<>();
        int sort = 0;
        for (Map<String, Object> r : list) {
            String field = s(r.get("targetField"), "").trim();
            String label = s(r.get("targetLabel"), "").trim();
            String header = s(r.get("sourceHeader"), "").trim();
            boolean auto = flag(r.get("autoFlag"));
            if (field.isEmpty()) return R.fail("400", "系统字段不能为空");
            if (label.isEmpty()) return R.fail("400", "字段中文名不能为空");
            if (!auto && header.isEmpty()) return R.fail("400", label + "：请填写名单列名，或勾成自动推导");
            if (keep.contains(field)) return R.fail("400", "系统字段重复：" + field);
            keep.add(field);
            sort += 10;
            int sortNo = r.get("sortNo") == null ? sort : ((Number) r.get("sortNo")).intValue();
            Integer exists = jdbc.queryForObject("SELECT COUNT(*) FROM sys_import_mapping WHERE biz_code=? AND target_field=?",
                    Integer.class, biz, field);
            if (exists != null && exists > 0) {
                jdbc.update("UPDATE sys_import_mapping SET target_label=?, source_header=?, required_flag=?," +
                                " auto_flag=?, rule_text=?, sort_no=? WHERE biz_code=? AND target_field=?",
                        label, header, flag(r.get("required")) ? 1 : 0, auto ? 1 : 0,
                        s(r.get("ruleText"), ""), sortNo, biz, field);
            } else {
                jdbc.update("INSERT INTO sys_import_mapping" +
                                "(biz_code,target_field,target_label,source_header,required_flag,auto_flag,rule_text,sort_no)" +
                                " VALUES(?,?,?,?,?,?,?,?)",
                        biz, field, label, header, flag(r.get("required")) ? 1 : 0, auto ? 1 : 0,
                        s(r.get("ruleText"), ""), sortNo);
            }
        }
        List<Map<String, Object>> old = rows("SELECT target_field FROM sys_import_mapping WHERE biz_code=?", biz);
        int removed = 0;
        for (Map<String, Object> o : old) {
            String f = s(o.get("target_field"), "");
            if (!keep.contains(f)) {
                jdbc.update("DELETE FROM sys_import_mapping WHERE biz_code=? AND target_field=?", biz, f);
                removed++;
            }
        }
        return R.ok(m("saved", keep.size(), "removed", removed));
    }

    @PostMapping("/orgRoster/mapping/delete")
    @Operation(summary = "删除一条导入字段映射")
    public R<?> rosterMappingDelete(@RequestBody Map<String, Object> body) {
        long id = Long.parseLong(s(body.get("id"), "0"));
        if (id <= 0) return R.fail("400", "缺少映射 id");
        jdbc.update("DELETE FROM sys_import_mapping WHERE id=?", id);
        return R.ok(m("id", id));
    }

    @PostMapping("/orgRoster/void")
    @Operation(summary = "名单作废")
    public R<?> rosterVoid(@RequestBody Map<String, Object> body) {
        long id = Long.parseLong(s(body.get("rosterId"), "0"));
        jdbc.update("UPDATE pe_person SET roster_status=9, roster_status_name='已作废', " +
                "import_fail_reason=? WHERE person_id=?", s(body.get("reason"), "作废"), id);
        return R.ok(m("rosterId", id));
    }

    /**
     * 删除名单人员（单位登记1 → 人员名单 → 删除）。
     *
     * <p>只删还没开始体检的人：名单导入/分配套餐后状态已自动置「登记」（roster_status=1），
     * 所以这里按「是否已有体检单 / 是否已体检」判断：没有体检单的名单人员可以删（置 -1 从名单里消失）；
     * 已有体检单或已体检的锁住不删，返回 blocked 让前端提示改用「作废」。</p>
     */
    @PostMapping("/orgRoster/delete")
    @Operation(summary = "删除名单人员（待登记才可删）")
    public R<Map<String, Object>> rosterDelete(@RequestBody Map<String, Object> body) {
        List<Object> ids = new ArrayList<>();
        Object one = body.get("rosterId");
        Object many = body.get("rosterIds");
        if (many instanceof List<?> l) {
            for (Object o : l) if (!s(o, "").isBlank()) ids.add(Long.parseLong(s(o, "0")));
        }
        if (one != null && !s(one, "").isBlank()) ids.add(Long.parseLong(s(one, "0")));
        if (ids.isEmpty()) return R.fail("400", "请选择要删除的人员");
        int deleted = 0;
        List<Map<String, Object>> blocked = new ArrayList<>();
        for (Object idObj : ids) {
            long id = (Long) idObj;
            List<Map<String, Object>> rs = rows("SELECT person_id, name AS person_name, id_card_no AS id_card, pe_no AS exam_no, roster_status" +
                    " FROM pe_person WHERE person_id=? AND IFNULL(is_deleted,0)=0", id);
            if (rs.isEmpty()) { blocked.add(m("name", id, "reason", "名单记录不存在")); continue; }
            Map<String, Object> r = rs.get(0);
            String name = s(r.get("person_name"), "");
            int st = r.get("roster_status") == null ? 0 : ((Number) r.get("roster_status")).intValue();
            String idCard = s(r.get("id_card"), "");
            String examNo = s(r.get("exam_no"), "");
            if (st == 2) {
                blocked.add(m("name", name, "reason", "已体检，不能删除（可作废）"));
                continue;
            }
            // 有体检单（已真正登记过）也不给删，避免档案与名单脱节
            Integer orders = 0;
            if (!idCard.isBlank()) {
                orders = jdbc.queryForObject("SELECT COUNT(*) FROM pe_exam_order e" +
                        " JOIN pe_person p ON p.person_id=e.person_id WHERE p.id_card_no=?", Integer.class, idCard);
            }
            if (orders == null || orders == 0) {
                if (!examNo.isBlank()) {
                    orders = jdbc.queryForObject("SELECT COUNT(*) FROM pe_exam_order WHERE pe_no=?", Integer.class, examNo);
                }
            }
            if (orders != null && orders > 0) {
                blocked.add(m("name", name, "reason", "已有体检单（" + examNo + "），不能删除（可作废）"));
                continue;
            }
            jdbc.update("UPDATE pe_person SET roster_status=-1, roster_status_name='已删除'," +
                    " import_fail_reason=?, is_deleted=1 WHERE person_id=?", "单位登记1 手工删除", id);
            deleted++;
        }
        return R.ok(m("deleted", deleted, "blocked", blocked));
    }

    // ==================== P11 单位套餐 ====================

    @GetMapping("/orgCombo/page")
    @Operation(summary = "单位套餐分页（可按单位、合同过滤）")
    public R<Map<String, Object>> orgComboPage(@RequestParam(defaultValue = "1") int current,
                                               @RequestParam(defaultValue = "20") int size,
                                               @RequestParam(required = false) String orgId,
                                               @RequestParam(required = false) String contractId) {
        List<String> w = new ArrayList<>();
        List<Object> a = new ArrayList<>();
        if (orgId != null && !orgId.isBlank()) { w.add("org_id=?"); a.add(orgId); }
        if (contractId != null && !contractId.isBlank()) { w.add("contract_id=?"); a.add(contractId); }
        String where = w.isEmpty() ? "" : " WHERE " + String.join(" AND ", w);
        return R.ok(page(rows("SELECT * FROM pe_org_combo" + where + " ORDER BY create_time DESC", a.toArray()), current, size));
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
        StringBuilder sql = new StringBuilder("SELECT combo_code, combo_name, pinyin_code, short_code, exec_dept_name, combo_price AS price, IFNULL(sort_no,9999) AS sort_no "
                + "FROM pe_combo WHERE status_flag=1 ");
        List<Object> a = new ArrayList<>();
        if (keyword != null && !keyword.isBlank()) {
            sql.append("AND (combo_name LIKE ? OR combo_code LIKE ? OR pinyin_code LIKE ? OR short_code LIKE ? OR exec_dept_name LIKE ?) ");
            for (int k = 0; k < 5; k++) a.add("%" + keyword.trim() + "%");
        }
        sql.append("ORDER BY " + DeptOrder.deptSort("exec_dept_name") + ", " + DeptOrder.deptName("exec_dept_name") + ", " + DeptOrder.comboSort("sort_no") + ", " + DeptOrder.comboName("combo_name") + ", id LIMIT 500");
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows(sql.toString(), a.toArray())) {
            out.add(m("comboCode", s(r.get("combo_code"), ""), "comboName", s(r.get("combo_name"), ""),
                    "pinyinCode", s(r.get("pinyin_code"), ""), "deptName", s(r.get("exec_dept_name"), ""),
                    "price", bd(r.get("price")), "sortNo", i(r.get("sort_no"), 9999)));
        }
        return R.ok(out);
    }

    /** 组合项目 + 其下体检项目明细：单位套餐「包含项目」按组合项目选时用（勾一个组合即带入它包含的全部体检项目）。 */
    @GetMapping("/orgCombo/combo-items")
    @Operation(summary = "组合项目及其体检项目明细")
    public R<List<Map<String, Object>>> comboWithItems(@RequestParam(required = false) String keyword) {
        StringBuilder sql = new StringBuilder("SELECT c.combo_code, c.combo_name, IFNULL(c.exec_dept_name,'') AS dept_name,"
                + " IFNULL(c.combo_price,0) AS price, i.item_code, i.item_name, IFNULL(i.price,0) AS item_price,"
                + " IFNULL(i.dept_name,'') AS item_dept"
                + " FROM pe_combo c"
                + " LEFT JOIN pe_combo_item ci ON ci.combo_code=c.combo_code"
                + " LEFT JOIN pe_exam_item i ON i.item_code=ci.item_code AND IFNULL(i.status_flag,1)=1"
                + " WHERE c.status_flag=1 ");
        List<Object> a = new ArrayList<>();
        if (keyword != null && !keyword.isBlank()) {
            sql.append("AND (c.combo_name LIKE ? OR c.combo_code LIKE ? OR IFNULL(c.pinyin_code,'') LIKE ?"
                    + " OR IFNULL(c.exec_dept_name,'') LIKE ?) ");
            for (int k = 0; k < 4; k++) a.add("%" + keyword.trim() + "%");
        }
        sql.append("ORDER BY " + DeptOrder.deptSort("c.exec_dept_name") + ", " + DeptOrder.deptName("c.exec_dept_name") + ", " + DeptOrder.comboSort("c.sort_no") + ", " + DeptOrder.comboName("c.combo_name") + ", c.id, ci.sort_no, ci.item_code");
        List<Map<String, Object>> out = new ArrayList<>();
        Map<String, Map<String, Object>> byCode = new LinkedHashMap<>();
        for (Map<String, Object> r : rows(sql.toString(), a.toArray())) {
            String code = s(r.get("combo_code"), "");
            if (code.isEmpty()) continue;
            Map<String, Object> combo = byCode.get(code);
            if (combo == null) {
                combo = m("comboCode", code, "comboName", s(r.get("combo_name"), ""),
                        "deptName", s(r.get("dept_name"), ""), "price", bd(r.get("price")),
                        "items", new ArrayList<Map<String, Object>>());
                byCode.put(code, combo);
                out.add(combo);
            }
            String itemCode = s(r.get("item_code"), "");
            if (itemCode.isEmpty()) continue;
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> items = (List<Map<String, Object>>) combo.get("items");
            items.add(m("code", itemCode, "name", s(r.get("item_name"), ""),
                    "price", bd(r.get("item_price")), "dept", s(r.get("item_dept"), "")));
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
        // 单位套餐必须挂合同：校验合同存在并回填合同编号
        String contractId = s(master.get("contractId"), "").trim();
        String contractNo = s(master.get("contractNo"), "").trim();
        if (!contractId.isEmpty() && !"0".equals(contractId)) {
            List<Map<String, Object>> cs = rows("SELECT id, contract_no FROM grp_contract WHERE id=? AND is_deleted=0",
                    Long.parseLong(contractId));
            if (cs.isEmpty()) return R.fail("400", "合同不存在：" + contractId);
            contractNo = s(cs.get(0).get("contract_no"), contractNo);
        } else {
            contractId = null;
            contractNo = null;
        }
        // 套餐编号未给则按 DT + 6 位规则取号
        String pkgCode = s(master.get("unitPackageCode"), "").trim();
        if (pkgCode.isEmpty()) {
            pkgCode = codeService.nextUnitPackageCode();
            master.put("unitPackageCode", pkgCode);
        }
        // 组合标识与组合编码兜底：新套餐统一用 DT 编号，避免 (org_id,combo_id) 唯一键冲突与 combo_code 空值
        if (s(master.get("comboId"), "").trim().isEmpty()) master.put("comboId", pkgCode);
        if (s(master.get("comboCode"), "").trim().isEmpty()) master.put("comboCode", pkgCode);
        if (id.isEmpty()) {
            jdbc.update("INSERT INTO pe_org_combo (org_combo_id,org_id,org_name,combo_id,combo_code,combo_name," +
                            "original_price,agreement_price,discount,effective_date,expire_date,person_limit,active_flag," +
                            "active_flag_name,memo,create_time,unit_package_code,package_type,contract_id,contract_no) " +
                            "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    cid, s(master.get("orgId"), ""), s(master.get("orgName"), ""),
                    s(master.get("comboId"), ""), s(master.get("comboCode"), ""), s(master.get("comboName"), ""),
                    original, agreement, discount, emptyToNull(s(master.get("effectiveDate"), "")),
                    emptyToNull(s(master.get("expireDate"), "")), master.get("personLimit") == null ? null : i(master.get("personLimit"), 0),
                    i(master.get("activeFlag"), 1), i(master.get("activeFlag"), 1) == 1 ? "启用" : "停用",
                    s(master.get("memo"), ""), now(),
                    pkgCode, s(master.get("packageType"), "unit"), contractId, contractNo);
        } else {
            jdbc.update("UPDATE pe_org_combo SET org_name=?,combo_code=?,combo_name=?,original_price=?,agreement_price=?, " +
                            "discount=?,effective_date=?,expire_date=?,person_limit=?,active_flag=?,active_flag_name=?,memo=?,update_time=NOW(), " +
                            "unit_package_code=?,package_type=?,contract_id=?,contract_no=? WHERE org_combo_id=?",
                    s(master.get("orgName"), ""), s(master.get("comboCode"), ""), s(master.get("comboName"), ""),
                    original, agreement, discount, emptyToNull(s(master.get("effectiveDate"), "")),
                    emptyToNull(s(master.get("expireDate"), "")), master.get("personLimit") == null ? null : i(master.get("personLimit"), 0),
                    i(master.get("activeFlag"), 1), i(master.get("activeFlag"), 1) == 1 ? "启用" : "停用",
                    s(master.get("memo"), ""),
                    pkgCode, s(master.get("packageType"), "unit"), contractId, contractNo, cid);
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
        return R.ok(m("orgComboId", cid, "unitPackageCode", pkgCode, "contractNo", contractNo));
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
        int noGenerated = 0;
        // 分配套餐当天即登记日期：写回名单时同步 register_time=NOW()
        String today = new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new java.util.Date());
        java.util.Set<String> used = new java.util.HashSet<>();
        if (rosterIds != null) for (Object rid : rosterIds) {
            long personId = Long.parseLong(s(rid, "0"));
            List<Map<String, Object>> rs = rows("SELECT person_id, IFNULL(pe_no,'') AS exam_no,"
                    + " IFNULL(roster_status,0) AS roster_status FROM pe_person WHERE person_id=? AND IFNULL(is_deleted,0)=0", personId);
            if (rs.isEmpty()) continue;
            String examNo = s(rs.get(0).get("exam_no"), "");
            int st = rs.get(0).get("roster_status") == null ? 0 : ((Number) rs.get(0).get("roster_status")).intValue();
            // 分到套餐的人若还没体检号，就地预生成（与现场登记同一套 TJ 号），避免到位后又要重新取号
            if (examNo.isEmpty()) {
                try {
                    examNo = nextRosterVisitNo(used);
                    noGenerated++;
                } catch (Exception e) {
                    examNo = "";
                }
            }
            if (!examNo.isEmpty()) used.add(examNo);
            // 只把「还没登记」的人置为登记，已体检/已作废的不回退状态
            boolean markRegistered = st == 0;
            String sets = "unit_package_id=?, unit_package_name=?, register_date=COALESCE(?,register_date),"
                    + " pe_no=COALESCE(NULLIF(?,''),pe_no)"
                    + (markRegistered ? ", roster_status=1, roster_status_name='登记'" : "");
            updated += jdbc.update("UPDATE pe_person SET " + sets + " WHERE person_id=?",
                    cid, comboName, today, examNo, personId);
            // 分配即建档：同步生成 pe_exam_order / pe_order_item，
            // 这样名单里的人到科室接诊刷号就能直接打开（否则只会报「未找到体检号」）
            if (!examNo.isEmpty()) {
                try {
                    ensureRosterPerson(personId);
                } catch (Exception e) {
                    log.warn("名单建档失败 personId={} examNo={}: {}", personId, examNo, e.toString());
                }
            }
        }
        // 已分配人数据实回填（按名单实际持有该套餐的人数统计）
        if (!cid.isEmpty() && !"0".equals(cid)) {
            jdbc.update("UPDATE pe_org_combo SET used_count=(SELECT COUNT(*) FROM pe_person WHERE CAST(unit_package_id AS CHAR)=?) "
                    + "WHERE org_combo_id=?", cid, Long.parseLong(cid));
        }
        return R.ok(m("assignId", aid, "rosterUpdated", updated, "visitNoGenerated", noGenerated));
    }

    // ==================== 名单即建档 ====================

    /**
     * 单位名册人员并入 pe_person：身份证（兜底体检号）查重，已存在则回填名册/合同/套餐/职业病属性，
     * 不存在则生成待登记档案。合并后 pe_person 为唯一人员主表，不再写 pe_org_roster。
     *
     * @return 人员档案 personId
     */
    private Long upsertOrgPerson(Long batchId, Long rosterSourceId, String orgId, String orgName, String dept,
                                 String name, Integer sex, String idCard, String phone, String birthday, String examNo,
                                 Long contractId, String contractNo, String contractName, String workType, String hazardFactors,
                                 java.math.BigDecimal exposureYears, String examStage, String autoComboId, String autoComboName,
                                 String autoComboCodes, String autoComboNames, String fallbackComboName) {
        Long personId = null;
        if (!idCard.isEmpty()) {
            List<Map<String, Object>> ex = rows("SELECT person_id FROM pe_person WHERE id_card_no=? AND IFNULL(is_deleted,0)=0 ORDER BY person_id DESC LIMIT 1", idCard);
            if (!ex.isEmpty()) personId = ((Number) ex.get(0).get("person_id")).longValue();
        }
        if (personId == null && !examNo.isEmpty()) {
            List<Map<String, Object>> ex = rows("SELECT person_id FROM pe_person WHERE pe_no=? AND IFNULL(is_deleted,0)=0 LIMIT 1", examNo);
            if (!ex.isEmpty()) personId = ((Number) ex.get(0).get("person_id")).longValue();
        }
        String pkgName = !autoComboName.isEmpty() ? autoComboName : fallbackComboName;
        if (personId == null) {
            String bd = birthday == null ? null : (birthday.length() >= 10 ? birthday.substring(0, 10) : null);
            int age = 0;
            if (bd != null) {
                try {
                    LocalDate b = LocalDate.parse(bd);
                    LocalDate t = LocalDate.now();
                    age = t.getYear() - b.getYear() - (t.getDayOfYear() < b.getDayOfYear() ? 1 : 0);
                    if (age < 0) age = 0;
                } catch (Exception ignore) { }
            }
            String personSql = "INSERT INTO pe_person (pe_no,name,id_type_flag,id_card_no,sex_flag,birthday,age,phone,"
                    + " work_unit,dept_name,register_date,physical_type_flag,person_status,"
                    + " unit_id,unit_code,contract_id,contract_code,contract_name,work_type,hazard_factor,hazard_factors,"
                    + " exposure_years,exam_stage,unit_package_id,unit_package_name,occ_combo_codes,occ_combo_names,"
                    + " batch_id,roster_source_id,roster_status,roster_status_name,creator,remark,campus_id) "
                    + " VALUES (?,?,?,?,?,?,?,?,?,?,CURDATE(),'1','10',?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)";
            Object[] pa = {
                    examNo.isEmpty() ? null : examNo, name, "1", idCard.isEmpty() ? null : idCard, sex, bd, age,
                    phone.isEmpty() ? null : phone, orgName.isEmpty() ? null : orgName, dept.isEmpty() ? null : dept,
                    nullIfEmpty(orgId), nullIfEmpty(orgId), contractId, nullIfEmpty(contractNo), nullIfEmpty(contractName),
                    workType.isEmpty() ? null : workType, hazardFactors.isEmpty() ? null : hazardFactors,
                    hazardFactors.isEmpty() ? null : hazardFactors, exposureYears, examStage.isEmpty() ? null : examStage,
                    nullIfEmpty(autoComboId), pkgName.isEmpty() ? null : pkgName, autoComboCodes, autoComboNames,
                    batchId, rosterSourceId, 1, "登记", "单位名单导入", "单位名册导入生成的待登记档案",
                    dataScope.currentCampusId()
            };
            KeyHolder kh = new GeneratedKeyHolder();
            jdbc.update(con -> {
                var ps = con.prepareStatement(personSql, Statement.RETURN_GENERATED_KEYS);
                for (int k = 0; k < pa.length; k++) ps.setObject(k + 1, pa[k]);
                return ps;
            }, kh);
            Number key = kh.getKey();
            return key == null ? null : key.longValue();
        }
        jdbc.update("UPDATE pe_person SET "
                        + " unit_id=IFNULL(unit_id,?), unit_code=IFNULL(unit_code,?), work_unit=COALESCE(?,work_unit), dept_name=COALESCE(?,dept_name),"
                        + " contract_id=?, contract_code=?, contract_name=?, "
                        + " unit_package_id=IFNULL(unit_package_id,?), unit_package_name=COALESCE(?,unit_package_name), "
                        + " work_type=COALESCE(?,work_type), hazard_factors=COALESCE(?,hazard_factors), hazard_factor=COALESCE(?,hazard_factor),"
                        + " exposure_years=COALESCE(?,exposure_years), exam_stage=COALESCE(?,exam_stage),"
                        + " occ_combo_codes=COALESCE(?,occ_combo_codes), occ_combo_names=COALESCE(?,occ_combo_names),"
                        + " batch_id=IFNULL(batch_id,?), roster_source_id=IFNULL(roster_source_id,?),"
                        + " pe_no=COALESCE(?,pe_no), roster_status=1, roster_status_name='登记' "
                        + " WHERE person_id=?",
                nullIfEmpty(orgId), nullIfEmpty(orgId), nullIfEmpty(orgName), nullIfEmpty(dept),
                contractId, nullIfEmpty(contractNo), nullIfEmpty(contractName),
                nullIfEmpty(autoComboId), nullIfEmpty(pkgName),
                nullIfEmpty(workType), nullIfEmpty(hazardFactors), nullIfEmpty(hazardFactors),
                exposureYears, nullIfEmpty(examStage), nullIfEmpty(autoComboCodes), nullIfEmpty(autoComboNames),
                batchId, rosterSourceId, examNo.isEmpty() ? null : examNo, personId);
        return personId;
    }

    /**
     * 名单人员建档：把「名单里已有体检号、但还没有人员档案」的人补建成正式体检档案
     * （pe_person + pe_exam_order + pe_order_item 组合行），科室接诊刷这个体检号才能打开。
     * 幂等：已有档案 / 已有订单的人员直接跳过，可反复调用。
     *
     * @return true 表示该人员现在具备可接诊档案
     */
    private boolean ensureRosterPerson(long personId) {
        List<Map<String, Object>> rs = rows(
                "SELECT person_id, IFNULL(pe_no,'') exam_no, IFNULL(unit_package_id,'') combo_id,"
                        + " IFNULL(unit_package_name,'') combo_name"
                        + " FROM pe_person WHERE person_id=? AND IFNULL(is_deleted,0)=0", personId);
        if (rs.isEmpty()) return false;
        Map<String, Object> r = rs.get(0);
        String examNo = s(r.get("exam_no"), "").trim();
        if (examNo.isEmpty()) return false;

        // 单位套餐（价格口径与组合明细）
        String comboId = s(r.get("combo_id"), "").trim();
        Map<String, Object> oc = null;
        if (!comboId.isEmpty()) {
            List<Map<String, Object>> list = rows("SELECT org_combo_id, IFNULL(combo_code,'') combo_code,"
                    + " IFNULL(combo_name,'') combo_name, original_price, agreement_price"
                    + " FROM pe_org_combo WHERE CAST(org_combo_id AS CHAR)=?", comboId);
            if (!list.isEmpty()) oc = list.get(0);
        }
        BigDecimal origin = oc == null ? BigDecimal.ZERO : bd(oc.get("original_price"));
        BigDecimal agreement = oc == null ? origin : bd(oc.get("agreement_price"));
        if (agreement == null || agreement.compareTo(BigDecimal.ZERO) <= 0) agreement = origin;
        String pkgCode = oc == null ? "" : s(oc.get("combo_code"), "");
        String pkgName = oc == null ? s(r.get("combo_name"), "") : s(oc.get("combo_name"), "");

        // 体检订单（已有就不重复建）
        Long orderId = null;
        List<Map<String, Object>> o = rows(
                "SELECT order_id FROM pe_exam_order WHERE pe_no=? ORDER BY order_id DESC LIMIT 1", examNo);
        if (!o.isEmpty()) orderId = ((Number) o.get(0).get("order_id")).longValue();
        if (orderId == null) {
            String orderSql = "INSERT INTO pe_exam_order (person_id,pe_no,physical_type_flag,package_code,package_name,"
                    + " package_price,package_type,total_origin,total_discount,total_receivable,total_paid,"
                    + " change_amount,status,operator,exam_year,source_channel,print_count,campus_id)"
                    + " VALUES (?,?,?,?,?,?,?,?,?,?,0,0,'1',?,?,'UNIT',0,?)";
            Object[] oa = new Object[]{
                    personId, examNo, "1", nullIfEmpty(pkgCode), nullIfEmpty(pkgName),
                    origin, "4", origin, origin.subtract(agreement), agreement,
                    "系统", LocalDate.now().getYear(), dataScope.currentCampusId()
            };
            KeyHolder kh2 = new GeneratedKeyHolder();
            jdbc.update(con -> {
                var ps = con.prepareStatement(orderSql, Statement.RETURN_GENERATED_KEYS);
                for (int k = 0; k < oa.length; k++) ps.setObject(k + 1, oa[k]);
                return ps;
            }, kh2);
            Number key2 = kh2.getKey();
            if (key2 == null) return false;
            orderId = key2.longValue();
        }

        // 订单明细：单位套餐里的每个组合项目各写一条顶层行（parent_item_id=0）。
        if (!comboId.isEmpty() && orderId != null) {
            List<Map<String, Object>> items = rows("SELECT ci.ref_id, ci.ref_code, ci.ref_name, ci.price, ci.discount,"
                    + " c.exec_dept_id, c.exec_dept_name FROM pe_org_combo_item ci"
                    + " LEFT JOIN pe_combo c ON c.combo_code=ci.ref_code"
                    + " WHERE CAST(ci.org_combo_id AS CHAR)=? AND ci.item_type=1"
                    + " ORDER BY ci.sort, ci.org_combo_item_id", comboId);
            int sort = 1;
            for (Map<String, Object> it : items) {
                BigDecimal price = bd(it.get("price"));
                BigDecimal disc = bd(it.get("discount"));
                if (disc.compareTo(BigDecimal.ZERO) <= 0) disc = BigDecimal.ONE;
                BigDecimal finalPrice = price.multiply(disc).setScale(2, RoundingMode.HALF_UP);
                jdbc.update("INSERT IGNORE INTO pe_order_item (order_id,parent_item_id,item_type,source_type,source_id,"
                                + "name_snapshot,dept_id,dept_name_snapshot,origin_price,unit_price,discount,final_price,"
                                + "qty,pay_status,exec_status,audit_status,discard_flag,manual_discount,price_changed,"
                                + "sort_no,add_channel,pay_way)"
                                + " VALUES (?,0,'2','2',?,?,?,?,?,?,?,?,1,'0','0','0',0,0,0,?,'UNIT','2')",
                        orderId, s(it.get("ref_code"), ""), s(it.get("ref_name"), ""),
                        it.get("exec_dept_id"), it.get("exec_dept_name"),
                        price, price, disc, finalPrice, sort++);
            }
        }

        // 名单状态：登记（不覆盖已有登记日期）
        jdbc.update("UPDATE pe_person SET roster_status=1, roster_status_name='登记',"
                + " register_date=IFNULL(register_date,CURDATE()) WHERE person_id=?", personId);
        return true;
    }

    @PostMapping("/orgRoster/buildPersons")
    @Operation(summary = "名单批量建档（把名单里已有体检号的人补成正式体检档案）")
    public R<Map<String, Object>> buildPersons(@RequestBody(required = false) Map<String, Object> body) {
        String orgId = body == null ? "" : s(body.get("orgId"), "").trim();
        String contractId = body == null ? "" : s(body.get("contractId"), "").trim();
        StringBuilder sql = new StringBuilder(
                "SELECT person_id FROM pe_person WHERE (roster_source_id IS NOT NULL OR data_source_flag='org') "
                        + "AND IFNULL(is_deleted,0)=0 AND IFNULL(roster_status,0)<>-1");
        List<Object> args = new ArrayList<>();
        if (!orgId.isEmpty()) { sql.append(" AND unit_id=?"); args.add(orgId); }
        if (!contractId.isEmpty()) { sql.append(" AND contract_id=?"); args.add(contractId); }
        sql.append(" ORDER BY person_id");
        List<Map<String, Object>> list = rows(sql.toString(), args.toArray());
        int ok = 0;
        int fail = 0;
        for (Map<String, Object> row : list) {
            long personId = ((Number) row.get("person_id")).longValue();
            try {
                if (ensureRosterPerson(personId)) ok++; else fail++;
            } catch (Exception e) {
                fail++;
                Throwable root = e;
                while (root.getCause() != null) root = root.getCause();
                log.warn("名单补建档失败 personId={}: {} | {}", personId, e.toString(), root.toString());
            }
        }
        log.info("名单批量建档完成 total={} ok={} fail={}", list.size(), ok, fail);
        return R.ok(m("total", list.size(), "ok", ok, "fail", fail));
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
        String sql = "SELECT DISTINCT p.pe_no AS exam_no, p.name AS person_name, CAST(p.sex_flag AS CHAR) AS roster_sex, p.sex_flag, "
                + "IFNULL(o.package_name, p.unit_package_name) package_name, "
                + "IFNULL(o.total_origin, oc.original_price) total_origin, "
                + "IFNULL(o.total_receivable, oc.agreement_price) total_receivable, "
                + "DATE_FORMAT(IFNULL(p.exam_date,p.register_date),'%Y-%m-%d') exam_date, "
                + "p.contract_id, p.contract_name, "
                + "IFNULL(ip.paid_flag,0) paid_flag, IFNULL(ip.paid_amount,0) paid_amount, "
                + "IFNULL(ip.settle_mode,'package') settle_mode, "
                + "(SELECT st.settlement_no FROM exam_settlement st WHERE st.visit_no=p.pe_no AND st.is_deleted=0 "
                + " ORDER BY st.created_at DESC, st.id DESC LIMIT 1) settlement_no, "
                + "(SELECT st.created_at FROM exam_settlement st WHERE st.visit_no=p.pe_no AND st.is_deleted=0 "
                + " ORDER BY st.created_at DESC, st.id DESC LIMIT 1) settle_time, "
                + "IFNULL(ip.settle_status,'未结算') settle_status "
                + "FROM pe_person p "
                + "LEFT JOIN pe_exam_order o ON o.pe_no=p.pe_no "
                + "  AND o.order_id=(SELECT o2.order_id FROM pe_exam_order o2 WHERE o2.pe_no=p.pe_no "
                + "       ORDER BY o2.register_time DESC, o2.order_id DESC LIMIT 1) "
                + "LEFT JOIN pe_org_combo oc ON CAST(oc.org_combo_id AS CHAR)=CAST(p.unit_package_id AS CHAR) "
                + "LEFT JOIN pe_org_settlement_item ip ON ip.exam_no=p.pe_no AND ip.settle_status='已结算' "
                + "WHERE p.unit_id=? AND p.contract_id IN (" + inIds + ") "
                + "AND (p.roster_source_id IS NOT NULL OR p.data_source_flag='org') AND IFNULL(p.is_deleted,0)=0 "
                + "ORDER BY p.contract_id, exam_date, p.pe_no";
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
                List<Map<String, Object>> ocRows = rows("SELECT unit_package_id AS org_combo_id FROM pe_person "
                        + "WHERE pe_no=? AND unit_package_id IS NOT NULL AND CAST(unit_package_id AS CHAR)<>'' LIMIT 1", visitNo);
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
            List<Map<String, Object>> roster = rows("SELECT oc.original_price,oc.agreement_price,p.name person_name,p.unit_package_name combo_name "
                    + "FROM pe_person p LEFT JOIN pe_org_combo oc ON CAST(oc.org_combo_id AS CHAR)=CAST(p.unit_package_id AS CHAR) "
                    + "WHERE p.pe_no=? ORDER BY p.person_id DESC LIMIT 1", visitNo);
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
                            "paid_amount,status,pay_method,oper_user_name,page_code,button_code,created_at,campus_id) "
                            + "VALUES (?,?,?,?,?,?,?,?,?,?,?,NOW(),?)",
                    nextId(), no, visitNo, origin, agreement, agreement, 1, mode, operator(), "org-settlement", "personSettle",
                    dataScope.currentCampusId());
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
            // 预览下一个合同编号（不占号），用户保存合同后才真正取号
            r.put("contractNo", codeService.peekContractNo());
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
        // 规则：HT + 年份后两位 + 4 位流水，例如 HT260001
        if (no.isEmpty()) no = codeService.nextContractNo();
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
        // 联系人挂在单位当前（最新）合同上；没有合同才新建一份并取 HT 号
        List<Map<String, Object>> old = rows("SELECT id, contract_no FROM grp_contract "
                + "WHERE is_deleted=0 AND company_id=? ORDER BY start_date DESC, id DESC LIMIT 1", safeLong(unitId));
        if (old.isEmpty()) {
            String contractNo = codeService.nextContractNo();
            long cid = nextId();
            jdbc.update("INSERT INTO grp_contract (id,institution_id,company_id,contract_no,contract_name,start_date,end_date,"
                            + "status,created_by,contact_name,contact_phone,contact_person) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",
                    cid, 0L, safeLong(unitId), contractNo, unitName + year + "年度体检",
                    java.sql.Date.valueOf(year + "-01-01"), java.sql.Date.valueOf(year + "-12-31"),
                    1, safeLong(s(body.get("userId"), "0")), contactName, contactPhone, contactName);
            return R.ok(m("contractId", cid, "contractNo", contractNo));
        }
        long cid = Long.parseLong(String.valueOf(old.get(0).get("id")));
        String contractNo = s(old.get(0).get("contract_no"), "");
        jdbc.update("UPDATE grp_contract SET contact_name=?,contact_phone=?,contact_person=? WHERE id=?",
                contactName, contactPhone, contactName, cid);
        return R.ok(m("contractId", cid, "contractNo", contractNo));
    }

    private static long safeLong(String v) {
        try { return Long.parseLong(v); } catch (Exception e) { return 0L; }
    }

    private void fillContractCounts(Map<String, Object> r, String unitId) {
        String cid = s(r.get("contractId"), "0");
        boolean byContract = !cid.isEmpty() && !"0".equals(cid);
        String base = "SELECT COUNT(*) cnt, "
                + "SUM(CASE WHEN sex_flag='1' THEN 1 ELSE 0 END) male, "
                + "SUM(CASE WHEN sex_flag='2' THEN 1 ELSE 0 END) female "
                + "FROM pe_person WHERE IFNULL(is_deleted,0)=0 AND (roster_source_id IS NOT NULL OR data_source_flag='org') AND unit_id=? ";
        List<Map<String, Object>> st = byContract
                ? rows(base + "AND contract_id=?", unitId, safeLong(cid))
                : rows(base, unitId);
        int total = st.isEmpty() ? 0 : i(st.get(0).get("cnt"), 0);
        int male = st.isEmpty() ? 0 : i(st.get(0).get("male"), 0);
        int female = st.isEmpty() ? 0 : i(st.get(0).get("female"), 0);
        r.put("examTotalCount", total);
        r.put("maleCount", male);
        r.put("femaleCount", female);
        r.put("contactName", s(r.get("contactName"), s(r.get("contactPerson"), "")));
    }

    /** 单位套餐编码：DT + 6 位流水，例如 DT000001（与个人套餐号段分离）。 */
    @GetMapping("/orgCombo/next-code")
    @Operation(summary = "生成单位套餐编码 DTxxxxxx")
    public R<Map<String, Object>> nextUnitPackageCode() {
        String code = codeService.nextUnitPackageCode();
        return R.ok(m("packageCode", code, "rule", "DT + 6 位流水，例如 DT000001"));
    }

    /** 导入人员行的套餐组合项目明细（单位套餐 → 基础套餐 → 组合项目）。 */
    @GetMapping("/orgRoster/comboItems")
    @Operation(summary = "体检人员套餐的组合项目明细")
    public R<List<Map<String, Object>>> rosterComboItems(@RequestParam(required = false) String rosterId,
                                                         @RequestParam(required = false) String comboName) {
        String target = s(comboName, "");
        if (rosterId != null && !rosterId.isBlank()) {
            List<Map<String, Object>> rs = rows("SELECT unit_package_name AS combo_name FROM pe_person WHERE person_id=?", rosterId);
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
        if (id == null) return false;
        id = id.trim().toUpperCase();
        if (!id.matches("\\d{17}[\\dX]")) return false;
        // 出生日期必须真实存在且在合理区间（1900 ~ 今天），否则视为身份证号错误
        if (!birthDateOk(id)) return false;
        try {
            String body = id.substring(0, 17);
            int[] w = {7,9,10,5,8,4,2,1,6,3,7,9,10,5,8,4,2};
            char[] c = "10X98765432".toCharArray();
            int sum = 0;
            for (int k = 0; k < 17; k++) sum += (body.charAt(k) - '0') * w[k];
            return c[sum % 11] == id.charAt(17);
        } catch (Exception e) { return false; }
    }

    /** 身份证第 7-14 位出生日期是否合法（真实存在、不晚于今天）。 */
    private static boolean birthDateOk(String id) {
        try {
            int y = Integer.parseInt(id.substring(6, 10));
            int m = Integer.parseInt(id.substring(10, 12));
            int d = Integer.parseInt(id.substring(12, 14));
            java.time.LocalDate b = java.time.LocalDate.of(y, m, d);
            return !b.isBefore(java.time.LocalDate.of(1900, 1, 1)) && !b.isAfter(java.time.LocalDate.now());
        } catch (Exception e) { return false; }
    }

    /** 从身份证号取出生日期（yyyy-MM-dd）。 */
    private static String birthFromIdCard(String id) {
        if (id == null || id.length() < 14) return "";
        return id.substring(6, 10) + "-" + id.substring(10, 12) + "-" + id.substring(12, 14);
    }
    /** 职业病体检的体检阶段取值（与前端下拉、名单模板保持一致）。 */
    private static final List<String> EXAM_STAGES = List.of("上岗前", "在岗期间", "离岗时", "应急");

    /**
     * 合同体检类别是否属于职业健康（职业病）体检。
     *
     * <p>「职业健康体检」是职业卫生口径的总称，和「职业病体检 · 上岗前 / 在岗期间 / 离岗时 / 应急」
     * 用同一套名单必填口径与组合项目自动匹配，不能只判「职业病」三个字。</p>
     */
    private static boolean isOccExamType(String examType) {
        if (examType == null) return false;
        return examType.contains("职业病") || examType.contains("职业健康");
    }

    /** 接害工龄：接受 3 / 3.5 这类数字，非法返回 null。 */
    private static java.math.BigDecimal parseYears(String raw) {
        if (raw == null) return null;
        String v = raw.trim().replace("年", "").replace(" ", "");
        if (v.isEmpty()) return null;
        try {
            java.math.BigDecimal d = new java.math.BigDecimal(v);
            if (d.compareTo(java.math.BigDecimal.ZERO) < 0 || d.compareTo(new java.math.BigDecimal("100")) > 0) return null;
            return d.setScale(1, java.math.RoundingMode.HALF_UP);
        } catch (Exception e) {
            return null;
        }
    }

    private static Integer parseSex(String sex, String idCard) {
        // 身份证第 17 位奇偶优先（用户要求：性别以身份证号为准）
        if (idCard != null && idCard.length() >= 17) {
            int g = idCard.charAt(16) - '0';
            return g % 2 == 1 ? 1 : 2;
        }
        if ("男".equals(sex) || "1".equals(sex)) return 1;
        if ("女".equals(sex) || "2".equals(sex)) return 2;
        return null;
    }
}
