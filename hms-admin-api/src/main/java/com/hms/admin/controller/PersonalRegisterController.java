package com.hms.admin.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hms.admin.v2.V2DataStore;
import com.hms.common.core.BizCode;
import com.hms.common.core.R;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * 个人登记（接待管理 → 个人登记）配套后端接口。
 *
 * <p>与 PersonalRegister.vue 一一对应：证件读取渠道 / 证件类型（CHECKBOX 多选）、
 * 表单下拉字典、单位档案、介绍人、三栏项目区数据、登记详情读回、档案查询、
 * 历史记录与渠道排序持久化。数据优先取 sys_cert_channel / sys_cert_type /
 * sys_register_meta / visit_register，数据库不可用时回落到内置演示数据或内存态，
 * 保证后端未启动时前端交互仍可演示。</p>
 *
 * <p>登记保存沿用 /admin/v2/visit/save（V2Controller 已增强为全字段结构化落库）。</p>
 *
 * @author hms
 */
@RestController
@RequestMapping("/admin/v2")
@Tag(name = "个人登记", description = "渠道/证件类型 CHECKBOX、字典与项目元数据、登记读回与档案")
public class PersonalRegisterController {

    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final V2DataStore store;
    private final JdbcTemplate jdbc;
    private final HttpServletRequest request;

    public PersonalRegisterController(V2DataStore store, JdbcTemplate jdbc, HttpServletRequest request) {
        this.store = store;
        this.jdbc = jdbc;
        this.request = request;
    }

    // ==================== 1. 页面元数据（一次拉齐全部下拉 / CHECKBOX / 项目数据） ====================

