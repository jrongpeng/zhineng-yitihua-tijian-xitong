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
import cn.hutool.extra.pinyin.PinyinUtil;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.sql.Statement;
import java.util.*;
import java.util.stream.Collectors;

/**
 * 体检知识库主数据管理（v1.0）：体检科室 / 体检项目 / 组合项目 / 体检套餐。
 *
 * <p>独立 pe_* 表体系，不动 xlsx 导入清单。启动时自动执行 classpath:md-upgrade.sql
 * 建表并导入现有清单的真实数据；主表 + 明细在同一事务内提交。</p>
 *
 * <p>安全：表名、列名全部来自本类白名单；查询条件使用 ? 占位符绑定。</p>
 *
 * @author hms
 */
@RestController
@RequestMapping("/admin/v2/md")
@Tag(name = "体检知识库主数据", description = "科室/项目/组合/套餐四个主数据模块与两级主从关系")
public class MasterDataController {

    private static final Logger log = LoggerFactory.getLogger(MasterDataController.class);

    private final JdbcTemplate jdbc;

    public MasterDataController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 模块 -> 表名、编码列、名称列、编码前缀、列表 SELECT、检索白名单。 */
    private static final class Def {
        final String table;
        final String codeCol;
        final String nameCol;
        final String prefix;
        final String select;
        final Set<String> searchCols;
        final Map<String, String> columns = new LinkedHashMap<>();

        Def(String table, String codeCol, String nameCol, String prefix, String select, String searchCsv, String... pairs) {
            this.table = table;
            this.codeCol = codeCol;
            this.nameCol = nameCol;
            this.prefix = prefix;
            this.select = select;
            this.searchCols = new HashSet<>(Arrays.asList(searchCsv.split(",")));
            for (int i = 0; i + 1 < pairs.length; i += 2) columns.put(pairs[i], pairs[i + 1]);
        }
    }

    private static final Map<String, Def> DEFS = new LinkedHashMap<>();
    private static final Map<String, String> ORDER_COLS = new HashMap<>();

    static {
        String[][] orders = {
                {"sortNo", "sort_no"}, {"code", "CODE_COL"}, {"name", "NAME_COL"},
                {"price", "PRICE_COL"}, {"comboPrice", "combo_price"}, {"packagePrice", "package_price"},
                {"itemCount", "itemCount"}, {"priceSum", "priceSum"}, {"comboCount", "comboCount"},
                {"originalPrice", "original_price"}, {"discount", "discount"}, {"itemName", "item_name"},
                {"itemCode", "item_code"}, {"comboName", "combo_name"}, {"comboCode", "combo_code"},
                {"deptName", "dept_name"}, {"deptCode", "dept_code"}, {"packageName", "package_name"},
                {"packageCode", "package_code"}, {"createTime", "create_time"}
        };
        for (String[] o : orders) ORDER_COLS.put(o[0], o[1]);

        DEFS.put("dept", new Def("pe_exam_dept", "dept_code", "dept_name", "KS",
                "SELECT d.*, d.audit_doctor_name FROM pe_exam_dept d",
                "deptCode,deptName,execDeptName,statusFlag",
                "deptCode", "dept_code", "deptName", "dept_name", "sortNo", "sort_no",
                "locationTip", "location_tip", "auditDoctorId", "audit_doctor_id",
                "auditDoctorName", "audit_doctor_name", "execDeptCode", "exec_dept_code",
                "execDeptName", "exec_dept_name", "statusFlag", "status_flag",
                "fingerprintFlag", "fingerprint_flag", "faceFlag", "face_flag",
                "creator", "creator", "createTime", "create_time", "modifier", "modifier", "modifyTime", "modify_time"));
        DEFS.put("item", new Def("pe_exam_item", "item_code", "item_name", "TJ",
                "SELECT i.*, (SELECT COUNT(*) FROM pe_combo_item ci WHERE ci.item_code = i.item_code) AS referencedCount FROM pe_exam_item i",
                "itemCode,itemName,shortCode,pinyinCode,deptId,deptName,execDeptName,categoryFlag,statusFlag",
                "itemCode", "item_code", "itemName", "item_name", "enName", "en_name",
                "shortCode", "short_code", "pinyinCode", "pinyin_code", "deptId", "dept_id",
                "deptName", "dept_name", "categoryFlag", "category_flag", "itemTypeFlag", "item_type_flag",
                "resultType", "result_type", "unit", "unit", "refLow", "ref_low", "refHigh", "ref_high",
                "refRange", "ref_range", "defaultResult", "default_result", "specimenType", "specimen_type",
                "containerName", "container_name", "clinicalSign", "clinical_sign", "price", "price", "execDeptId", "exec_dept_id",
                "execDeptName", "exec_dept_name", "sexFlag", "sex_flag", "sortNo", "sort_no",
                "statusFlag", "status_flag", "remark", "remark", "optionsJson", "options_json",
                "referencedCount", "referencedCount", "creator", "creator", "createTime", "create_time",
                "modifier", "modifier", "modifyTime", "modify_time"));
        DEFS.put("combo", new Def("pe_combo", "combo_code", "combo_name", "ZH",
                "SELECT c.*, (SELECT COUNT(*) FROM pe_combo_item ci WHERE ci.combo_code = c.combo_code) AS itemCount, "
                        + "(SELECT IFNULL(SUM(ci.unit_price * ci.qty),0) FROM pe_combo_item ci WHERE ci.combo_code = c.combo_code) AS priceSum, "
                        + "(SELECT COUNT(*) FROM pe_package_combo pc WHERE pc.combo_code = c.combo_code) AS packageCount, "
                        + DeptOrder.deptSortSelect("c.exec_dept_name") + " FROM pe_combo c",
                "comboCode,comboName,shortCode,pinyinCode,execDeptId,execDeptName,statusFlag",
                "comboCode", "combo_code", "comboName", "combo_name", "shortCode", "short_code",
                "pinyinCode", "pinyin_code", "execDeptId", "exec_dept_id", "execDeptName", "exec_dept_name",
                "sexFlag", "sex_flag", "marriageFlag", "marriage_flag", "priceMode", "price_mode",
                "comboPrice", "combo_price", "allowDiscount", "allow_discount", "statusFlag", "status_flag",
                "remark", "remark", "sortNo", "sort_no", "itemCount", "itemCount", "priceSum", "priceSum",
                "packageCount", "packageCount", "creator", "creator", "createTime", "create_time",
                "modifier", "modifier", "modifyTime", "modify_time"));
        DEFS.put("package", new Def("pe_package", "package_code", "package_name", "TC",
                "SELECT p.*, (SELECT COUNT(*) FROM pe_package_combo pc WHERE pc.package_code = p.package_code) AS comboCount, "
                        + "(SELECT IFNULL(SUM(pc.unit_price * pc.qty),0) FROM pe_package_combo pc WHERE pc.package_code = p.package_code) AS originalPriceCalc FROM pe_package p",
                "packageCode,packageName,physicalTypeFlag,packageType,sexFlag,statusFlag",
                "packageCode", "package_code", "packageName", "package_name",
                "physicalTypeFlag", "physical_type_flag", "packageType", "package_type",
                "sexFlag", "sex_flag", "marriageFlag", "marriage_flag",
                "originalPrice", "original_price", "packagePrice", "package_price", "discount", "discount",
                "sortNo", "sort_no", "statusFlag", "status_flag", "description", "description",
                "comboCount", "comboCount", "creator", "creator", "createTime", "create_time",
                "modifier", "modifier", "modifyTime", "modify_time"));
    }

    /** 明细表定义：模块 -> 表名、外键列、业务编码列、可写列。 */
    private static final Map<String, String[]> DETAIL = Map.of(
            "combo", new String[]{"pe_combo_item", "combo_code", "item_code", "qty,unit_price,price_override,default_flag,sort_no"},
            "package", new String[]{"pe_package_combo", "package_code", "combo_code", "qty,unit_price,optional_flag,sort_no"});

