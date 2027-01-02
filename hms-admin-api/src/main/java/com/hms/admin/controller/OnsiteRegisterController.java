package com.hms.admin.controller;

import com.hms.admin.service.DeptOrder;
import com.hms.common.core.BizCode;
import com.hms.common.core.R;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.Period;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * 现场登记页面（前端生成提示词 v1.0）：两大区块页面的全部后端能力。
 *
 * <p>接口契约对齐提示词第七章 /api/medicare/* 占位路径，统一挂现有 /admin/v2/reg。
 * 数据来自知识库 pe_* 主数据（只读快照），落库为五层单据表
 * pe_person -&gt; pe_exam_order -&gt; pe_order_item -&gt; pe_order_item_sub / pe_payment。</p>
 *
 * <p>保存为一次事务报文：人员 + 单头 + 明细 + 小项 + 收费 + 改价留痕同事务提交，失败不落半张单。</p>
 *
 * @author hms
 */
@RestController
@RequestMapping("/admin/v2/reg")
@Tag(name = "现场登记", description = "人员信息区 + 项目信息区：字典、套餐、组合项目、查重、事务保存")
public class OnsiteRegisterController {

    private static final Logger log = LoggerFactory.getLogger(OnsiteRegisterController.class);
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyyMMdd");
    private static final Set<String> DICT_CODES = Set.of("physicalType", "hospitalArea", "sex", "marriage",
            "residenceType", "reportGet", "pregnant", "breakfast", "payType", "idType", "nationality",
            "nation", "culture", "occupation", "userLevel", "dataSource", "precheckPeriod", "feeType");

    private final JdbcTemplate jdbc;
    private final com.hms.admin.service.ComboCodeSupport comboCodeSupport;
    private final com.hms.service.v2.SysParamService paramService;
    private final SettleChargeController settleCharge;
    /** 数据权限执行层：新建人员/订单/结算写入当前院区（S2-P1-4 第二批）。 */
    private final com.hms.admin.v2.DataScopeService dataScope;

    public OnsiteRegisterController(JdbcTemplate jdbc,
                                    com.hms.admin.service.ComboCodeSupport comboCodeSupport,
                                    com.hms.service.v2.SysParamService paramService,
                                    SettleChargeController settleCharge,
                                    com.hms.admin.v2.DataScopeService dataScope) {
        this.jdbc = jdbc;
        this.comboCodeSupport = comboCodeSupport;
        this.paramService = paramService;
        this.settleCharge = settleCharge;
        this.dataScope = dataScope;
    }

