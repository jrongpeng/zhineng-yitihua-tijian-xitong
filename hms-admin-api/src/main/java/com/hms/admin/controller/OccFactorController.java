package com.hms.admin.controller;

import cn.hutool.extra.pinyin.PinyinUtil;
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

import java.nio.charset.StandardCharsets;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.*;
import java.util.stream.Collectors;

/**
 * 职业病危害因素配置（GBZ 188—2025）。
 *
 * <p>主数据 → 职业病危害因素配置：危害因素（97 项，第 5~9 章）为左侧主列表，
 * 右侧按「基本信息 / 体检项目配置（上岗前、在岗期间、离岗时、应急）/ 目标疾病 / 名称对照」维护，
 * 关联对象是现有「主数据·组合项目」里的组合项目（pe_combo）。</p>
 *
 * <p>启动时执行 classpath:occ-upgrade.sql 建表、classpath:occ-seed.sql 导入 GBZ188 种子（幂等）。</p>
 */
@RestController
@RequestMapping("/admin/v2/occ")
@Tag(name = "职业病危害因素配置", description = "GBZ188 危害因素与组合项目关联配置")
public class OccFactorController {

    private static final Logger log = LoggerFactory.getLogger(OccFactorController.class);

    private static final List<String> CATS = List.of("上岗前", "在岗期间", "离岗时", "应急");
    private static final List<String> SCOPES = List.of("化学因素类", "粉尘类", "物理因素类", "生物因素类", "特殊作业类");

    private final JdbcTemplate jdbc;

    public OccFactorController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @PostConstruct
    public void init() {
        ensureSchema();
        seedData();
        backfillPinyin();
    }

