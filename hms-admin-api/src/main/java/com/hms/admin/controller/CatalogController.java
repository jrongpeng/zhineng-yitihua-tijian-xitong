package com.hms.admin.controller;

import com.hms.admin.v2.CodeGenerator;
import com.hms.common.core.BizCode;
import com.hms.common.core.R;
import com.hms.common.util.SnowflakeIdWorker;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.stream.Collectors;

/**
 * 基础数据清单（由四份 xlsx 导入）查询与维护接口。
 *
 * <p>对应表：exam_department（科室）、kb_diagnosis（诊断）、
 * kb_exam_item（体检项目）、kb_combo_item（组合项目）。</p>
 *
 * <p>安全：表名、可筛选/可更新列名全部来自本类硬编码白名单，
 * 查询值统一使用 PreparedStatement 占位符绑定，不拼接用户输入。</p>
 *
 * @author hms
 */
@RestController
@RequestMapping("/admin/v2/catalog")
@Tag(name = "基础数据清单", description = "科室/诊断/体检项目/组合项目清单查询与维护")
public class CatalogController {

    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final Set<String> RESERVED = Set.of(
            "pageNum", "pageSize", "orderBy", "orderType", "_t", "keyword", "type", "id", "data",
            "deleted", "ids");
    /**
     * 系统列：新增/编辑均不可写入。dept_ids 是 JSON 列（科室ID集合），需结构化维护，暂不开放直接编辑。
     * created_at_input 是清单自带的「录入日期」业务字段，允许维护，故不列入。
     */
    private static final Set<String> NON_EDITABLE = Set.of(
            "id", "dept_ids", "institution_id", "created_at", "updated_at", "is_deleted");
    private static final Set<String> INT_COLS = Set.of(
            "sort_no", "status", "print_flag", "guide_sort_no", "report_sort_no");

    /** 每类清单的业务编码列 + 名称/结果列：新增必填，且编码全表唯一（含回收站记录）。 */
    private static final Map<String, String[]> REQUIRED_COLS = Map.of(
            "department", new String[]{"dept_code", "dept_name"},
            "diagnosis", new String[]{"diag_code", "diag_result"},
            "exam-item", new String[]{"item_code", "item_name"},
            "combo-item", new String[]{"combo_code", "combo_name"});

    /**
     * 清单导入数据自带 19 位雪花 ID（约 1.6e18）。内置生成器 EPOCH 为 2024-01-01，
     * 当前毫秒序列约 3.8e17（18 位）；加固定基数对齐为 19 位，且与导入 ID 区间不重叠。
     */
    private static final long CATALOG_ID_BASE = 1_000_000_000_000_000_000L;

    private final JdbcTemplate jdbc;
    private final SnowflakeIdWorker idWorker = new SnowflakeIdWorker();
    private final CodeGenerator codes;