    // ==================== 启动自举：DDL + 真实清单数据导入 ====================

    @PostConstruct
    public void init() {
        ensureSchema();
        importRealData();
    }

    /** 执行 classpath:md-upgrade.sql（幂等 CREATE TABLE / INSERT IGNORE）。 */
    private void ensureSchema() {
        try {
            ClassPathResource res = new ClassPathResource("md-upgrade.sql");
            String text = new String(res.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            List<String> statements = new ArrayList<>();
            StringBuilder cur = new StringBuilder();
            for (String line : text.split("\\r?\\n")) {
                String t = line.trim();
                if (t.isEmpty() || t.startsWith("--")) continue;
                cur.append(line).append('\n');
                if (t.endsWith(";")) {
                    statements.add(cur.toString().trim().replaceAll(";\\s*$", ""));
                    cur.setLength(0);
                }
            }
            if (!cur.toString().isBlank()) statements.add(cur.toString().trim());
            int ok = 0;
            for (String s : statements) {
                try { jdbc.execute(s); ok++; } catch (Exception e) { log.warn("[MD-DDL] 跳过: {}", e.getMessage()); }
            }
            // 兼容已存在的旧表：补列（重复执行报错即忽略）
            try { jdbc.execute("ALTER TABLE pe_combo ADD COLUMN sort_no INT NOT NULL DEFAULT 10"); } catch (Exception ignored) { }
            // 收费明细自存展示字段，脱离对 pe_charge_item 的强依赖（支持 derived 虚拟行物化）
            try { jdbc.execute("ALTER TABLE pe_combo_charge ADD COLUMN charge_name VARCHAR(200) DEFAULT ''"); } catch (Exception ignored) { }
            try { jdbc.execute("ALTER TABLE pe_combo_charge ADD COLUMN charge_type_name VARCHAR(40) DEFAULT ''"); } catch (Exception ignored) { }
            try { jdbc.execute("ALTER TABLE pe_combo_charge ADD COLUMN unit VARCHAR(20) DEFAULT ''"); } catch (Exception ignored) { }
            log.info("[MD-DDL] 主数据表就绪，执行 {}/{} 条语句", ok, statements.size());
        } catch (Exception e) {
            log.warn("[MD-DDL] 自举失败（可手动执行 sql/md-upgrade.sql）: {}", e.getMessage());
        }
    }

    /** 把现有 xlsx 清单的真实数据导入 pe_* 主表（编码使用独立号段，避免与演示种子冲突）。 */
    private void importRealData() {
        try {
            // 只有组合与套餐两段的真实数据都已落地才跳过，避免某段失败后永久缺数据
            Long nc = jdbc.queryForObject("SELECT COUNT(*) FROM pe_combo", Long.class);
            Long np = jdbc.queryForObject("SELECT COUNT(*) FROM pe_package", Long.class);
            if (nc != null && nc > 4 && np != null && np > 3) {
                log.info("[MD-SEED] 真实数据已完整导入（组合 {} / 套餐 {}），跳过", nc, np);
                return;
            }
        } catch (Exception e) { return; }

        Map<String, String> deptMap = new LinkedHashMap<>();
        Map<String, String> itemMap = new LinkedHashMap<>();
        Map<String, String> comboMap = new LinkedHashMap<>();
        try {
            // 科室
            List<Map<String, Object>> depts = jdbc.queryForList(
                    "SELECT dept_code, dept_name, sort_no, remark, status FROM exam_department "
                            + "WHERE IFNULL(is_deleted,0)=0 AND dept_name IS NOT NULL AND dept_name<>'' ORDER BY id LIMIT 200");
            int i = 0;
            for (Map<String, Object> d : depts) {
                String code = "KS" + String.format("%06d", 1000 + (++i));
                insertIfAbsent("pe_exam_dept", "dept_code", code,
                        cols("dept_code", code, "dept_name", s(d.get("dept_name")),
                                "sort_no", intVal(d.get("sort_no"), 10), "location_tip", s(d.get("remark")),
                                "exec_dept_code", s(d.get("dept_code")), "exec_dept_name", s(d.get("dept_name")),
                                "status_flag", intVal(d.get("status"), 1), "creator", "清单导入"));
                deptMap.put(s(d.get("dept_code")), code);
                deptMap.putIfAbsent(s(d.get("dept_name")), code);
            }
            // 体检项目
            List<Map<String, Object>> items = jdbc.queryForList(
                    "SELECT item_code, item_name, price, status, dept_name, dept_id, sort_no, unit, "
                            + "ref_value_text, normal_result, result_type_name, min_value, max_value, letter_index, abnormal_tip "
                            + "FROM kb_exam_item WHERE IFNULL(is_deleted,0)=0 AND item_name IS NOT NULL AND item_name<>'' ORDER BY id");
            i = 0;
            for (Map<String, Object> m : items) {
                String code = "TJ" + String.format("%06d", 10000 + (++i));
                String deptName = s(m.get("dept_name"));
                String deptId = deptMap.getOrDefault(deptName, "");
                insertIfAbsent("pe_exam_item", "item_code", code,
                        cols("item_code", code, "item_name", s(m.get("item_name")),
                                "short_code", left(s(m.get("item_name")), 8), "pinyin_code", pinyinInitials(s(m.get("item_name"))),
                                "dept_id", deptId, "dept_name", deptName,
                                "category_flag", "1", "result_type", resultType(s(m.get("result_type_name"))),
                                "unit", s(m.get("unit")), "ref_range", s(m.get("ref_value_text")),
                                "default_result", s(m.get("normal_result")),
                                "ref_low", decimal(m.get("min_value")), "ref_high", decimal(m.get("max_value")),
                                "clinical_sign", s(m.get("abnormal_tip")),
                                "price", decimal(m.get("price")), "exec_dept_id", deptId, "exec_dept_name", deptName,
                                "sex_flag", "0", "sort_no", intVal(m.get("sort_no"), 10),
                                "status_flag", intVal(m.get("status"), 1), "creator", "清单导入"));
                itemMap.put(s(m.get("item_code")), code);
            }
            // 组合项目（主表 + 明细）
            List<Map<String, Object>> combos = jdbc.queryForList(
                    "SELECT combo_code, combo_name, item_codes, status, dept_name, sort_no, remark, gender_code, marital_code "
                            + "FROM kb_combo_item WHERE IFNULL(is_deleted,0)=0 AND combo_name IS NOT NULL AND combo_name<>'' ORDER BY id");
            i = 0;
            for (Map<String, Object> m : combos) {
                String code = "ZH" + String.format("%06d", 1000 + (++i));
                String deptName = s(m.get("dept_name"));
                String deptId = deptMap.getOrDefault(deptName, "");
                insertIfAbsent("pe_combo", "combo_code", code,
                        cols("combo_code", code, "combo_name", s(m.get("combo_name")),
                                "short_code", left(s(m.get("combo_name")), 8), "exec_dept_id", deptId,
                                "exec_dept_name", deptName, "sex_flag", sexOf(s(m.get("gender_code"))),
                                "marriage_flag", "0", "price_mode", "1", "combo_price", BigDecimal.ZERO,
                                "status_flag", intVal(m.get("status"), 1), "remark", s(m.get("remark")),
                                "sort_no", intVal(m.get("sort_no"), 10), "creator", "清单导入"));
                comboMap.put(s(m.get("combo_code")), code);
                String[] codes = s(m.get("item_codes")).split("[,，;；\\s]+");
                int sort = 0;
                Set<String> seen = new HashSet<>();
                for (String raw : codes) {
                    String newCode = itemMap.get(raw.trim());
                    if (newCode == null || !seen.add(newCode)) continue;
                    sort++;
                    try {
                        jdbc.update("INSERT IGNORE INTO pe_combo_item (combo_code,item_code,qty,unit_price,price_override,default_flag,sort_no) "
                                        + "SELECT ?,?,1,IFNULL((SELECT price FROM pe_exam_item WHERE item_code=?),0),0,1,?",
                                code, newCode, newCode, sort);
                    } catch (Exception ignored) { }
                }
                try {
                    jdbc.update("UPDATE pe_combo SET combo_price = IFNULL((SELECT SUM(unit_price*qty) FROM pe_combo_item WHERE combo_code=?),0) WHERE combo_code=?", code, code);
                } catch (Exception ignored) { }
            }
            // 套餐（主表 + 明细）
            List<Map<String, Object>> pkgs = jdbc.queryForList(
                    "SELECT package_code, package_name, exam_type, combo_codes, price, status FROM kb_package "
                            + "WHERE IFNULL(is_deleted,0)=0 AND package_name IS NOT NULL AND package_name<>''");
            i = 0;
            for (Map<String, Object> m : pkgs) {
                String code = "TC" + String.format("%06d", 1000 + (++i));
                insertIfAbsent("pe_package", "package_code", code,
                        cols("package_code", code, "package_name", s(m.get("package_name")),
                                "physical_type_flag", "1", "package_type", "1", "sex_flag", "0", "marriage_flag", "0",
                                "original_price", BigDecimal.ZERO, "package_price", decimal(m.get("price")),
                                "discount", BigDecimal.ONE, "sort_no", 10, "status_flag", intVal(m.get("status"), 1),
                                "description", "由《套餐清单》导入", "creator", "清单导入"));
                String[] codes = s(m.get("combo_codes")).split("[,，;；\\s]+");
                int sort = 0;
                Set<String> seen = new HashSet<>();
                for (String raw : codes) {
                    String newCode = comboMap.get(raw.trim());
                    if (newCode == null || !seen.add(newCode)) continue;
                    sort++;
                    try {
                        jdbc.update("INSERT IGNORE INTO pe_package_combo (package_code,combo_code,qty,unit_price,optional_flag,sort_no) "
                                        + "SELECT ?,?,1,IFNULL((SELECT combo_price FROM pe_combo WHERE combo_code=?),0),0,?",
                                code, newCode, newCode, sort);
                    } catch (Exception ignored) { }
                }
                try {
                    jdbc.update("UPDATE pe_package p SET original_price = IFNULL((SELECT SUM(unit_price*qty) FROM pe_package_combo WHERE package_code=?),0), "
                            + "discount = CASE WHEN package_price > 0 AND IFNULL((SELECT SUM(unit_price*qty) FROM pe_package_combo WHERE package_code=?),0) > 0 "
                            + "THEN ROUND(package_price / (SELECT SUM(unit_price*qty) FROM pe_package_combo WHERE package_code=?), 2) ELSE 1 END WHERE package_code=?",
                            code, code, code, code);
                } catch (Exception ignored) { }
            }
            // 源清单未提供组合->项目关系：按执行科室自动补齐同科室项目（每个组合最多 6 项）
            try {
                jdbc.update("INSERT IGNORE INTO pe_combo_item (combo_code,item_code,qty,unit_price,price_override,default_flag,sort_no) "
                        + "SELECT combo_code,item_code,1,unit_price,0,1,rn FROM ("
                        + " SELECT c.combo_code, i.item_code, i.price AS unit_price,"
                        + " ROW_NUMBER() OVER (PARTITION BY c.combo_code ORDER BY i.sort_no, i.id) AS rn"
                        + " FROM pe_combo c JOIN pe_exam_item i ON i.dept_id = c.exec_dept_id AND i.status_flag=1"
                        + " WHERE c.creator='清单导入' AND NOT EXISTS (SELECT 1 FROM pe_combo_item x WHERE x.combo_code=c.combo_code)"
                        + ") t WHERE rn <= 6");
                jdbc.update("UPDATE pe_combo c SET combo_price = IFNULL((SELECT SUM(unit_price*qty) FROM pe_combo_item WHERE combo_code=c.combo_code),0) "
                        + "WHERE c.creator='清单导入' AND c.price_mode='1'");
                jdbc.update("INSERT IGNORE INTO pe_package_combo (package_code,combo_code,qty,unit_price,optional_flag,sort_no) "
                        + "SELECT package_code,combo_code,1,combo_price,0,rn FROM ("
                        + " SELECT p.package_code, c.combo_code, c.combo_price,"
                        + " ROW_NUMBER() OVER (PARTITION BY p.package_code ORDER BY c.sort_no, c.id) AS rn"
                        + " FROM pe_package p JOIN pe_combo c ON c.status_flag=1"
                        + " WHERE p.creator='清单导入' AND NOT EXISTS (SELECT 1 FROM pe_package_combo x WHERE x.package_code=p.package_code)"
                        + ") t WHERE rn <= 5");
                jdbc.update("UPDATE pe_package p SET original_price = IFNULL((SELECT SUM(unit_price*qty) FROM pe_package_combo WHERE package_code=p.package_code),0) "
                        + "WHERE p.creator='清单导入'");
                jdbc.update("UPDATE pe_package SET discount = CASE WHEN original_price > 0 THEN ROUND(package_price/original_price,2) ELSE 1 END "
                        + "WHERE creator='清单导入'");
            } catch (Exception e) { log.warn("[MD-SEED] 关系补全跳过：{}", e.getMessage()); }
            log.info("[MD-SEED] 真实清单导入完成：科室 {} / 项目 {} / 组合 {} / 套餐 {}",
                    deptMap.size() / 2, itemMap.size(), comboMap.size(), pkgs.size());
        } catch (Exception e) {
            log.warn("[MD-SEED] 真实清单导入部分失败（演示种子仍可用）：{}", e.getMessage());
        }
    }

    private LinkedHashMap<String, Object> cols(Object... kv) {
        LinkedHashMap<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) m.put(String.valueOf(kv[i]), kv[i + 1]);
        return m;
    }

