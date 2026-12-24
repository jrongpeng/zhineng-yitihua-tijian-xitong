package com.hms.admin.controller;

import com.hms.common.core.BizCode;
import com.hms.common.core.R;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.PostConstruct;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.sql.Statement;
import java.util.*;
import java.util.stream.Collectors;

/**
 * 单位登记（受检单位主数据）v1.0。
 *
 * <p>接口对齐《单位登记页面前端生成提示词》第六章 /api/medicare/organizationArchives/*
 * 占位路径，统一挂现有 /admin/v2/unit。字段口径严格按「单位档案」24 项，
 * 不暴露联系人 / 电话 / 备注 / 启停用 / 排序号等字典外字段。</p>
 *
 * <p>安全：表名、列名、排序字段全部来自本类白名单；所有用户输入用 ? 占位符绑定。</p>
 *
 * @author hms
 */
@RestController
@RequestMapping("/admin/v2/unit")
@Tag(name = "单位登记", description = "受检单位主数据：分页/详情/保存/隐藏/删除保护/选择单位/字典")
public class UnitRegisterController {

    private static final Logger log = LoggerFactory.getLogger(UnitRegisterController.class);

    private final JdbcTemplate jdbc;

    public UnitRegisterController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 启动时幂等建表、灌字典与演示单位，并给 pe_person 补单位回写列。 */
    @PostConstruct
    public void bootstrap() {
        try {
            ClassPathResource res = new ClassPathResource("unit-register-upgrade.sql");
            String text = new String(res.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            List<String> statements = Arrays.stream(text.split(";"))
                    .map(x -> x.replaceAll("(?m)^\\s*--.*$", "").trim())
                    .filter(x -> !x.isEmpty()).collect(Collectors.toList());
            int ok = 0;
            for (String stmt : statements) {
                try { jdbc.execute(stmt); ok++; }
                catch (Exception e) { log.warn("[UNIT-DDL] 跳过: {}", e.getMessage()); }
            }
            log.info("[UNIT-DDL] 单位档案表就绪，执行 {}/{} 条语句", ok, statements.size());
        } catch (Exception e) {
            log.warn("[UNIT-DDL] 自举失败（可手动执行 sql/unit-register-upgrade.sql）: {}", e.getMessage());
        }
    }

    /** 24 业务字段 -> 数据库列（界面字段与字典一一对应）。 */
    private static final LinkedHashMap<String, String> COLS = new LinkedHashMap<>();
    /** 允许作为查询条件的字段 -> 数据库列。 */
    private static final Map<String, String> FILTERS = new HashMap<>();
    /** 合法字典键。 */
    private static final Set<String> DICT_KEYS = Set.of(
            "organizationType", "area", "industryCategory", "economicType", "enterpriseScale");

    static {
        COLS.put("organizationArchivesId", "organization_archives_id");
        COLS.put("organizationCode", "organization_code");
        COLS.put("creditCode", "credit_code");
        COLS.put("organizationType", "organization_type");
        COLS.put("organizationTypeName", "organization_type_name");
        COLS.put("name", "name");
        COLS.put("area", "area");
        COLS.put("areaCode", "area_code");
        COLS.put("alphabet", "alphabet");
        COLS.put("organizationStructureCode", "organization_structure_code");
        COLS.put("industryCategory", "industry_category");
        COLS.put("industryCategoryId", "industry_category_id");
        COLS.put("economicType", "economic_type");
        COLS.put("economicTypeId", "economic_type_id");
        COLS.put("enterpriseScale", "enterprise_scale");
        COLS.put("enterpriseScaleId", "enterprise_scale_id");
        COLS.put("address", "address");
        COLS.put("postCode", "post_code");
        COLS.put("email", "email");
        COLS.put("fax", "fax");
        COLS.put("legalPerson", "legal_person");
        COLS.put("legalPersonCertificateNo", "legal_person_certificate_no");
        COLS.put("hideFlag", "hide_flag");
        COLS.put("hideFlagName", "hide_flag_name");

        FILTERS.put("name", "name");
        FILTERS.put("organizationCode", "organization_code");
        FILTERS.put("creditCode", "credit_code");
        FILTERS.put("organizationType", "organization_type");
        FILTERS.put("areaCode", "area_code");
        FILTERS.put("hideFlag", "hide_flag");
        FILTERS.put("industryCategoryId", "industry_category_id");
    }

    // ------------------------------------------------------------------ 一、字典与分页

    @Operation(summary = "单位登记字典（organizationType/area/industryCategory/economicType/enterpriseScale）")
    @GetMapping("/dict/{key}")
    public R<?> dict(@PathVariable String key) {
        if (!DICT_KEYS.contains(key)) return R.fail(BizCode.PARAM_ERROR, "未知字典：" + key);
        return R.ok(rows("SELECT dict_code AS dictCode, dict_name AS dictName, dict_id AS dictId, "
                + "area_code AS areaCode, sort_no AS sortNo FROM sys_unit_dict WHERE dict_key=? ORDER BY sort_no", key));
    }

    @Operation(summary = "一次取全部字典（前端 sessionStorage 缓存 30 分钟）")
    @GetMapping("/dict-all")
    public R<?> dictAll() {
        Map<String, Object> all = new LinkedHashMap<>();
        for (String k : DICT_KEYS) {
            all.put(k, rows("SELECT dict_code AS dictCode, dict_name AS dictName, dict_id AS dictId, "
                    + "area_code AS areaCode, sort_no AS sortNo FROM sys_unit_dict WHERE dict_key=? ORDER BY sort_no", k));
        }
        return R.ok(all);
    }

    @Operation(summary = "单位档案分页查询")
    @GetMapping("/page")
    public R<?> page(@RequestParam(required = false, defaultValue = "1") int current,
                     @RequestParam(required = false, defaultValue = "20") int size,
                     @RequestParam Map<String, String> allParams) {
        StringBuilder where = new StringBuilder(" WHERE 1=1 ");
        List<Object> args = new ArrayList<>();
        for (Map.Entry<String, String> col : FILTERS.entrySet()) {
            String v = trim(s(allParams.get(col.getKey())));
            if (v.isEmpty()) continue;
            if ("name".equals(col.getKey()) || "organizationCode".equals(col.getKey())
                    || "creditCode".equals(col.getKey())) {
                where.append(" AND ").append(col.getValue()).append(" LIKE ?");
                args.add("%" + v + "%");
            } else if ("areaCode".equals(col.getKey())) {
                where.append(" AND (area_code=? OR area LIKE ?)");
                args.add(v); args.add("%" + v + "%");
            } else {
                where.append(" AND ").append(col.getValue()).append("=?");
                args.add(v);
            }
        }
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM organization_archives" + where, Long.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(Math.max(0, (current - 1) * size));
        pageArgs.add(Math.min(100, Math.max(1, size)));
        List<Map<String, Object>> records = jdbc.queryForList(
                "SELECT organization_archives_id AS organizationArchivesId, organization_code AS organizationCode, "
                        + "credit_code AS creditCode, organization_type AS organizationType, "
                        + "organization_type_name AS organizationTypeName, name, area, area_code AS areaCode, "
                        + "alphabet, organization_structure_code AS organizationStructureCode, "
                        + "industry_category AS industryCategory, industry_category_id AS industryCategoryId, "
                        + "economic_type AS economicType, economic_type_id AS economicTypeId, "
                        + "enterprise_scale AS enterpriseScale, enterprise_scale_id AS enterpriseScaleId, "
                        + "address, post_code AS postCode, email, fax, legal_person AS legalPerson, "
                        + "legal_person_certificate_no AS legalPersonCertificateNo, "
                        + "hide_flag AS hideFlag, hide_flag_name AS hideFlagName "
                        + "FROM organization_archives" + where
                        + " ORDER BY organization_archives_id DESC LIMIT ?,?", pageArgs.toArray());
        return R.ok(map("records", records, "total", total == null ? 0 : total, "current", current, "size", size));
    }

    @Operation(summary = "单位档案详情")
    @GetMapping("/{id}")
    public R<?> detail(@PathVariable String id) {
        List<Map<String, Object>> rs = rows("SELECT organization_archives_id AS organizationArchivesId, "
                + "organization_code AS organizationCode, credit_code AS creditCode, "
                + "organization_type AS organizationType, organization_type_name AS organizationTypeName, "
                + "name, area, area_code AS areaCode, alphabet, "
                + "organization_structure_code AS organizationStructureCode, "
                + "industry_category AS industryCategory, industry_category_id AS industryCategoryId, "
                + "economic_type AS economicType, economic_type_id AS economicTypeId, "
                + "enterprise_scale AS enterpriseScale, enterprise_scale_id AS enterpriseScaleId, "
                + "address, post_code AS postCode, email, fax, legal_person AS legalPerson, "
                + "legal_person_certificate_no AS legalPersonCertificateNo, "
                + "hide_flag AS hideFlag, hide_flag_name AS hideFlagName "
                + "FROM organization_archives WHERE organization_archives_id=?", id);
        if (rs.isEmpty()) return R.fail(BizCode.PARAM_NOT_FOUND, "单位不存在");
        return R.ok(rs.get(0));
    }

    // ------------------------------------------------------------------ 二、保存（新增 / 修改）

    @Operation(summary = "新增单位（编码由后端生成 DW + 6 位）")
    @PostMapping
    @Transactional(rollbackFor = Exception.class)
    public R<?> create(@RequestBody Map<String, Object> body) { return save(body, false); }

    @Operation(summary = "修改单位（必须携带 organizationArchivesId）")
    @PutMapping
    @Transactional(rollbackFor = Exception.class)
    public R<?> update(@RequestBody Map<String, Object> body) { return save(body, true); }

    private R<?> save(Map<String, Object> body, boolean update) {
        String id = trim(s(body.get("organizationArchivesId")));
        if (update && id.isEmpty()) return fieldError("organizationArchivesId", "缺少单位档案ID，无法修改");

        // 校验按字段顺序执行，保证提交失败可定位到首个错误字段
        R<?> bad = validate(body);
        if (bad != null) return bad;

        String name = trim(s(body.get("name")));
        String credit = s(body.get("creditCode")).toUpperCase(Locale.ROOT).trim();
        String duplicate = duplicate(name, credit, id);
        if (duplicate != null) return fieldError(duplicate,
                "name".equals(duplicate) ? "单位名称已存在" : "统一社会信用代码已存在");

        String code;
        if (update) {
            List<Map<String, Object>> old = rows("SELECT organization_code FROM organization_archives WHERE organization_archives_id=?", id);
            if (old.isEmpty()) return R.fail(BizCode.PARAM_NOT_FOUND, "单位不存在");
            code = s(old.get(0).get("organization_code"));
        } else {
            code = genCode();
        }

        String[] fields = COLS.keySet().stream().filter(k -> !"organizationArchivesId".equals(k)
                && !"organizationCode".equals(k)).toArray(String[]::new);
        List<Object> args = new ArrayList<>();
        if (update) {
            StringBuilder sql = new StringBuilder("UPDATE organization_archives SET ");
            for (int j = 0; j < fields.length; j++) {
                if (j > 0) sql.append(",");
                sql.append(COLS.get(fields[j])).append("=?");
                args.add(value(body, fields[j]));
            }
            sql.append(" WHERE organization_archives_id=?");
            args.add(id);
            jdbc.update(sql.toString(), args.toArray());
        } else {
            String cols = Arrays.stream(fields).map(COLS::get).collect(Collectors.joining(","));
            String ph = String.join(",", Collections.nCopies(fields.length + 1, "?"));
            args.add(code);
            for (String key : fields) args.add(value(body, key));
            jdbc.update("INSERT INTO organization_archives (organization_code," + cols + ") VALUES (" + ph + ")",
                    args.toArray());
        }
        Map<String, Object> out = map("organizationCode", code, "name", name);
        if (update) out.put("organizationArchivesId", id);
        return R.ok(out);
    }

    /** 字段校验：返回带 fieldErrors 的失败响应，全部通过返回 null。 */
    private R<?> validate(Map<String, Object> b) {
        String name = trim(s(b.get("name")));
        if (name.isEmpty()) return fieldError("name", "单位名称不能为空");
        if (name.length() > 100) return fieldError("name", "单位名称不能超过 100 字");
        String oType = trim(s(b.get("organizationType")));
        if (oType.isEmpty()) return fieldError("organizationType", "单位类型必填");
        if (!dictExists("organizationType", oType)) return fieldError("organizationType", "单位类型不在值域内");
        String area = trim(s(b.get("area")));
        if (area.isEmpty()) return fieldError("area", "地区必填");
        String areaCode = trim(s(b.get("areaCode")));
        if (areaCode.isEmpty() || !areaCode.matches("\\d{6}")) return fieldError("areaCode", "请先选择有效地区（6 位行政区划码）");

        String credit = s(b.get("creditCode")).toUpperCase(Locale.ROOT).trim();
        if (!credit.isEmpty() && !credit.matches("[0-9A-Z]{18}")) return fieldError("creditCode", "统一社会信用代码须为 18 位大写字母或数字");
        String alphabet = s(b.get("alphabet")).toUpperCase(Locale.ROOT).trim();
        if (alphabet.length() > 10) return fieldError("alphabet", "字母索引不能超过 10 位");
        String structCode = trim(s(b.get("organizationStructureCode")));
        if (structCode.length() > 30) return fieldError("organizationStructureCode", "隶属结构编码不能超过 30 位");

        String[] pairs = {"industryCategory", "industryCategoryId", "economicType", "economicTypeId",
                "enterpriseScale", "enterpriseScaleId"};
        for (int k = 0; k < pairs.length; k += 2) {
            String nm = trim(s(b.get(pairs[k])));
            String dictId = trim(s(b.get(pairs[k + 1])));
            if (!nm.isEmpty() && dictId.isEmpty()) return fieldError(pairs[k + 1], "请通过下拉选择" + pairs[k] + "，勿手工填写");
            if (!dictId.isEmpty() && nm.isEmpty()) return fieldError(pairs[k], pairs[k] + "名称缺失，请重新选择");
        }

        String address = s(b.get("address"));
        if (address.length() > 200) return fieldError("address", "地址不能超过 200 字");
        String post = trim(s(b.get("postCode")));
        if (!post.isEmpty() && !post.matches("\\d{6}")) return fieldError("postCode", "邮编须为 6 位数字");
        String email = trim(s(b.get("email")));
        if (!email.isEmpty() && (!email.matches("^[^\\s@]+@[^\\s@]+\\.[^\\s@]{2,}$") || email.length() > 60))
            return fieldError("email", "邮箱格式不正确或超过 60 字");
        String fax = trim(s(b.get("fax")));
        if (!fax.isEmpty() && !fax.matches("[\\d\\-+() ]{6,30}")) return fieldError("fax", "传真格式不正确");
        if (s(b.get("legalPerson")).length() > 30) return fieldError("legalPerson", "法人不能超过 30 字");
        String cert = s(b.get("legalPersonCertificateNo")).toUpperCase(Locale.ROOT).trim();
        if (!cert.isEmpty() && !cert.matches("(\\d{15}|\\d{17}[\\dX])"))
            return fieldError("legalPersonCertificateNo", "法人证件号须为 15 位或 18 位");
        return null;
    }

    /** 名字唯一 + creditCode 有值时唯一；返回冲突字段名，无冲突返回 null。 */
    private String duplicate(String name, String credit, String excludeId) {
        List<Map<String, Object>> rs = rows("SELECT organization_archives_id AS id FROM organization_archives WHERE name=?", name);
        if (!rs.isEmpty() && !sameId(rs, excludeId)) return "name";
        if (!credit.isEmpty()) {
            rs = rows("SELECT organization_archives_id AS id FROM organization_archives WHERE credit_code=?", credit);
            if (!rs.isEmpty() && !sameId(rs, excludeId)) return "creditCode";
        }
        return null;
    }

    private static boolean sameId(List<Map<String, Object>> rs, String excludeId) {
        return !excludeId.isEmpty() && rs.stream().anyMatch(r -> excludeId.equals(s(r.get("id"))));
    }

    private boolean dictExists(String key, String code) {
        Long n = jdbc.queryForObject("SELECT COUNT(*) FROM sys_unit_dict WHERE dict_key=? AND dict_code=?", Long.class, key, code);
        return n != null && n > 0;
    }

    private static Object value(Map<String, Object> b, String key) {
        Object v = b.get(key);
        if ("creditCode".equals(key) || "alphabet".equals(key) || "legalPersonCertificateNo".equals(key)) {
            String x = s(v).toUpperCase(Locale.ROOT).trim();
            return x.isEmpty() ? null : x;
        }
        if ("hideFlag".equals(key)) return i(v, 0);
        if ("organizationType".equals(key)) return i(v, 0);
        String x = s(v).trim();
        return x.isEmpty() ? null : x;
    }

    // ------------------------------------------------------------------ 三、删除保护 / 批量隐藏 / 选择单位

    @Operation(summary = "删除单位（被登记引用返回 409，引导改为隐藏）")
    @DeleteMapping("/{id}")
    public R<?> delete(@PathVariable String id, HttpServletResponse response) {
        List<Map<String, Object>> unit = rows("SELECT name FROM organization_archives WHERE organization_archives_id=?", id);
        if (unit.isEmpty()) return R.fail(BizCode.PARAM_NOT_FOUND, "单位不存在");
        String name = s(unit.get(0).get("name"));
        Long ref = jdbc.queryForObject("SELECT COUNT(*) FROM pe_person WHERE unit_id=? OR work_unit=?",
                Long.class, id, name);
        if (ref != null && ref > 0) {
            response.setStatus(409);
            return R.fail("40900", "单位「" + name + "」已被 " + ref + " 条体检登记引用，不能删除，请改为隐藏");
        }
        jdbc.update("DELETE FROM organization_archives WHERE organization_archives_id=?", id);
        return R.ok(map("deleted", 1));
    }

    @Operation(summary = "批量隐藏 / 取消隐藏（同步 hideFlagName）")
    @PutMapping("/hide")
    @Transactional(rollbackFor = Exception.class)
    public R<?> hide(@RequestBody Map<String, Object> body) {
        @SuppressWarnings("unchecked")
        List<Object> ids = body.get("ids") instanceof List ? (List<Object>) body.get("ids") : new ArrayList<>();
        if (ids.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "请先勾选单位");
        int flag = i(body.get("hideFlag"), 0) == 1 ? 1 : 0;
        String flagName = flag == 1 ? "是" : "否";
        String ph = String.join(",", Collections.nCopies(ids.size(), "?"));
        List<Object> args = new ArrayList<>();
        args.add(flag); args.add(flagName); args.addAll(ids);
        int n = jdbc.update("UPDATE organization_archives SET hide_flag=?, hide_flag_name=? "
                + "WHERE organization_archives_id IN (" + ph + ")", args.toArray());
        return R.ok(map("updated", n, "hideFlag", flag, "hideFlagName", flagName));
    }

    @Operation(summary = "选择单位（供现场登记，默认仅 hideFlag=0）")
    @GetMapping("/options")
    public R<?> options(@RequestParam(required = false, defaultValue = "") String keyword,
                        @RequestParam(required = false, defaultValue = "false") boolean includeHidden) {
        String kw = trim(keyword);
        StringBuilder sql = new StringBuilder("SELECT organization_archives_id AS organizationArchivesId, "
                + "organization_code AS organizationCode, name, alphabet, area, "
                + "organization_type_name AS organizationTypeName, hide_flag AS hideFlag, "
                + "hide_flag_name AS hideFlagName FROM organization_archives WHERE 1=1 ");
        List<Object> args = new ArrayList<>();
        if (!includeHidden) sql.append(" AND hide_flag=0 ");
        if (!kw.isEmpty()) {
            sql.append(" AND (name LIKE ? OR organization_code LIKE ? OR UPPER(IFNULL(alphabet,'')) LIKE ?) ");
            String like = "%" + kw.toUpperCase(Locale.ROOT) + "%";
            args.add(like); args.add(like); args.add(like);
        }
        sql.append(" ORDER BY hide_flag, organization_archives_id DESC LIMIT 100");
        return R.ok(rows(sql.toString(), args.toArray()));
    }

    // ------------------------------------------------------------------ 四、工具

    /** 生成 DW + 6 位编码，复用全局 sys_code_seq，保证与其它前缀号段不重复。 */
    private synchronized String genCode() {
        for (int attempt = 0; attempt < 100; attempt++) {
            long n;
            try {
                KeyHolder kh = new GeneratedKeyHolder();
                jdbc.update(con -> con.prepareStatement("INSERT INTO sys_code_seq (created_at) VALUES (NOW())",
                        Statement.RETURN_GENERATED_KEYS), kh);
                Number key = kh.getKey();
                n = key == null ? System.currentTimeMillis() : key.longValue();
            } catch (Exception e) {
                n = System.nanoTime();
            }
            String code = "DW" + String.format("%06d", Math.floorMod(n, 1_000_000L));
            Long c = jdbc.queryForObject("SELECT COUNT(*) FROM organization_archives WHERE organization_code=?", Long.class, code);
            if (c == null || c == 0) return code;
        }
        throw new IllegalStateException("单位编码生成失败");
    }

    private R<Map<String, Object>> fieldError(String field, String message) {
        R<Map<String, Object>> r = R.fail(BizCode.PARAM_ERROR, message);
        r.setData(map("field", field, "fieldErrors", map(field, message)));
        return r;
    }

    private static String s(Object v) { return v == null ? "" : String.valueOf(v); }
    private static String trim(String v) { return v == null ? "" : v.trim(); }
    private static int i(Object v, int d) {
        try { return Integer.parseInt(s(v).trim()); } catch (Exception e) { return d; }
    }
    private static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int k = 0; k + 1 < kv.length; k += 2) m.put(s(kv[k]), kv[k + 1]);
        return m;
    }
    private List<Map<String, Object>> rows(String sql, Object... args) { return jdbc.queryForList(sql, args); }
}