    /** 启动时幂等执行五层单据表 + 字典值域脚本。 */
    @PostConstruct
    public void bootstrap() {
        try {
            ClassPathResource res = new ClassPathResource("onsite-register-upgrade.sql");
            String text = new String(res.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            List<String> statements = Arrays.stream(text.split(";"))
                    .map(x -> x.replaceAll("(?m)^\\s*--.*$", "").trim())
                    .filter(x -> !x.isEmpty()).collect(Collectors.toList());
            int ok = 0;
            for (String s : statements) {
                try { jdbc.execute(s); ok++; } catch (Exception e) { log.warn("[REG-DDL] 跳过: {}", e.getMessage()); }
            }
            log.info("[REG-DDL] 现场登记五层单据表就绪，执行 {}/{} 条语句", ok, statements.size());
        } catch (Exception e) {
            log.warn("[REG-DDL] 自举失败（可手动执行 sql/onsite-register-upgrade.sql）: {}", e.getMessage());
        }
    }

    // ------------------------------------------------------------------ 通用工具

    private static String s(Object v) { return v == null ? "" : String.valueOf(v); }

    private static int i(Object v, int d) {
        try { return Integer.parseInt(s(v)); } catch (Exception e) { return d; }
    }

    private static BigDecimal bd(Object v) {
        try { return new BigDecimal(s(v).isEmpty() ? "0" : s(v)); } catch (Exception e) { return BigDecimal.ZERO; }
    }

    private static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int k = 0; k + 1 < kv.length; k += 2) m.put(s(kv[k]), kv[k + 1]);
        return m;
    }

    private Long insert(String sql, Object... args) {
        KeyHolder kh = new GeneratedKeyHolder();
        jdbc.update(con -> {
            var ps = con.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS);
            for (int k = 0; k < args.length; k++) ps.setObject(k + 1, args[k]);
            return ps;
        }, kh);
        Number key = kh.getKey();
        return key == null ? null : key.longValue();
    }

    private List<Map<String, Object>> rows(String sql, Object... args) {
        return jdbc.queryForList(sql, args);
    }

    // ------------------------------------------------------------------ 一、字典与配置

    @Operation(summary = "字典值域（R1/R2 判定数据源）")
    @GetMapping("/dict")
    public R<?> dict(@RequestParam(required = false, defaultValue = "") String dictCode) {
        if (!dictCode.isEmpty() && !DICT_CODES.contains(dictCode)) return R.fail(BizCode.PARAM_ERROR, "未知字典编码");
        String sql = "SELECT dict_code, item_code, item_name, pinyin_code FROM pe_reg_dict WHERE enabled=1 "
                + (dictCode.isEmpty() ? "" : " AND dict_code=? ") + " ORDER BY dict_code, sort_no, item_code";
        List<Map<String, Object>> list = dictCode.isEmpty() ? rows(sql) : rows(sql, dictCode);
        List<Map<String, Object>> items = list.stream().map(r -> map(
                "dictCode", s(r.get("dict_code")), "itemCode", s(r.get("item_code")),
                "itemName", s(r.get("item_name")), "pinyinCode", s(r.get("pinyin_code")))).collect(Collectors.toList());
        if (!dictCode.isEmpty()) return R.ok(items);
        Map<String, List<Map<String, Object>>> grouped = new LinkedHashMap<>();
        for (Map<String, Object> it : items) grouped.computeIfAbsent(s(it.get("dictCode")), x -> new ArrayList<>()).add(it);
        return R.ok(grouped);
    }

    @Operation(summary = "页面初始配置（默认院区/类别、折扣权限、用户等级默认折扣）")
    @GetMapping("/config")
    public R<?> config() {
        Map<String, Object> out = map(
                "defaultHospitalArea", "01", "defaultPhysicalType", "01", "defaultReportGet", "01",
                "defaultIdType", "01", "defaultNationality", "CHN", "defaultNation", "01",
                "defaultBreakfast", "0", "defaultDataSource", "01",
                "discountAuth", true, "peNoPrefix", "TJ",
                "defaultUserLevelDiscount", map("01", 1.0, "02", 0.95, "03", 0.9, "04", 0.85,
                        "05", 0.8, "06", 0.9, "07", 0.75, "99", 1.0));
        return R.ok(out);
    }

    @Operation(summary = "预检时段（按院区+日期）")
    @GetMapping("/periods")
    public R<?> periods(@RequestParam(required = false) String hospitalAreaFlag,
                        @RequestParam(required = false) String date) {
        List<Map<String, Object>> list = rows("SELECT item_code AS itemCode, item_name AS itemName FROM pe_reg_dict "
                + "WHERE dict_code='precheckPeriod' AND enabled=1 ORDER BY sort_no");
        // 周末下午时段置灰，演示按院区+日期过滤
        String d = s(date).isEmpty() ? LocalDate.now().toString() : s(date);
        boolean weekend = false;
        try { int w = LocalDate.parse(d).getDayOfWeek().getValue(); weekend = w >= 6; } catch (Exception ignored) { }
        for (Map<String, Object> m : list) {
            String code = s(m.get("itemCode"));
            m.put("available", !(weekend && Integer.parseInt(code) >= 5));
        }
        return R.ok(list);
    }

    // ------------------------------------------------------------------ 二、套餐（R2 remote 检索）

    @Operation(summary = "套餐远程检索（聚焦即加载热门 20 条）")
    @GetMapping("/packages")
    public R<?> packages(@RequestParam(required = false, defaultValue = "") String keyword,
                         @RequestParam(required = false) String physicalTypeFlag,
                         @RequestParam(required = false) String sexFlag,
                         @RequestParam(required = false) String category,
                         @RequestParam(required = false) String contractId,
                         @RequestParam(required = false, defaultValue = "1") int current,
                         @RequestParam(required = false, defaultValue = "20") int size) {
        StringBuilder w = new StringBuilder(" WHERE status_flag=1 ");
        List<Object> args = new ArrayList<>();
        // 已选单位合同时，把该合同的单位套餐标出来并排在最前
        Long cid = null;
        try { if (!s(contractId).isEmpty()) cid = Long.parseLong(s(contractId).trim()); } catch (Exception ignore) { }
        // 合同套餐表里既可能存套餐ID，也可能只留了套餐名称（历史数据），两种都认
        String join = cid == null ? "" : " LEFT JOIN grp_contract_package gcp ON gcp.contract_id=" + cid
                + " AND gcp.is_deleted=0 AND (gcp.package_id=p.id OR (gcp.package_name<>'' AND gcp.package_name=p.package_name)) ";
        String cpCols = cid == null ? "0 AS contract_pkg, 0 AS contract_price "
                : "IF(gcp.id IS NULL,0,1) AS contract_pkg, IFNULL(gcp.price,0) AS contract_price ";
        if (!s(category).isEmpty() && !"全部".equals(category)) {
            w.append(" AND IFNULL(exam_category_name,'其他')=? ");
            args.add(category);
        }
        if (!keyword.isBlank()) {
            w.append(" AND (package_name LIKE ? OR package_code LIKE ? OR LOWER(package_name) LIKE ?) ");
            args.add("%" + keyword + "%"); args.add("%" + keyword + "%"); args.add("%" + keyword.toLowerCase() + "%");
        }
        if (!s(physicalTypeFlag).isEmpty()) {
            // 前端字典用 '01'，主数据套餐表用 '1'，两种口径都兼容
            String alt = physicalTypeFlag.startsWith("0") ? physicalTypeFlag.substring(1) : "0" + physicalTypeFlag;
            w.append(" AND (physical_type_flag=? OR physical_type_flag=? OR IFNULL(physical_type_flag,'')='') ");
            args.add(physicalTypeFlag); args.add(alt);
        }
        if (!s(sexFlag).isEmpty()) { w.append(" AND (sex_flag=? OR sex_flag='0' OR sex_flag IS NULL) "); args.add(sexFlag); }
        int off = Math.max(0, (current - 1) * Math.min(size, 100));
        int lim = Math.min(Math.max(size, 1), 100);
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM pe_package" + w, Long.class, args.toArray());
        List<Map<String, Object>> rs = rows("SELECT p.id, p.package_code, p.package_name, p.physical_type_flag, p.package_type, "
                + "p.sex_flag, p.marriage_flag, p.original_price, p.package_price, p.discount, p.description, p.exam_category_name, " + cpCols
                + " ,(SELECT COUNT(*) FROM pe_package_combo pc WHERE pc.package_code=p.package_code) AS combo_count "
                + "FROM pe_package p" + join + w
                + " ORDER BY contract_pkg DESC, p.sort_no, p.id LIMIT " + lim + " OFFSET " + off, args.toArray());
        List<Map<String, Object>> records = rs.stream().map(r -> map(
                "packageId", r.get("id"), "packageCode", s(r.get("package_code")), "packageName", s(r.get("package_name")),
                "price", bd(r.get("package_price")), "originalPrice", bd(r.get("original_price")),
                "sexLimit", s(r.get("sex_flag")), "marriageLimit", s(r.get("marriage_flag")),
                "physicalTypeFlag", s(r.get("physical_type_flag")), "packageType", s(r.get("package_type")),
                "category", s(r.get("exam_category_name")),
                "discount", bd(r.get("discount")), "comboCount", i(r.get("combo_count"), 0),
                "shortCode", s(r.get("package_code")), "pinyinCode", "",
                "contractPackage", i(r.get("contract_pkg"), 0) == 1,
                "contractPrice", bd(r.get("contract_price")),
                "description", s(r.get("description")))).collect(Collectors.toList());
        return R.ok(map("records", records, "total", total, "current", current, "size", lim));
    }

    @Operation(summary = "套餐详情（含组合项目与下挂小项）")
    @GetMapping("/package/detail")
    public R<?> packageDetail(@RequestParam String packageId) {
        List<Map<String, Object>> p = rows("SELECT * FROM pe_package WHERE id=?", bd(packageId).longValue());
        if (p.isEmpty()) return R.fail(BizCode.PARAM_NOT_FOUND, "套餐不存在");
        Map<String, Object> pkg = p.get(0);
        String code = s(pkg.get("package_code"));
        List<Map<String, Object>> cs = rows("SELECT pc.combo_code, pc.qty, pc.unit_price, pc.optional_flag, pc.sort_no, "
                + "c.id AS combo_id, c.combo_name, c.short_code, c.pinyin_code, c.exec_dept_id, c.exec_dept_name, "
                + "c.combo_price, c.allow_discount, c.sex_flag, c.marriage_flag, IFNULL(c.sort_no,9999) AS sort_no "
                + "FROM pe_package_combo pc LEFT JOIN pe_combo c ON c.combo_code=pc.combo_code "
                + "WHERE pc.package_code=? ORDER BY " + DeptOrder.deptSort("c.exec_dept_name") + ", " + DeptOrder.deptName("c.exec_dept_name")
                + ", " + DeptOrder.comboSort("c.sort_no") + ", " + DeptOrder.comboName("c.combo_name") + ", pc.id", code);
        List<Map<String, Object>> comboList = new ArrayList<>();
        for (Map<String, Object> c : cs) {
            comboList.add(comboRow(c, s(c.get("combo_code")), s(c.get("combo_id"))));
        }
        return R.ok(map("packageId", pkg.get("id"), "packageCode", code, "packageName", s(pkg.get("package_name")),
                "price", bd(pkg.get("package_price")), "packageType", s(pkg.get("package_type")),
                "physicalTypeFlag", s(pkg.get("physical_type_flag")), "sexLimit", s(pkg.get("sex_flag")),
                "marriageLimit", s(pkg.get("marriage_flag")), "comboList", comboList));
    }

    private Map<String, Object> comboRow(Map<String, Object> c, String code, String comboId) {
        String deptId = s(c.get("exec_dept_id"));
        String deptName = s(c.get("exec_dept_name"));
        if (deptName.isEmpty()) deptName = "未指定科室";
        BigDecimal price = bd(c.get("combo_price"));
        if (price.compareTo(BigDecimal.ZERO) == 0) price = bd(c.get("unit_price"));
        return map("comboId", comboId.isEmpty() ? code : comboId, "comboCode", code,
                "comboName", s(c.get("combo_name")).isEmpty() ? code : s(c.get("combo_name")),
                "shortCode", s(c.get("short_code")), "pinyinCode", s(c.get("pinyin_code")),
                "deptId", deptId, "deptName", deptName, "price", price,
                "sortNo", i(c.get("sort_no"), 9999),
                "allowDiscount", i(c.get("allow_discount"), 1), "qty", i(c.get("qty"), 1),
                "optionalFlag", i(c.get("optional_flag"), 0), "sexFlag", s(c.get("sex_flag")),
                "marriageFlag", s(c.get("marriage_flag")), "subList", subItems(code));
    }

    /** 组合项目下挂小项（形态二内联展开用）。 */
    private List<Map<String, Object>> subItems(String comboCode) {
        String code = comboCodeSupport.resolve(comboCode);
        List<Map<String, Object>> rs = rows("SELECT ci.item_code, ci.qty, ci.unit_price, i.item_name, "
                + "IFNULL(i.exec_dept_name, IFNULL(i.dept_name,'')) AS dept_name "
                + "FROM pe_combo_item ci LEFT JOIN pe_exam_item i ON i.item_code=ci.item_code "
                + "WHERE ci.combo_code=? ORDER BY ci.sort_no, ci.id LIMIT 100", code);
        return rs.stream().map(r -> map("subCode", s(r.get("item_code")),
                "subName", s(r.get("item_name")).isEmpty() ? s(r.get("item_code")) : s(r.get("item_name")),
                "deptName", s(r.get("dept_name")), "price", bd(r.get("unit_price")),
                "barcode", "", "execStatus", "0")).collect(Collectors.toList());
    }

    @Operation(summary = "组合项目检索（快速添加行 / 全量挑选弹窗）")
    @GetMapping("/combos")
    public R<?> combos(@RequestParam(required = false, defaultValue = "") String keyword,
                       @RequestParam(required = false) String deptId,
                       @RequestParam(required = false, defaultValue = "1") int current,
                       @RequestParam(required = false, defaultValue = "30") int size) {
        StringBuilder w = new StringBuilder(" WHERE c.status_flag=1 ");
        List<Object> args = new ArrayList<>();
        if (!s(deptId).isEmpty()) { w.append(" AND c.exec_dept_id=? "); args.add(deptId); }
        if (!keyword.isBlank()) {
            w.append(" AND (c.combo_name LIKE ? OR c.combo_code LIKE ? OR c.short_code LIKE ? "
                    + "OR c.pinyin_code LIKE ? OR c.exec_dept_name LIKE ?) ");
            for (int k = 0; k < 5; k++) args.add("%" + keyword + "%");
        }
        int lim = Math.min(Math.max(size, 1), 100);
        int off = Math.max(0, (current - 1) * lim);
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM pe_combo c" + w, Long.class, args.toArray());
        // 排序：科室升序（按 GBK 序≈拼音），再按组合项目名称升序，最后用排序号/ID 兜底保证稳定分页
        List<Map<String, Object>> rs = rows("SELECT c.* FROM pe_combo c "
                + "LEFT JOIN (SELECT dept_code, MIN(sort_no) AS dept_sort_no FROM pe_exam_dept GROUP BY dept_code) d "
                + "ON d.dept_code=c.exec_dept_id " + w
                + " ORDER BY " + DeptOrder.deptSort("c.exec_dept_name") + ", " + DeptOrder.deptName("c.exec_dept_name")
                + ", " + DeptOrder.comboSort("c.sort_no") + ", " + DeptOrder.comboName("c.combo_name")
                + ", c.id LIMIT " + lim + " OFFSET " + off,
                args.toArray());
        List<Map<String, Object>> records = rs.stream().map(c -> {
            Map<String, Object> m = comboRow(c, s(c.get("combo_code")), s(c.get("id")));
            m.remove("subList");
            return m;
        }).collect(Collectors.toList());
        return R.ok(map("records", records, "total", total, "current", current, "size", lim));
    }

    @Operation(summary = "组合项目小项")
    @GetMapping("/combo/subs")
    public R<?> comboSubs(@RequestParam String comboId) {
        return R.ok(subItems(comboId));
    }

    @Operation(summary = "科室树（左树，含每个科室的组合项目数）")
    @GetMapping("/dept-tree")
    public R<?> deptTree(@RequestParam(required = false) String hospitalAreaFlag) {
        List<Map<String, Object>> rs = rows("SELECT d.dept_code, d.dept_name, "
                + "(SELECT COUNT(*) FROM pe_combo c WHERE c.exec_dept_id=d.dept_code AND c.status_flag=1) AS combo_count "
                + "FROM pe_exam_dept d WHERE d.status_flag=1 ORDER BY d.sort_no, d.id LIMIT 200");
        List<Map<String, Object>> tree = rs.stream().map(r -> map("deptId", s(r.get("dept_code")),
                "deptCode", s(r.get("dept_code")), "deptName", s(r.get("dept_name")),
                "comboCount", i(r.get("combo_count"), 0))).collect(Collectors.toList());
        return R.ok(tree);
    }

    // ------------------------------------------------------------------ 三、人员联动

    @Operation(summary = "18 位身份证解析（出生日期/性别/年龄/校验位）")
    @GetMapping("/parse-id-card")
    public R<?> parseIdCard(@RequestParam String idCardNo) {
        String no = s(idCardNo).trim().toUpperCase();
        Map<String, Object> out = map("valid", false, "idCardNo", no);
        if (no.length() != 18 || !no.substring(0, 17).matches("\\d{17}")) { out.put("msg", "需 18 位身份证号码"); return R.ok(out); }
        int[] w = {7, 9, 10, 5, 8, 4, 2, 1, 6, 3, 7, 9, 10, 5, 8, 4, 2};
        char[] chk = {'1', '0', 'X', '9', '8', '7', '6', '5', '4', '3', '2'};
        int sum = 0;
        for (int k = 0; k < 17; k++) sum += (no.charAt(k) - '0') * w[k];
        boolean checkOk = chk[sum % 11] == no.charAt(17);
        String birth = no.substring(6, 10) + "-" + no.substring(10, 12) + "-" + no.substring(12, 14);
        int age = 0;
        try { age = Period.between(LocalDate.parse(birth), LocalDate.now()).getYears(); } catch (Exception ignored) { }
        out.put("valid", checkOk);
        out.put("checkCodeOk", checkOk);
        out.put("birthday", birth);
        out.put("sexFlag", (no.charAt(16) - '0') % 2 == 1 ? "1" : "2");
        out.put("age", age);
        out.put("msg", checkOk ? "解析成功" : "校验位错误，请核对证件号码");
        return R.ok(out);
    }

    @Operation(summary = "重复登记校验（证件号 + 体检类别 + 近 30 天）")
    @GetMapping("/check-repeat")
    public R<?> checkRepeat(@RequestParam String idCardNo, @RequestParam(required = false) String physicalTypeFlag) {
        List<Map<String, Object>> rs = rows("SELECT o.order_id, o.pe_no, o.register_time, o.physical_type_flag, p.name "
                + "FROM pe_exam_order o JOIN pe_person p ON p.person_id=o.person_id "
                + "WHERE p.id_card_no=? AND o.register_time >= DATE_SUB(NOW(), INTERVAL 30 DAY) "
                + "AND ( ?='' OR o.physical_type_flag=? ) ORDER BY o.register_time DESC LIMIT 5",
                s(idCardNo), s(physicalTypeFlag), s(physicalTypeFlag));
        return R.ok(map("repeat", !rs.isEmpty(), "orders", rs));
    }

    /**
     * 查询人员项目：按「当前登记人的证件号码」查该人员在本院历次体检做过的组合项目，
     * 按组合去重后合并「做过几次 / 最近一次日期 / 最近体检号」，供本次登记直接复用。
     * 只查这个人自己的历史；查不到就返回空列表，不再回退成项目库里随手取几条。
     */
    @Operation(summary = "查询人员历史项目（按证件号聚合本人体检史的组合项目）")
    @GetMapping("/person-items")
    public R<?> personItems(@RequestParam String idCardNo,
                            @RequestParam(required = false, defaultValue = "") String keyword) {
        String card = s(idCardNo).trim();
        Map<String, Object> person = new LinkedHashMap<>();
        if (card.isEmpty()) {
            return R.ok(map("person", person, "records", new ArrayList<>(), "reason", "NO_ID_CARD"));
        }
        List<Map<String, Object>> ps = rows("SELECT p.person_id, p.name, p.sex_flag, p.sex_name, p.age, p.phone, "
                + " IFNULL(p.archive_no,'') AS archive_no, COUNT(DISTINCT o.order_id) AS visit_count, "
                + " DATE_FORMAT(MAX(o.register_time),'%Y-%m-%d') AS last_date "
                + " FROM pe_person p LEFT JOIN pe_exam_order o ON o.person_id=p.person_id "
                + " WHERE p.id_card_no=? AND IFNULL(p.is_deleted,0)=0 GROUP BY p.person_id "
                + " ORDER BY last_date DESC, p.person_id DESC LIMIT 1", card);
        if (ps.isEmpty()) {
            return R.ok(map("person", person, "records", new ArrayList<>(), "reason", "NOT_FOUND"));
        }
        Map<String, Object> row = ps.get(0);
        // 统一成前端用的驼峰键，页面直接绑 person.name / visitCount / lastDate
        Map<String, Object> personOut = map(
                "personId", s(row.get("person_id")),
                "name", s(row.get("name")),
                "sexFlag", s(row.get("sex_flag")),
                "sexName", s(row.get("sex_name")),
                "age", row.get("age"),
                "phone", s(row.get("phone")),
                "archiveNo", s(row.get("archive_no")),
                "idCardNo", card,
                "visitCount", row.get("visit_count"),
                "lastDate", s(row.get("last_date")));
        String kw = s(keyword).trim();
        List<Map<String, Object>> items = rows("SELECT it.source_id AS comboCode, "
                + " COALESCE(NULLIF(MAX(c.combo_name),''), MAX(it.name_snapshot)) AS comboName, "
                + " COALESCE(NULLIF(MAX(c.exec_dept_name),''), MAX(it.dept_name_snapshot)) AS deptName, "
                + " IFNULL(MAX(c.sex_flag),'0') AS sexFlag, "
                + " IFNULL(MAX(it.origin_price),0) AS price, "
                + " COUNT(DISTINCT o.order_id) AS times, "
                + " DATE_FORMAT(MAX(o.register_time),'%Y-%m-%d') AS lastDate, "
                + " SUBSTRING_INDEX(GROUP_CONCAT(o.pe_no ORDER BY o.register_time DESC, o.order_id DESC),',',1) AS lastPeNo "
                + " FROM pe_order_item it JOIN pe_exam_order o ON o.order_id=it.order_id "
                + " JOIN pe_person p ON p.person_id=o.person_id "
                + " LEFT JOIN pe_combo c ON c.combo_code=it.source_id "
                + " WHERE p.id_card_no=? AND it.item_type='2' AND IFNULL(it.discard_flag,0)=0 "
                + (kw.isEmpty() ? "" : " AND (it.name_snapshot LIKE ? OR c.combo_name LIKE ? OR it.dept_name_snapshot LIKE ?) ")
                + " GROUP BY it.source_id ORDER BY times DESC, lastDate DESC, comboName ASC LIMIT 500",
                kw.isEmpty() ? new Object[]{card} : new Object[]{card, "%" + kw + "%", "%" + kw + "%", "%" + kw + "%"});
        return R.ok(map("person", personOut, "records", items, "reason", ""));
    }

    @Operation(summary = "介绍人远程检索")
    @GetMapping("/introducers")
    public R<?> introducers(@RequestParam(required = false, defaultValue = "") String keyword) {
        List<Map<String, Object>> rs = rows("SELECT username AS itemCode, IFNULL(real_name, username) AS itemName "
                + "FROM sys_user WHERE IFNULL(status,1)=1 AND (username LIKE ? OR IFNULL(real_name,'') LIKE ?) LIMIT 20",
                "%" + keyword + "%", "%" + keyword + "%");
        if (rs.isEmpty()) rs = new ArrayList<>(List.of(map("itemCode", "A001", "itemName", "张医生"),
                map("itemCode", "A002", "itemName", "李顾问"), map("itemCode", "A003", "itemName", "王主管")));
        return R.ok(rs);
    }

    @Operation(summary = "单位合同选择（选择单位按钮，读取团体合同）")
    @GetMapping("/units")
    public R<?> units(@RequestParam(required = false, defaultValue = "") String keyword,
                      @RequestParam(required = false, defaultValue = "false") boolean includeHidden) {
        List<Map<String, Object>> rs;
        try {
            StringBuilder sql = new StringBuilder("SELECT c.id AS contractId, c.contract_no AS contractCode, "
                    + " c.contract_name AS unitName, c.contract_name AS contractName, c.company_id AS unitId, "
                    + " a.organization_code AS unitCode, a.name AS archiveName, IFNULL(a.name,'') AS companyName, "
                    + " IFNULL(a.area,'') AS area, IFNULL(a.organization_type_name,'') AS organizationTypeName, "
                    + " DATE_FORMAT(c.start_date,'%Y-%m-%d') AS startDate, DATE_FORMAT(c.end_date,'%Y-%m-%d') AS endDate, "
                    + " c.status, IFNULL(c.contract_amount,0) AS amount, IFNULL(c.contract_people,0) AS people, "
                    + " IFNULL(c.quota_settle,0) AS quotaSettle, IFNULL(c.quota_amount,0) AS quotaAmount, "
                    + " DATE_FORMAT(c.created_at,'%Y-%m-%d %H:%i') AS createdAt "
                    + " FROM grp_contract c LEFT JOIN organization_archives a ON a.organization_archives_id=c.company_id "
                    + " WHERE c.is_deleted=0 ");
            // 下拉/搜索只出执行中的合同：作废(status<>1)与已过合同期(end_date < 今天)一律不出现
            if (!includeHidden) sql.append(" AND c.status=1 AND (c.end_date IS NULL OR c.end_date>=CURDATE()) ");
            sql.append(" AND (c.contract_no LIKE ? OR c.contract_name LIKE ? OR a.name LIKE ? OR a.organization_code LIKE ?) "
                    + " ORDER BY c.created_at DESC, c.id DESC LIMIT 100");
            String like = "%" + keyword.toUpperCase(Locale.ROOT) + "%";
            rs = rows(sql.toString(), like, like, like, like);
        } catch (Exception e) { rs = new ArrayList<>(); }
        return R.ok(rs);
    }

    // ------------------------------------------------------------------ 费用行 / 报表统计

    /**
     * 超定额自付报表：按登记日期区间统计「定额结算」单据里超出人均定额、由个人自付的差额。
     *
     * <p>口径：定额体检单位只按人均定额支付（如 500），项目合计 520 时多出的 20 不挂到任何检查项目上，
     * 而是落成一条 fee_type=OVER_QUOTA 的费用行。这里按订单快照 over_quota_amount 汇总，
     * 项目统计、科室工作量、导检单都不受影响。</p>
     */
    @Operation(summary = "报表统计：超定额自付明细与合计")
    @GetMapping("/fee/over-quota")
    public R<?> overQuotaReport(@RequestParam(required = false, defaultValue = "") String dateFrom,
                                @RequestParam(required = false, defaultValue = "") String dateTo,
                                @RequestParam(required = false, defaultValue = "") String unit,
                                @RequestParam(required = false, defaultValue = "1") int current,
                                @RequestParam(required = false, defaultValue = "20") int size) {
        StringBuilder where = new StringBuilder(" WHERE o.status<>'9' AND IFNULL(o.over_quota_amount,0)>0 ");
        List<Object> args = new ArrayList<>();
        String from = dateFrom.trim();
        String to = dateTo.trim();
        if (!from.isEmpty()) { where.append(" AND o.register_time>=? "); args.add(from + " 00:00:00"); }
        if (!to.isEmpty()) { where.append(" AND o.register_time<=? "); args.add(to + " 23:59:59"); }
        if ("散客".equals(unit)) where.append(" AND IFNULL(p.work_unit,'')='' ");
        else if (!unit.isEmpty() && !"全部单位".equals(unit) && !"全部单位 / 散客".equals(unit)) {
            where.append(" AND p.work_unit=? ");
            args.add(unit);
        }
        String base = " FROM pe_exam_order o JOIN pe_person p ON p.person_id=o.person_id " + where;
        Map<String, Object> sum = jdbc.queryForMap("SELECT COUNT(*) cnt, IFNULL(SUM(o.over_quota_amount),0) overTotal, "
                + "IFNULL(SUM(o.total_receivable),0) receivable" + base, args.toArray());
        int pg = Math.max(1, current);
        int sz = Math.max(1, Math.min(100, size));
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add((pg - 1) * sz);
        pageArgs.add(sz);
        List<Map<String, Object>> records = rows("SELECT o.pe_no peNo, p.name, IFNULL(p.work_unit,'散客') unitName, "
                + "o.package_name packageName, IFNULL(o.quota_amount,0) quotaAmount, o.over_quota_amount overQuota, "
                + "o.total_receivable receivable, o.total_paid paid, IFNULL(o.fee_remark,'') feeRemark, "
                + "DATE_FORMAT(o.register_time,'%Y-%m-%d %H:%i') registerTime, "
                + "(SELECT GROUP_CONCAT(CONCAT(f.fee_name,' ',f.amount)) FROM pe_order_fee f "
                + " WHERE f.order_id=o.order_id AND f.fee_type='OVER_QUOTA') feeDetail "
                + base + " ORDER BY o.order_id DESC LIMIT ?,?", pageArgs.toArray());
        return R.ok(map("records", records, "total", i(sum.get("cnt"), 0), "current", pg, "size", sz,
                "summary", map("count", i(sum.get("cnt"), 0),
                        "overTotal", bd(sum.get("overTotal")).setScale(2, RoundingMode.HALF_UP),
                        "receivableTotal", bd(sum.get("receivable")).setScale(2, RoundingMode.HALF_UP))));
    }

    // ------------------------------------------------------------------ 现场照片（身份证读卡照 + 摄像头拍照）

    /** 照片落库：读卡后或拍照后立即保存，以证件号为主键，登记前即可暂存。 */
    @PostMapping("/photo/save")
    @Operation(summary = "保存身份证读卡照与现场照片", description = "按证件号 upsert；照片为 data:image/...;base64 数据 URL")
    public R<Map<String, Object>> savePhoto(@RequestBody Map<String, Object> body) {
        String card = s(body.get("idCardNo")).trim();
        if (card.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "证件号码不能为空");
        String idPhoto = s(body.get("idcardPhoto"));
        String sitePhoto = s(body.get("sitePhoto"));
        if (!idPhoto.isEmpty() && !idPhoto.startsWith("data:image/")) return R.fail(BizCode.PARAM_ERROR, "身份证照片格式不正确");
        if (!sitePhoto.isEmpty() && !sitePhoto.startsWith("data:image/")) return R.fail(BizCode.PARAM_ERROR, "现场照片格式不正确");
        if (idPhoto.length() > 8_000_000 || sitePhoto.length() > 8_000_000) return R.fail(BizCode.PARAM_ERROR, "照片过大（单张不超过 6MB）");
        String peNo = s(body.get("peNo"));
        List<Map<String, Object>> old = rows("SELECT photo_id,idcard_photo,site_photo FROM pe_person_photo WHERE id_card_no=?", card);
        if (old.isEmpty()) {
            jdbc.update("INSERT INTO pe_person_photo (id_card_no,pe_no,idcard_photo,site_photo,remark) VALUES (?,?,?,?,?)",
                    card, peNo, nullIfEmpty(idPhoto), nullIfEmpty(sitePhoto), s(body.get("remark")));
        } else {
            jdbc.update("UPDATE pe_person_photo SET pe_no=COALESCE(?,pe_no), "
                            + "idcard_photo=COALESCE(?,idcard_photo), site_photo=COALESCE(?,site_photo) WHERE id_card_no=?",
                    nullIfEmpty(peNo), nullIfEmpty(idPhoto), nullIfEmpty(sitePhoto), card);
        }
        if (!peNo.isEmpty()) {
            jdbc.update("UPDATE pe_person SET idcard_photo=COALESCE(?,idcard_photo), site_photo=COALESCE(?,site_photo) WHERE pe_no=?",
                    nullIfEmpty(idPhoto), nullIfEmpty(sitePhoto), peNo);
        }
        return R.ok(map("idCardNo", card, "hasIdcardPhoto", !idPhoto.isEmpty(), "hasSitePhoto", !sitePhoto.isEmpty()));
    }

    /** 读取已保存照片（按证件号或体检号），用于回显。 */
    @GetMapping("/photo")
    @Operation(summary = "读取身份证读卡照与现场照片")
    public R<Map<String, Object>> getPhoto(@RequestParam(required = false) String idCardNo,
                                           @RequestParam(required = false) String peNo) {
        List<Map<String, Object>> rs;
        if (idCardNo != null && !idCardNo.isBlank()) rs = rows("SELECT * FROM pe_person_photo WHERE id_card_no=?", idCardNo);
        else if (peNo != null && !peNo.isBlank()) rs = rows("SELECT * FROM pe_person_photo WHERE pe_no=?", peNo);
        else rs = Collections.emptyList();
        Map<String, Object> r = map("idCardNo", s(idCardNo), "peNo", s(peNo), "idcardPhoto", "", "sitePhoto", "");
        if (!rs.isEmpty()) {
            r.put("photoId", rs.get(0).get("photo_id"));
            r.put("peNo", rs.get(0).get("pe_no") == null ? s(peNo) : s(rs.get(0).get("pe_no")));
            r.put("idcardPhoto", s(rs.get(0).get("idcard_photo")));
            r.put("sitePhoto", s(rs.get(0).get("site_photo")));
        }
        return R.ok(r);
    }

    /** 身份证读卡设备占位：返回可用于界面回显的证件照（真实设备接入后替换此处）。 */
    @GetMapping("/photo/card-demo")
    @Operation(summary = "身份证读卡照演示图")
    public R<Map<String, Object>> cardDemoPhoto(@RequestParam(required = false) String name) {
        String label = s(name).isEmpty() ? "读卡人员" : s(name);
        String svg = "<svg xmlns='http://www.w3.org/2000/svg' width='240' height='320'>"
                + "<rect width='240' height='320' fill='#eaf1f8'/>"
                + "<circle cx='120' cy='112' r='52' fill='#b9c9d9'/>"
                + "<path d='M32 300 Q120 196 208 300 Z' fill='#b9c9d9'/>"
                + "<text x='120' y='42' text-anchor='middle' font-size='18' fill='#46627d'>身份证读卡照</text>"
                + "<text x='120' y='316' text-anchor='middle' font-size='14' fill='#46627d'>" + label + "</text></svg>";
        return R.ok(map("photo", "data:image/svg+xml;base64," + Base64.getEncoder().encodeToString(svg.getBytes(java.nio.charset.StandardCharsets.UTF_8))));
    }

    // ------------------------------------------------------------------ 四、事务保存

    @SuppressWarnings("unchecked")
    @Operation(summary = "保存登记（人员 + 单头 + 明细 + 小项 + 收费 + 改价留痕，一次事务）")
    @PostMapping("/save")
    @Transactional(rollbackFor = Exception.class)
    public R<?> save(@RequestBody Map<String, Object> body) {
        Map<String, Object> person = (Map<String, Object>) body.getOrDefault("person", new LinkedHashMap<>());
        Map<String, Object> order = (Map<String, Object>) body.getOrDefault("order", new LinkedHashMap<>());
        List<Map<String, Object>> items = (List<Map<String, Object>>) body.getOrDefault("items", new ArrayList<>());
        List<Map<String, Object>> payments = (List<Map<String, Object>>) body.getOrDefault("payments", new ArrayList<>());
        List<Map<String, Object>> logs = (List<Map<String, Object>>) body.getOrDefault("logs", new ArrayList<>());
        // 费用行（定额结算超定额自付等）：不进 pe_order_item，只落 pe_order_fee
        List<Map<String, Object>> fees = (List<Map<String, Object>>) body.getOrDefault("fees", new ArrayList<>());

        // 结算收费模式（系统参数 settle.charge.mode）：BOTH 结算+收费 / SEPARATE 结算收费分开
        String chargeMode = paramService.get(com.hms.service.v2.SysParamService.DEFAULT_INSTITUTION_ID,
                com.hms.service.v2.SysParamService.KEY_SETTLE_CHARGE_MODE);
        if (chargeMode == null || !com.hms.service.v2.SysParamService.SETTLE_CHARGE_MODES.contains(chargeMode)) {
            chargeMode = com.hms.service.v2.SysParamService.DEFAULT_SETTLE_CHARGE_MODE;
        }
        boolean chargeTogether = "BOTH".equals(chargeMode);

        String idCard = s(person.get("idCardNo"));
        String physicalType = s(order.get("physicalTypeFlag"));
        // 性别适配校验：男性不能选女性专用套餐/项目，女性不能选男性专用（前端已提前拦截，此处兜底）
        R<?> sexFail = sexMatchFail(person, order, items);
        if (sexFail != null) return sexFail;
        List<Map<String, Object>> dup = rows("SELECT o.pe_no FROM pe_exam_order o JOIN pe_person p ON p.person_id=o.person_id "
                + "WHERE p.id_card_no=? AND o.physical_type_flag=? AND o.register_time >= DATE_SUB(NOW(), INTERVAL 30 DAY) LIMIT 1",
                idCard, physicalType);
        if (!dup.isEmpty() && !"true".equals(s(body.get("forceContinue")))) {
            return R.fail(BizCode.BIZ_ERROR, "近 30 天已存在同类体检登记：" + s(dup.get(0).get("pe_no")) + "，如确认继续请强制继续");
        }

        // 续办：带 srcOrderId 时沿用原体检号，并把原单置为作废（status=9），台账只留最新一张
        String srcOrderId = s(body.get("srcOrderId"));
        String peNo;
        if (!srcOrderId.isEmpty()) {
            List<Map<String, Object>> old = rows("SELECT pe_no FROM pe_exam_order WHERE order_id=?", Long.parseLong(srcOrderId));
            if (old.isEmpty()) {
                peNo = nextPeNo();
            } else {
                peNo = s(old.get(0).get("pe_no"));
                jdbc.update("UPDATE pe_exam_order SET status='9', fee_remark=CONCAT(IFNULL(fee_remark,''),' [被重新登记替代]') "
                        + "WHERE order_id=?", Long.parseLong(srcOrderId));
            }
        } else {
            // 单位名单在导入/分配套餐时已预生成体检号：同一证件号来现场办登记时沿用该号，避免名单与单据两个号
            peNo = preassignedPeNo(idCard);
            if (peNo.isEmpty()) peNo = nextPeNo();
        }
        Long campusId = dataScope.currentCampusId();
        Long personId = insert("INSERT INTO pe_person (pe_no,name,en_name,pinyin_code,id_type_flag,id_card_no,sex_flag, "
                        + "birthday,age,phone,family_phone,nationality_flag,nation_flag,culture_flag,occupation_flag,marriage_flag, "
                        + "residence_type_flag,work_unit,dept_name,introducer_id,user_level_flag,report_get_flag, "
                        + "data_source_flag,precheck_period,pregnant_flag,breakfast_flag,group_num,residence_address, "
                        + "home_address,remark,register_date,exam_date,physical_type_flag,hospital_area_flag,unit_id,unit_code,"
                        + "contract_id,contract_code,creator,idcard_photo,site_photo,campus_id) VALUES "
                        + "(" + String.join(",", Collections.nCopies(42, "?")) + ")",
                peNo, s(person.get("name")), s(person.get("enName")), s(person.get("pinyinCode")),
                s(person.get("idTypeFlag")), idCard, s(person.get("sexFlag")),
                nullIfEmpty(s(person.get("birthday"))), i(person.get("age"), 0), s(person.get("phone")),
                s(person.get("familyPhone")),
                s(person.get("nationalityFlag")), s(person.get("nationFlag")), s(person.get("cultureFlag")),
                s(person.get("occupationFlag")), s(person.get("marriageFlag")), s(person.get("residenceTypeFlag")),
                s(person.get("workUnit")), s(person.get("deptName")), s(person.get("introducerId")),
                s(person.get("userLevelFlag")), s(person.get("reportGetFlag")), s(person.get("dataSourceFlag")),
                s(person.get("precheckPeriod")), s(person.get("pregnantFlag")), s(person.get("breakfastFlag")),
                i(person.get("groupNum"), 0), s(person.get("residenceAddress")), s(person.get("homeAddress")),
                s(person.get("remark")),
                // 登记日期口径：登记（分配套餐）保存当天；前端未传时兜底今天，体检日期留空
                s(person.get("registerDate")).isEmpty() ? java.time.LocalDate.now().toString() : s(person.get("registerDate")), null, physicalType,
                s(person.get("hospitalAreaFlag")),                 nullIfEmpty(s(person.get("unitId"))),
                nullIfEmpty(s(person.get("unitCode"))),
                nullIfEmpty(s(person.get("contractId"))), nullIfEmpty(s(person.get("contractCode"))),
                s(body.get("userName")).isEmpty() ? "系统管理员" : s(body.get("userName")),
                nullIfEmpty(s(person.get("idcardPhoto"))), nullIfEmpty(s(person.get("sitePhoto"))), campusId);
        // 读卡/拍照阶段暂存的照片绑定体检号，保证登记后仍可按体检号回显
        String idPhoto = s(person.get("idcardPhoto"));
        String sitePhoto = s(person.get("sitePhoto"));
        if (!idCard.isEmpty() && (!idPhoto.isEmpty() || !sitePhoto.isEmpty())) {
            jdbc.update("INSERT INTO pe_person_photo (id_card_no,pe_no,idcard_photo,site_photo) VALUES (?,?,?,?) "
                            + "ON DUPLICATE KEY UPDATE pe_no=VALUES(pe_no), "
                            + "idcard_photo=COALESCE(VALUES(idcard_photo),idcard_photo), "
                            + "site_photo=COALESCE(VALUES(site_photo),site_photo)",
                    idCard, peNo, nullIfEmpty(idPhoto), nullIfEmpty(sitePhoto));
        }

        BigDecimal totalOrigin = bd(order.get("totalOrigin"));
        BigDecimal totalReceivable = bd(order.get("totalReceivable"));
        BigDecimal cashReceived = bd(order.get("totalPaid"));   // 前台填的「实收金额」可能大于应收（需找零）
        // 账单口径：实收 = min(实收, 应收)，找零 = max(0, 实收 - 应收)，避免出现负找零或超收
        BigDecimal totalPaid = cashReceived.min(totalReceivable).setScale(2, RoundingMode.HALF_UP);
        BigDecimal changeAmount = cashReceived.subtract(totalReceivable).max(BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP);
        // 结算收费分开：本界面只做结算（不走收款），订单层实收与找零置 0，等收费台收费再回写
        if (!chargeTogether) {
            totalPaid = BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
            changeAmount = BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        }
        boolean printFlag = "true".equalsIgnoreCase(s(order.get("printFlag"))) || "1".equals(s(order.get("printFlag")));
        // 草稿：status=0（暂存，不进入在检队列）；正式登记：status=1
        boolean draft = "true".equalsIgnoreCase(s(order.get("draft"))) || "1".equals(s(order.get("draft")));
        String orderStatus = draft ? "0" : "1";
        String sourceChannel = s(order.get("sourceChannel")).isEmpty() ? "ONSITE" : s(order.get("sourceChannel")).toUpperCase();
        Long orderId = insert("INSERT INTO pe_exam_order (person_id,pe_no,hospital_area_flag,physical_type_flag,exam_method_flag, "
                        + "package_id,package_code,package_name,package_price,package_type,total_origin,total_discount, "
                        + "total_receivable,total_paid,change_amount,status,operator,package_remark,exam_year,group_desc,use_place,fee_remark,group_num, "
                        + "source_channel,voice_text,voice_confidence,print_count,last_print_time,campus_id) "
                        + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                personId, peNo, s(person.get("hospitalAreaFlag")), physicalType, s(order.get("examMethodFlag")),
                nullIfEmpty(s(order.get("packageId"))), s(order.get("packageCode")), s(order.get("packageName")),
                bd(order.get("packagePrice")), s(order.get("packageType")), totalOrigin,
                totalOrigin.subtract(totalReceivable).setScale(2, RoundingMode.HALF_UP), totalReceivable,
                totalPaid, changeAmount, orderStatus,
                s(body.get("userName")).isEmpty() ? "系统管理员" : s(body.get("userName")),
                s(order.get("packageRemark")), s(order.get("examYear")), s(order.get("groupDesc")),
                s(order.get("usePlace")), s(order.get("feeRemark")),
                i(person.get("groupNum"), 0),
                sourceChannel, nullIfEmpty(s(order.get("voiceText"))),
                s(order.get("voiceConfidence")).isEmpty() ? null : bd(order.get("voiceConfidence")),
                printFlag ? 1 : 0, printFlag ? new java.sql.Timestamp(System.currentTimeMillis()) : null, campusId);

        // 定额结算快照：合同「是否定额结算」=是时，单位只按人均定额支付，超出部分转个人自付（费用行承载）
        String quotaSettleFlag = "1".equals(s(order.get("quotaSettleFlag"))) ? "1" : "0";
        BigDecimal quotaAmount = bd(order.get("quotaAmount")).setScale(2, RoundingMode.HALF_UP);
        BigDecimal overQuota = bd(order.get("overQuotaAmount")).setScale(2, RoundingMode.HALF_UP);
        if ("1".equals(quotaSettleFlag) || overQuota.compareTo(BigDecimal.ZERO) > 0) {
            jdbc.update("UPDATE pe_exam_order SET quota_settle=?, quota_amount=?, over_quota_amount=? WHERE order_id=?",
                    quotaSettleFlag, quotaAmount, overQuota, orderId);
            // 合同上记住人均定额：下一位同单位人员登记时直接带出，不用每次手输
            String quotaContractId = s(person.get("contractId"));
            if ("1".equals(quotaSettleFlag) && !quotaContractId.isEmpty() && quotaAmount.compareTo(BigDecimal.ZERO) > 0) {
                try {
                    jdbc.update("UPDATE grp_contract SET quota_amount=? WHERE id=? AND is_deleted=0 AND IFNULL(quota_settle,0)=1",
                            quotaAmount, Long.parseLong(quotaContractId));
                } catch (Exception e) {
                    log.warn("[定额] 回写合同人均定额失败：{}", e.getMessage());
                }
            }
        }

        // 单位名单联动：此人来自单位名单时，把名单行标成「登记」并回填体检号，名单与单据保持同一个号
        if (!idCard.isEmpty()) {
            try {
                jdbc.update("UPDATE pe_person SET pe_no=COALESCE(pe_no,?), roster_status=1, roster_status_name='登记',"
                                + " register_date=COALESCE(register_date,CURDATE())"
                                + " WHERE id_card_no=? AND roster_source_id IS NOT NULL AND IFNULL(roster_status,0) NOT IN (-1,9,2)",
                        peNo, idCard);
            } catch (Exception e) {
                log.warn("[现场登记] 回填单位名单体检号失败：peNo={}, {}", peNo, e.getMessage());
            }
        }

        // tempId -> 真实 item_id，供 parent_item_id 自关联解析
        Map<String, Long> idMap = new LinkedHashMap<>();
        int sort = 0;
        for (Map<String, Object> it : items) {
            String tempId = s(it.get("tempId"));
            String sourceId = s(it.get("sourceId"));
            String sourceType = s(it.get("sourceType"));
            String deptId = s(it.get("deptId"));
            String itemType = s(it.get("itemType")).isEmpty() ? "2" : s(it.get("itemType"));
            // 组合项目快照统一落标准组合编码（ZH000033），避免写入 pe_combo.id 后科室工作站按编码查不到明细
            if ("2".equals(itemType) && !sourceId.isEmpty()) {
                sourceId = comboCodeSupport.resolve(sourceId);
                if (sourceType.isEmpty()) sourceType = "2";
            }
            String parentItemId = "0";
            if (!s(it.get("parentTempId")).isEmpty()) parentItemId = s(idMap.getOrDefault(s(it.get("parentTempId")), 0L));
            BigDecimal unit = bd(it.get("unitPrice"));
            BigDecimal disc = bd(it.get("discount"));
            if (disc.compareTo(BigDecimal.ONE) > 0 || disc.compareTo(BigDecimal.ZERO) < 0) disc = BigDecimal.ONE;
            BigDecimal fin = unit.multiply(disc).setScale(2, RoundingMode.HALF_UP);
            Long itemId;
            try {
                itemId = insert("INSERT IGNORE INTO pe_order_item (order_id,parent_item_id,parent_temp_id,item_type, "
                                + "source_type,source_id,name_snapshot,dept_id,dept_name_snapshot,origin_price,unit_price, "
                                + "discount,final_price,qty,pay_status,exec_status,audit_status,discard_flag,manual_discount, "
                                + "price_changed,remark,sort_no,add_channel,pay_way) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                        orderId, Long.parseLong(parentItemId), nullIfEmpty(s(it.get("parentTempId"))), itemType,
                        sourceType, sourceId, s(it.get("name")), nullIfEmpty(deptId), s(it.get("deptName")),
                        bd(it.get("originPrice")), unit, disc, fin, i(it.get("qty"), 1),
                        s(it.get("payStatus")).isEmpty() ? "0" : s(it.get("payStatus")), "0", "0",
                        i(it.get("discardFlag"), 0), i(it.get("manualDiscount"), 0), i(it.get("priceChanged"), 0),
                        s(it.get("remark")), ++sort,
                        s(it.get("addChannel")).isEmpty() ? "MANUAL" : s(it.get("addChannel")).toUpperCase(),
                        s(it.get("payWay")).isEmpty() ? "2" : s(it.get("payWay")));
            } catch (Exception e) {
                // 唯一键去重命中：跳过该行而不回滚整单
                log.warn("[REG-SAVE] 明细去重拦截: {}", e.getMessage());
                continue;
            }
            if (tempId.isEmpty()) tempId = "auto-" + itemId;
            idMap.put(tempId, itemId == null ? 0L : itemId);
            if (itemId == null) continue;
            List<Map<String, Object>> subs = (List<Map<String, Object>>) it.getOrDefault("subList", new ArrayList<>());
            for (Map<String, Object> sub : subs) {
                insert("INSERT INTO pe_order_item_sub (item_id,sub_name,dept_name,price,barcode,exec_status,sort_no) "
                                + "VALUES (?,?,?,?,?,?,?)", itemId, s(sub.get("subName")), s(sub.get("deptName")),
                        bd(sub.get("price")), nullIfEmpty(s(sub.get("barcode"))), "0", i(sub.get("sortNo"), 10));
            }
        }

        String firstPayType = "";
        // 费用行落库（超定额自付）：前端未单列时按订单超定额金额补一条，保证结算单与报表都查得到；
        // 不进 pe_order_item，因此不参与检查、不打印导检单、不计入项目统计。
        if (fees.isEmpty() && overQuota.compareTo(BigDecimal.ZERO) > 0) {
            fees = new ArrayList<>(List.of(map("feeType", "OVER_QUOTA", "feeName", "超定额自付",
                    "amount", overQuota, "payWay", "2", "remark", "项目合计超出人均定额部分，由本人自付")));
        }
        for (Map<String, Object> f : fees) {
            BigDecimal amt = bd(f.get("amount")).setScale(2, RoundingMode.HALF_UP);
            if (amt.compareTo(BigDecimal.ZERO) <= 0) continue;
            insert("INSERT INTO pe_order_fee (order_id,pe_no,fee_type,fee_name,amount,pay_way,remark) VALUES (?,?,?,?,?,?,?)",
                    orderId, peNo,
                    s(f.get("feeType")).isEmpty() ? "OVER_QUOTA" : s(f.get("feeType")).toUpperCase(),
                    s(f.get("feeName")).isEmpty() ? "超定额自付" : s(f.get("feeName")),
                    amt, s(f.get("payWay")).isEmpty() ? "2" : s(f.get("payWay")), s(f.get("remark")));
        }
        if (chargeTogether) {
            for (Map<String, Object> pay : payments) {
                BigDecimal amt = bd(pay.get("amount"));
                if (amt.compareTo(BigDecimal.ZERO) <= 0) continue;   // 未收款不写空流水
                // 找零部分不计入收款流水：单笔收款不超过应收
                amt = amt.min(totalReceivable.subtract(sumPaid(orderId))).max(BigDecimal.ZERO);
                if (amt.compareTo(BigDecimal.ZERO) <= 0) continue;
                if (firstPayType.isEmpty()) firstPayType = s(pay.get("payType")).isEmpty() ? "1" : s(pay.get("payType"));
                insert("INSERT INTO pe_payment (order_id,pay_type,amount,cashier,reverse_flag) VALUES (?,?,?,?,0)",
                        orderId, s(pay.get("payType")).isEmpty() ? "1" : s(pay.get("payType")), amt,
                        s(body.get("userName")).isEmpty() ? "系统管理员" : s(body.get("userName")));
            }
        }
        // 结算单：两种模式都落 exam_settlement；合并模式 paid_amount 为本次实收，分开模式为 0（等收费台回写）
        BigDecimal settlePaid = chargeTogether ? sumPaid(orderId) : BigDecimal.ZERO;
        writeSettlement(peNo, totalOrigin, totalReceivable, settlePaid,
                chargeTogether ? changeAmount : BigDecimal.ZERO, firstPayType, chargeTogether, quotaAmount, overQuota);
        // 开票信息（有填才落库，同一体检号覆盖）
        settleCharge.upsertInvoice(peNo, body, s(body.get("userName")));
        for (Map<String, Object> lg : logs) {
            insert("INSERT INTO pe_reg_price_log (order_id,source_id,field_name,old_value,new_value,operator) "
                            + "VALUES (?,?,?,?,?,?)", orderId, s(lg.get("sourceId")), s(lg.get("fieldName")),
                    s(lg.get("oldValue")), s(lg.get("newValue")),
                    s(body.get("userName")).isEmpty() ? "系统管理员" : s(body.get("userName")));
        }
        return R.ok(map("peNo", peNo, "personId", personId, "orderId", orderId, "itemCount", idMap.size(),
                "totalReceivable", totalReceivable, "status", orderStatus, "draft", draft));
    }

    private static Object nullIfEmpty(String v) { return v == null || v.isEmpty() ? null : v; }

    /**
     * 性别适配校验（服务端兜底）：套餐 / 组合项目标注 sex_flag 时，男性不能选女性专用、女性不能选男性专用。
     * <p>sex_flag 口径：空 / '0' 不限，'1' 男性，'2' 女性。冲突时返回失败结果，由前端提示具体项目名。
     */
    private R<?> sexMatchFail(Map<String, Object> person, Map<String, Object> order,
                             List<Map<String, Object>> items) {
        String sex = s(person.get("sexFlag"));
        if (sex.isEmpty()) return null;
        List<String> bad = new ArrayList<>();
        String pkgCode = s(order.get("packageCode"));
        if (!pkgCode.isEmpty()) {
            List<Map<String, Object>> ps = rows(
                    "SELECT package_name, sex_flag FROM pe_package WHERE package_code=? LIMIT 1", pkgCode);
            if (!ps.isEmpty() && sexConflict(ps.get(0).get("sex_flag"), sex)) {
                bad.add("套餐「" + s(ps.get(0).get("package_name")) + "」");
            }
        }
        for (Map<String, Object> it : items) {
            String itemType = s(it.get("itemType")).isEmpty() ? "2" : s(it.get("itemType"));
            if (!"2".equals(itemType)) continue;
            String code = comboCodeSupport.resolve(s(it.get("sourceId")));
            if (code.isEmpty()) continue;
            List<Map<String, Object>> cs = rows(
                    "SELECT combo_name, sex_flag FROM pe_combo WHERE combo_code=? LIMIT 1", code);
            if (cs.isEmpty()) continue;
            if (sexConflict(cs.get(0).get("sex_flag"), sex)) {
                bad.add("项目「" + (s(cs.get(0).get("combo_name")).isEmpty() ? s(it.get("name")) : s(cs.get(0).get("combo_name"))) + "」");
            }
        }
        if (bad.isEmpty()) return null;
        String names = bad.stream().distinct().collect(Collectors.joining("、"));
        return R.fail(BizCode.BIZ_ERROR,
                "以下套餐/项目限" + ("1".equals(sex) ? "女性" : "男性") + "，与受检人性别不符，请删除后再保存：" + names);
    }

    private boolean sexConflict(Object limitObj, String sex) {
        String limit = s(limitObj);
        if (limit.isEmpty() || "0".equals(limit)) return false;
        return !limit.equals(sex);
    }

    /** 已收金额（未反结算流水合计），用于按应收上限拆分收款流水。 */
    private BigDecimal sumPaid(Long orderId) {
        BigDecimal v = jdbc.queryForObject(
                "SELECT IFNULL(SUM(amount),0) FROM pe_payment WHERE order_id=? AND IFNULL(reverse_flag,0)=0",
                BigDecimal.class, orderId);
        return v == null ? BigDecimal.ZERO : v;
    }

    /**
     * 写结算单（exam_settlement）：同一体检号已存在未删除结算单时覆盖金额，否则新开一张。
     *
     * <p>合并模式（结算+收费）paid_amount 为本次实收；分开模式 paid_amount=0，
     * 由收费台 {@code /admin/v2/settle-charge/pay} 收费后回写。</p>
     */
    private void writeSettlement(String peNo, BigDecimal origin, BigDecimal receivable, BigDecimal paid,
                                 BigDecimal change, String payMethod, boolean chargeTogether,
                                 BigDecimal quotaAmount, BigDecimal overQuota) {
        String op = "系统管理员";
        List<Map<String, Object>> ex = rows("SELECT id FROM exam_settlement WHERE visit_no=? AND IFNULL(is_deleted,0)=0 "
                + "ORDER BY id DESC LIMIT 1", peNo);
        String button = chargeTogether ? "SAVE_AND_CHARGE" : "SAVE_SETTLE";
        BigDecimal discount = origin.subtract(receivable).max(BigDecimal.ZERO);
        if (ex.isEmpty()) {
            insert("INSERT INTO exam_settlement (id,institution_id,settlement_no,visit_no,original_amount,discount_mode,"
                            + "discount_amount,payable_amount,paid_amount,change_amount,pay_method,status,"
                            + "oper_user_name,page_code,button_code,quota_amount,over_quota_amount,campus_id) "
                            + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    settleCharge.nextId(),
                    com.hms.service.v2.SysParamService.DEFAULT_INSTITUTION_ID, settleCharge.nextSettlementNo(peNo),
                    peNo, origin, 0, discount, receivable, paid, change,
                    payMethod.isEmpty() ? null : payMethod, 1, op, "onsite-register", button,
                    quotaAmount, overQuota, dataScope.currentCampusId());
        } else {
            jdbc.update("UPDATE exam_settlement SET original_amount=?,discount_amount=?,payable_amount=?,paid_amount=?,"
                            + "change_amount=?,pay_method=?,status=1,oper_user_name=?,page_code='onsite-register',"
                            + "button_code=?,quota_amount=?,over_quota_amount=?,updated_at=NOW() WHERE id=?",
                    origin, discount, receivable, paid, change, payMethod.isEmpty() ? null : payMethod,
                    op, button, quotaAmount, overQuota, ex.get(0).get("id"));
        }
        log.info("[REG-SETTLE] 体检号 {} 结算单已写入：应收 {} 实收 {} 定额 {} 超定额自付 {} 模式 {}", peNo, receivable, paid,
                quotaAmount, overQuota, chargeTogether ? "BOTH" : "SEPARATE");
    }

    /**
     * 名单预分配体检号：同一证件号在单位名单里已有体检号且该号未被任何体检单/档案占用时，现场登记直接沿用。
     * 这样单位登记里看到的体检号，就是这个人真正办登记后落在体检单上的号。
     */
    private String preassignedPeNo(String idCard) {
        if (idCard == null || idCard.isBlank()) return "";
        List<Map<String, Object>> rs = rows("SELECT IFNULL(pe_no,'') AS exam_no FROM pe_person"
                + " WHERE id_card_no=? AND roster_source_id IS NOT NULL AND IFNULL(pe_no,'')<>'' AND IFNULL(roster_status,0) NOT IN (-1,9)"
                + " ORDER BY person_id DESC LIMIT 1", idCard);
        if (rs.isEmpty()) return "";
        String no = s(rs.get(0).get("exam_no"));
        if (no.isBlank()) return "";
        Long used = jdbc.queryForObject("SELECT (SELECT COUNT(*) FROM pe_exam_order WHERE pe_no=?)"
                + " + (SELECT COUNT(*) FROM pe_person WHERE pe_no=?)", Long.class, no, no);
        return used != null && used > 0 ? "" : no;
    }

    private String nextPeNo() {
        String prefix = "TJ" + LocalDate.now().format(DAY);
        // 取当天已用最大流水 +1（不能按 COUNT 算：删除/回滚过单据会重号）
        Long maxSeq = jdbc.queryForObject(
                "SELECT IFNULL(MAX(CAST(SUBSTRING(pe_no, ?) AS UNSIGNED)),0) FROM pe_exam_order WHERE pe_no LIKE ?",
                Long.class, prefix.length() + 1, prefix + "%");
        int seq = (maxSeq == null ? 0 : maxSeq.intValue()) + 1;
        String no = prefix + String.format("%04d", seq);
        // 兜底：万一仍撞号（并发/异常数据/单位名单已预占该号），顺延到第一个未占用的号
        for (int i = 0; i < 2000; i++) {
            Long cnt = jdbc.queryForObject("SELECT (SELECT COUNT(*) FROM pe_exam_order WHERE pe_no=?)"
                    + " + (SELECT COUNT(*) FROM pe_person WHERE pe_no=?)", Long.class, no, no);
            if (cnt == null || cnt == 0) break;
            seq++;
            no = prefix + String.format("%04d", seq);
        }
        return no;
    }

    /**
     * 现场登记台账：真实登记列表（分页 + 关键词 + 收费/打印筛选 + 今日统计 + 单位下拉）。
     * 供抽屉版工作台首页表格使用，替代原型里的演示台账。
     */
    @Operation(summary = "现场登记台账：真实登记列表（分页 + 筛选 + 统计）")
    @GetMapping("/list")
    public R<?> list(@RequestParam(required = false, defaultValue = "") String keyword,
                     @RequestParam(required = false, defaultValue = "全部") String status,
                     @RequestParam(required = false, defaultValue = "") String unit,
                     @RequestParam(required = false, defaultValue = "1") int current,
                     @RequestParam(required = false, defaultValue = "20") int size) {
        StringBuilder where = new StringBuilder(" WHERE o.status<>'9' ");
        List<Object> args = new ArrayList<>();
        String kw = keyword.trim();
        if (!kw.isEmpty()) {
            where.append(" AND (o.pe_no LIKE ? OR p.name LIKE ? OR p.phone LIKE ? OR p.id_card_no LIKE ? OR p.work_unit LIKE ?) ");
            for (int k = 0; k < 5; k++) args.add("%" + kw + "%");
        }
        if ("散客".equals(unit)) {
            where.append(" AND IFNULL(p.work_unit,'') = '' ");
        } else if (!unit.isEmpty() && !"全部单位 / 散客".equals(unit) && !"全部单位".equals(unit)) {
            where.append(" AND p.work_unit = ? ");
            args.add(unit);
        }
        if ("待收费".equals(status)) where.append(" AND o.total_paid < o.total_receivable ");
        else if ("已收费".equals(status)) where.append(" AND o.total_paid >= o.total_receivable AND IFNULL(o.print_count,0)=0 ");
        else if ("已打印".equals(status)) where.append(" AND IFNULL(o.print_count,0)>0 ");

        String base = " FROM pe_exam_order o JOIN pe_person p ON p.person_id=o.person_id " + where;
        int total = i(jdbc.queryForMap("SELECT COUNT(*) c " + base, args.toArray()).get("c"), 0);
        int pg = Math.max(1, current);
        int sz = Math.max(1, Math.min(100, size));
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add((pg - 1) * sz);
        pageArgs.add(sz);
        List<Map<String, Object>> records = rows("SELECT o.order_id id, o.pe_no peNo, p.person_id personId, p.name, "
                + "p.sex_flag sexFlag, p.age, p.phone, IFNULL(p.work_unit,'') unit, IFNULL(p.dept_name,'') dept, "
                + "p.id_card_no idCardNo, IFNULL(o.package_name,'') packageName, IFNULL(o.package_id,'') packageId, "
                + "o.total_receivable receivable, o.total_paid paid, IFNULL(o.print_count,0) printCount, "
                + "o.status orderStatus, DATE_FORMAT(o.register_time,'%m-%d %H:%i') registerTime, "
                + "(SELECT COUNT(*) FROM pe_order_item it WHERE it.order_id=o.order_id AND it.discard_flag=0 "
                + " AND it.parent_item_id=0) itemCount " + base + " ORDER BY o.order_id DESC LIMIT ?,?", pageArgs.toArray());

        for (Map<String, Object> r : records) {
            BigDecimal rec = bd(r.get("receivable"));
            BigDecimal paid = bd(r.get("paid"));
            int pc = i(r.get("printCount"), 0);
            String st = pc > 0 ? "已打印" : (rec.compareTo(BigDecimal.ZERO) > 0 && paid.compareTo(rec) >= 0 ? "已收费" : "待收费");
            r.put("statusText", st);
            r.put("sexName", "1".equals(s(r.get("sexFlag"))) ? "男" : "2".equals(s(r.get("sexFlag"))) ? "女" : "");
        }

        Map<String, Object> summary = jdbc.queryForMap("SELECT "
                + "SUM(CASE WHEN DATE(o.register_time)=CURDATE() AND o.status<>'9' THEN 1 ELSE 0 END) today, "
                + "SUM(CASE WHEN o.status<>'9' AND o.total_paid < o.total_receivable THEN 1 ELSE 0 END) unpaid, "
                + "SUM(CASE WHEN o.status<>'9' AND IFNULL(o.print_count,0)>0 AND DATE(o.register_time)=CURDATE() THEN 1 ELSE 0 END) printed "
                + " FROM pe_exam_order o");
        List<Map<String, Object>> units = rows("SELECT IFNULL(p.work_unit,'') unit FROM pe_exam_order o "
                + "JOIN pe_person p ON p.person_id=o.person_id WHERE o.status<>'9' AND IFNULL(p.work_unit,'')<>'' "
                + "GROUP BY p.work_unit ORDER BY COUNT(*) DESC LIMIT 200");

        return R.ok(map("records", records, "total", total, "current", pg, "size", sz,
                "summary", map("today", i(summary.get("today"), 0), "unpaid", i(summary.get("unpaid"), 0),
                        "printed", i(summary.get("printed"), 0)),
                "units", units.stream().map(x -> s(x.get("unit"))).collect(Collectors.toList())));
    }

    /** 单张单据详情：用于台账「继续登记」回填（人员 + 单头 + 明细 + 小项 + 收费）。 */
    @Operation(summary = "现场登记单据详情（续办回填）")
    @GetMapping("/order")
    public R<?> orderDetail(@RequestParam String peNo) {
        List<Map<String, Object>> os = rows("SELECT o.*, DATE_FORMAT(o.register_time,'%Y-%m-%d %H:%i') AS registerTimeText "
                + "FROM pe_exam_order o WHERE o.pe_no=? ORDER BY o.order_id DESC LIMIT 1", peNo);
        if (os.isEmpty()) return R.fail(BizCode.BIZ_ERROR, "单据不存在：" + peNo);
        Map<String, Object> o = os.get(0);
        Long orderId = Long.valueOf(s(o.get("order_id")));
        Map<String, Object> person = rows("SELECT * FROM pe_person WHERE person_id=? LIMIT 1", o.get("person_id"))
                .stream().findFirst().orElse(new LinkedHashMap<>());
        List<Map<String, Object>> items = rows("SELECT item_id itemId, name_snapshot name, IFNULL(dept_id,'') deptId, "
                + "IFNULL(dept_name_snapshot,'') deptName, origin_price price, unit_price unitPrice, "
                + "ROUND(discount*100) discount, final_price finalPrice, IFNULL(pay_way,'2') payWay, "
                + "IFNULL(source_id,'') comboId, source_type sourceType, IFNULL(add_channel,'MANUAL') addChannel, "
                + "IFNULL(remark,'') remark FROM pe_order_item WHERE order_id=? AND discard_flag=0 AND parent_item_id=0 "
                + "ORDER BY sort_no", orderId);
        for (Map<String, Object> it : items) {
            it.put("subs", rows("SELECT sub_name subName, IFNULL(dept_name,'') deptName, price "
                    + "FROM pe_order_item_sub WHERE item_id=? ORDER BY sort_no", it.get("itemId")));
        }
        List<Map<String, Object>> pays = rows("SELECT pay_type payType, amount, "
                + "DATE_FORMAT(pay_time,'%Y-%m-%d %H:%i') payTime FROM pe_payment WHERE order_id=? AND reverse_flag=0", orderId);
        // 费用行（超定额自付）：结算单重打、收费台核对时都要能看到，且与检查项目分开列
        List<Map<String, Object>> fees = rows("SELECT IFNULL(fee_type,'OVER_QUOTA') feeType, "
                + "IFNULL(fee_name,'超定额自付') feeName, amount, IFNULL(pay_way,'2') payWay, IFNULL(remark,'') remark "
                + "FROM pe_order_fee WHERE order_id=? ORDER BY fee_id", orderId);
        return R.ok(map("order", o, "person", person, "items", items, "payments", pays, "fees", fees));
    }

    @Operation(summary = "已登记单据（保存成功后回填与跳转）")
    @GetMapping("/orders")
    public R<?> orders(@RequestParam(required = false, defaultValue = "") String keyword) {
        List<Map<String, Object>> rs = rows("SELECT o.order_id, o.pe_no, p.name, p.id_card_no, o.package_name, "
                + "o.total_receivable, o.status, o.register_time FROM pe_exam_order o "
                + "JOIN pe_person p ON p.person_id=o.person_id "
                + "WHERE o.pe_no LIKE ? OR p.name LIKE ? ORDER BY o.order_id DESC LIMIT 20",
                "%" + keyword + "%", "%" + keyword + "%");
        return R.ok(rs);
    }

    /**
     * 在检管理列表：读真实登记数据（pe_exam_order JOIN pe_person），替代旧 exam_visit 空表。
     * 支持关键字（体检号/姓名/证件号）检索与「仅看今天」过滤，字段对齐在检管理表格。
     */
    @Operation(summary = "在检管理：真实登记人员列表（默认今天）")
    @GetMapping("/inspect-list")
    public R<?> inspectList(@RequestParam(required = false, defaultValue = "") String keyword,
                            @RequestParam(required = false, defaultValue = "true") boolean todayOnly,
                            @RequestParam(required = false, defaultValue = "200") int size,
                            @RequestParam(required = false) String orgName,
                            @RequestParam(required = false) String packageName,
                            @RequestParam(required = false) String visitNoStart,
                            @RequestParam(required = false) String visitNoEnd,
                                            @RequestParam(required = false) String examDateStart,
                                            @RequestParam(required = false) String examDateEnd,
                                            @RequestParam(required = false) String registerDateStart,
                                            @RequestParam(required = false) String registerDateEnd,
                                            @RequestParam(required = false) String visitNo,
                                            @RequestParam(required = false) String name,
                                            @RequestParam(required = false) String gender,
                                            @RequestParam(required = false) String statusText,
                                            @RequestParam(required = false) String campusName) {
        StringBuilder sql = new StringBuilder(
                "SELECT o.order_id AS id, o.pe_no AS visitNo, p.name AS name, "
                        + "CASE p.sex_flag WHEN '1' THEN '男' WHEN '2' THEN '女' ELSE '' END AS gender, "
                        + "p.age AS age, p.phone AS phone, p.id_card_no AS idCard, "
                        + "IFNULL(p.work_unit,'') AS orgName, "
                        + "o.package_name AS packageName, o.hospital_area_flag AS campusId, "
                        + "CASE o.hospital_area_flag WHEN '1' THEN '东院区' WHEN '2' THEN '西院区' ELSE '总院区' END AS campusName, "
                        + "DATE_FORMAT(p.exam_date,'%Y-%m-%d') AS examDate, "
                        + "DATE_FORMAT(o.register_time,'%Y-%m-%d') AS registerDate, "
                        + "o.register_time AS checkinTime, o.status AS status, "
                        + "IFNULL(d.status_name,'登记') AS statusText, IFNULL(d.status_color,'#86909C') AS statusColor, "
                        + "IFNULL(p.person_status,'10') AS personStatus, "
                        + "CAST(o.person_id AS CHAR) AS personId, "
                        + "o.total_receivable AS totalReceivable "
                        + "FROM pe_exam_order o JOIN pe_person p ON CAST(p.person_id AS CHAR)=CAST(o.person_id AS CHAR) "
                        + "LEFT JOIN pe_person_status_dict d ON d.status_code=IFNULL(p.person_status,'10') "
                        + "WHERE 1=1 ");
        List<Object> args = new ArrayList<>();
        if (todayOnly) sql.append(" AND DATE(o.register_time)=CURDATE() ");
        String kw = s(keyword).trim();
        String like = "%" + kw + "%";
        if (!kw.isEmpty()) {
            sql.append(" AND (o.pe_no LIKE ? OR p.name LIKE ? OR p.id_card_no LIKE ?) ");
            args.add(like); args.add(like); args.add(like);
        }
        if (!s(orgName).isEmpty()) { sql.append(" AND p.work_unit LIKE ? "); args.add("%" + s(orgName).trim() + "%"); }
        if (!s(packageName).isEmpty()) { sql.append(" AND o.package_name LIKE ? "); args.add("%" + s(packageName).trim() + "%"); }
        if (!s(visitNo).isEmpty()) { sql.append(" AND o.pe_no LIKE ? "); args.add("%" + s(visitNo).trim() + "%"); }
        if (!s(name).isEmpty()) { sql.append(" AND p.name LIKE ? "); args.add("%" + s(name).trim() + "%"); }
        // 性别、状态为小值域列头筛选（下拉选择），必须按精确值过滤，不能只显示筛选标签。
        if (!s(gender).isEmpty()) {
            String g = s(gender).trim();
            String code = "女".equals(g) ? "2" : "男".equals(g) ? "1" : "";
            if (code.isEmpty()) sql.append(" AND 1=0 ");
            else { sql.append(" AND p.sex_flag=? "); args.add(code); }
        }
        if (!s(statusText).isEmpty()) {
            String st = s(statusText).trim();
            if ("待登记".equals(st)) sql.append(" AND 1=0 ");
            else { sql.append(" AND d.status_name=? "); args.add(st); }
        }
        if (!s(campusName).isEmpty()) {
            String c = s(campusName).trim();
            if ("东院区".equals(c)) sql.append(" AND o.hospital_area_flag='1' ");
            else if ("西院区".equals(c)) sql.append(" AND o.hospital_area_flag='2' ");
            else if ("总院区".equals(c)) sql.append(" AND IFNULL(o.hospital_area_flag,'') NOT IN ('1','2') ");
            else sql.append(" AND 1=0 ");
        }
        if (!s(visitNoStart).isEmpty()) { sql.append(" AND o.pe_no>=? "); args.add(s(visitNoStart).trim()); }
        if (!s(visitNoEnd).isEmpty()) { sql.append(" AND o.pe_no<=? "); args.add(s(visitNoEnd).trim()); }
        if (!s(examDateStart).isEmpty()) { sql.append(" AND p.exam_date>=? "); args.add(s(examDateStart).trim()); }
        if (!s(examDateEnd).isEmpty()) { sql.append(" AND p.exam_date<=? "); args.add(s(examDateEnd).trim()); }
        if (!s(registerDateStart).isEmpty()) { sql.append(" AND DATE(o.register_time)>=? "); args.add(s(registerDateStart).trim()); }
        if (!s(registerDateEnd).isEmpty()) { sql.append(" AND DATE(o.register_time)<=? "); args.add(s(registerDateEnd).trim()); }
        sql.append(" ORDER BY o.register_time DESC, o.order_id DESC LIMIT ? ");
        args.add(Math.min(Math.max(size, 1), 1000));
        List<Map<String, Object>> rs = rows(sql.toString(), args.toArray());

        // 单位名单：已分配套餐但尚未现场登记（未生成体检订单）的人员也纳入在检管理，状态「待登记」。
        // 这样在单位登记里分配套餐后，无需先单独登记即可在在检管理看到这些人。
        StringBuilder rsql = new StringBuilder(
                "SELECT p.person_id AS id, p.person_id AS personId, IFNULL(p.pe_no,'') AS visitNo, p.name AS name, "
                        + "CASE p.sex_flag WHEN 1 THEN '男' WHEN 2 THEN '女' ELSE '' END AS gender, "
                        + "CASE WHEN p.birthday IS NOT NULL THEN TIMESTAMPDIFF(YEAR,p.birthday,CURDATE()) "
                        + "WHEN CHAR_LENGTH(p.id_card_no)>=14 AND SUBSTRING(p.id_card_no,7,8) REGEXP '^[0-9]{8}$' "
                        + "THEN TIMESTAMPDIFF(YEAR,STR_TO_DATE(SUBSTRING(p.id_card_no,7,8),'%Y%m%d'),CURDATE()) ELSE NULL END AS age, "
                        + "IFNULL(p.phone,'') AS phone, IFNULL(p.id_card_no,'') AS idCard, IFNULL(p.work_unit,'') AS orgName, "
                        + "IFNULL(p.unit_package_name,'') AS packageName, NULL AS campusId, NULL AS examDate, NULL AS registerDate, "
                        + "p.register_date AS checkinTime, '0' AS status, '登记' AS statusText, '#86909C' AS statusColor, "
                        + "'10' AS personStatus, NULL AS totalReceivable, '1' AS rosterPending "
                        + "FROM pe_person p WHERE (p.roster_source_id IS NOT NULL OR p.data_source_flag='org') "
                        + "AND p.unit_package_id IS NOT NULL AND CAST(p.unit_package_id AS CHAR)<>'' AND IFNULL(p.is_deleted,0)=0 "
                        + "AND NOT EXISTS (SELECT 1 FROM pe_exam_order o2 WHERE o2.person_id=p.person_id "
                        + "OR (p.pe_no<>'' AND o2.pe_no=p.pe_no)) ");
        List<Object> ra = new ArrayList<>();
        if (!kw.isEmpty()) { rsql.append(" AND (p.name LIKE ? OR p.id_card_no LIKE ?) "); ra.add(like); ra.add(like); }
        if (!s(orgName).isEmpty()) { rsql.append(" AND p.work_unit LIKE ? "); ra.add("%" + s(orgName).trim() + "%"); }
        if (!s(packageName).isEmpty()) { rsql.append(" AND p.unit_package_name LIKE ? "); ra.add("%" + s(packageName).trim() + "%"); }
        if (!s(visitNo).isEmpty()) { rsql.append(" AND p.pe_no LIKE ? "); ra.add("%" + s(visitNo).trim() + "%"); }
        if (!s(name).isEmpty()) { rsql.append(" AND p.name LIKE ? "); ra.add("%" + s(name).trim() + "%"); }
        if (!s(gender).isEmpty()) {
            String g = s(gender).trim();
            String code = "女".equals(g) ? "2" : "男".equals(g) ? "1" : "";
            if (code.isEmpty()) rsql.append(" AND 1=0 ");
            else { rsql.append(" AND p.sex_flag=? "); ra.add(Integer.parseInt(code)); }
        }
        if (!s(statusText).isEmpty() && !"待登记".equals(s(statusText).trim())
                && !"登记".equals(s(statusText).trim())) rsql.append(" AND 1=0 ");
        // 待登记名单没有院区信息，按院区筛选时排除这部分数据
        if (!s(campusName).isEmpty()) rsql.append(" AND 1=0 ");
        // 待登记人员没有体检日期/登记日期，一旦按这两个维度筛选就应排除，避免淹没有日期的结果
        if (!s(examDateStart).isEmpty() || !s(examDateEnd).isEmpty()) rsql.append(" AND 1=0 ");
        if (!s(registerDateStart).isEmpty() || !s(registerDateEnd).isEmpty()) rsql.append(" AND 1=0 ");
        rsql.append(" ORDER BY p.create_time DESC, p.person_id DESC LIMIT ? ");
        ra.add(Math.min(Math.max(size, 1), 1000));
        try {
            List<Map<String, Object>> rosterRows = rows(rsql.toString(), ra.toArray());
            rs.addAll(rosterRows);
        } catch (Exception e) {
            log.warn("[在检管理] 合并单位名单待登记人员失败：{}", e.getMessage());
        }
        // 已有体检单的（真正登记过）在前，只有名单没有单据的在后；同组按到检时间倒序
        rs.sort((x, y) -> {
            int a = "1".equals(s(x.get("rosterPending"))) ? 1 : 0;
            int b = "1".equals(s(y.get("rosterPending"))) ? 1 : 0;
            if (a != b) return Integer.compare(a, b);
            String ta = s(x.get("checkinTime")), tb = s(y.get("checkinTime"));
            return tb.compareTo(ta);
        });
        return R.ok(rs);
    }

    // ------------------------------------------------------------------ 在检管理：所选组合项目 + 结算收费（正逆操作）

    private Map<String, Object> latestOrder(String visitNo) {
        List<Map<String, Object>> os = rows(
                "SELECT * FROM pe_exam_order WHERE pe_no=? ORDER BY register_time DESC, order_id DESC LIMIT 1", visitNo);
        return os.isEmpty() ? null : os.get(0);
    }

    private static String comboStatus(String v) {
        if ("1".equals(v)) return "1";
        if ("2".equals(v)) return "2";
        return "0";
    }

    private static String comboStatusName(String v) {
        return switch (comboStatus(v)) { case "1" -> "已检"; case "2" -> "弃检"; default -> "未检"; };
    }

    @Operation(summary = "在检管理：所选组合项目（含状态/原价/折扣价）")
    @GetMapping("/inspect-combos")
    public R<?> inspectCombos(@RequestParam(required = false, defaultValue = "") String visitNo) {
        String no = s(visitNo).trim();
        if (no.isEmpty()) return R.ok(List.of());
        List<Map<String, Object>> out = new ArrayList<>();
        Map<String, Object> order = latestOrder(no);
        if (order == null) return R.ok(safeRosterPackageCombos(no));
        long orderId = ((Number) order.get("order_id")).longValue();
        for (Map<String, Object> r : rows(
                "SELECT item_id, source_id, name_snapshot, dept_name_snapshot, origin_price, unit_price, discount, "
                        + "final_price, qty, exec_status, pay_status, discard_flag "
                        + "FROM pe_order_item WHERE order_id=? AND item_type='2' AND IFNULL(discard_flag,0)=0 "
                        + "ORDER BY sort_no, item_id", orderId)) {
            String st = comboStatus(s(r.get("exec_status")));
            out.add(map("itemId", r.get("item_id"), "comboCode", s(r.get("source_id")),
                    "comboName", s(r.get("name_snapshot")), "deptName", s(r.get("dept_name_snapshot")),
                    "status", st, "statusName", comboStatusName(st),
                    "originPrice", r.get("origin_price"), "unitPrice", r.get("unit_price"),
                    "discount", r.get("discount"), "finalPrice", r.get("final_price"),
                    "qty", r.get("qty"), "payStatus", s(r.get("pay_status"))));
        }
        // 已登记但订单内没有组合明细时，也按单位分配套餐回退展示，避免展开面板为空。
        if (out.isEmpty()) out.addAll(safeRosterPackageCombos(no));
        return R.ok(out);
    }

    private List<Map<String, Object>> safeRosterPackageCombos(String visitNo) {
        try {
            return rosterPackageCombos(visitNo);
        } catch (Exception e) {
            log.warn("[在检管理] 读取单位套餐组合项目失败：visitNo={}, {}", visitNo, e.getMessage());
            return List.of();
        }
    }

    /** 待登记人员没有订单时，按单位名单已分配套餐读取组合项目；返回字段与订单组合行一致。 */
    private List<Map<String, Object>> rosterPackageCombos(String visitNo) {
        List<Map<String, Object>> out = new ArrayList<>();
        String no = s(visitNo).trim();
        if (no.isEmpty()) return out;
        List<Map<String, Object>> roster = rows(
                "SELECT person_id, unit_package_id AS org_combo_id, unit_package_name AS combo_name FROM pe_person "
                        + "WHERE pe_no=? AND unit_package_id IS NOT NULL AND CAST(unit_package_id AS CHAR)<>'' "
                        + "ORDER BY create_time DESC, person_id DESC LIMIT 1", no);
        if (roster.isEmpty()) return out;
        String orgComboId = s(roster.get(0).get("org_combo_id"));
        String comboName = s(roster.get(0).get("combo_name")).trim();

        if (!orgComboId.isEmpty()) {
            for (Map<String, Object> r : rows(
                    "SELECT i.org_combo_item_id, i.ref_code, i.ref_name, i.price, i.discount, c.exec_dept_name "
                            + "FROM pe_org_combo_item i LEFT JOIN pe_combo c ON c.combo_code=i.ref_code "
                            + "WHERE i.org_combo_id=? AND i.item_type=1 "
                            + "ORDER BY i.sort, i.org_combo_item_id", orgComboId)) {
                out.add(packageComboRow(r.get("org_combo_item_id"), r.get("ref_code"), r.get("ref_name"),
                        r.get("exec_dept_name"), r.get("price"), r.get("discount"), 1));
            }
            if (!out.isEmpty()) return out;
            // 单位套餐明细为空时，兼容从基础套餐读取组合项目。
            for (Map<String, Object> r : rows(
                    "SELECT DISTINCT pc.combo_code AS ref_code, c.combo_name AS ref_name, c.exec_dept_name, "
                            + "pc.unit_price AS price, 1.00 AS discount, pc.qty AS qty "
                            + "FROM pe_org_combo oc "
                            + "JOIN pe_package_combo pc ON pc.package_code IN (oc.combo_code, oc.combo_id) "
                            + "JOIN pe_combo c ON c.combo_code=pc.combo_code "
                            + "WHERE oc.org_combo_id=? ORDER BY pc.sort_no, pc.combo_code", orgComboId)) {
                out.add(packageComboRow(null, r.get("ref_code"), r.get("ref_name"),
                        r.get("exec_dept_name"), r.get("price"), r.get("discount"), r.get("qty")));
            }
            if (!out.isEmpty()) return out;
        }

        // 历史名单可能只记录套餐名称，按名称再兜底一次。
        if (!comboName.isEmpty()) {
            for (Map<String, Object> r : rows(
                    "SELECT i.org_combo_item_id, i.ref_code, i.ref_name, i.price, i.discount, cb.exec_dept_name "
                            + "FROM pe_org_combo c JOIN pe_org_combo_item i ON i.org_combo_id=c.org_combo_id "
                            + "LEFT JOIN pe_combo cb ON cb.combo_code=i.ref_code "
                            + "WHERE (c.combo_name=? OR c.unit_package_code=?) AND i.item_type=1 "
                            + "ORDER BY i.sort, i.org_combo_item_id", comboName, comboName)) {
                out.add(packageComboRow(r.get("org_combo_item_id"), r.get("ref_code"), r.get("ref_name"),
                        r.get("exec_dept_name"), r.get("price"), r.get("discount"), 1));
            }
            if (!out.isEmpty()) return out;
            for (Map<String, Object> r : rows(
                    "SELECT pc.combo_code AS ref_code, c.combo_name AS ref_name, c.exec_dept_name, "
                            + "pc.unit_price AS price, 1.00 AS discount, pc.qty AS qty "
                            + "FROM pe_package_combo pc JOIN pe_combo c ON c.combo_code=pc.combo_code "
                            + "JOIN pe_package p ON p.package_code=pc.package_code "
                            + "WHERE p.package_name=? ORDER BY pc.sort_no, pc.combo_code", comboName)) {
                out.add(packageComboRow(null, r.get("ref_code"), r.get("ref_name"),
                        r.get("exec_dept_name"), r.get("price"), r.get("discount"), r.get("qty")));
            }
        }
        return out;
    }

    private Map<String, Object> packageComboRow(Object itemId, Object code, Object name, Object dept,
                                                Object price, Object discount, Object qty) {
        BigDecimal origin = bd(price);
        BigDecimal rate = bd(discount);
        if (rate.compareTo(BigDecimal.ZERO) <= 0) rate = BigDecimal.ONE;
        BigDecimal finalPrice = origin.multiply(rate).setScale(2, RoundingMode.HALF_UP);
        return map("itemId", itemId, "comboCode", s(code), "comboName", s(name), "deptName", s(dept),
                "status", "0", "statusName", "未检",
                "originPrice", origin, "unitPrice", origin, "discount", rate, "finalPrice", finalPrice,
                "qty", Math.max(1, i(qty, 1)), "payStatus", "0");
    }

    /** 结算收费行：以有效收费记录为准；无有效收费时返回一条待结算行。 */
    private List<Map<String, Object>> settlementRows(Map<String, Object> order) {
        long orderId = ((Number) order.get("order_id")).longValue();
        BigDecimal origin = bd(order.get("total_origin"));
        BigDecimal receivable = bd(order.get("total_receivable"));
        double rate = origin.compareTo(BigDecimal.ZERO) > 0
                ? receivable.multiply(BigDecimal.valueOf(100)).divide(origin, 2, RoundingMode.HALF_UP).doubleValue()
                : 100.0;
        List<Map<String, Object>> pays = rows(
                "SELECT pay_id, pay_type, amount, cashier, pay_time, reverse_flag FROM pe_payment "
                        + "WHERE order_id=? ORDER BY pay_id DESC", orderId);
        List<Map<String, Object>> out = new ArrayList<>();
        boolean hasActive = false;
        for (Map<String, Object> p : pays) {
            boolean reversed = i(p.get("reverse_flag"), 0) == 1;
            BigDecimal amount = bd(p.get("amount"));
            boolean paid = !reversed && (receivable.compareTo(BigDecimal.ZERO) <= 0 || amount.compareTo(receivable) >= 0);
            if (!reversed) hasActive = true;
            String payTime = p.get("pay_time") == null ? "" : s(p.get("pay_time"));
            String digits = payTime.replaceAll("[^0-9]", "");
            if (digits.length() > 8) digits = digits.substring(0, 8);
            long payId = ((Number) p.get("pay_id")).longValue();
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("paymentId", p.get("pay_id"));
            m.put("settlementNo", "JS" + digits + String.format("%04d", payId));
            m.put("receivable", receivable);
            m.put("received", amount);
            m.put("discountRate", rate);
            m.put("settleTime", payTime);
            m.put("paid", paid);
            m.put("payTime", paid ? payTime : "");
            m.put("reversed", reversed);
            m.put("payType", s(p.get("pay_type")));
            m.put("cashier", s(p.get("cashier")));
            m.put("statusName", reversed ? "已退费" : (paid ? "已付费" : "未付费"));
            out.add(m);
        }
        if (!hasActive) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("paymentId", null);
            m.put("settlementNo", "JS" + String.format("%08d", orderId));
            m.put("receivable", receivable);
            m.put("received", BigDecimal.ZERO);
            m.put("discountRate", rate);
            m.put("settleTime", "");
            m.put("paid", receivable.compareTo(BigDecimal.ZERO) <= 0);
            m.put("payTime", "");
            m.put("reversed", false);
            m.put("payType", "");
            m.put("cashier", "");
            m.put("statusName", receivable.compareTo(BigDecimal.ZERO) <= 0 ? "已付费" : "未付费");
            out.add(0, m);
        }
        return out;
    }

    @Operation(summary = "在检管理：结算收费列表")
    @GetMapping("/inspect-settlements")
    public R<?> inspectSettlements(@RequestParam(required = false, defaultValue = "") String visitNo) {
        String no = s(visitNo).trim();
        if (no.isEmpty()) return R.ok(List.of());
        Map<String, Object> order = latestOrder(no);
        if (order == null) return R.ok(List.of());
        return R.ok(settlementRows(order));
    }

    @Operation(summary = "在检管理：正操作-收费结算")
    @PostMapping("/inspect-settlement/pay")
    @Transactional(rollbackFor = Exception.class)
    public R<?> inspectSettlementPay(@RequestBody Map<String, Object> body) {
        String no = s(body.get("visitNo")).trim();
        if (no.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "缺少体检号");
        Map<String, Object> order = latestOrder(no);
        if (order == null) return R.fail(BizCode.PARAM_NOT_FOUND, "未找到体检号对应订单：" + no);
        long orderId = ((Number) order.get("order_id")).longValue();
        BigDecimal receivable = bd(order.get("total_receivable"));
        BigDecimal amount = body.get("amount") == null || s(body.get("amount")).isBlank() ? receivable : bd(body.get("amount"));
        if (amount.compareTo(BigDecimal.ZERO) < 0) return R.fail(BizCode.PARAM_ERROR, "实收金额不能为负数");
        String cashier = s(body.get("userName")).isEmpty() ? s(body.get("userId")) : s(body.get("userName"));
        if (cashier.isEmpty()) cashier = "admin";
        String payType = s(body.get("payType")).isEmpty() ? "1" : s(body.get("payType"));
        List<Map<String, Object>> active = rows(
                "SELECT pay_id, amount FROM pe_payment WHERE order_id=? AND IFNULL(reverse_flag,0)=0 ORDER BY pay_id DESC LIMIT 1", orderId);
        if (!active.isEmpty()) {
            long payId = ((Number) active.get(0).get("pay_id")).longValue();
            jdbc.update("UPDATE pe_payment SET amount=?, pay_type=?, cashier=?, pay_time=NOW(), reverse_flag=0 WHERE pay_id=?",
                    amount, payType, cashier, payId);
        } else {
            jdbc.update("INSERT INTO pe_payment (order_id, pay_type, amount, cashier, pay_time, reverse_flag) VALUES (?,?,?,?,NOW(),0)",
                    orderId, payType, amount, cashier);
        }
        BigDecimal paid = jdbc.queryForObject(
                "SELECT IFNULL(SUM(amount),0) FROM pe_payment WHERE order_id=? AND IFNULL(reverse_flag,0)=0", BigDecimal.class, orderId);
        jdbc.update("UPDATE pe_exam_order SET total_paid=? WHERE order_id=?", paid == null ? BigDecimal.ZERO : paid, orderId);
        return R.ok(map("paid", true, "settlements", settlementRows(latestOrder(no))));
    }

    @Operation(summary = "在检管理：逆操作-退费反结算")
    @PostMapping("/inspect-settlement/reverse")
    @Transactional(rollbackFor = Exception.class)
    public R<?> inspectSettlementReverse(@RequestBody Map<String, Object> body) {
        String no = s(body.get("visitNo")).trim();
        if (no.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "缺少体检号");
        Map<String, Object> order = latestOrder(no);
        if (order == null) return R.fail(BizCode.PARAM_NOT_FOUND, "未找到体检号对应订单：" + no);
        long orderId = ((Number) order.get("order_id")).longValue();
        int n = jdbc.update("UPDATE pe_payment SET reverse_flag=1 WHERE order_id=? AND IFNULL(reverse_flag,0)=0", orderId);
        if (n == 0) return R.fail(BizCode.BIZ_ERROR, "当前没有可退费的收费记录");
        jdbc.update("UPDATE pe_exam_order SET total_paid=0 WHERE order_id=?", orderId);
        return R.ok(map("reversed", n, "settlements", settlementRows(latestOrder(no))));
    }

    // ================================================================== 对话（语音）推荐：套餐候选 + 加项

    /** 对话语义 → 套餐名称/品类匹配片段（| 分隔，命中即加分，可叠加）。 */
    private static final String[][] PKG_INTENT = {
            {"商务", "优选|精英"}, {"白领", "优选|精英"}, {"办公室", "优选|精英"}, {"上班", "优选|精英"},
            {"高管", "贵宾|高端"}, {"领导", "贵宾|高端"}, {"老板", "贵宾|高端"}, {"全面", "高端|贵宾"},
            {"深度", "高端|贵宾"}, {"贵宾", "贵宾"}, {"高端", "高端"}, {"至尊", "至尊"},
            {"精英", "精英"}, {"优选", "优选"},
            {"夕阳红", "夕阳红"}, {"老年", "夕阳红"}, {"中老年", "夕阳红"}, {"退休", "夕阳红"},
            {"青少年", "青少年"}, {"学生", "青少年|入学"}, {"孩子", "青少年"}, {"儿童", "青少年"},
            {"婚育", "婚育"}, {"婚检", "婚育"}, {"结婚", "婚育"}, {"备孕", "婚育"}, {"孕前", "婚育"},
            {"女性专项", "女性专项"}, {"妇科", "妇科|女性"},
            {"糖尿病", "糖尿病"}, {"血糖高", "糖尿病"}, {"心血管", "心血管"}, {"心脏", "心血管"},
            {"高血压", "高血压"}, {"血压高", "高血压"}, {"肝病", "肝病"}, {"脂肪肝", "肝病"},
            {"肥胖", "肥胖"}, {"减肥", "肥胖"}, {"肺癌", "肺癌"}, {"宫颈", "宫颈"},
            {"肠癌", "直结肠癌"}, {"胃癌", "胃癌"},
            {"高知", "高知"}, {"普干", "普干"},
            {"入职", "入职"}, {"新员工", "入职"}, {"招工", "入职"}, {"上岗", "入职"}, {"用工", "入职"},
            {"公务员", "公务员"}, {"家政", "家政"}, {"入户", "入户"},
            {"医师", "执业医师"}, {"护士", "执业护士"}, {"教师", "教师资格"}, {"药品", "药品从业"}, {"入学", "入学"},
            {"基础", "入职|优选"}, {"常规", "优选|入职"}
    };

    /** 对话语义 → 组合项目名称匹配片段。 */
    private static final String[][] ITEM_INTENT = {
            {"血常规", "血常规"}, {"尿常规", "尿常规"}, {"肝功", "肝功能"}, {"肾功", "肾功能"},
            {"血脂", "血脂"}, {"血糖", "血糖"}, {"心电图", "心电图"}, {"胸片", "胸"},
            {"彩超", "彩超"}, {"B超", "彩超"}, {"甲状腺", "甲状腺彩超"}, {"颈动脉", "颈部血管彩超"},
            {"听力", "听力"}, {"肺功能", "肺功能"}, {"视力", "视力"}, {"眼科", "眼科"},
            {"耳鼻喉", "耳鼻咽喉"}, {"幽门", "幽门"}, {"骨密度", "骨密度"},
            {"肿瘤标志物", "肿瘤"}, {"TCT", "TCT"}, {"HPV", "HPV"}, {"甲功", "甲状腺功能"},
            {"同型半胱氨酸", "同型半胱氨酸"}, {"凝血", "凝血"}, {"乙肝", "乙肝"}, {"心肌酶", "心肌酶"}
    };

    private static final Pattern LEVEL_PAT = Pattern.compile("([ABCＡＢＣ])\\s*(?:套餐|套|型)");

    @Operation(summary = "套餐品类（真实套餐库分类与数量）")
    @GetMapping("/package/categories")
    public R<?> packageCategories() {
        List<Map<String, Object>> rs = rows("SELECT IFNULL(exam_category_name,'其他') AS cat, COUNT(*) AS c "
                + "FROM pe_package WHERE status_flag=1 GROUP BY IFNULL(exam_category_name,'其他') ORDER BY c DESC");
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rs) out.add(map("category", s(r.get("cat")), "count", i(r.get("c"), 0)));
        return R.ok(out);
    }

    /**
     * 对话（语音）推荐：从一段现场交谈文本里识别「想做什么体检 + 想加什么项目」，
     * 输出可直接带入项目表的套餐候选（含置信度与依据）与加项清单。
     *
     * <p>入参：{@code text} 对话原文，{@code sexFlag} 1男/2女，{@code age} 年龄，{@code physicalTypeFlag} 体检类别（可选）。
     * 出参：{@code packages[]}（packageId/packageCode/packageName/price/category/comboCount/confidence/basis/source）、
     * {@code items[]}（comboId/comboCode/comboName/deptId/deptName/price/confidence/basis/inPackage/addChannel）、{@code summary}。</p>
     */
    @Operation(summary = "对话（语音）推荐套餐候选与加项")
    @PostMapping("/voice/recommend")
    public R<?> voiceRecommend(@RequestBody Map<String, Object> body) {
        String text = s(body.get("text")).trim();
        if (text.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "缺少对话文本");
        String sex = s(body.get("sexFlag"));
        int age = i(body.get("age"), 0);

        Map<String, Integer> pkgHits = new LinkedHashMap<>();
        List<String> matched = new ArrayList<>();
        for (String[] it : PKG_INTENT) {
            if (!text.contains(it[0])) continue;
            if (!matched.contains(it[0])) matched.add(it[0]);
            for (String p : it[1].split("\\|")) pkgHits.merge(p, 12, Integer::sum);
        }
        String level = "";
        Matcher lm = LEVEL_PAT.matcher(text);
        if (lm.find()) level = lm.group(1).replace('Ａ', 'A').replace('Ｂ', 'B').replace('Ｃ', 'C');

        StringBuilder cond = new StringBuilder();
        List<Object> args = new ArrayList<>();
        for (String p : pkgHits.keySet()) {
            if (cond.length() > 0) cond.append(" OR ");
            cond.append("package_name LIKE ? OR IFNULL(exam_category_name,'') LIKE ?");
            args.add("%" + p + "%");
            args.add("%" + p + "%");
        }
        String baseCols = "SELECT id, package_code, package_name, package_price, exam_category_name, package_type, "
                + "sex_flag, min_age, max_age, "
                + "(SELECT COUNT(*) FROM pe_package_combo pc WHERE pc.package_code=p.package_code) AS combo_count "
                + "FROM pe_package p WHERE status_flag=1 AND ";
        List<Map<String, Object>> cand = cond.length() == 0
                ? rows(baseCols + "1=1 ORDER BY sort_no, id LIMIT 60")
                : rows(baseCols + "(" + cond + ") ORDER BY package_price DESC LIMIT 60", args.toArray());
        if (cand.isEmpty()) cand = rows(baseCols + "1=1 ORDER BY sort_no, id LIMIT 60");

        List<Map<String, Object>> scored = new ArrayList<>();
        for (Map<String, Object> r : cand) {
            String name = s(r.get("package_name"));
            String cat = s(r.get("exam_category_name"));
            int score = 0;
            List<String> why = new ArrayList<>();
            for (Map.Entry<String, Integer> e : pkgHits.entrySet()) {
                if (name.contains(e.getKey())) {
                    score += e.getValue();
                    if (!why.contains(e.getKey())) why.add(e.getKey());
                } else if (cat.contains(e.getKey())) {
                    score += e.getValue() - 4;
                    if (!why.contains(e.getKey())) why.add(e.getKey());
                }
            }
            if (!level.isEmpty()) {
                if (name.contains(level)) { score += 8; why.add("等级 " + level); } else score -= 5;
            }
            String nSex = s(r.get("sex_flag"));
            if ("1".equals(sex) && name.contains("女")) score -= 8;
            if ("2".equals(sex) && name.contains("男")) score -= 8;
            if (!nSex.isEmpty() && !"0".equals(nSex) && !sex.isEmpty()) {
                if (nSex.equals(sex)) { score += 4; if (!why.contains("性别适配")) why.add("性别适配"); }
                else score -= 10;
            }
            int minA = i(r.get("min_age"), 0), maxA = i(r.get("max_age"), 0);
            if (age > 0 && maxA > 0 && age > maxA) score -= 6;
            if (age > 0 && minA > 0 && age < minA) score -= 6;
            if (age > 0 && minA > 0 && maxA > 0 && age >= minA && age <= maxA) {
                score += 3;
                if (!why.contains("年龄适配")) why.add("年龄适配");
            }
            if (age >= 60 && name.contains("夕阳红")) score += 6;
            if (age > 0 && age <= 18 && name.contains("青少年")) score += 6;
            scored.add(map("packageId", r.get("id"), "packageCode", s(r.get("package_code")),
                    "packageName", name, "price", bd(r.get("package_price")),
                    "category", cat, "comboCount", i(r.get("combo_count"), 0),
                    "score", score, "basis", why.isEmpty() ? "套餐库常规推荐" : String.join("、", why)));
        }
        scored.sort((a, b) -> {
            int c = Integer.compare((Integer) b.get("score"), (Integer) a.get("score"));
            if (c != 0) return c;
            return bd(a.get("price")).compareTo(bd(b.get("price")));
        });
        List<Map<String, Object>> packages = new ArrayList<>();
        int rank = 0;
        for (Map<String, Object> m : scored) {
            if (packages.size() >= 6) break;
            int score = (Integer) m.get("score");
            int conf = Math.max(60, Math.min(96, 58 + score + (rank == 0 ? 8 : 0) - rank));
            m.put("confidence", score > 0 ? conf : Math.min(conf, 66));
            m.put("source", score > 0 ? "VOICE" : "RECOMMEND");
            m.remove("score");
            packages.add(m);
            rank++;
        }

        List<Map<String, Object>> items = new ArrayList<>();
        for (String[] it : ITEM_INTENT) {
            if (!text.contains(it[0])) continue;
            boolean dup = false;
            for (Map<String, Object> ex : items) if (s(ex.get("basis")).contains("「" + it[0] + "」")) dup = true;
            if (dup) continue;
            List<Map<String, Object>> cs = rows("SELECT id, combo_code, combo_name, combo_price, exec_dept_id, exec_dept_name "
                    + "FROM pe_combo WHERE status_flag=1 AND combo_name LIKE ? ORDER BY LENGTH(combo_name), id LIMIT 1", "%" + it[1] + "%");
            if (cs.isEmpty()) continue;
            Map<String, Object> c = cs.get(0);
            items.add(map("comboId", s(c.get("id")), "comboCode", s(c.get("combo_code")),
                    "comboName", s(c.get("combo_name")), "deptId", s(c.get("exec_dept_id")),
                    "deptName", s(c.get("exec_dept_name")), "price", bd(c.get("combo_price")),
                    "confidence", 88, "basis", "对话提到「" + it[0] + "」", "inPackage", false, "addChannel", "VOICE"));
        }
        if (!packages.isEmpty()) {
            String topCode = s(packages.get(0).get("packageCode"));
            Set<String> pkgCombos = new HashSet<>();
            for (Map<String, Object> r : rows("SELECT c.combo_code, c.combo_name FROM pe_package_combo pc "
                    + "LEFT JOIN pe_combo c ON c.combo_code=pc.combo_code WHERE pc.package_code=?", topCode)) {
                pkgCombos.add(s(r.get("combo_code")));
                pkgCombos.add(s(r.get("combo_name")));
            }
            for (Map<String, Object> it : items) {
                boolean in = pkgCombos.contains(s(it.get("comboCode"))) || pkgCombos.contains(s(it.get("comboName")));
                it.put("inPackage", in);
                if (in) it.put("basis", s(it.get("basis")) + "·套餐已含");
            }
        }
        long extra = items.stream().filter(x -> !Boolean.TRUE.equals(x.get("inPackage"))).count();
        return R.ok(map("transcript", text, "packages", packages, "items", items,
                "summary", map("pkgCount", packages.size(), "itemCount", items.size(), "extraCount", extra,
                        "matchedWords", matched)));
    }
}