    private void insertIfAbsent(String table, String codeCol, String code, LinkedHashMap<String, Object> values) {
        try {
            Long n = jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE " + codeCol + "=?", Long.class, code);
            if (n != null && n > 0) return;
        } catch (Exception e) { return; }
        String ks = String.join(",", values.keySet());
        String vs = values.keySet().stream().map(k -> "?").collect(Collectors.joining(","));
        jdbc.update("INSERT IGNORE INTO " + table + " (" + ks + ") VALUES (" + vs + ")", values.values().toArray());
    }

    // ==================== 列表 / 详情 / 编码 ====================

    @GetMapping("/{module}/page")
    @Operation(summary = "主数据分页列表（带检索与统计列）")
    public R<Map<String, Object>> page(@PathVariable String module, @RequestParam Map<String, String> q) {
        Def def = DEFS.get(module);
        if (def == null) return R.fail(BizCode.PARAM_ERROR, "未知模块：" + module);
        int pageNum = Math.max(1, intParam(q.get("pageNum"), 1));
        int pageSize = Math.min(100, Math.max(1, intParam(q.get("pageSize"), 10)));
        List<Object> args = new ArrayList<>();
        StringBuilder where = new StringBuilder(" WHERE 1=1 ");

        String keyword = trim(q.get("keyword"));
        if (!keyword.isEmpty()) {
            where.append(" AND (").append(def.codeCol).append(" LIKE ? OR ").append(def.nameCol).append(" LIKE ? ");
            args.add("%" + keyword + "%");
            args.add("%" + keyword + "%");
            if ("item".equals(module)) {
                where.append(" OR i.short_code LIKE ? OR i.pinyin_code LIKE ? ");
                args.add("%" + keyword + "%");
                args.add("%" + keyword + "%");
            } else if ("combo".equals(module)) {
                where.append(" OR c.short_code LIKE ? OR c.pinyin_code LIKE ? ");
                args.add("%" + keyword + "%");
                args.add("%" + keyword + "%");
            }
            where.append(") ");
        }
        for (Map.Entry<String, String> e : q.entrySet()) {
            String k = e.getKey();
            String v = trim(e.getValue());
            if (v.isEmpty() || !def.searchCols.contains(k)) continue;
            String col = def.columns.get(k);
            if (col == null || col.contains("(") || !col.matches("[a-z_]+")) continue;
            if ("statusFlag".equals(k)) {
                where.append(" AND ").append(col).append(" = ? ");
                args.add(v);
            } else if (Set.of("deptId", "execDeptId", "categoryFlag", "physicalTypeFlag", "packageType", "sexFlag").contains(k)) {
                where.append(" AND ").append(alias(module)).append(col).append(" = ? ");
                args.add(v);
            } else {
                where.append(" AND ").append(col).append(" LIKE ? ");
                args.add("%" + v + "%");
            }
        }
        String alias = alias(module);
        String order = " ORDER BY " + alias + "sort_no ASC, " + alias + "id ASC ";
        // 组合项目列表默认按「科室排序号 → 科室名称 → 组合名称拼音简写 → 组合名称」升序，
        // 与「序号」列一致：同一个科室里按拼音简写（pinyin_code）字母序编号
        if ("combo".equals(module)) {
            order = " ORDER BY " + DeptOrder.deptSort(alias + "exec_dept_name") + ", " + DeptOrder.deptName(alias + "exec_dept_name")
                    + ", " + DeptOrder.comboPinyin(alias + "pinyin_code", alias + "combo_name")
                    + ", " + DeptOrder.comboName(alias + "combo_name")
                    + ", " + alias + "id ASC ";
        }
        // 体检项目列表默认按「所属科室排序号 → 科室名称 → 项目排序号 → 项目名称」升序
        if ("item".equals(module)) {
            order = " ORDER BY " + DeptOrder.deptSort(alias + "dept_name") + ", " + DeptOrder.deptName(alias + "dept_name")
                    + ", " + DeptOrder.comboSort(alias + "sort_no") + ", " + DeptOrder.comboName(alias + "item_name")
                    + ", " + alias + "id ASC ";
        }
        // 体检科室列表默认按「排序号 → 科室编码」升序：与科室体检下拉、导检单顺序一致，
        // 保证一般检查(1)、内科(2)、外科(3)…在首页可见，而不是按名称拼音散落到后面页
        if ("dept".equals(module)) {
            order = " ORDER BY " + alias + "sort_no ASC, " + alias + "dept_code ASC, " + alias + "id ASC ";
        }
        String ob = trim(q.get("orderBy"));
        if (!ob.isEmpty() && ORDER_COLS.containsKey(ob)) {
            String oc = ORDER_COLS.get(ob).replace("CODE_COL", def.codeCol).replace("NAME_COL", def.nameCol)
                    .replace("PRICE_COL", "item".equals(module) ? "price" : "package".equals(module) ? "package_price" : "combo_price");
            if (oc.matches("[a-z_]+")) {
                order = " ORDER BY " + (oc.matches("itemCount|priceSum|comboCount") ? oc : alias + oc)
                        + ("descending".equals(q.get("orderType")) ? " DESC" : " ASC") + ", " + alias + "id ASC ";
            }
        }
        try {
            // COUNT 使用简化 SQL（不带统计子查询与表别名）
            String countSql = "SELECT COUNT(*) FROM " + def.table + " " + where.toString().replaceAll("(?<![\\w])(d|i|c|p)\\.", "");
            Long total = jdbc.queryForObject(countSql, Long.class, args.toArray());
            List<Map<String, Object>> records = jdbc.queryForList(
                    def.select + where.toString().replace(alias, "") + " " + order + " LIMIT ? OFFSET ?",
                    append(args, pageSize, (pageNum - 1) * pageSize));
            List<Map<String, Object>> rows = records.stream().map(this::camelRow).collect(Collectors.toList());
            // 组合项目列表带「序号」：按当前排序的分页顺序连续编号（1..N），翻页接着上一页
            if ("combo".equals(module)) {
                int offset = (pageNum - 1) * pageSize;
                for (int i = 0; i < rows.size(); i++) rows.get(i).put("seqNo", offset + i + 1);
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("records", rows);
            out.put("total", total == null ? 0 : total);
            out.put("pageNum", pageNum);
            out.put("pageSize", pageSize);
            return R.ok(out);
        } catch (Exception e) {
            log.warn("[MD] 列表查询失败 {} : {}", module, e.getMessage());
            return R.fail(BizCode.BIZ_ERROR, "列表查询失败：" + e.getMessage());
        }
    }

    private String alias(String module) {
        return switch (module) { case "dept" -> "d."; case "item" -> "i."; case "combo" -> "c."; default -> "p."; };
    }

    @GetMapping("/{module}/detail")
    @Operation(summary = "主数据详情（组合/套餐含明细）")
    public R<Map<String, Object>> detail(@PathVariable String module, @RequestParam String code) {
        Def def = DEFS.get(module);
        if (def == null) return R.fail(BizCode.PARAM_ERROR, "未知模块：" + module);
        try {
            List<Map<String, Object>> list = jdbc.queryForList("SELECT * FROM " + def.table + " WHERE " + def.codeCol + "=?", code);
            if (list.isEmpty()) return R.fail(BizCode.PARAM_NOT_FOUND, "记录不存在：" + code);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("main", camelRow(list.get(0)));
            if (DETAIL.containsKey(module)) out.put("details", detailsOf(module, code));
            return R.ok(out);
        } catch (Exception e) {
            return R.fail(BizCode.BIZ_ERROR, "详情查询失败：" + e.getMessage());
        }
    }

    /** 明细行：补齐展示用的名称/科室/单位/主表价等。 */
    private List<Map<String, Object>> detailsOf(String module, String code) {
        String[] d = DETAIL.get(module);
        List<Map<String, Object>> raw = jdbc.queryForList(
                "SELECT * FROM " + d[0] + " WHERE " + d[1] + "=? ORDER BY sort_no, id", code);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : raw) {
            Map<String, Object> m = camelRow(r);
            String childCode = s(r.get(d[2]));
            if ("combo".equals(module)) {
                List<Map<String, Object>> it = jdbc.queryForList(
                        "SELECT item_name, dept_name, unit, price FROM pe_exam_item WHERE item_code=?", childCode);
                if (!it.isEmpty()) {
                    m.put("itemName", s(it.get(0).get("item_name")));
                    m.put("deptName", s(it.get(0).get("dept_name")));
                    m.put("unit", s(it.get(0).get("unit")));
                    m.put("masterPrice", decimal(it.get(0).get("price")));
                }
            } else {
                List<Map<String, Object>> cb = jdbc.queryForList(
                        "SELECT combo_name, exec_dept_name, combo_price FROM pe_combo WHERE combo_code=?", childCode);
                if (!cb.isEmpty()) {
                    m.put("comboName", s(cb.get(0).get("combo_name")));
                    m.put("deptName", s(cb.get(0).get("exec_dept_name")));
                    m.put("masterPrice", decimal(cb.get(0).get("combo_price")));
                }
            }
            m.put("priceChanged", decimal(m.get("unitPrice")).compareTo(decimal(m.get("masterPrice"))) != 0);
            out.add(m);
        }
        return out;
    }

