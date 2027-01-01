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
        bootstrapDiseases();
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
            // 批量取当前页各因素的组合项目关联，按 factor_id 分组，供主表行展开子表按阶段展示
            List<Long> ids = rows.stream().map(r -> Long.valueOf(String.valueOf(r.get("id")))).collect(Collectors.toList());
            Map<Long, List<Map<String, Object>>> linkMap = new HashMap<>();
            if (!ids.isEmpty()) {
                String in = ids.stream().map(x -> "?").collect(Collectors.joining(","));
                List<Map<String, Object>> allLinks = jdbc.queryForList(
                        "SELECT l.*, IFNULL(c.combo_name,'') AS combo_name, IFNULL(c.exec_dept_name,'') AS dept_name, "
                                + "IFNULL(c.status_flag,0) AS combo_status, IFNULL(c.combo_price,0) AS combo_price "
                                + "FROM pe_occ_factor_combo l LEFT JOIN pe_combo c ON c.combo_code = l.combo_code "
                                + "WHERE l.factor_id IN (" + in + ") "
                                + "ORDER BY FIELD(l.check_category,'上岗前','在岗期间','离岗时','应急'), l.sort_no ASC, l.id ASC",
                        ids.toArray());
                for (Map<String, Object> m : allLinks) {
                    Long fid = Long.valueOf(String.valueOf(m.get("factor_id")));
                    linkMap.computeIfAbsent(fid, k -> new ArrayList<>()).add(camel(m));
                }
            }
            List<Map<String, Object>> records = rows.stream().map(r -> {
                Map<String, Object> o = camel(r);
                Long fid = Long.valueOf(String.valueOf(r.get("id")));
                o.put("links", linkMap.getOrDefault(fid, new ArrayList<>()));
                return o;
            }).collect(Collectors.toList());
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("records", records);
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
            out.put("reexam", reexamOf(id));
            out.put("standards", standardsOf(id));
            out.put("bans", factorDiseasesOf(id, "ban"));
            out.put("susses", factorDiseasesOf(id, "sus"));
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
                            "INSERT INTO pe_occ_factor (factor_code,factor_name,factor_scope,risk_type,occ_type,pinyin_code,onjob_cycle,offjob_cycle,"
                                    + "ban_disease,occ_disease,judge_std,evaluate_std,protect,symptoms,sort_no,monitor_flag,status_flag,remark,creator) "
                                    + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,'admin')", Statement.RETURN_GENERATED_KEYS);
                    ps.setString(1, finalCode);
                    ps.setString(2, name);
                    ps.setString(3, scope);
                    ps.setString(4, riskOf(scope));
                    ps.setString(5, occTypeOf(str(body.get("occType")), scope));
                    ps.setString(6, finalPinyin);
                    ps.setString(7, str(body.get("onjobCycle")));
                    ps.setString(8, str(body.get("offjobCycle")));
                    ps.setString(9, str(body.get("banDisease")));
                    ps.setString(10, str(body.get("occDisease")));
                    ps.setString(11, str(body.get("judgeStd")));
                    ps.setString(12, str(body.get("evaluateStd")));
                    ps.setString(13, str(body.get("protect")));
                    ps.setString(14, str(body.get("symptoms")));
                    ps.setInt(15, intParam(body.get("sortNo"), 10));
                    ps.setInt(16, intParam(body.get("monitorFlag"), 0));
                    ps.setInt(17, intParam(body.get("statusFlag"), 1));
                    ps.setString(18, str(body.get("remark")));
                    return ps;
                }, kh);
                id = kh.getKey() == null ? null : kh.getKey().longValue();
            } else {
                jdbc.update("UPDATE pe_occ_factor SET factor_name=?, factor_scope=?, risk_type=?, occ_type=?, pinyin_code=?, onjob_cycle=?, offjob_cycle=?, "
                                + "ban_disease=?, occ_disease=?, judge_std=?, evaluate_std=?, protect=?, symptoms=?, sort_no=?, monitor_flag=?, "
                                + "status_flag=?, remark=?, modifier='admin' WHERE id=?",
                        name, scope, riskOf(scope), occTypeOf(str(body.get("occType")), scope), pinyin,
                        str(body.get("onjobCycle")), str(body.get("offjobCycle")),
                        str(body.get("banDisease")), str(body.get("occDisease")), str(body.get("judgeStd")),
                        str(body.get("evaluateStd")), str(body.get("protect")), str(body.get("symptoms")),
                        intParam(body.get("sortNo"), 10), intParam(body.get("monitorFlag"), 0),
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

    // ==================== 复检项目 ====================

    private List<Map<String, Object>> reexamOf(Long factorId) {
        return jdbc.queryForList(
                        "SELECT r.*, IFNULL(c.combo_name,'') AS combo_name, IFNULL(c.exec_dept_name,'') AS dept_name, "
                                + "IFNULL(c.status_flag,0) AS combo_status FROM pe_occ_factor_reexam r "
                                + "LEFT JOIN pe_combo c ON c.combo_code = r.combo_code "
                                + "WHERE r.factor_id = ? ORDER BY r.sort_no ASC, r.id ASC", factorId)
                .stream().map(this::camel).collect(Collectors.toList());
    }

    @PostMapping("/factors/reexam/save")
    @Operation(summary = "整体保存复检项目")
    @Transactional
    public R<Map<String, Object>> saveReexam(@RequestBody Map<String, Object> body) {
        try {
            Long factorId = Long.valueOf(String.valueOf(body.get("factorId")));
            List<Map<String, Object>> items = body.get("items") instanceof List
                    ? (List<Map<String, Object>>) body.get("items") : Collections.emptyList();
            jdbc.update("DELETE FROM pe_occ_factor_reexam WHERE factor_id=?", factorId);
            int i = 0;
            Set<String> seen = new HashSet<>();
            for (Map<String, Object> it : items) {
                String code = str(it.get("comboCode"));
                if (code.isEmpty() || !seen.add(code)) continue;
                i++;
                jdbc.update("INSERT INTO pe_occ_factor_reexam (factor_id,combo_code,must_flag,sort_no) VALUES (?,?,?,?)",
                        factorId, code, intParam(it.get("mustFlag"), 1), i * 10);
            }
            return R.ok(new LinkedHashMap<>(Map.of("count", i)));
        } catch (Exception e) {
            return R.fail(BizCode.BIZ_ERROR, "保存复检项目失败：" + e.getMessage());
        }
    }

    @PostMapping("/factors/reexam/must")
    @Operation(summary = "切换复检项目是否必检")
    public R<String> reexamMust(@RequestBody Map<String, Object> body) {
        try {
            jdbc.update("UPDATE pe_occ_factor_reexam SET must_flag=? WHERE id=?",
                    intParam(body.get("mustFlag"), 1), Long.valueOf(String.valueOf(body.get("id"))));
            return R.ok("ok");
        } catch (Exception e) {
            return R.fail(BizCode.BIZ_ERROR, "操作失败：" + e.getMessage());
        }
    }

    // ==================== 判断标准 ====================

    private List<Map<String, Object>> standardsOf(Long factorId) {
        return jdbc.queryForList(
                        "SELECT * FROM pe_occ_factor_standard WHERE factor_id=? ORDER BY sort_no ASC, id ASC", factorId)
                .stream().map(this::camel).collect(Collectors.toList());
    }

    @GetMapping("/factors/standards")
    @Operation(summary = "判断标准列表")
    public R<List<Map<String, Object>>> standards(@RequestParam Long id) {
        try {
            return R.ok(standardsOf(id));
        } catch (Exception e) {
            return R.fail(BizCode.BIZ_ERROR, "查询失败：" + e.getMessage());
        }
    }

    /** 体检项目候选（pe_exam_item），供「添加体检项目」使用。 */
    @GetMapping("/items/options")
    @Operation(summary = "体检项目候选")
    public R<List<Map<String, Object>>> itemOptions(@RequestParam(required = false) String keyword,
                                                    @RequestParam(required = false) String limit) {
        try {
            int lim = Math.min(500, Math.max(1, intParam(limit, 120)));
            String kw = trim(keyword);
            String sql = "SELECT item_code, item_name, data_type_name, result_type, unit, ref_range, sex_flag, exec_dept_name "
                    + "FROM pe_exam_item WHERE IFNULL(status_flag,1)=1 ";
            List<Object> args = new ArrayList<>();
            if (!kw.isEmpty()) {
                sql += " AND (item_name LIKE ? OR item_code LIKE ? OR pinyin_code LIKE ?) ";
                args.add("%" + kw + "%");
                args.add("%" + kw + "%");
                args.add("%" + kw + "%");
            }
            sql += " ORDER BY exec_dept_name, sort_no, item_name LIMIT ?";
            args.add(lim);
            return R.ok(jdbc.queryForList(sql, args.toArray()).stream().map(this::camel).collect(Collectors.toList()));
        } catch (Exception e) {
            return R.fail(BizCode.BIZ_ERROR, "项目候选查询失败：" + e.getMessage());
        }
    }

    /** 把体检项目加入判断标准（同项目已存在则返回已有行）。 */
    @PostMapping("/factors/standards/add")
    @Operation(summary = "从体检项目库添加判断标准行")
    public R<Map<String, Object>> addStandard(@RequestBody Map<String, Object> body) {
        try {
            Long factorId = Long.valueOf(String.valueOf(body.get("factorId")));
            String itemCode = str(body.get("itemCode"));
            if (itemCode.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "体检项目不能为空");
            List<Map<String, Object>> exists = jdbc.queryForList(
                    "SELECT * FROM pe_occ_factor_standard WHERE factor_id=? AND item_code=?", factorId, itemCode);
            if (!exists.isEmpty()) {
                return R.ok(camel(exists.get(0)));
            }
            List<Map<String, Object>> items = jdbc.queryForList(
                    "SELECT item_code, item_name, data_type_name, result_type, ref_range, sex_flag FROM pe_exam_item WHERE item_code=?", itemCode);
            String itemName = str(body.get("itemName"));
            String dataType = "数值";
            String sexFlag = "0";
            if (!items.isEmpty()) {
                Map<String, Object> it = items.get(0);
                if (itemName.isEmpty()) itemName = str(it.get("item_name"));
                dataType = dataTypeOf(str(it.get("data_type_name")), str(it.get("result_type")));
                String sf = str(it.get("sex_flag"));
                sexFlag = "1".equals(sf) ? "1" : "2".equals(sf) ? "2" : "0";
            } else if (itemName.isEmpty()) {
                return R.fail(BizCode.PARAM_ERROR, "体检项目不存在：" + itemCode);
            }
            Long maxSort = jdbc.queryForObject("SELECT IFNULL(MAX(sort_no),0) FROM pe_occ_factor_standard WHERE factor_id=?",
                    Long.class, factorId);
            jdbc.update("INSERT INTO pe_occ_factor_standard (factor_id,item_code,item_name,data_type,sex_flag,sort_no) VALUES (?,?,?,?,?,?)",
                    factorId, itemCode, itemName, dataType, sexFlag, (maxSort == null ? 0 : maxSort.intValue()) + 10);
            List<Map<String, Object>> row = jdbc.queryForList(
                    "SELECT * FROM pe_occ_factor_standard WHERE factor_id=? AND item_code=?", factorId, itemCode);
            return R.ok(camel(row.get(0)));
        } catch (Exception e) {
            return R.fail(BizCode.BIZ_ERROR, "添加失败：" + e.getMessage());
        }
    }

    /** 批量保存判断标准（前端整表提交，按 item_code 覆盖）。 */
    @PostMapping("/factors/standards/save")
    @Operation(summary = "批量保存判断标准")
    @Transactional
    public R<Map<String, Object>> saveStandards(@RequestBody Map<String, Object> body) {
        try {
            Long factorId = Long.valueOf(String.valueOf(body.get("factorId")));
            List<Map<String, Object>> items = body.get("items") instanceof List
                    ? (List<Map<String, Object>>) body.get("items") : Collections.emptyList();
            jdbc.update("DELETE FROM pe_occ_factor_standard WHERE factor_id=?", factorId);
            int i = 0;
            Set<String> seen = new HashSet<>();
            for (Map<String, Object> it : items) {
                String code = str(it.get("itemCode"));
                if (code.isEmpty() || !seen.add(code)) continue;
                i++;
                jdbc.update("INSERT INTO pe_occ_factor_standard (factor_id,item_code,item_name,data_type,sex_flag,age_limit_flag,"
                                + "age_min,age_max,result_low,result_high,kw,qualitative,occ_suggest_flag,diagnose_result,diagnose_advice,sort_no) "
                                + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                        factorId, code, str(it.get("itemName")), orDefault(str(it.get("dataType")), "数值"),
                        orDefault(str(it.get("sexFlag")), "0"), orDefault(str(it.get("ageLimitFlag")), "0"),
                        numOrNull(it.get("ageMin")), numOrNull(it.get("ageMax")),
                        decOrNull(it.get("resultLow")), decOrNull(it.get("resultHigh")),
                        str(it.get("kw")), str(it.get("qualitative")), intParam(it.get("occSuggestFlag"), 0),
                        str(it.get("diagnoseResult")), str(it.get("diagnoseAdvice")), i * 10);
            }
            return R.ok(new LinkedHashMap<>(Map.of("count", i)));
        } catch (Exception e) {
            return R.fail(BizCode.BIZ_ERROR, "保存失败：" + e.getMessage());
        }
    }

    @PostMapping("/factors/standards/remove")
    @Operation(summary = "删除一条判断标准")
    public R<String> removeStandard(@RequestBody Map<String, Object> body) {
        try {
            jdbc.update("DELETE FROM pe_occ_factor_standard WHERE id=?",
                    Long.valueOf(String.valueOf(body.get("id"))));
            return R.ok("ok");
        } catch (Exception e) {
            return R.fail(BizCode.BIZ_ERROR, "删除失败：" + e.getMessage());
        }
    }

    /** 导出该危害因素的判断标准 CSV（Excel 可直接打开）。 */
    @GetMapping("/factors/standards/export")
    @Operation(summary = "导出判断标准")
    public org.springframework.http.ResponseEntity<byte[]> exportStandards(@RequestParam Long id) {
        List<Map<String, Object>> factor = jdbc.queryForList("SELECT factor_code, factor_name FROM pe_occ_factor WHERE id=?", id);
        String title = factor.isEmpty() ? ("危害因素" + id)
                : (str(factor.get(0).get("factor_name")) + "（" + str(factor.get(0).get("factor_code")) + "）");
        StringBuilder sb = new StringBuilder("\uFEFF");
        sb.append("项目编码,项目名称,数据类型,性别限制,年龄限制,年龄区间,结果区间,关键字,定性结论,职业病建议,诊断结果,诊断建议\r\n");
        for (Map<String, Object> r : standardsOf(id)) {
            sb.append(csvCell(str(r.get("itemCode")))).append(',')
                    .append(csvCell(str(r.get("itemName")))).append(',')
                    .append(csvCell(str(r.get("dataType")))).append(',')
                    .append(csvCell(sexText(str(r.get("sexFlag"))))).append(',')
                    .append(csvCell("1".equals(str(r.get("ageLimitFlag"))) ? "限制" : "不限")).append(',')
                    .append(csvCell(ageRangeText(r))).append(',')
                    .append(csvCell(resultRangeText(r))).append(',')
                    .append(csvCell(str(r.get("kw")))).append(',')
                    .append(csvCell(str(r.get("qualitative")))).append(',')
                    .append(csvCell("1".equals(str(r.get("occSuggestFlag"))) ? "是" : "否")).append(',')
                    .append(csvCell(str(r.get("diagnoseResult")))).append(',')
                    .append(csvCell(str(r.get("diagnoseAdvice")))).append("\r\n");
        }
        byte[] bytes = sb.toString().getBytes(StandardCharsets.UTF_8);
        String fname = "危害因素判断标准-" + title + ".csv";
        String encoded;
        try {
            encoded = java.net.URLEncoder.encode(fname, StandardCharsets.UTF_8).replace("+", "%20");
        } catch (Exception e) {
            encoded = "occ-standard.csv";
        }
        return org.springframework.http.ResponseEntity.ok()
                .header("Content-Type", "text/csv;charset=UTF-8")
                .header("Content-Disposition", "attachment; filename*=UTF-8''" + encoded)
                .body(bytes);
    }

    private static String csvCell(String v) {
        String s = v == null ? "" : v;
        if (s.contains(",") || s.contains("\"") || s.contains("\n")) {
            s = "\"" + s.replace("\"", "\"\"") + "\"";
        }
        return s;
    }

    private static String sexText(String flag) {
        if ("1".equals(flag)) return "男";
        if ("2".equals(flag)) return "女";
        return "不限";
    }

    private static Object pick(Map<String, Object> r, String camelKey, String snakeKey) {
        Object v = r.get(camelKey);
        return v != null ? v : r.get(snakeKey);
    }

    private static String ageRangeText(Map<String, Object> r) {
        Object lo = pick(r, "ageMin", "age_min");
        Object hi = pick(r, "ageMax", "age_max");
        if (lo == null && hi == null) return "—";
        if (lo == null) return "≤" + hi;
        if (hi == null) return "≥" + lo;
        return lo + " ~ " + hi;
    }

    private static String resultRangeText(Map<String, Object> r) {
        Object lo = pick(r, "resultLow", "result_low");
        Object hi = pick(r, "resultHigh", "result_high");
        if (lo == null && hi == null) return "—";
        if (lo == null) return "≤" + hi;
        if (hi == null) return "≥" + lo;
        return lo + " ~ " + hi;
    }

    // ==================== 禁忌与疑似（病种库） ====================

    private List<Map<String, Object>> factorDiseasesOf(Long factorId, String kind) {
        return jdbc.queryForList(
                        "SELECT l.id AS link_id, l.sort_no, d.id AS disease_id, d.disease_code, d.disease_name, "
                                + "d.occ_code, d.contra_code, d.disease_type, d.diagnose_result "
                                + "FROM pe_occ_factor_disease l JOIN pe_occ_disease d ON d.id = l.disease_id "
                                + "WHERE l.factor_id = ? AND l.disease_kind = ? ORDER BY l.sort_no ASC, l.id ASC",
                        factorId, kind)
                .stream().map(this::camel).collect(Collectors.toList());
    }

    @GetMapping("/diseases/page")
    @Operation(summary = "病种库列表（1=职业禁忌症 2=职业病）")
    public R<Map<String, Object>> diseasePage(@RequestParam Map<String, String> q) {
        try {
            String type = trim(q.get("diseaseType"));
            String keyword = trim(q.get("keyword"));
            int pageNum = Math.max(1, intParam(q.get("pageNum"), 1));
            int pageSize = Math.min(300, Math.max(1, intParam(q.get("pageSize"), 100)));
            StringBuilder where = new StringBuilder(" WHERE IFNULL(status_flag,1)=1 ");
            List<Object> args = new ArrayList<>();
            if (!type.isEmpty()) {
                where.append(" AND disease_type = ? ");
                args.add(type);
            }
            if (!keyword.isEmpty()) {
                where.append(" AND (disease_name LIKE ? OR disease_code LIKE ? OR pinyin_code LIKE ?) ");
                args.add("%" + keyword + "%");
                args.add("%" + keyword + "%");
                args.add("%" + keyword + "%");
            }
            Long total = jdbc.queryForObject("SELECT COUNT(*) FROM pe_occ_disease " + where, Long.class, args.toArray());
            List<Object> pageArgs = new ArrayList<>(args);
            pageArgs.add(pageSize);
            pageArgs.add((pageNum - 1) * pageSize);
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT * FROM pe_occ_disease " + where + " ORDER BY sort_no ASC, id ASC LIMIT ? OFFSET ?",
                    pageArgs.toArray()).stream().map(this::camel).collect(Collectors.toList());
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("records", rows);
            out.put("total", total == null ? 0 : total);
            return R.ok(out);
        } catch (Exception e) {
            return R.fail(BizCode.BIZ_ERROR, "病种库查询失败：" + e.getMessage());
        }
    }

    @PostMapping("/factors/diseases/add")
    @Operation(summary = "添加病种到职业禁忌证/疑似职业病")
    public R<Map<String, Object>> addDisease(@RequestBody Map<String, Object> body) {
        try {
            Long factorId = Long.valueOf(String.valueOf(body.get("factorId")));
            String kind = orDefault(str(body.get("diseaseKind")), "ban");
            Long diseaseId = Long.valueOf(String.valueOf(body.get("diseaseId")));
            Long dup = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM pe_occ_factor_disease WHERE factor_id=? AND disease_kind=? AND disease_id=?",
                    Long.class, factorId, kind, diseaseId);
            if (dup != null && dup > 0) return R.fail(BizCode.PARAM_ERROR, "该病种已在清单中");
            Long maxSort = jdbc.queryForObject(
                    "SELECT IFNULL(MAX(sort_no),0) FROM pe_occ_factor_disease WHERE factor_id=? AND disease_kind=?",
                    Long.class, factorId, kind);
            jdbc.update("INSERT INTO pe_occ_factor_disease (factor_id,disease_kind,disease_id,sort_no) VALUES (?,?,?,?)",
                    factorId, kind, diseaseId, (maxSort == null ? 0 : maxSort.intValue()) + 10);
            return R.ok(new LinkedHashMap<>(Map.of("diseaseId", diseaseId)));
        } catch (Exception e) {
            return R.fail(BizCode.BIZ_ERROR, "添加失败：" + e.getMessage());
        }
    }

    @PostMapping("/factors/diseases/remove")
    @Operation(summary = "从清单移除病种")
    public R<String> removeDisease(@RequestBody Map<String, Object> body) {
        try {
            jdbc.update("DELETE FROM pe_occ_factor_disease WHERE id=?",
                    Long.valueOf(String.valueOf(body.get("linkId"))));
            return R.ok("ok");
        } catch (Exception e) {
            return R.fail(BizCode.BIZ_ERROR, "移除失败：" + e.getMessage());
        }
    }

    /** 病种库为空时，先尝试导入 occ-disease-seed.sql（GBZ188 目标疾病精确抽取），失败再从各因素原文切分兜底。 */
    private void bootstrapDiseases() {
        try {
            Long n = jdbc.queryForObject("SELECT COUNT(*) FROM pe_occ_disease", Long.class);
            if (n != null && n > 0) {
                log.info("[OCC-DISEASE] 病种库已存在 {} 条，跳过自举", n);
                return;
            }
        } catch (Exception e) {
            return;
        }
        try {
            int ok = runSqlFile("occ-disease-seed.sql");
            Long after = jdbc.queryForObject("SELECT COUNT(*) FROM pe_occ_disease", Long.class);
            if (after != null && after > 0) {
                log.info("[OCC-DISEASE] 病种种子导入完成：语句 {} 条，病种 {} 条", ok, after);
                return;
            }
        } catch (Exception e) {
            log.warn("[OCC-DISEASE] 病种种子导入失败，改用原文切分: {}", e.getMessage());
        }
        try {
            List<Map<String, Object>> factors = jdbc.queryForList(
                    "SELECT id, factor_code, ban_disease, occ_disease FROM pe_occ_factor");
            int links = 0;
            for (Map<String, Object> f : factors) {
                Long fid = ((Number) f.get("id")).longValue();
                for (String raw : splitDisease(str(f.get("ban_disease")))) {
                    String name = cleanupDisease(raw);
                    if (name.length() < 2) continue;
                    Long did = upsertDisease(name, "1");
                    if (did != null && linkDisease(fid, "ban", did)) links++;
                }
                for (String raw : splitDisease(str(f.get("occ_disease")))) {
                    String name = cleanupDisease(raw);
                    if (name.length() < 2) continue;
                    Long did = upsertDisease(name, "2");
                    if (did != null && linkDisease(fid, "sus", did)) links++;
                }
            }
            Long dn = jdbc.queryForObject("SELECT COUNT(*) FROM pe_occ_disease", Long.class);
            log.info("[OCC-DISEASE] 病种库自举完成：病种 {} 条，关联 {} 条", dn, links);
        } catch (Exception e) {
            log.warn("[OCC-DISEASE] 病种库自举失败: {}", e.getMessage());
        }
    }

    /** 按中英文分号、顿号、换行切分疾病短句，剔除「同x.y」「见x.y」引用。 */
    private static List<String> splitDisease(String text) {
        List<String> out = new ArrayList<>();
        if (text == null || text.isEmpty()) return out;
        for (String seg : text.split("[；;\\n\\r]")) {
            for (String one : seg.split("[、]")) {
                String s = one.trim();
                if (s.isEmpty()) continue;
                if (s.matches(".*同\\s*\\d+(\\.\\d+)+.*")) continue;
                if (s.matches(".*见\\s*\\d+(\\.\\d+)+.*")) continue;
                out.add(s);
            }
        }
        return out;
    }

    /** 去掉 a) / 1) / 1、 前缀与括号内的标准号，保留病种名。 */
    private static String cleanupDisease(String raw) {
        String s = raw == null ? "" : raw.trim();
        s = s.replaceAll("^[a-zA-Z]\\)\\s*", "");
        s = s.replaceAll("^\\d+\\)\\s*", "");
        s = s.replaceAll("^\\d+[、.]\\s*", "");
        s = s.replaceAll("[（(]\\s*按\\s*GBZ?\\s*[0-9.\\-—]+\\s*[)）]", "");
        s = s.replaceAll("[（(][^)）]*GBZ[^)）]*[)）]", "");
        s = s.replaceAll("^\\d+\\s*", "");
        return s.trim();
    }

    private Long upsertDisease(String name, String type) {
        try {
            List<Map<String, Object>> ex = jdbc.queryForList(
                    "SELECT id FROM pe_occ_disease WHERE disease_name=? AND disease_type=?", name, type);
            if (!ex.isEmpty()) return ((Number) ex.get(0).get("id")).longValue();
            Long maxSort = jdbc.queryForObject(
                    "SELECT IFNULL(MAX(sort_no),0) FROM pe_occ_disease WHERE disease_type=?", Long.class, type);
            KeyHolder kh = new GeneratedKeyHolder();
            jdbc.update(con -> {
                PreparedStatement ps = con.prepareStatement(
                        "INSERT INTO pe_occ_disease (disease_code,disease_name,disease_type,pinyin_code,sort_no) VALUES (?,?,?,?,?)",
                        Statement.RETURN_GENERATED_KEYS);
                ps.setString(1, "BD" + System.nanoTime() % 1000000);
                ps.setString(2, name);
                ps.setString(3, type);
                ps.setString(4, pinyinInitials(name));
                ps.setInt(5, (maxSort == null ? 0 : maxSort.intValue()) + 10);
                return ps;
            }, kh);
            return kh.getKey() == null ? null : kh.getKey().longValue();
        } catch (Exception e) {
            return null;
        }
    }

    private boolean linkDisease(Long factorId, String kind, Long diseaseId) {
        try {
            Long dup = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM pe_occ_factor_disease WHERE factor_id=? AND disease_kind=? AND disease_id=?",
                    Long.class, factorId, kind, diseaseId);
            if (dup != null && dup > 0) return false;
            jdbc.update("INSERT INTO pe_occ_factor_disease (factor_id,disease_kind,disease_id,sort_no) VALUES (?,?,?,10)",
                    factorId, kind, diseaseId);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    // ==================== 复制 / 删除 ====================

    @PostMapping("/factors/copy")
    @Operation(summary = "复制为新危害因素（含关联、复检、禁忌疑似、判断标准）")
    @Transactional
    public R<Map<String, Object>> copyFactor(@RequestBody Map<String, Object> body) {
        try {
            Long srcId = Long.valueOf(String.valueOf(body.get("id")));
            List<Map<String, Object>> src = jdbc.queryForList("SELECT * FROM pe_occ_factor WHERE id=?", srcId);
            if (src.isEmpty()) return R.fail(BizCode.PARAM_NOT_FOUND, "源危害因素不存在");
            Map<String, Object> f = src.get(0);
            Long maxId = jdbc.queryForObject("SELECT IFNULL(MAX(id),0) FROM pe_occ_factor", Long.class);
            String newCode = "CP" + String.format("%04d", (maxId == null ? 0 : maxId) + 1);
            String newName = str(f.get("factor_name")) + "（副本）";
            KeyHolder kh = new GeneratedKeyHolder();
            jdbc.update(con -> {
                PreparedStatement ps = con.prepareStatement(
                        "INSERT INTO pe_occ_factor (factor_code,factor_name,factor_scope,risk_type,occ_type,pinyin_code,onjob_cycle,"
                                + "offjob_cycle,ban_disease,occ_disease,judge_std,evaluate_std,protect,symptoms,sort_no,monitor_flag,"
                                + "status_flag,remark,creator) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,'admin')",
                        Statement.RETURN_GENERATED_KEYS);
                ps.setString(1, newCode);
                ps.setString(2, newName);
                ps.setString(3, str(f.get("factor_scope")));
                ps.setString(4, str(f.get("risk_type")));
                ps.setString(5, str(f.get("occ_type")));
                ps.setString(6, pinyinInitials(newName));
                ps.setString(7, str(f.get("onjob_cycle")));
                ps.setString(8, str(f.get("offjob_cycle")));
                ps.setString(9, str(f.get("ban_disease")));
                ps.setString(10, str(f.get("occ_disease")));
                ps.setString(11, str(f.get("judge_std")));
                ps.setString(12, str(f.get("evaluate_std")));
                ps.setString(13, str(f.get("protect")));
                ps.setString(14, str(f.get("symptoms")));
                ps.setInt(15, intParam(f.get("sort_no"), 10));
                ps.setInt(16, intParam(f.get("monitor_flag"), 0));
                ps.setInt(17, intParam(f.get("status_flag"), 1));
                ps.setString(18, str(f.get("remark")));
                return ps;
            }, kh);
            Long newId = kh.getKey() == null ? null : kh.getKey().longValue();
            if (newId == null) return R.fail(BizCode.BIZ_ERROR, "复制失败");
            jdbc.update("INSERT INTO pe_occ_factor_combo (factor_id,check_category,combo_code,must_flag,ref_name,match_type,sort_no) "
                    + "SELECT ?,check_category,combo_code,must_flag,ref_name,match_type,sort_no FROM pe_occ_factor_combo WHERE factor_id=?", newId, srcId);
            jdbc.update("INSERT INTO pe_occ_factor_reexam (factor_id,combo_code,must_flag,sort_no) "
                    + "SELECT ?,combo_code,must_flag,sort_no FROM pe_occ_factor_reexam WHERE factor_id=?", newId, srcId);
            jdbc.update("INSERT INTO pe_occ_factor_standard (factor_id,item_code,item_name,data_type,sex_flag,age_limit_flag,age_min,age_max,"
                    + "result_low,result_high,kw,qualitative,occ_suggest_flag,diagnose_result,diagnose_advice,sort_no) "
                    + "SELECT ?,item_code,item_name,data_type,sex_flag,age_limit_flag,age_min,age_max,result_low,result_high,kw,qualitative,"
                    + "occ_suggest_flag,diagnose_result,diagnose_advice,sort_no FROM pe_occ_factor_standard WHERE factor_id=?", newId, srcId);
            jdbc.update("INSERT INTO pe_occ_factor_disease (factor_id,disease_kind,disease_id,sort_no) "
                    + "SELECT ?,disease_kind,disease_id,sort_no FROM pe_occ_factor_disease WHERE factor_id=?", newId, srcId);
            return R.ok(new LinkedHashMap<>(Map.of("id", newId, "factorCode", newCode)));
        } catch (Exception e) {
            return R.fail(BizCode.BIZ_ERROR, "复制失败：" + e.getMessage());
        }
    }

    @PostMapping("/factors/remove")
    @Operation(summary = "删除危害因素（连带关联）")
    @Transactional
    public R<String> removeFactor(@RequestBody Map<String, Object> body) {
        try {
            Long id = Long.valueOf(String.valueOf(body.get("id")));
            jdbc.update("DELETE FROM pe_occ_factor_combo WHERE factor_id=?", id);
            jdbc.update("DELETE FROM pe_occ_factor_reexam WHERE factor_id=?", id);
            jdbc.update("DELETE FROM pe_occ_factor_standard WHERE factor_id=?", id);
            jdbc.update("DELETE FROM pe_occ_factor_disease WHERE factor_id=?", id);
            jdbc.update("DELETE FROM pe_occ_factor WHERE id=?", id);
            return R.ok("ok");
        } catch (Exception e) {
            return R.fail(BizCode.BIZ_ERROR, "删除失败：" + e.getMessage());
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

    private String occTypeOf(String occType, String scope) {
        if (!occType.isEmpty()) return occType;
        String s = scope == null ? "" : scope;
        if (s.contains("粉尘")) return "粉尘";
        if (s.contains("放射")) return "放射性因素";
        if (s.contains("化学")) return "化学物质";
        if (s.contains("物理")) return "物理因素";
        if (s.contains("生物")) return "生物因素";
        if (s.contains("特殊作业")) return "特殊作业";
        return "";
    }

    private static String dataTypeOf(String dataTypeName, String resultType) {
        String s = (dataTypeName == null ? "" : dataTypeName) + (resultType == null ? "" : resultType);
        if (s.contains("定性") || "2".equals(resultType) || "D".equalsIgnoreCase(resultType)) return "定性";
        if (s.contains("文本") || "3".equals(resultType) || "T".equalsIgnoreCase(resultType)) return "文本";
        return "数值";
    }

    private static String orDefault(String v, String def) {
        return v == null || v.isEmpty() ? def : v;
    }

    private static Integer numOrNull(Object o) {
        String s = str(o);
        if (s.isEmpty()) return null;
        try {
            return (int) Double.parseDouble(s);
        } catch (Exception e) {
            return null;
        }
    }

    private static java.math.BigDecimal decOrNull(Object o) {
        String s = str(o);
        if (s.isEmpty()) return null;
        try {
            return new java.math.BigDecimal(s);
        } catch (Exception e) {
            return null;
        }
    }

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