    /** 种子未带拼音码，启动时补齐（名称检索用拼音简码命中）。 */
    private void backfillPinyin() {
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT id, factor_name FROM pe_occ_factor WHERE IFNULL(pinyin_code,'')=''");
            for (Map<String, Object> r : rows) {
                jdbc.update("UPDATE pe_occ_factor SET pinyin_code=? WHERE id=?",
                        pinyinInitials(str(r.get("factor_name"))), r.get("id"));
            }
            if (!rows.isEmpty()) log.info("[OCC-SEED] 补齐拼音简码 {} 条", rows.size());
        } catch (Exception e) {
            log.debug("[OCC-SEED] 拼音补齐跳过: {}", e.getMessage());
        }
    }

    // ==================== 自举 ====================

    private void ensureSchema() {
        try {
            int ok = runSqlFile("occ-upgrade.sql");
            log.info("[OCC-DDL] 职业病危害因素表就绪，执行 {} 条语句", ok);
        } catch (Exception e) {
            log.warn("[OCC-DDL] 自举失败（可手动执行 sql/occ-upgrade.sql）: {}", e.getMessage());
        }
    }

    private void seedData() {
        try {
            Long n = jdbc.queryForObject("SELECT COUNT(*) FROM pe_occ_factor", Long.class);
            if (n != null && n > 50) {
                log.info("[OCC-SEED] 危害因素已存在 {} 条，跳过种子导入", n);
                return;
            }
        } catch (Exception e) {
            return;
        }
        try {
            int ok = runSqlFile("occ-seed.sql");
            Long n1 = jdbc.queryForObject("SELECT COUNT(*) FROM pe_occ_factor", Long.class);
            Long n2 = jdbc.queryForObject("SELECT COUNT(*) FROM pe_occ_factor_combo", Long.class);
            log.info("[OCC-SEED] GBZ188 种子导入完成：执行 {} 条，危害因素 {} 条，关联 {} 条", ok, n1, n2);
        } catch (Exception e) {
            log.warn("[OCC-SEED] 种子导入失败: {}", e.getMessage());
        }
    }

    /** 逐条执行 classpath 下的 SQL 文件（以行尾分号切分，跳过注释与空行）。 */
    private int runSqlFile(String name) throws Exception {
        ClassPathResource res = new ClassPathResource(name);
        String text = new String(res.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        int ok = 0;
        StringBuilder cur = new StringBuilder();
        for (String line : text.split("\\r?\\n")) {
            String t = line.trim();
            if (t.isEmpty() || t.startsWith("--")) continue;
            cur.append(line).append('\n');
            if (t.endsWith(";")) {
                String sql = cur.toString().trim().replaceAll(";\\s*$", "");
                cur.setLength(0);
                try {
                    if (name.endsWith("occ-seed.sql")) {
                        jdbc.update(sql);
                    } else {
                        jdbc.execute(sql);
                    }
                    ok++;
                } catch (Exception e) {
                    log.debug("[OCC-SQL] 跳过: {} ({})", sql.substring(0, Math.min(60, sql.length())), e.getMessage());
                }
            }
        }
        return ok;
    }

    // ==================== 列表 / 树 ====================

    @GetMapping("/factors/tree")
    @Operation(summary = "检查因素分类树（含每类危害因素数量）")
    public R<List<Map<String, Object>>> tree() {
        try {
            Map<String, Long> cnt = new HashMap<>();
            for (Map<String, Object> m : jdbc.queryForList(
                    "SELECT factor_scope AS s, COUNT(*) AS c FROM pe_occ_factor GROUP BY factor_scope")) {
                cnt.put(str(m.get("s")), ((Number) m.get("c")).longValue());
            }
            Long total = jdbc.queryForObject("SELECT COUNT(*) FROM pe_occ_factor", Long.class);
            List<Map<String, Object>> out = new ArrayList<>();
            for (String s : SCOPES) {
                Map<String, Object> one = new LinkedHashMap<>();
                one.put("scope", s);
                one.put("count", cnt.getOrDefault(s, 0L));
                out.add(one);
            }
            Map<String, Object> all = new LinkedHashMap<>();
            all.put("scope", "全部");
            all.put("count", total == null ? 0L : total);
            out.add(0, all);
            return R.ok(out);
        } catch (Exception e) {
            return R.fail(BizCode.BIZ_ERROR, "分类查询失败：" + e.getMessage());
        }
    }

    @GetMapping("/factors/page")
    @Operation(summary = "危害因素分页列表")
    public R<Map<String, Object>> page(@RequestParam Map<String, String> q) {
        int pageNum = Math.max(1, intParam(q.get("pageNum"), 1));
        int pageSize = Math.min(200, Math.max(1, intParam(q.get("pageSize"), 20)));
        String scope = trim(q.get("scope"));
        String keyword = trim(q.get("keyword"));
        String statusFlag = trim(q.get("statusFlag"));
        StringBuilder where = new StringBuilder(" WHERE 1=1 ");
        List<Object> args = new ArrayList<>();
        if (!scope.isEmpty() && !"全部".equals(scope)) {
            where.append(" AND f.factor_scope = ? ");
            args.add(scope);
        }
        if (!keyword.isEmpty()) {
            where.append(" AND (f.factor_name LIKE ? OR f.factor_code LIKE ? OR f.pinyin_code LIKE ?) ");
            args.add("%" + keyword + "%");
            args.add("%" + keyword + "%");
            args.add("%" + keyword + "%");
        }
        if (!statusFlag.isEmpty()) {
            where.append(" AND f.status_flag = ? ");
            args.add(statusFlag);
        }
        try {
            Long total = jdbc.queryForObject("SELECT COUNT(*) FROM pe_occ_factor f " + where, Long.class, args.toArray());
            List<Object> pageArgs = new ArrayList<>(args);
            pageArgs.add(pageSize);
            pageArgs.add((pageNum - 1) * pageSize);
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT f.*, "
                            + "(SELECT COUNT(*) FROM pe_occ_factor_combo c WHERE c.factor_id = f.id AND c.match_type <> 'missing') AS link_count, "
                            + "(SELECT COUNT(DISTINCT c.check_category) FROM pe_occ_factor_combo c WHERE c.factor_id = f.id AND c.match_type <> 'missing') AS cat_count, "
                            + "(SELECT GROUP_CONCAT(DISTINCT c.check_category ORDER BY FIELD(c.check_category,'上岗前','在岗期间','离岗时','应急') SEPARATOR ',') "
                            + "FROM pe_occ_factor_combo c WHERE c.factor_id = f.id AND c.match_type <> 'missing') AS cat_names "
                            + "FROM pe_occ_factor f " + where + " ORDER BY f.sort_no ASC, f.id ASC LIMIT ? OFFSET ?",
                    pageArgs.toArray());
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("records", rows.stream().map(this::camel).collect(Collectors.toList()));
            out.put("total", total == null ? 0 : total);
            out.put("pageNum", pageNum);
            out.put("pageSize", pageSize);
            return R.ok(out);
        } catch (Exception e) {
            return R.fail(BizCode.BIZ_ERROR, "列表查询失败：" + e.getMessage());
        }
    }

    @GetMapping("/factors/detail")
    @Operation(summary = "危害因素详情（含四类体检查项目关联）")
    public R<Map<String, Object>> detail(@RequestParam Long id) {
        try {
            List<Map<String, Object>> list = jdbc.queryForList("SELECT * FROM pe_occ_factor WHERE id = ?", id);
            if (list.isEmpty()) return R.fail(BizCode.PARAM_NOT_FOUND, "危害因素不存在：" + id);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("factor", camel(list.get(0)));
            out.put("links", linksOf(id));
            return R.ok(out);
        } catch (Exception e) {
            return R.fail(BizCode.BIZ_ERROR, "详情查询失败：" + e.getMessage());
        }
    }

    private List<Map<String, Object>> linksOf(Long factorId) {
        return jdbc.queryForList(
                        "SELECT l.*, IFNULL(c.combo_name,'') AS combo_name, IFNULL(c.exec_dept_name,'') AS dept_name, "
                                + "IFNULL(c.status_flag,0) AS combo_status, IFNULL(c.combo_price,0) AS combo_price "
                                + "FROM pe_occ_factor_combo l LEFT JOIN pe_combo c ON c.combo_code = l.combo_code "
                                + "WHERE l.factor_id = ? ORDER BY FIELD(l.check_category,'上岗前','在岗期间','离岗时','应急'), l.sort_no ASC, l.id ASC",
                        factorId)
                .stream().map(this::camel).collect(Collectors.toList());
    }

    // ==================== 保存 ====================

    @PostMapping("/factors/save")
    @Operation(summary = "保存危害因素主信息")
    @Transactional
    public R<Map<String, Object>> save(@RequestBody Map<String, Object> body) {
        try {
            Long id = body.get("id") == null || "".equals(body.get("id")) ? null : Long.valueOf(String.valueOf(body.get("id")));
            String code = str(body.get("factorCode"));
            String name = str(body.get("factorName"));
            if (name.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "危害因素名称不能为空");
            String scope = str(body.get("factorScope"));
            String pinyin = str(body.get("pinyinCode"));
            if (pinyin.isEmpty()) pinyin = pinyinInitials(name);
            if (id == null) {
                if (code.isEmpty()) {
                    Long max = jdbc.queryForObject("SELECT IFNULL(MAX(id),0) FROM pe_occ_factor", Long.class);
                    code = "OCC" + String.format("%04d", (max == null ? 0 : max) + 1);
                }
                KeyHolder kh = new GeneratedKeyHolder();
                String finalCode = code;
                String finalPinyin = pinyin;
                jdbc.update(con -> {
                    PreparedStatement ps = con.prepareStatement(
                            "INSERT INTO pe_occ_factor (factor_code,factor_name,factor_scope,risk_type,pinyin_code,onjob_cycle,offjob_cycle,"
                                    + "ban_disease,occ_disease,judge_std,protect,symptoms,sort_no,status_flag,remark,creator) "
                                    + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,'admin')", Statement.RETURN_GENERATED_KEYS);
                    ps.setString(1, finalCode);
                    ps.setString(2, name);
                    ps.setString(3, scope);
                    ps.setString(4, riskOf(scope));
                    ps.setString(5, finalPinyin);
                    ps.setString(6, str(body.get("onjobCycle")));
                    ps.setString(7, str(body.get("offjobCycle")));
                    ps.setString(8, str(body.get("banDisease")));
                    ps.setString(9, str(body.get("occDisease")));
                    ps.setString(10, str(body.get("judgeStd")));
                    ps.setString(11, str(body.get("protect")));
                    ps.setString(12, str(body.get("symptoms")));
                    ps.setInt(13, intParam(body.get("sortNo"), 10));
                    ps.setInt(14, intParam(body.get("statusFlag"), 1));
                    ps.setString(15, str(body.get("remark")));
                    return ps;
                }, kh);
                id = kh.getKey() == null ? null : kh.getKey().longValue();
            } else {
                jdbc.update("UPDATE pe_occ_factor SET factor_name=?, factor_scope=?, risk_type=?, pinyin_code=?, onjob_cycle=?, offjob_cycle=?, "
                                + "ban_disease=?, occ_disease=?, judge_std=?, protect=?, symptoms=?, sort_no=?, status_flag=?, remark=?, modifier='admin' "
                                + "WHERE id=?",
                        name, scope, riskOf(scope), pinyin, str(body.get("onjobCycle")), str(body.get("offjobCycle")),
                        str(body.get("banDisease")), str(body.get("occDisease")), str(body.get("judgeStd")),
                        str(body.get("protect")), str(body.get("symptoms")), intParam(body.get("sortNo"), 10),
                        intParam(body.get("statusFlag"), 1), str(body.get("remark")), id);
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("id", id);
            return R.ok(out);
        } catch (Exception e) {
            return R.fail(BizCode.BIZ_ERROR, "保存失败：" + e.getMessage());
        }
    }

    @PostMapping("/factors/status")
    @Operation(summary = "危害因素启停用")
    public R<String> status(@RequestBody Map<String, Object> body) {
        try {
            jdbc.update("UPDATE pe_occ_factor SET status_flag=?, modifier='admin' WHERE id=?",
                    intParam(body.get("statusFlag"), 1), Long.valueOf(String.valueOf(body.get("id"))));
            return R.ok("ok");
        } catch (Exception e) {
            return R.fail(BizCode.BIZ_ERROR, "操作失败：" + e.getMessage());
        }
    }

    // ==================== 关联（组合项目） ====================

    @PostMapping("/factors/links/save")
    @Operation(summary = "整体保存某个体检类别的组合项目配置")
    @Transactional
    public R<Map<String, Object>> saveLinks(@RequestBody Map<String, Object> body) {
        try {
            Long factorId = Long.valueOf(String.valueOf(body.get("factorId")));
            String cat = str(body.get("checkCategory"));
            if (!CATS.contains(cat)) return R.fail(BizCode.PARAM_ERROR, "未知体检类别：" + cat);
            Object itemsObj = body.get("items");
            List<Map<String, Object>> items = itemsObj instanceof List ? (List<Map<String, Object>>) itemsObj : Collections.emptyList();
            jdbc.update("DELETE FROM pe_occ_factor_combo WHERE factor_id=? AND check_category=?", factorId, cat);
            int i = 0;
            Set<String> seen = new HashSet<>();
            for (Map<String, Object> it : items) {
                String comboCode = str(it.get("comboCode"));
                if (comboCode.isEmpty() || !seen.add(comboCode)) continue;
                i++;
                jdbc.update("INSERT INTO pe_occ_factor_combo (factor_id,check_category,combo_code,must_flag,ref_name,match_type,sort_no) VALUES (?,?,?,?,?,?,?)",
                        factorId, cat, comboCode, intParam(it.get("mustFlag"), 1),
                        str(it.get("refName")), str(it.get("matchType")).isEmpty() ? "manual" : str(it.get("matchType")), i * 10);
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("count", i);
            return R.ok(out);
        } catch (Exception e) {
            return R.fail(BizCode.BIZ_ERROR, "保存失败：" + e.getMessage());
        }
    }

    @PostMapping("/factors/links/add")
    @Operation(summary = "添加单个组合项目到某类别")
    public R<Map<String, Object>> addLink(@RequestBody Map<String, Object> body) {
        try {
            Long factorId = Long.valueOf(String.valueOf(body.get("factorId")));
            String cat = str(body.get("checkCategory"));
            if (!CATS.contains(cat)) return R.fail(BizCode.PARAM_ERROR, "未知体检类别：" + cat);
            String comboCode = str(body.get("comboCode"));
            if (comboCode.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "组合项目不能为空");
            Long dup = jdbc.queryForObject("SELECT COUNT(*) FROM pe_occ_factor_combo WHERE factor_id=? AND check_category=? AND combo_code=?",
                    Long.class, factorId, cat, comboCode);
            if (dup != null && dup > 0) return R.fail(BizCode.PARAM_ERROR, "该组合项目已在该类别中");
            Long maxSort = jdbc.queryForObject("SELECT IFNULL(MAX(sort_no),0) FROM pe_occ_factor_combo WHERE factor_id=? AND check_category=?",
                    Long.class, factorId, cat);
            jdbc.update("INSERT INTO pe_occ_factor_combo (factor_id,check_category,combo_code,must_flag,ref_name,match_type,sort_no) VALUES (?,?,?,?,?,?,?)",
                    factorId, cat, comboCode, intParam(body.get("mustFlag"), 1), str(body.get("refName")),
                    str(body.get("matchType")).isEmpty() ? "manual" : str(body.get("matchType")),
                    (maxSort == null ? 0 : maxSort.intValue()) + 10);
            return R.ok(new LinkedHashMap<>(Map.of("comboCode", comboCode)));
        } catch (Exception e) {
            return R.fail(BizCode.BIZ_ERROR, "添加失败：" + e.getMessage());
        }
    }

    @PostMapping("/factors/links/remove")
    @Operation(summary = "删除一条组合项目关联")
    public R<String> removeLink(@RequestBody Map<String, Object> body) {
        try {
            jdbc.update("DELETE FROM pe_occ_factor_combo WHERE id=?", Long.valueOf(String.valueOf(body.get("linkId"))));
            return R.ok("ok");
        } catch (Exception e) {
            return R.fail(BizCode.BIZ_ERROR, "删除失败：" + e.getMessage());
        }
    }

    @PostMapping("/factors/links/must")
    @Operation(summary = "切换是否必检")
    public R<String> toggleMust(@RequestBody Map<String, Object> body) {
        try {
            jdbc.update("UPDATE pe_occ_factor_combo SET must_flag=? WHERE id=?",
                    intParam(body.get("mustFlag"), 1), Long.valueOf(String.valueOf(body.get("linkId"))));
            return R.ok("ok");
        } catch (Exception e) {
            return R.fail(BizCode.BIZ_ERROR, "操作失败：" + e.getMessage());
        }
    }

    // ==================== 组合项目候选 ====================

    @GetMapping("/factors/combo-options")
    @Operation(summary = "组合项目候选（复用主数据组合项目库）")
    public R<List<Map<String, Object>>> comboOptions(@RequestParam(required = false) String keyword,
                                                     @RequestParam(required = false) String limit) {
        try {
            int lim = Math.min(500, Math.max(1, intParam(limit, 200)));
            String kw = trim(keyword);
            String sql = "SELECT combo_code, combo_name, exec_dept_name, combo_price, status_flag FROM pe_combo WHERE IFNULL(status_flag,1)=1 ";
            List<Object> args = new ArrayList<>();
            if (!kw.isEmpty()) {
                sql += " AND (combo_name LIKE ? OR combo_code LIKE ? OR pinyin_code LIKE ?) ";
                args.add("%" + kw + "%");
                args.add("%" + kw + "%");
                args.add("%" + kw + "%");
            }
            sql += " ORDER BY exec_dept_name, combo_name LIMIT ?";
            args.add(lim);
            List<Map<String, Object>> rows = jdbc.queryForList(sql, args.toArray())
                    .stream().map(this::camel).collect(Collectors.toList());
            return R.ok(rows);
        } catch (Exception e) {
            return R.fail(BizCode.BIZ_ERROR, "候选查询失败：" + e.getMessage());
        }
    }

    // ==================== 名称对照 / 统计 ====================

    @GetMapping("/factors/diff")
    @Operation(summary = "GBZ188 必检项目与现有组合项目名称对照（近似 / 未匹配）")
    public R<Map<String, Object>> diff() {
        try {
            List<Map<String, Object>> approx = jdbc.queryForList(
                    "SELECT l.ref_name AS gbzName, MAX(c.combo_name) AS comboName, l.combo_code AS comboCode, "
                            + "MAX(c.exec_dept_name) AS deptName, COUNT(DISTINCT l.factor_id) AS factorCount, "
                            + "GROUP_CONCAT(DISTINCT f.factor_name ORDER BY f.sort_no SEPARATOR '、') AS factors "
                            + "FROM pe_occ_factor_combo l LEFT JOIN pe_combo c ON c.combo_code=l.combo_code "
                            + "LEFT JOIN pe_occ_factor f ON f.id=l.factor_id "
                            + "WHERE l.match_type='approx' GROUP BY l.combo_code, l.ref_name ORDER BY factorCount DESC, gbzName");
            List<Map<String, Object>> missing = jdbc.queryForList(
                    "SELECT ref_name AS gbzName, COUNT(DISTINCT factor_id) AS factorCount FROM pe_occ_factor_combo "
                            + "WHERE match_type='missing' GROUP BY ref_name ORDER BY factorCount DESC");
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("approx", approx.stream().map(this::camel).collect(Collectors.toList()));
            out.put("missing", missing.stream().map(this::camel).collect(Collectors.toList()));
            return R.ok(out);
        } catch (Exception e) {
            return R.fail(BizCode.BIZ_ERROR, "对照查询失败：" + e.getMessage());
        }
    }

    @GetMapping("/factors/summary")
    @Operation(summary = "配置统计")
    public R<Map<String, Object>> summary() {
        try {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("factorTotal", jdbc.queryForObject("SELECT COUNT(*) FROM pe_occ_factor", Long.class));
            out.put("factorEnabled", jdbc.queryForObject("SELECT COUNT(*) FROM pe_occ_factor WHERE status_flag=1", Long.class));
            out.put("linkTotal", jdbc.queryForObject(
                    "SELECT COUNT(*) FROM pe_occ_factor_combo WHERE match_type <> 'missing'", Long.class));
            out.put("comboUsed", jdbc.queryForObject(
                    "SELECT COUNT(DISTINCT combo_code) FROM pe_occ_factor_combo WHERE match_type <> 'missing'", Long.class));
            out.put("exactCount", jdbc.queryForObject("SELECT COUNT(*) FROM pe_occ_factor_combo WHERE match_type='exact'", Long.class));
            out.put("approxCount", jdbc.queryForObject("SELECT COUNT(*) FROM pe_occ_factor_combo WHERE match_type='approx'", Long.class));
            out.put("missingCount", jdbc.queryForObject("SELECT COUNT(*) FROM pe_occ_factor_combo WHERE match_type='missing'", Long.class));
            out.put("configuredFactors", jdbc.queryForObject(
                    "SELECT COUNT(DISTINCT factor_id) FROM pe_occ_factor_combo WHERE match_type <> 'missing'", Long.class));
            return R.ok(out);
        } catch (Exception e) {
            return R.fail(BizCode.BIZ_ERROR, "统计失败：" + e.getMessage());
        }
    }

    // ==================== 工具 ====================

    private String riskOf(String scope) {
        if (scope == null) return "";
        if (scope.contains("粉尘")) return "粉尘";
        if (scope.contains("化学")) return "化学";
        if (scope.contains("物理")) return "物理";
        if (scope.contains("放射")) return "放射";
        if (scope.contains("生物")) return "生物";
        if (scope.contains("特殊作业")) return "特殊作业";
        return scope;
    }

    private static String pinyinInitials(String name) {
        String v = str(name);
        if (v.isEmpty()) return "";
        try {
            String initials = PinyinUtil.getFirstLetter(v, "").toLowerCase().replaceAll("[^a-z0-9]", "");
            if (!initials.isEmpty()) return initials.substring(0, Math.min(32, initials.length()));
            return v.length() > 32 ? v.substring(0, 32).toLowerCase() : v.toLowerCase();
        } catch (Exception e) {
            return v.length() > 32 ? v.substring(0, 32).toLowerCase() : v.toLowerCase();
        }
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }

    private static String trim(String s) {
        return s == null ? "" : s.trim();
    }

    private static int intParam(Object o, int def) {
        try {
            String s = str(o);
            if (s.isEmpty()) return def;
            return (int) Double.parseDouble(s);
        } catch (Exception e) {
            return def;
        }
    }

    /** 下划线列名 -> 小驼峰 */
    private Map<String, Object> camel(Map<String, Object> row) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : row.entrySet()) {
            String k = e.getKey();
            StringBuilder sb = new StringBuilder();
            boolean up = false;
            for (char ch : k.toCharArray()) {
                if (ch == '_') { up = true; continue; }
                sb.append(up ? Character.toUpperCase(ch) : ch);
                up = false;
            }
            out.put(sb.toString(), e.getValue());
        }
        return out;
    }
}