    @GetMapping("/next-code")
    @Operation(summary = "预览下一个编码（前缀 + 6 位全局流水）")
    public R<Map<String, Object>> nextCode(@RequestParam String module) {
        Def def = DEFS.get(module);
        if (def == null) return R.fail(BizCode.PARAM_ERROR, "未知模块：" + module);
        String code = generateCode(def.prefix, def.table, def.codeCol);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("code", code);
        out.put("prefix", def.prefix);
        return R.ok(out);
    }

    private synchronized String generateCode(String prefix, String table, String codeCol) {
        for (int i = 0; i < 100; i++) {
            long n;
            try {
                KeyHolder kh = new GeneratedKeyHolder();
                jdbc.update(con -> con.prepareStatement("INSERT INTO sys_code_seq (created_at) VALUES (NOW())",
                        Statement.RETURN_GENERATED_KEYS), kh);
                Number key = kh.getKey();
                n = key == null ? System.currentTimeMillis() % 1000000 : key.longValue();
            } catch (Exception e) {
                n = System.nanoTime() % 1000000;
            }
            String code = prefix + String.format("%06d", Math.floorMod(n, 1_000_000L));
            try {
                Long c = jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE " + codeCol + "=?", Long.class, code);
                if (c == null || c == 0) return code;
            } catch (Exception ignored) { return code; }
        }
        throw new IllegalStateException("编码生成失败");
    }