    public CatalogController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
        this.codes = new CodeGenerator(jdbc);
    }

    /** 每类清单：表名 + 有序列定义（prop -> 中文标签）+ 可检索列 + 默认排序。 */
    private static final class Def {
        final String table;
        final String title;
        final String defaultOrder;
        final LinkedHashMap<String, String> cols = new LinkedHashMap<>();
        final Set<String> search = new HashSet<>();

        Def(String table, String title, String defaultOrder, String searchCsv, String... pairs) {
            this.table = table;
            this.title = title;
            this.defaultOrder = defaultOrder;
            for (int i = 0; i + 1 < pairs.length; i += 2) {
                cols.put(pairs[i], pairs[i + 1]);
            }
            if (searchCsv != null && !searchCsv.isBlank()) {
                search.addAll(Arrays.asList(searchCsv.split(",")));
            }
        }
    }

    private static final Map<String, Def> DEFS;

    static {
        Map<String, Def> m = new LinkedHashMap<>();
        m.put("department", new Def("exam_department", "科室管理", "sort_no, id",
                "dept_code,dept_name,letter_index",
                "dept_code", "科室编码", "dept_name", "科室名称", "general_flag", "全科体检标记",
                "sort_no", "排序号", "remark", "备注", "status", "状态",
                // V3：图一「编辑科室」弹窗的三项病史
                "disease_history", "疾病史", "family_history", "家族史", "surgery_history", "手术史",
                "letter_index", "字母索引", "id", "科室ID"));
        m.put("diagnosis", new Def("kb_diagnosis", "诊断管理", "sort_no, id",
                "diag_code,diag_result,dept_name,creator",
                "diag_code", "诊断编码", "star_level", "诊断星级", "diag_result", "诊断结果",
                "sort_no", "排序号", "status", "状态", "suggestion", "诊断建议",
                "dept_name", "所属科室", "expert_tip", "专家提示", "medical_explain", "医学解释",
                "creator", "录入人", "created_at_input", "录入日期", "ref_count", "被引用",
                "dept_ids", "科室ID集合", "id", "诊断ID"));
        m.put("exam-item", new Def("kb_exam_item", "体检项目", "sort_no, id",
                "item_code,item_name,dept_name,unit",
                "item_code", "项目编码", "item_name", "项目名称", "dept_name", "科室名称",
                "dept_summary", "科室小结", "need_result", "需要结果", "result_type_name", "数据类型",
                "ref_value_text", "常规参考值", "sort_no", "排序号", "normal_result", "正常结果",
                "unit", "单位", "status", "状态", "letter_index", "字母索引",
                "result_type_code", "数据类型编码", "dept_id", "科室ID", "positive_symbol", "默认阳性符号",
                "wechat_show", "微信展示", "mutual_code", "互认编码", "mutual_name", "互认名称",
                "precision_num", "精度", "max_value", "最大值", "min_value", "最小值",
                "special_category", "特殊分类", "abnormal_tip", "异常提示",
                // V3：导检单 / 报告单双排序
                "guide_sort_no", "导检单排序", "report_sort_no", "报告单排序", "id", "项目ID"));
        m.put("combo-item", new Def("kb_combo_item", "组合项目", "sort_no, id",
                "combo_code,combo_name,dept_name,check_type_name",
                "combo_code", "组合项目编码", "combo_name", "组合项目名称", "dept_name", "科室名称",
                "item_category", "项目类别", "check_type_name", "检查类型", "gender_limit", "性别",
                "marital_status", "婚姻", "print_flag", "是否打印", "need_image", "需要图片",
                "meal_timing", "餐前餐后", "sort_no", "排序号", "status", "状态",
                "remark", "备注", "letter_index", "字母索引", "check_type_code", "检查类型编码",
                "gender_code", "性别编码", "marital_code", "婚姻编码", "mutual_code", "互认编码",
                // V3：组合项目导检单 / 报告单双排序
                "guide_sort_no", "导检单排序", "report_sort_no", "报告单排序", "id", "组合项目ID"));
        DEFS = Collections.unmodifiableMap(m);
    }

    // ==================== 1. 分页检索 + 动态列定义 ====================

    @GetMapping("/{type}")
    @Operation(summary = "清单分页检索（支持关键字、逐列模糊筛选、排序）")
    public R<Map<String, Object>> list(@PathVariable String type,
                                       @RequestParam Map<String, String> params) {
        Def def = DEFS.get(type);
        if (def == null) {
            return R.fail(BizCode.PARAM_NOT_FOUND, "未知清单类型：" + type);
        }
        int pageNum = Math.max(1, intOf(params.get("pageNum"), 1));
        int pageSize = Math.min(Math.max(1, intOf(params.get("pageSize"), 20)), 200);

        // deleted=1 切换为回收站视图（仅看软删记录），默认只看在用记录
        boolean deletedMode = "1".equals(params.get("deleted")) || "true".equalsIgnoreCase(trim(params.get("deleted")));
        StringBuilder where = new StringBuilder(deletedMode ? " WHERE is_deleted = 1 " : " WHERE is_deleted = 0 ");
        List<Object> args = new ArrayList<>();

        // 全局关键字：仅在配置的检索列上做模糊匹配
        String keyword = trim(params.get("keyword"));
        if (!keyword.isEmpty()) {
            StringJoiner or = new StringJoiner(" OR ");
            for (String c : def.search) {
                if (def.cols.containsKey(c)) {
                    or.add(c + " LIKE ?");
                    args.add("%" + keyword + "%");
                }
            }
            if (or.length() > 0) {
                where.append(" AND (").append(or).append(") ");
            }
        }
        // 逐列筛选（ProTable 查询表单 + 列头双击筛选）：列名必须命中白名单
        for (Map.Entry<String, String> e : params.entrySet()) {
            String k = e.getKey();
            String v = trim(e.getValue());
            if (v.isEmpty() || RESERVED.contains(k) || !def.cols.containsKey(k)) {
                continue;
            }
            where.append(" AND CAST(").append(k).append(" AS CHAR) LIKE ?");
            args.add("%" + v + "%");
        }

        String orderBy = params.get("orderBy");
        String orderCol = def.cols.containsKey(orderBy) ? orderBy : null;
        String order = orderCol != null
                ? orderCol + ("descending".equals(params.get("orderType")) ? " DESC" : " ASC")
                : def.defaultOrder;

        Object[] whereArgs = args.toArray();
        Long total = jdbc.queryForObject(
                "SELECT COUNT(*) FROM " + def.table + where, Long.class, whereArgs);

        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(pageSize);
        pageArgs.add((long) (pageNum - 1) * pageSize);
        List<Map<String, Object>> raw = jdbc.queryForList(
                "SELECT * FROM " + def.table + where + " ORDER BY " + order + " LIMIT ? OFFSET ?",
                pageArgs.toArray());
        List<Map<String, Object>> rows = raw.stream().map(this::normalize).collect(Collectors.toList());

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("list", rows);
        out.put("total", total == null ? 0 : total);
        out.put("pageNum", pageNum);
        out.put("pageSize", pageSize);
        out.put("title", def.title);
        out.put("table", def.table);
        out.put("deletedMode", deletedMode);
        out.put("columns", frontColumns(def));
        return R.ok(out);
    }

    // ==================== 2. 科室下拉选项 ====================

    @GetMapping("/dept-options")
    @Operation(summary = "科室下拉选项（来自科室清单）")
    public R<List<Map<String, Object>>> deptOptions() {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, dept_code, dept_name FROM exam_department "
                        + "WHERE is_deleted = 0 AND dept_name IS NOT NULL AND dept_name <> '' "
                        + "ORDER BY sort_no, id");
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("value", str(r.get("dept_name")));
            m.put("label", str(r.get("dept_name")));
            m.put("code", str(r.get("dept_code")));
            m.put("id", str(r.get("id")));
            out.add(m);
        }
        return R.ok(out);
    }

    // ==================== 3. 编辑保存（白名单列，写回数据库） ====================

    @PostMapping("/save")
    @Operation(summary = "编辑清单记录（按主键更新白名单字段）")
    @SuppressWarnings("unchecked")
    public R<Map<String, Object>> save(@RequestBody Map<String, Object> body) {
        String type = str(body.get("type"));
        Def def = DEFS.get(type);
        String id = str(body.get("id"));
        if (def == null || id.isEmpty()) {
            return R.fail(BizCode.PARAM_NOT_FOUND, "缺少清单类型或记录 ID");
        }
        Map<String, Object> data = body.get("data") instanceof Map
                ? (Map<String, Object>) body.get("data") : new LinkedHashMap<>();

        List<String> sets = new ArrayList<>();
        List<Object> args = new ArrayList<>();
        for (Map.Entry<String, Object> e : data.entrySet()) {
            String k = e.getKey();
            if (!def.cols.containsKey(k) || NON_EDITABLE.contains(k)) {
                continue;
            }
            sets.add(k + " = ?");
            args.add(toDbValue(k, e.getValue()));
        }
        if (sets.isEmpty()) {
            return R.fail(BizCode.PARAM_NOT_FOUND, "无允许更新的字段");
        }
        args.add(Long.parseLong(id));
        int updated = jdbc.update(
                "UPDATE " + def.table + " SET " + String.join(", ", sets) + " WHERE id = ?",
                args.toArray());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("updated", updated);
        out.put("id", id);
        out.put("table", def.table);
        return R.ok(out);
    }

    // ==================== 4. 新增（雪花 ID + 编码唯一校验） ====================

    @PostMapping("/create")
    @Operation(summary = "新增清单记录（自动生成 19 位雪花 ID，编码全表唯一）")
    @SuppressWarnings("unchecked")
    public R<Map<String, Object>> create(@RequestBody Map<String, Object> body) {
        String type = str(body.get("type"));
        Def def = DEFS.get(type);
        if (def == null) {
            return R.fail(BizCode.PARAM_NOT_FOUND, "未知清单类型：" + type);
        }
        Map<String, Object> data = body.get("data") instanceof Map
                ? (Map<String, Object>) body.get("data") : new LinkedHashMap<>();
        String[] req = REQUIRED_COLS.get(type);
        String code = trim(str(data.get(req[0])));
        String name = trim(str(data.get(req[1])));
        if (name.isEmpty()) {
            return R.fail(BizCode.PARAM_ERROR, "名称/诊断结果为必填项");
        }
        // V4：体检项目 / 组合项目新增时编码自动生成（TJ / ZH + 6 位全局唯一数字）
        if (code.isEmpty()) {
            if (codes.prefixOf(type) == null) {
                return R.fail(BizCode.PARAM_ERROR, "业务编码为必填项");
            }
            try {
                code = codes.generate(type, def.table, req[0]);
            } catch (Exception e) {
                return R.fail(BizCode.SYSTEM_ERROR, "编码生成失败：" + e.getMessage());
            }
            data.put(req[0], code);
        }
        // 唯一索引是全表级：软删记录仍占用编码，因此查重不限定 is_deleted
        Long dup = jdbc.queryForObject(
                "SELECT COUNT(*) FROM " + def.table + " WHERE " + req[0] + " = ?", Long.class, code);
        if (dup != null && dup > 0) {
            return R.fail(BizCode.BIZ_ERROR,
                    "编码「" + code + "」已存在（含回收站记录），请更换编码或在回收站恢复原记录");
        }

        long id = CATALOG_ID_BASE + idWorker.nextId();
        LinkedHashMap<String, Object> row = new LinkedHashMap<>();
        row.put("id", id);
        for (Map.Entry<String, Object> e : data.entrySet()) {
            String k = e.getKey();
            if (!def.cols.containsKey(k) || NON_EDITABLE.contains(k)) {
                continue;
            }
            Object v = toDbValue(k, e.getValue());
            if (v != null) {
                row.put(k, v);
            }
        }
        row.put(req[0], code);
        row.put(req[1], name);
        // 未提供的列交由数据库 DEFAULT 填充（institution_id / status / share_scope /
        // price / is_deleted / created_at 等 NOT NULL 列均有默认值），不显式写 0，避免覆盖约束。
        try {
            jdbc.update("INSERT INTO " + def.table
                            + " (" + String.join(", ", row.keySet()) + ") VALUES ("
                            + String.join(", ", Collections.nCopies(row.size(), "?")) + ")",
                    row.values().toArray());
        } catch (DataAccessException e) {
            return R.fail(BizCode.SYSTEM_ERROR, "新增失败：" + rootMessage(e));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", Long.toString(id));   // 19 位 ID 必须转字符串，避免 JS 精度丢失
        out.put("code", code);
        out.put("table", def.table);
        out.put("created", true);
        return R.ok(out);
    }

    // ==================== 5. 删除（软删除，可批量，进回收站） ====================

    @PostMapping("/delete")
    @Operation(summary = "删除清单记录（软删除，支持批量；可在回收站恢复）")
    public R<Map<String, Object>> delete(@RequestBody Map<String, Object> body) {
        String type = str(body.get("type"));
        Def def = DEFS.get(type);
        if (def == null) {
            return R.fail(BizCode.PARAM_NOT_FOUND, "未知清单类型：" + type);
        }
        List<Long> ids;
        try {
            ids = parseIds(body);
        } catch (IllegalArgumentException e) {
            return R.fail(BizCode.PARAM_ERROR, e.getMessage());
        }
        if (ids.isEmpty()) {
            return R.fail(BizCode.PARAM_ERROR, "请至少选择一条记录");
        }
        // 删除科室时统计仍被引用的项目/诊断，供前端二次确认时提示
        long referenced = "department".equals(type) ? referencedDeptCount(ids) : 0L;
        try {
            int n = jdbc.update("UPDATE " + def.table + " SET is_deleted = 1 "
                            + "WHERE is_deleted = 0 AND id IN (" + marks(ids.size()) + ")",
                    ids.toArray());
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("deleted", n);
            out.put("ids", ids.stream().map(String::valueOf).collect(Collectors.toList()));
            out.put("table", def.table);
            out.put("referenced", referenced);
            return R.ok(out);
        } catch (DataAccessException e) {
            return R.fail(BizCode.SYSTEM_ERROR, "删除失败：" + rootMessage(e));
        }
    }

    // ==================== 6. 回收站：恢复 / 彻底删除 ====================

    @PostMapping("/restore")
    @Operation(summary = "从回收站恢复记录（编码被占用时拒绝恢复并提示）")
    public R<Map<String, Object>> restore(@RequestBody Map<String, Object> body) {
        String type = str(body.get("type"));
        Def def = DEFS.get(type);
        if (def == null) {
            return R.fail(BizCode.PARAM_NOT_FOUND, "未知清单类型：" + type);
        }
        List<Long> ids;
        try {
            ids = parseIds(body);
        } catch (IllegalArgumentException e) {
            return R.fail(BizCode.PARAM_ERROR, e.getMessage());
        }
        if (ids.isEmpty()) {
            return R.fail(BizCode.PARAM_ERROR, "请至少选择一条记录");
        }
        String codeCol = REQUIRED_COLS.get(type)[0];
        List<String> codes = jdbc.queryForList(
                "SELECT " + codeCol + " FROM " + def.table
                        + " WHERE is_deleted = 1 AND id IN (" + marks(ids.size()) + ")",
                String.class, ids.toArray());
        for (String code : codes) {
            if (code == null || code.isBlank()) {
                continue;
            }
            Long dup = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM " + def.table + " WHERE " + codeCol + " = ? AND is_deleted = 0",
                    Long.class, code);
            if (dup != null && dup > 0) {
                return R.fail(BizCode.BIZ_ERROR,
                        "编码「" + code + "」已被在用记录占用，无法恢复；请先修改在用记录的编码");
            }
        }
        try {
            int n = jdbc.update("UPDATE " + def.table + " SET is_deleted = 0 "
                            + "WHERE is_deleted = 1 AND id IN (" + marks(ids.size()) + ")",
                    ids.toArray());
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("restored", n);
            out.put("table", def.table);
            return R.ok(out);
        } catch (DataAccessException e) {
            return R.fail(BizCode.SYSTEM_ERROR, "恢复失败：" + rootMessage(e));
        }
    }

    @PostMapping("/purge")
    @Operation(summary = "彻底删除回收站记录（物理 DELETE，仅允许已软删的记录，不可恢复）")
    public R<Map<String, Object>> purge(@RequestBody Map<String, Object> body) {
        String type = str(body.get("type"));
        Def def = DEFS.get(type);
        if (def == null) {
            return R.fail(BizCode.PARAM_NOT_FOUND, "未知清单类型：" + type);
        }
        List<Long> ids;
        try {
            ids = parseIds(body);
        } catch (IllegalArgumentException e) {
            return R.fail(BizCode.PARAM_ERROR, e.getMessage());
        }
        if (ids.isEmpty()) {
            return R.fail(BizCode.PARAM_ERROR, "请至少选择一条记录");
        }
        try {
            int n = jdbc.update("DELETE FROM " + def.table
                            + " WHERE is_deleted = 1 AND id IN (" + marks(ids.size()) + ")",
                    ids.toArray());
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("purged", n);
            out.put("table", def.table);
            return R.ok(out);
        } catch (DataAccessException e) {
            return R.fail(BizCode.SYSTEM_ERROR, "彻底删除失败：" + rootMessage(e));
        }
    }

    // ==================== 新增/删除辅助 ====================

    /** 兼容 ids 数组 / 逗号串 / 单条 id，统一去重并按 19 位 BIGINT 解析。 */
    private List<Long> parseIds(Map<String, Object> body) {
        Object raw = body.containsKey("ids") ? body.get("ids") : body.get("id");
        List<Object> items = new ArrayList<>();
        if (raw instanceof List<?> l) {
            items.addAll(l);
        } else if (raw instanceof Object[] arr) {
            items.addAll(Arrays.asList(arr));
        } else {
            for (String s : str(raw).split(",")) {
                if (!trim(s).isEmpty()) {
                    items.add(trim(s));
                }
            }
        }
        LinkedHashSet<Long> ids = new LinkedHashSet<>();
        for (Object o : items) {
            try {
                ids.add(Long.parseLong(str(o).trim()));
            } catch (NumberFormatException ignored) {
                // 忽略非法 ID
            }
        }
        if (ids.size() > 100) {
            throw new IllegalArgumentException("单次最多操作 100 条记录，请先缩小选择范围");
        }
        return new ArrayList<>(ids);
    }

    private static String marks(int n) {
        return String.join(", ", Collections.nCopies(n, "?"));
    }

    /** 统计待删科室名称仍被多少条在用项目/诊断引用，仅用于前端提示，不阻止删除。 */
    private long referencedDeptCount(List<Long> ids) {
        List<String> names = jdbc.queryForList(
                "SELECT dept_name FROM exam_department WHERE id IN (" + marks(ids.size()) + ") "
                        + "AND dept_name IS NOT NULL AND dept_name <> ''",
                String.class, ids.toArray());
        long n = 0L;
        for (String name : names) {
            Long a = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM kb_exam_item WHERE is_deleted = 0 AND dept_name = ?", Long.class, name);
            Long b = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM kb_combo_item WHERE is_deleted = 0 AND dept_name = ?", Long.class, name);
            Long c = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM kb_diagnosis WHERE is_deleted = 0 AND dept_name LIKE ?",
                    Long.class, "%" + name + "%");
            n += (a == null ? 0 : a) + (b == null ? 0 : b) + (c == null ? 0 : c);
        }
        return n;
    }

    private static String rootMessage(Exception e) {
        Throwable t = e;
        while (t.getCause() != null) {
            t = t.getCause();
        }
        String m = t.getMessage();
        if (m == null || m.isBlank()) {
            return e.getClass().getSimpleName();
        }
        return m.length() > 180 ? m.substring(0, 180) : m;
    }

    // ==================== 内部工具 ====================

    private List<Map<String, Object>> frontColumns(Def def) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map.Entry<String, String> e : def.cols.entrySet()) {
            String prop = e.getKey();
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("prop", prop);
            m.put("label", e.getValue());
            m.put("search", def.search.contains(prop));
            m.put("editable", !NON_EDITABLE.contains(prop));
            boolean wide = prop.contains("suggestion") || prop.contains("tip") || prop.contains("explain")
                    || prop.equals("dept_name") || prop.equals("remark") || prop.equals("dept_ids")
                    || prop.equals("normal_result") || prop.equals("ref_value_text");
            m.put("minWidth", wide ? 190 : 120);
            out.add(m);
        }
        return out;
    }

    private Object toDbValue(String col, Object v) {
        if (v == null) {
            return null;
        }
        String s = str(v);
        if (s.isEmpty()) {
            return null;
        }
        if (INT_COLS.contains(col)) {
            try {
                return Integer.parseInt(s);
            } catch (NumberFormatException ignored) {
                return 0;
            }
        }
        if ("dept_id".equals(col)) {
            try {
                return Long.parseLong(s);   // BIGINT 关联科室表 ID，非法值按 NULL 处理
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return s;
    }

    /** JDBC 返回值规范化：BIGINT/时间/JSON 统一转字符串，避免 JS 19 位精度丢失。 */
    private Map<String, Object> normalize(Map<String, Object> src) {
        LinkedHashMap<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : src.entrySet()) {
            Object v = e.getValue();
            if (v == null) {
                out.put(e.getKey(), null);
            } else if (v instanceof byte[] b) {
                out.put(e.getKey(), new String(b, StandardCharsets.UTF_8));
            } else if (v instanceof Timestamp t) {
                out.put(e.getKey(), t.toLocalDateTime().format(FMT));
            } else if (v instanceof LocalDateTime ld) {
                out.put(e.getKey(), ld.format(FMT));
            } else if (v instanceof BigInteger || v instanceof Long) {
                out.put(e.getKey(), v.toString());
            } else if (v instanceof BigDecimal) {
                out.put(e.getKey(), v.toString());
            } else {
                out.put(e.getKey(), v);
            }
        }
        return out;
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o);
    }

    private static String trim(String s) {
        return s == null ? "" : s.trim();
    }

    private static int intOf(String s, int dft) {
        try {
            return Integer.parseInt(trim(s));
        } catch (NumberFormatException e) {
            return dft;
        }
    }
}