    @GetMapping("/personal/meta")
    @Operation(summary = "个人登记页面元数据：证件渠道、证件类型、字典、单位、介绍人、套餐、组合项目、费用项")
    public R<Map<String, Object>> meta() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("channels", channels());
        out.put("certTypes", certTypes());
        out.put("options", options());
        out.put("units", units());
        out.put("introducers", introducers());
        out.put("packages", packages());
        out.put("combos", combos());
        out.put("fees", fees());
        out.put("payWays", payWays());
        out.put("exclusionGroups", exclusionGroups());
        out.put("examTypes", store.examTypes);
        return R.ok(out);
    }

    private List<Map<String, Object>> channels() {
        List<Map<String, Object>> rows = new ArrayList<>();
        try {
            for (Map<String, Object> r : jdbc.queryForList(
                    "SELECT channel_code,channel_name,description,sort_no,enabled FROM sys_cert_channel "
                            + "WHERE is_deleted=0 ORDER BY sort_no")) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("code", str(r.get("channel_code"), ""));
                m.put("name", str(r.get("channel_name"), ""));
                m.put("desc", str(r.get("description"), ""));
                m.put("sortNo", intVal(r.get("sort_no")));
                m.put("enabled", intValOr(r.get("enabled"), 1));
                rows.add(m);
            }
        } catch (Exception ignored) {
            // 配置表未就绪 → 内置兜底
        }
        return rows.isEmpty() ? demoChannels() : rows;
    }

    private List<Map<String, Object>> certTypes() {
        List<Map<String, Object>> rows = new ArrayList<>();
        try {
            for (Map<String, Object> r : jdbc.queryForList(
                    "SELECT type_code,type_name,sort_no,enabled FROM sys_cert_type "
                            + "WHERE is_deleted=0 ORDER BY sort_no")) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("code", str(r.get("type_code"), ""));
                m.put("name", str(r.get("type_name"), ""));
                m.put("sortNo", intVal(r.get("sort_no")));
                m.put("enabled", intValOr(r.get("enabled"), 1));
                rows.add(m);
            }
        } catch (Exception ignored) {
        }
        return rows.isEmpty() ? demoCertTypes() : rows;
    }

    /** 下拉字典按 item_value（分组码）聚合；证件类型复用 sys_cert_type，保证下拉与 CHECKBOX 同源。 */
    private Map<String, Object> options() {
        Map<String, Object> opts = new LinkedHashMap<>();
        try {
            for (Map<String, Object> r : jdbc.queryForList(
                    "SELECT item_name,item_value FROM sys_register_meta "
                            + "WHERE meta_type='option' AND enabled=1 AND is_deleted=0 ORDER BY item_value,sort_no")) {
                String group = str(r.get("item_value"), "");
                if (group.isBlank()) continue;
                @SuppressWarnings("unchecked")
                List<String> list = (List<String>) opts.computeIfAbsent(group, k -> new ArrayList<String>());
                list.add(str(r.get("item_name"), ""));
            }
        } catch (Exception ignored) {
        }
        List<String> types = new ArrayList<>();
        for (Map<String, Object> m : certTypes()) {
            String n = str(m.get("name"), "");
            if (!n.isBlank()) types.add(n);
        }
        if (!types.isEmpty()) opts.put("idType", types);
        return opts;
    }

    private List<Map<String, Object>> units() {
        List<Map<String, Object>> rows = new ArrayList<>();
        try {
            for (Map<String, Object> r : jdbc.queryForList(
                    "SELECT item_name,item_value FROM sys_register_meta "
                            + "WHERE meta_type='unit' AND enabled=1 AND is_deleted=0 ORDER BY sort_no")) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("name", str(r.get("item_name"), ""));
                m.put("type", str(r.get("item_value"), ""));
                rows.add(m);
            }
        } catch (Exception ignored) {
        }
        return rows;
    }

    private List<Map<String, Object>> introducers() {
        List<Map<String, Object>> rows = new ArrayList<>();
        try {
            for (Map<String, Object> r : jdbc.queryForList(
                    "SELECT item_name,item_value FROM sys_register_meta "
                            + "WHERE meta_type='introducer' AND enabled=1 AND is_deleted=0 ORDER BY sort_no")) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("name", str(r.get("item_name"), ""));
                m.put("dept", str(r.get("item_value"), "-"));
                rows.add(m);
            }
        } catch (Exception ignored) {
        }
        return rows;
    }

    private List<Map<String, Object>> packages() {
        List<Map<String, Object>> rows = new ArrayList<>();
        try {
            for (Map<String, Object> r : jdbc.queryForList(
                    "SELECT item_code,item_name,item_value,ext_json FROM sys_register_meta "
                            + "WHERE meta_type='package' AND enabled=1 AND is_deleted=0 ORDER BY sort_no")) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("code", str(r.get("item_code"), ""));
                m.put("name", str(r.get("item_name"), ""));
                m.put("price", num(r.get("item_value")));
                Map<String, Object> ext = extMap(r.get("ext_json"));
                m.put("short", str(ext.get("short"), ""));
                m.put("examType", str(ext.get("examType"), "HEALTH"));
                m.put("gender", str(ext.get("gender"), "不限"));
                m.put("marriage", str(ext.get("marriage"), "不限"));
                m.put("group", str(ext.get("group"), "DEFAULT"));
                m.put("children", jsonList(ext.get("children")));
                rows.add(m);
            }
        } catch (Exception ignored) {
        }
        return rows;
    }

    private List<Map<String, Object>> combos() {
        List<Map<String, Object>> rows = new ArrayList<>();
        try {
            for (Map<String, Object> r : jdbc.queryForList(
                    "SELECT item_code,item_name,item_value,ext_json FROM sys_register_meta "
                            + "WHERE meta_type='combo' AND enabled=1 AND is_deleted=0 ORDER BY sort_no")) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("code", str(r.get("item_code"), ""));
                m.put("name", str(r.get("item_name"), ""));
                m.put("price", num(r.get("item_value")));
                Map<String, Object> ext = extMap(r.get("ext_json"));
                m.put("required", bool(ext.get("required")));
                m.put("deptName", str(ext.get("deptName"), ""));
                m.put("examType", str(ext.get("examType"), "HEALTH"));
                m.put("gender", str(ext.get("gender"), "不限"));
                m.put("marriage", str(ext.get("marriage"), "不限"));
                m.put("radioactive", bool(ext.get("radioactive")));
                rows.add(m);
            }
        } catch (Exception ignored) {
        }
        return rows;
    }

    private List<Map<String, Object>> fees() {
        List<Map<String, Object>> rows = new ArrayList<>();
        try {
            for (Map<String, Object> r : jdbc.queryForList(
                    "SELECT item_code,item_name,item_value FROM sys_register_meta "
                            + "WHERE meta_type='fee' AND enabled=1 AND is_deleted=0 ORDER BY sort_no")) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("code", str(r.get("item_code"), ""));
                m.put("name", str(r.get("item_name"), ""));
                m.put("price", num(r.get("item_value")));
                rows.add(m);
            }
        } catch (Exception ignored) {
        }
        return rows;
    }

    private List<String> payWays() {
        List<String> rows = new ArrayList<>();
        try {
            for (Map<String, Object> r : jdbc.queryForList(
                    "SELECT item_name FROM sys_register_meta "
                            + "WHERE meta_type='payway' AND enabled=1 AND is_deleted=0 ORDER BY sort_no")) {
                rows.add(str(r.get("item_name"), ""));
            }
        } catch (Exception ignored) {
        }
        return rows;
    }

    private List<List<String>> exclusionGroups() {
        List<List<String>> rows = new ArrayList<>();
        try {
            for (Map<String, Object> r : jdbc.queryForList(
                    "SELECT ext_json FROM sys_register_meta "
                            + "WHERE meta_type='exclusion' AND enabled=1 AND is_deleted=0 ORDER BY sort_no")) {
                List<String> members = new ArrayList<>();
                for (Object o : jsonList(extMap(r.get("ext_json")).get("members"))) {
                    members.add(String.valueOf(o));
                }
                if (!members.isEmpty()) rows.add(members);
            }
        } catch (Exception ignored) {
        }
        return rows;
    }

    // ==================== 2. 登记详情 / 档案 / 历史 ====================

    @GetMapping("/personal/detail")
    @Operation(summary = "按体检号读回完整登记（结构化字段，供个人档案 / 画像 / 回显）")
    public R<Map<String, Object>> detail(@RequestParam String visitNo) {
        Map<String, Object> row = findVisit(visitNo);
        if (row == null) return R.fail(BizCode.PARAM_NOT_FOUND, "登记记录不存在：" + visitNo);
        return R.ok(toForm(row));
    }

    @GetMapping("/personal/archive")
    @Operation(summary = "按证件号 / 姓名查询历史档案并回填登记表单")
    public R<Map<String, Object>> archive(@RequestParam(required = false) String idCard,
                                          @RequestParam(required = false) String name) {
        Map<String, Object> row = null;
        String card = str(idCard, "").trim();
        String nm = str(name, "").trim();
        try {
            List<Map<String, Object>> rows;
            if (!card.isBlank()) {
                rows = jdbc.queryForList("SELECT * FROM visit_register WHERE id_card=? AND is_deleted=0 "
                        + "ORDER BY created_at DESC LIMIT 1", card);
            } else if (!nm.isBlank()) {
                rows = jdbc.queryForList("SELECT * FROM visit_register WHERE name=? AND is_deleted=0 "
                        + "ORDER BY created_at DESC LIMIT 1", nm);
            } else {
                rows = List.of();
            }
            if (!rows.isEmpty()) row = rows.get(0);
        } catch (Exception ignored) {
        }
        if (row == null) {
            for (Map<String, Object> m : store.registers) {
                boolean hit = (!card.isBlank() && card.equals(str(m.get("idCard"), "")))
                        || (!nm.isBlank() && nm.equals(str(m.get("name"), "")));
                if (hit) { row = m; break; }
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        if (row == null) {
            out.put("found", false);
            return R.ok(out);
        }
        out.putAll(toForm(row));
        out.put("found", true);
        return R.ok(out);
    }

    @GetMapping("/personal/history")
    @Operation(summary = "个人登记历史记录（DB 优先 / 内存兜底）")
    public R<List<Map<String, Object>>> history(@RequestParam(defaultValue = "20") int limit) {
        int size = Math.min(Math.max(limit, 1), 200);
        List<Map<String, Object>> out = new ArrayList<>();
        try {
            for (Map<String, Object> r : jdbc.queryForList(
                    "SELECT * FROM visit_register WHERE is_deleted=0 ORDER BY created_at DESC LIMIT ?", size)) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("visitNo", str(r.get("visit_no"), ""));
                m.put("name", str(r.get("name"), ""));
                m.put("examType", str(r.get("exam_type"), ""));
                m.put("examDate", str(r.get("pre_date"), str(r.get("created_at"), "")));
                m.put("archiveNo", str(r.get("archive_no"), ""));
                m.put("idTypes", jsonList(r.get("id_types")));
                m.put("readChannels", jsonList(r.get("read_channels")));
                out.add(m);
            }
        } catch (Exception ignored) {
        }
        if (out.isEmpty()) {
            for (Map<String, Object> r : store.registers.subList(0, Math.min(size, store.registers.size()))) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("visitNo", str(r.get("visitNo"), ""));
                m.put("name", str(r.get("name"), ""));
                m.put("examDate", str(r.get("createdAt"), ""));
                out.add(m);
            }
        }
        return R.ok(out);
    }

    // ==================== 3. 证件读取渠道排序持久化 ====================

    @PostMapping("/personal/channel-sort")
    @Operation(summary = "保存证件读取渠道显示顺序（配置排序）")
    public R<Map<String, Object>> channelSort(@RequestBody Map<String, Object> body) {
        Object raw = body.get("channels");
        if (!(raw instanceof List<?> list)) return R.fail(BizCode.PARAM_ERROR, "缺少渠道顺序列表");
        int n = 0;
        boolean persisted = true;
        for (Object o : list) {
            String code = (o instanceof Map<?, ?> mm) ? str(mm.get("code"), "") : str(o, "");
            if (code.isBlank()) continue;
            try {
                jdbc.update("UPDATE sys_cert_channel SET sort_no=? WHERE channel_code=?", ++n, code);
            } catch (Exception e) {
                persisted = false;
            }
        }
        log(body, "personal-register", "card.sort", "保存证件读取渠道排序，共 " + n + " 项");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("sorted", n);
        out.put("persisted", persisted);
        return R.ok(out);
    }

    // ==================== 内部方法 ====================

    private Map<String, Object> findVisit(String visitNo) {
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT * FROM visit_register WHERE visit_no=? AND is_deleted=0 LIMIT 1", visitNo);
            if (!rows.isEmpty()) return rows.get(0);
        } catch (Exception ignored) {
        }
        for (Map<String, Object> m : store.registers) {
            if (visitNo.equals(str(m.get("visitNo"), ""))) return m;
        }
        return null;
    }

    /** DB 行（下划线列）→ 前端表单结构（camelCase）；ext_json 兜底 + 结构化列优先覆盖。 */
    private Map<String, Object> toForm(Map<String, Object> row) {
        Map<String, Object> form = new LinkedHashMap<>();
        String ext = str(row.get("ext_json"), str(row.get("extJson"), ""));
        if (!ext.isBlank() && !"{}".equals(ext)) {
            try {
                @SuppressWarnings("unchecked")
                Map<String, Object> m = MAPPER.readValue(ext, Map.class);
                form.putAll(m);
            } catch (Exception ignored) {
            }
        }
        putIf(form, row, "visitNo", "visit_no", "visitNo", "");
        putIf(form, row, "regType", "reg_type", "regType", "PERSON");
        putIf(form, row, "examType", "exam_type", "examType", "HEALTH");
        putIf(form, row, "examMethod", "exam_method", "examMethod", "");
        putIf(form, row, "idType", "id_type", "idType", "居民身份证");
        putIf(form, row, "idCard", "id_card", "idCard", "");
        putIf(form, row, "name", "name", "name", "");
        putIf(form, row, "nameEn", "name_en", "nameEn", "");
        putIf(form, row, "gender", "gender", "gender", "");
        putIf(form, row, "birthday", "birthday", "birthday", "");
        putIf(form, row, "age", "age", "age", null);
        putIf(form, row, "ageUnit", "age_unit", "ageUnit", "岁");
        putIf(form, row, "phone", "phone", "phone", "");
        putIf(form, row, "preDate", "pre_date", "preDate", "");
        putIf(form, row, "preSlot", "pre_slot", "preSlot", "");
        putIf(form, row, "marriage", "marriage", "marriage", "");
        putIf(form, row, "nationality", "nationality", "nationality", "");
        putIf(form, row, "education", "education", "education", "");
        putIf(form, row, "occupation", "occupation", "occupation", "");
        putIf(form, row, "pregnant", "pregnant", "pregnant", "");
        putIf(form, row, "dept", "dept", "dept", "");
        putIf(form, row, "company", "company_name", "company", "");
        putIf(form, row, "companyKeep", "company_keep", "companyKeep", false);
        putIf(form, row, "householdType", "household_type", "householdType", "");
        putIf(form, row, "householdAddress", "household_address", "householdAddress", "");
        putIf(form, row, "homeAddress", "home_address", "homeAddress", "");
        putIf(form, row, "introducer", "introducer", "introducer", "");
        putIf(form, row, "introducerDept", "introducer_dept", "introducerDept", "-");
        putIf(form, row, "familyContact", "family_contact", "familyContact", "");
        putIf(form, row, "userLevel", "user_level", "userLevel", "");
        putIf(form, row, "identityDesc", "identity_desc", "identityDesc", "");
        putIf(form, row, "reportReceiveWay", "report_receive_way", "reportReceiveWay", "");
        putIf(form, row, "freeBreakfast", "free_breakfast", "freeBreakfast", "");
        putIf(form, row, "campusType", "campus_type", "campusType", "");
        putIf(form, row, "dataSource", "data_source", "dataSource", "");
        putIf(form, row, "usePlace", "use_place", "usePlace", "");
        putIf(form, row, "remark", "remark", "remark", "");
        putIf(form, row, "packageRemark", "package_remark", "packageRemark", "");
        putIf(form, row, "originalTotal", "original_total", "originalTotal", null);
        putIf(form, row, "discount", "discount", "discount", null);
        putIf(form, row, "payable", "payable", "payable", null);
        putIf(form, row, "updateArchive", "update_archive", "updateArchive", true);
        putIf(form, row, "photoFlag", "photo_flag", "photoFlag", false);
        putIf(form, row, "archiveNo", "archive_no", "archiveNo", "");
        putIf(form, row, "campusId", "campus_id", "campusId", "0");
        putIf(form, row, "createdAt", "created_at", "createdAt", "");
        form.put("idTypes", jsonList(first(row, "id_types", "idTypes")));
        form.put("readChannels", jsonList(first(row, "read_channels", "readChannels")));
        form.put("items", jsonList(first(row, "items_json", "items")));
        form.put("fees", jsonList(first(row, "fees_json", "fees")));
        // 套餐名称/编码保留在 ext_json 中，避免无对应独立列时被覆盖为空
        if (!form.containsKey("packageName")) form.put("packageName", "");
        if (!form.containsKey("packageCode")) form.put("packageCode", "");
        return form;
    }

    private static void putIf(Map<String, Object> form, Map<String, Object> row,
                              String key, String dbKey, String camelKey, Object def) {
        Object v = first(row, dbKey, camelKey);
        if (v == null || String.valueOf(v).isBlank()) {
            if (!form.containsKey(key) || form.get(key) == null) form.put(key, def);
            return;
        }
        form.put(key, v);
    }

    private static Object first(Map<String, Object> row, String a, String b) {
        Object v = row.get(a);
        if (v == null) v = row.get(b);
        return v;
    }

    private static Map<String, Object> extMap(Object o) {
        if (o == null) return new LinkedHashMap<>();
        try {
            @SuppressWarnings("unchecked")
            Map<String, Object> m = MAPPER.readValue(String.valueOf(o), Map.class);
            return m == null ? new LinkedHashMap<>() : m;
        } catch (Exception e) {
            return new LinkedHashMap<>();
        }
    }

    private static List<Object> jsonList(Object o) {
        if (o == null) return new ArrayList<>();
        if (o instanceof List<?> l) return new ArrayList<>(l);
        String s = String.valueOf(o);
        if (s.isBlank() || s.equals("null")) return new ArrayList<>();
        try {
            Object v = MAPPER.readValue(s, Object.class);
            if (v instanceof List<?> l) return new ArrayList<>(l);
        } catch (Exception ignored) {
        }
        return new ArrayList<>();
    }

    private static Object num(Object o) {
        if (o == null || String.valueOf(o).isBlank()) return 0;
        try {
            return new java.math.BigDecimal(String.valueOf(o)).stripTrailingZeros();
        } catch (Exception e) {
            return 0;
        }
    }

    private void log(Map<String, Object> body, String page, String button, String action) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", String.valueOf(store.nextId()));
        m.put("userId", str(body.get("userId"), "admin"));
        m.put("userName", str(body.get("userName"), "系统管理员"));
        m.put("jobNo", str(body.get("jobNo"), "A001"));
        m.put("module", "personal-register");
        m.put("pageCode", str(body.get("pageCode"), page));
        m.put("buttonCode", str(body.get("buttonCode"), button));
        m.put("action", action);
        m.put("requestUri", request.getRequestURI());
        m.put("ip", request.getRemoteAddr());
        m.put("resultCode", "0");
        m.put("createdAt", LocalDateTime.now().format(FMT));
        store.operLogs.add(0, m);
    }

    private static List<Map<String, Object>> demoChannels() {
        String[][] d = {
                {"IDCARD", "身份证读取", "读取居民身份证芯片信息，回填证件与基本信息。"},
                {"CITIZEN", "市民卡", "读取市民卡信息，回填证件与基本信息。"},
                {"PHOTO", "拍照", "无证件设备时，通过人像采集与手工录入建档。"},
                {"MEDICARE", "医保卡读取", "读取医保卡信息，回填身份与医保信息。"},
                {"PASSPORT", "护照读取", "读取护照机读码，回填英文姓名与证件信息。"},
                {"EHEALTH", "医保电子凭证", "扫码读取医保电子凭证信息。"},
                {"FACECMP", "人证对比", "核验证件人像与持证人一致性。"},
                {"SOCIAL", "社保卡读取", "读取社保卡信息，回填身份信息。"}
        };
        List<Map<String, Object>> rows = new ArrayList<>();
        for (int i = 0; i < d.length; i++) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("code", d[i][0]);
            m.put("name", d[i][1]);
            m.put("desc", d[i][2]);
            m.put("sortNo", i + 1);
            m.put("enabled", 1);
            rows.add(m);
        }
        return rows;
    }

    private static List<Map<String, Object>> demoCertTypes() {
        String[][] d = {
                {"IDCARD", "居民身份证"}, {"PASSPORT", "护照"}, {"HKMO", "港澳居民居住证"},
                {"TAIWAN", "台湾居民居住证"}, {"OFFICER", "军官证"}, {"CITIZEN", "市民卡"}
        };
        List<Map<String, Object>> rows = new ArrayList<>();
        for (int i = 0; i < d.length; i++) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("code", d[i][0]);
            m.put("name", d[i][1]);
            m.put("sortNo", i + 1);
            m.put("enabled", 1);
            rows.add(m);
        }
        return rows;
    }

    private static String str(Object o, String d) {
        return o == null ? d : String.valueOf(o);
    }

    private static boolean bool(Object o) {
        return o != null && (Boolean.TRUE.equals(o) || "true".equalsIgnoreCase(String.valueOf(o))
                || "1".equals(String.valueOf(o)));
    }

    private static int intVal(Object o) {
        return intValOr(o, 0);
    }

    private static int intValOr(Object o, int d) {
        if (o == null) return d;
        if (o instanceof Number n) return n.intValue();
        try {
            return Integer.parseInt(String.valueOf(o));
        } catch (NumberFormatException e) {
            return d;
        }
    }
}