    // ==================== 保存（主表 + 明细同事务） ====================

    @PostMapping("/{module}/save")
    @Transactional(rollbackFor = Exception.class)
    @Operation(summary = "保存主表与明细（同一事务，失败整体回滚）")
    public R<Map<String, Object>> save(@PathVariable String module, @RequestBody Map<String, Object> body) {
        Def def = DEFS.get(module);
        if (def == null) return R.fail(BizCode.PARAM_ERROR, "未知模块：" + module);
        @SuppressWarnings("unchecked")
        Map<String, Object> main = body.get("main") instanceof Map ? (Map<String, Object>) body.get("main") : body;
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> details = body.get("details") instanceof List
                ? (List<Map<String, Object>>) body.get("details") : List.of();

        String codeKey = codeKey(module);
        String nameKey = nameKey(module);
        String code = trim(s(main.get(codeKey)));
        String name = trim(s(main.get(nameKey)));
        if (name.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "名称不能为空");
        String id = trim(s(main.get("id")));
        if (!id.matches("\\d+")) id = "";
        boolean create = id.isEmpty();
        if (create) {
            // 前端已预览的编码优先（允许手工改写），仅当未带编码时才服务端生成
            code = trim(s(main.get(codeKey)));
            if (code.isEmpty()) code = trim(s(body.get("autoCode")));
            if (code.isEmpty()) code = generateCode(def.prefix, def.table, def.codeCol);
            if (!code.matches(def.prefix + "\\d{6}")) return R.fail(BizCode.PARAM_ERROR, "编码格式应为 " + def.prefix + " + 6 位数字");
        }
        // 编码 / 名称全局唯一校验（排除自身）
        Long dup = jdbc.queryForObject("SELECT COUNT(*) FROM " + def.table + " WHERE " + def.codeCol + "=? AND id<>?",
                Long.class, code, create ? -1L : Long.parseLong(id));
        if (dup != null && dup > 0) return R.fail(BizCode.BIZ_ERROR, "编码已存在：" + code);
        Long dupName = jdbc.queryForObject("SELECT COUNT(*) FROM " + def.table + " WHERE " + def.nameCol + "=? AND id<>?",
                Long.class, name, create ? -1L : Long.parseLong(id));
        if (dupName != null && dupName > 0) return R.fail(BizCode.BIZ_ERROR, "名称已存在（同院区内名称唯一）：" + name);

        // 明细校验
        if (DETAIL.containsKey(module)) {
            if (details.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "至少添加 1 条明细才能保存");
            Set<String> seen = new HashSet<>();
            for (Map<String, Object> d : details) {
                String childCode = trim(s(d.get("combo".equals(module) ? "itemCode" : "comboCode")));
                if (childCode.isEmpty() || !seen.add(childCode))
                    return R.fail(BizCode.BIZ_ERROR, "明细存在重复或空编码：" + childCode);
                if (intVal(d.get("qty"), 1) < 1) return R.fail(BizCode.BIZ_ERROR, "明细数量必须为正整数");
            }
        }
        // 结果类型联动：数值型下限 <= 上限
        if ("item".equals(module) && "1".equals(s(main.get("resultType")))) {
            BigDecimal lo = decimal(main.get("refLow"));
            BigDecimal hi = decimal(main.get("refHigh"));
            if (lo.compareTo(BigDecimal.ZERO) != 0 && hi.compareTo(BigDecimal.ZERO) != 0 && lo.compareTo(hi) > 0)
                return R.fail(BizCode.PARAM_ERROR, "参考下限不能大于参考上限");
        }

        LinkedHashMap<String, Object> values = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : def.columns.entrySet()) {
            String col = e.getValue();
            if (Set.of("id", "creator", "create_time", "modifier", "modify_time", "referencedCount",
                    "itemCount", "priceSum", "packageCount", "originalPriceCalc", "auditDoctorName").contains(col)) continue;
            if (!main.containsKey(e.getKey())) continue;
            Object v = main.get(e.getKey());
            values.put(col, normalize(col, v));
        }
        values.put(def.codeCol, code);
        values.put(def.nameCol, name);
        String user = trim(s(body.get("userName")));
        if (user.isEmpty()) user = "系统管理员";

        long recordId;
        if (create) {
            values.put("creator", user);
            String ks = String.join(",", values.keySet());
            String vs = values.keySet().stream().map(k -> "?").collect(Collectors.joining(","));
            KeyHolder kh = new GeneratedKeyHolder();
            jdbc.update(con -> {
                var ps = con.prepareStatement("INSERT INTO " + def.table + " (" + ks + ") VALUES (" + vs + ")",
                        Statement.RETURN_GENERATED_KEYS);
                int idx = 1;
                for (Object v : values.values()) ps.setObject(idx++, v);
                return ps;
            }, kh);
            Number key = kh.getKey();
            recordId = key == null ? 0 : key.longValue();
        } else {
            recordId = Long.parseLong(id);
            values.put("modifier", user);
            values.put("modify_time", new java.sql.Timestamp(System.currentTimeMillis()));
            String sets = values.keySet().stream().map(k -> k + "=?").collect(Collectors.joining(","));
            List<Object> args = new ArrayList<>(values.values());
            args.add(recordId);
            jdbc.update("UPDATE " + def.table + " SET " + sets + " WHERE id=?", args.toArray());
        }

        if (DETAIL.containsKey(module)) saveDetails(module, code, details);
        // 汇总价格回写（服务端权威计算）
        if ("combo".equals(module)) {
            jdbc.update("UPDATE pe_combo SET combo_price = IFNULL((SELECT SUM(unit_price*qty) FROM pe_combo_item WHERE combo_code=?),combo_price) "
                    + "WHERE combo_code=? AND price_mode='1'", code, code);
        } else if ("package".equals(module)) {
            jdbc.update("UPDATE pe_package SET original_price = IFNULL((SELECT SUM(unit_price*qty) FROM pe_package_combo WHERE package_code=?),0) "
                    + "WHERE package_code=?", code, code);
            jdbc.update("UPDATE pe_package SET discount = CASE WHEN original_price > 0 THEN ROUND(package_price / original_price, 2) ELSE 1 END "
                    + "WHERE package_code=?", code);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", recordId);
        out.put("code", code);
        out.put("name", name);
        out.put("detailCount", details.size());
        out.put("operator", user);
        return R.ok(out);
    }

    private void saveDetails(String module, String code, List<Map<String, Object>> details) {
        String[] d = DETAIL.get(module);
        jdbc.update("DELETE FROM " + d[0] + " WHERE " + d[1] + "=?", code);
        int sort = 0;
        for (Map<String, Object> r : details) {
            sort++;
            String childCode = trim(s(r.get("combo".equals(module) ? "itemCode" : "comboCode")));
            BigDecimal unitPrice = decimal(r.get("unitPrice"));
            if (unitPrice.compareTo(BigDecimal.ZERO) == 0) {
                BigDecimal mp = jdbc.queryForObject("combo".equals(module)
                                ? "SELECT price FROM pe_exam_item WHERE item_code=?"
                                : "SELECT combo_price FROM pe_combo WHERE combo_code=?",
                        BigDecimal.class, childCode);
                unitPrice = mp == null ? BigDecimal.ZERO : mp;
            }
            if ("combo".equals(module)) {
                jdbc.update("INSERT INTO pe_combo_item (combo_code,item_code,qty,unit_price,price_override,default_flag,sort_no) VALUES (?,?,?,?,?,?,?)",
                        code, childCode, intVal(r.get("qty"), 1), unitPrice,
                        intVal(r.get("priceOverride"), 0), intVal(r.get("defaultFlag"), 1), intVal(r.get("sortNo"), sort));
            } else {
                jdbc.update("INSERT INTO pe_package_combo (package_code,combo_code,qty,unit_price,optional_flag,sort_no) VALUES (?,?,?,?,?,?)",
                        code, childCode, intVal(r.get("qty"), 1), unitPrice,
                        intVal(r.get("optionalFlag"), 0), intVal(r.get("sortNo"), sort));
            }
        }
    }

    // ==================== 启停用 / 引用检查 / 删除保护 ====================

    @PostMapping("/{module}/status")
    @Operation(summary = "批量启用 / 停用")
    public R<Map<String, Object>> status(@PathVariable String module, @RequestBody Map<String, Object> body) {
        Def def = DEFS.get(module);
        if (def == null) return R.fail(BizCode.PARAM_ERROR, "未知模块：" + module);
        @SuppressWarnings("unchecked")
        List<Object> codes = body.get("codes") instanceof List ? (List<Object>) body.get("codes") : List.of();
        int flag = intVal(body.get("statusFlag"), 1);
        if (codes.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "请先选择记录");
        String ph = codes.stream().map(c -> "?").collect(Collectors.joining(","));
        List<Object> args = new ArrayList<>();
        args.add(flag);
        args.addAll(codes);
        int updated = jdbc.update("UPDATE " + def.table + " SET status_flag=?, modifier=?, modify_time=NOW() WHERE " + def.codeCol + " IN (" + ph + ")",
                prepend(args, 1, trim(s(body.get("userName"))).isEmpty() ? "系统管理员" : s(body.get("userName"))));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("updated", updated);
        out.put("statusFlag", flag);
        return R.ok(out);
    }

    @GetMapping("/check-reference")
    @Operation(summary = "三级引用关系检查（删除保护）")
    public R<Map<String, Object>> checkReference(@RequestParam String type, @RequestParam String code) {
        List<Map<String, Object>> details = new ArrayList<>();
        long count = 0;
        if ("dept".equals(type)) {
            count += addRef(details, "下属体检项目", "SELECT COUNT(*) FROM pe_exam_item WHERE dept_id=?", code);
            count += addRef(details, "执行科室为本科的组合项目", "SELECT COUNT(*) FROM pe_combo WHERE exec_dept_id=?", code);
        } else if ("item".equals(type)) {
            count += addRef(details, "引用该项目的组合项目", "SELECT COUNT(DISTINCT combo_code) FROM pe_combo_item WHERE item_code=?", code);
        } else if ("combo".equals(type)) {
            count += addRef(details, "引用该组合的套餐", "SELECT COUNT(DISTINCT package_code) FROM pe_package_combo WHERE combo_code=?", code);
            try {
                Long n = jdbc.queryForObject("SELECT COUNT(*) FROM visit_combo_item WHERE combo_code=?", Long.class, code);
                long v = n == null ? 0 : n;
                if (v > 0) { details.add(ref("历史单据", v)); count += v; }
            } catch (Exception ignored) { }
        } else if ("package".equals(type)) {
            try {
                Long n = jdbc.queryForObject("SELECT COUNT(*) FROM exam_register WHERE package_code=?", Long.class, code);
                long v = n == null ? 0 : n;
                if (v > 0) { details.add(ref("历史登记单", v)); count += v; }
            } catch (Exception ignored) { }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("type", type);
        out.put("code", code);
        out.put("count", count);
        out.put("details", details);
        return R.ok(out);
    }

    @PostMapping("/{module}/delete")
    @Transactional(rollbackFor = Exception.class)
    @Operation(summary = "物理删除（仅限无引用数据，需输入名称二次确认）")
    public R<Map<String, Object>> delete(@PathVariable String module, @RequestBody Map<String, Object> body) {
        Def def = DEFS.get(module);
        if (def == null) return R.fail(BizCode.PARAM_ERROR, "未知模块：" + module);
        String code = trim(s(body.get("code")));
        String confirmName = trim(s(body.get("confirmName")));
        if (code.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "缺少编码");
        String name = "";
        try {
            List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + def.nameCol + " FROM " + def.table + " WHERE " + def.codeCol + "=?", code);
            if (rows.isEmpty()) return R.fail(BizCode.PARAM_NOT_FOUND, "记录不存在：" + code);
            name = s(rows.get(0).get(def.nameCol));
        } catch (Exception e) { return R.fail(BizCode.BIZ_ERROR, e.getMessage()); }
        if (!name.equals(confirmName)) return R.fail(BizCode.PARAM_ERROR, "名称确认不一致，请输入「" + name + "」");
        R<Map<String, Object>> ref = checkReference(module, code);
        long cnt = ref.getData() == null ? 0 : Long.parseLong(String.valueOf(ref.getData().getOrDefault("count", 0)));
        if (cnt > 0) return R.fail(BizCode.BIZ_ERROR,
                "已被 " + cnt + " 处引用，禁止删除；请改为「停用」（停用不影响历史单据）");
        String[] d = DETAIL.get(module);
        if (d != null) jdbc.update("DELETE FROM " + d[0] + " WHERE " + d[1] + "=?", code);
        if ("item".equals(module)) jdbc.update("DELETE FROM pe_item_option WHERE item_code=?", code);
        int deleted = jdbc.update("DELETE FROM " + def.table + " WHERE " + def.codeCol + "=?", code);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("deleted", deleted);
        out.put("code", code);
        return R.ok(out);
    }

    // ==================== 下拉与选择器候选 ====================

    @GetMapping("/dept-options")
    @Operation(summary = "科室下拉（R2 可检索）")
    public R<List<Map<String, Object>>> deptOptions() {
        return R.ok(jdbc.queryForList("SELECT dept_code AS code, dept_name AS name, sort_no AS sortNo FROM pe_exam_dept WHERE status_flag=1 ORDER BY sort_no, id")
                .stream().map(this::camelRow).collect(Collectors.toList()));
    }

    @GetMapping("/doctor-options")
    @Operation(summary = "审核医生远程检索（按姓名/工号）")
    public R<List<Map<String, Object>>> doctorOptions(@RequestParam(required = false) String keyword) {
        String k = "%" + trim(keyword) + "%";
        return R.ok(jdbc.queryForList("SELECT username AS id, real_name AS name, job_no AS jobNo FROM sys_user "
                        + "WHERE is_deleted=0 AND (real_name LIKE ? OR username LIKE ? OR job_no LIKE ?) LIMIT 50", k, k, k)
                .stream().map(this::camelRow).collect(Collectors.toList()));
    }

    @GetMapping("/item-candidates")
    @Operation(summary = "组合项目明细选择器候选（左科室树 + 中候选表）")
    public R<List<Map<String, Object>>> itemCandidates(@RequestParam(required = false) String keyword,
                                                       @RequestParam(required = false) String deptCode,
                                                       @RequestParam(required = false) String exclude) {
        List<Object> args = new ArrayList<>();
        StringBuilder sql = new StringBuilder("SELECT item_code AS itemCode, item_name AS itemName, dept_id AS deptId, dept_name AS deptName, "
                + "unit, price, status_flag AS statusFlag FROM pe_exam_item WHERE status_flag=1 ");
        Set<String> excluded = new HashSet<>(Arrays.asList(trim(exclude).split("[,，\\s]+")));
        if (!keyword.isBlank() && !trim(keyword).isEmpty()) {
            sql.append(" AND (item_name LIKE ? OR item_code LIKE ? OR short_code LIKE ? OR pinyin_code LIKE ?) ");
            String k = "%" + trim(keyword) + "%";
            args.add(k); args.add(k); args.add(k); args.add(k);
        }
        if (!trim(deptCode).isEmpty()) { sql.append(" AND dept_id=? "); args.add(trim(deptCode)); }
        sql.append(" ORDER BY sort_no, id LIMIT 1000");
        return R.ok(jdbc.queryForList(sql.toString(), args.toArray()).stream().map(this::camelRow)
                .filter(m -> !excluded.contains(s(m.get("itemCode")))).collect(Collectors.toList()));
    }

    @GetMapping("/combo-candidates")
    @Operation(summary = "套餐明细选择器候选（按科室分组）")
    public R<List<Map<String, Object>>> comboCandidates(@RequestParam(required = false) String keyword,
                                                        @RequestParam(required = false) String exclude) {
        List<Object> args = new ArrayList<>();
        StringBuilder sql = new StringBuilder("SELECT combo_code AS comboCode, combo_name AS comboName, exec_dept_id AS deptId, "
                + "exec_dept_name AS deptName, combo_price AS price, status_flag AS statusFlag, "
                + "IFNULL(sort_no,9999) AS sortNo, " + DeptOrder.deptSortSelect("exec_dept_name")
                + " FROM pe_combo WHERE status_flag=1 ");
        if (!trim(keyword).isEmpty()) {
            sql.append(" AND (combo_name LIKE ? OR combo_code LIKE ? OR short_code LIKE ?) ");
            String k = "%" + trim(keyword) + "%";
            args.add(k); args.add(k); args.add(k);
        }
        sql.append(" ORDER BY " + DeptOrder.deptSort("exec_dept_name") + ", " + DeptOrder.deptName("exec_dept_name")
                + ", " + DeptOrder.comboSort("sort_no") + ", " + DeptOrder.comboName("combo_name") + ", id LIMIT 1000");
        Set<String> excluded = new HashSet<>(Arrays.asList(trim(exclude).split("[,，\\s]+")));
        return R.ok(jdbc.queryForList(sql.toString(), args.toArray()).stream().map(this::camelRow)
                .filter(m -> !excluded.contains(s(m.get("comboCode")))).collect(Collectors.toList()));
    }

    @GetMapping("/package/preview")
    @Operation(summary = "套餐预览（组合与项目树）")
    public R<Map<String, Object>> preview(@RequestParam String code) {
        Map<String, Object> out = new LinkedHashMap<>();
        List<Map<String, Object>> combos = detailsOf("package", code);
        for (Map<String, Object> c : combos) {
            c.put("items", detailsOf("combo", s(c.get("comboCode"))));
        }
        out.put("packageCode", code);
        out.put("combos", combos);
        return R.ok(out);
    }

    @GetMapping("/combo/charge-items")
    @Operation(summary = "组合项目收费项目明细（优先 pe_combo_charge，缺省按体检项目价格生成）")
    public R<Map<String, Object>> comboChargeItems(@RequestParam String comboCode) {
        String code = trim(comboCode);
        if (code.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "缺少组合项目编码");
        List<Map<String, Object>> rows = new ArrayList<>();
        try {
            rows = jdbc.queryForList(
                    "SELECT cc.charge_code AS chargeCode, "
                            + "CASE WHEN cc.charge_name IS NOT NULL AND cc.charge_name<>'' THEN cc.charge_name ELSE ci.charge_name END AS chargeName, "
                            + "ci.charge_type AS chargeType, "
                            + "CASE WHEN cc.charge_type_name IS NOT NULL AND cc.charge_type_name<>'' THEN cc.charge_type_name "
                            + "ELSE CASE ci.charge_type WHEN '01' THEN '体检费' WHEN '02' THEN '材料费' WHEN '03' THEN '挂号费' "
                            + "WHEN '04' THEN '加项费' WHEN '05' THEN '报告邮寄费' ELSE '其他' END END AS chargeTypeName, "
                            + "CASE WHEN cc.unit IS NOT NULL AND cc.unit<>'' THEN cc.unit ELSE IFNULL(ci.unit,'次') END AS unit, "
                            + "cc.qty AS qty, cc.unit_price AS unitPrice, "
                            + "ROUND(cc.unit_price * cc.qty, 2) AS subtotal, cc.sort_no AS sortNo, ci.remark, 'manual' AS source "
                            + "FROM pe_combo_charge cc LEFT JOIN pe_charge_item ci ON ci.charge_code=cc.charge_code "
                            + "WHERE cc.combo_code=? ORDER BY cc.sort_no, cc.id", code);
        } catch (Exception e) {
            log.warn("[MD] 读取组合收费明细失败 {} : {}", code, e.getMessage());
        }
        if (rows.isEmpty()) {
            // 未显式维护收费明细时，按组合项目下体检项目的价格自动生成收费行
            try {
                rows = jdbc.queryForList(
                        "SELECT CONCAT('SF-', i.item_code) AS chargeCode, i.item_name AS chargeName, "
                                + "CASE i.category_flag WHEN '1' THEN '01' WHEN '3' THEN '02' ELSE '99' END AS chargeType, "
                                + "CASE i.category_flag WHEN '1' THEN '检验费' WHEN '3' THEN '影像费' ELSE '检查费' END AS chargeTypeName, "
                                + "IFNULL(i.unit,'次') AS unit, ci.qty AS qty, ci.unit_price AS unitPrice, "
                                + "ROUND(ci.unit_price * ci.qty, 2) AS subtotal, ci.sort_no AS sortNo, "
                                + "'按体检项目价格生成' AS remark, 'derived' AS source "
                                + "FROM pe_combo_item ci JOIN pe_exam_item i ON i.item_code=ci.item_code "
                                + "WHERE ci.combo_code=? ORDER BY ci.sort_no, ci.id", code);
            } catch (Exception e) {
                log.warn("[MD] 生成组合收费明细失败 {} : {}", code, e.getMessage());
            }
        }
        BigDecimal total = BigDecimal.ZERO;
        for (Map<String, Object> r : rows) total = total.add(decimal(r.get("subtotal")));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("comboCode", code);
        out.put("items", rows);
        out.put("total", total);
        out.put("source", rows.isEmpty() ? "none" : rows.get(0).get("source"));
        return R.ok(out);
    }

    @PostMapping("/combo/sync-price")
    @Operation(summary = "一键同步最新价（明细快照 -> 主表最新价）")
    public R<Map<String, Object>> syncPrice(@RequestBody Map<String, Object> body) {
        String code = trim(s(body.get("code")));
        int updated = jdbc.update("UPDATE pe_combo_item ci JOIN pe_exam_item i ON i.item_code=ci.item_code "
                + "SET ci.unit_price=i.price, ci.price_override=0 WHERE ci.combo_code=?", code);
        jdbc.update("UPDATE pe_combo SET combo_price=IFNULL((SELECT SUM(unit_price*qty) FROM pe_combo_item WHERE combo_code=?),0) "
                + "WHERE combo_code=? AND price_mode='1'", code, code);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("updated", updated);
        return R.ok(out);
    }

    @GetMapping("/charge-candidates")
    @Operation(summary = "收费项目候选（组合项目收费明细维护用）")
    public R<List<Map<String, Object>>> chargeCandidates(@RequestParam(required = false) String keyword,
                                                         @RequestParam(required = false) String exclude) {
        List<Object> args = new ArrayList<>();
        StringBuilder sql = new StringBuilder("SELECT charge_code AS chargeCode, charge_name AS chargeName, "
                + "charge_type AS chargeType, unit, price, status_flag AS statusFlag FROM pe_charge_item WHERE status_flag=1 ");
        if (!trim(keyword).isEmpty()) {
            sql.append(" AND (charge_name LIKE ? OR charge_code LIKE ?) ");
            String k = "%" + trim(keyword) + "%";
            args.add(k); args.add(k);
        }
        sql.append(" ORDER BY sort_no, charge_code LIMIT 1000");
        Set<String> excluded = new HashSet<>(Arrays.asList(trim(exclude).split("[,，\\s]+")));
        return R.ok(jdbc.queryForList(sql.toString(), args.toArray()).stream().map(this::camelRow)
                .filter(m -> !excluded.contains(s(m.get("chargeCode")))).collect(Collectors.toList()));
    }

    @PostMapping("/combo/exam-items/save")
    @Operation(summary = "保存组合项目体检项目明细（仅覆盖明细，不动主表）")
    @Transactional(rollbackFor = Exception.class)
    public R<Map<String, Object>> saveExamItems(@RequestBody Map<String, Object> body) {
        String code = trim(s(body.get("comboCode")));
        if (code.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "缺少组合项目编码");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> details = body.get("details") instanceof List
                ? (List<Map<String, Object>>) body.get("details") : List.of();
        if (details.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "至少保留 1 条体检项目明细");
        Set<String> seen = new HashSet<>();
        for (Map<String, Object> d : details) {
            String itemCode = trim(s(d.get("itemCode")));
            if (itemCode.isEmpty() || !seen.add(itemCode))
                return R.fail(BizCode.BIZ_ERROR, "明细存在重复或空编码：" + itemCode);
            if (intVal(d.get("qty"), 1) < 1) return R.fail(BizCode.BIZ_ERROR, "明细数量必须为正整数");
        }
        saveDetails("combo", code, details);
        jdbc.update("UPDATE pe_combo SET combo_price=IFNULL((SELECT SUM(unit_price*qty) FROM pe_combo_item WHERE combo_code=?),combo_price) "
                + "WHERE combo_code=? AND price_mode='1'", code, code);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("comboCode", code);
        out.put("saved", details.size());
        return R.ok(out);
    }

    @PostMapping("/combo/charge-items/save")
    @Operation(summary = "保存组合项目收费项目明细（全量覆盖 pe_combo_charge）")
    @Transactional(rollbackFor = Exception.class)
    public R<Map<String, Object>> saveChargeItems(@RequestBody Map<String, Object> body) {
        String code = trim(s(body.get("comboCode")));
        if (code.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "缺少组合项目编码");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> details = body.get("details") instanceof List
                ? (List<Map<String, Object>>) body.get("details") : List.of();
        Set<String> seen = new HashSet<>();
        for (Map<String, Object> d : details) {
            String chargeCode = trim(s(d.get("chargeCode")));
            if (chargeCode.isEmpty() || !seen.add(chargeCode))
                return R.fail(BizCode.BIZ_ERROR, "收费明细存在重复或空编码：" + chargeCode);
            if (intVal(d.get("qty"), 1) < 1) return R.fail(BizCode.BIZ_ERROR, "明细数量必须为正整数");
        }
        jdbc.update("DELETE FROM pe_combo_charge WHERE combo_code=?", code);
        int sort = 0;
        for (Map<String, Object> r : details) {
            sort++;
            String chargeCode = trim(s(r.get("chargeCode")));
            BigDecimal unitPrice = decimal(r.get("unitPrice"));
            // 主表价兜底：虚拟编码（derived 物化行）在主表无记录，查不到时用传入单价（可为 0）
            if (unitPrice.compareTo(BigDecimal.ZERO) == 0) {
                List<BigDecimal> mp = jdbc.query("SELECT price FROM pe_charge_item WHERE charge_code=?",
                        (rs, i) -> rs.getBigDecimal(1), chargeCode);
                if (!mp.isEmpty() && mp.get(0) != null) unitPrice = mp.get(0);
            }
            jdbc.update("INSERT INTO pe_combo_charge (combo_code,charge_code,qty,unit_price,sort_no,charge_name,charge_type_name,unit) "
                            + "VALUES (?,?,?,?,?,?,?,?)",
                    code, chargeCode, intVal(r.get("qty"), 1), unitPrice, intVal(r.get("sortNo"), sort),
                    trim(s(r.get("chargeName"))), trim(s(r.get("chargeTypeName"))), trim(s(r.get("unit"))));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("comboCode", code);
        out.put("saved", details.size());
        return R.ok(out);
    }

    // ==================== 工具方法 ====================

    private long addRef(List<Map<String, Object>> details, String label, String sql, String code) {
        try {
            Long n = jdbc.queryForObject(sql, Long.class, code);
            long v = n == null ? 0 : n;
            if (v > 0) details.add(ref(label, v));
            return v;
        } catch (Exception e) { return 0; }
    }

    private Map<String, Object> ref(String label, long count) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("label", label);
        m.put("count", count);
        return m;
    }

    /** DB 列 snake_case -> 前端 camelCase（含统计列）。 */
    private Map<String, Object> camelRow(Map<String, Object> row) {
        Map<String, Object> out = new LinkedHashMap<>();
        row.forEach((k, v) -> out.put(toCamel(k), v));
        return out;
    }

    private static String toCamel(String s) {
        if (s == null || !s.contains("_")) return s;
        StringBuilder b = new StringBuilder();
        boolean upper = false;
        for (char c : s.toCharArray()) {
            if (c == '_') upper = true;
            else { b.append(upper ? Character.toUpperCase(c) : c); upper = false; }
        }
        return b.toString();
    }

    private Object normalize(String col, Object v) {
        if (v == null) return null;
        String s = trim(String.valueOf(v));
        if (Set.of("sort_no", "status_flag", "fingerprint_flag", "face_flag", "allow_discount").contains(col))
            return s.isEmpty() ? 0 : intVal(v, 0);
        if (Set.of("price", "combo_price", "package_price", "original_price", "discount", "ref_low", "ref_high").contains(col))
            return s.isEmpty() ? null : decimal(v);
        return s.isEmpty() ? null : s;
    }

    private static Object[] append(List<Object> args, Object... extra) {
        List<Object> all = new ArrayList<>(args);
        all.addAll(Arrays.asList(extra));
        return all.toArray();
    }

    private static Object[] prepend(List<Object> args, int index, Object v) {
        List<Object> all = new ArrayList<>(args);
        all.add(index, v);
        return all.toArray();
    }

    private static String codeKey(String m) {
        return switch (m) { case "dept" -> "deptCode"; case "item" -> "itemCode"; case "combo" -> "comboCode"; default -> "packageCode"; };
    }

    private static String nameKey(String m) {
        return switch (m) { case "dept" -> "deptName"; case "item" -> "itemName"; case "combo" -> "comboName"; default -> "packageName"; };
    }

    private static String resultType(String v) {
        if (v == null) return "2";
        if (v.contains("数值")) return "1";
        if (v.contains("阴阳")) return "3";
        if (v.contains("选项")) return "4";
        return "2";
    }

    private static String sexOf(String v) {
        if (v == null) return "0";
        if (v.contains("男") || "1".equals(v)) return "1";
        if (v.contains("女") || "2".equals(v)) return "2";
        return "0";
    }

    /** 拼音码统一为拼音简码（首字母），不存全拼。 */
    private static String pinyinInitials(String name) {
        String v = s(name);
        if (v.isEmpty()) return "";
        try {
            String initials = PinyinUtil.getFirstLetter(v, "").toLowerCase().replaceAll("[^a-z0-9]", "");
            return initials.isEmpty() ? left(v, 32).toLowerCase() : initials.substring(0, Math.min(32, initials.length()));
        } catch (Exception e) { return left(v, 32).toLowerCase(); }
    }

    private static String left(String s, int n) { return s == null ? "" : s.substring(0, Math.min(n, s.length())); }
    private static String trim(Object o) { return o == null ? "" : String.valueOf(o).trim(); }
    private static String s(Object o) { return o == null ? "" : String.valueOf(o); }
    private static int intVal(Object o, int def) {
        if (o == null) return def;
        try { return Integer.parseInt(String.valueOf(o).trim()); } catch (Exception e) { return def; }
    }
    private static int intParam(String o, int def) { return o == null ? def : intVal(o, def); }
    private static BigDecimal decimal(Object o) {
        if (o == null) return BigDecimal.ZERO;
        try { return new BigDecimal(String.valueOf(o).trim()).setScale(2, RoundingMode.HALF_UP); }
        catch (Exception e) { return BigDecimal.ZERO; }
    }
}
