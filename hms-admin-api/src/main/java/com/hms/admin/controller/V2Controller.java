package com.hms.admin.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hms.admin.v2.V2DataStore;
import com.hms.admin.v2.V2KbBridgeService;
import com.hms.admin.v2.V2PersistService;
import com.hms.admin.v2.V2PrefService;
import com.hms.common.core.BizCode;
import com.hms.common.core.R;
import com.hms.common.util.SnowflakeIdWorker;
import com.hms.service.v2.SysParamService;
import com.hms.service.v2.V2RuleService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.stream.Collectors;

/**
 * V2.0 九项功能优化配套接口。
 *
 * <p>统一前缀 /admin/v2，覆盖：系统参数中心、体检类型字典与报告模板联动、
 * 表格列头筛选配置与条件记忆、控制台点击统计与常用功能排序、菜单折叠与自定义图标、
 * 现场登记必填项与追加组合项目、结算折扣与折扣审批、团体合同与名单导入配对、
 * 知识库维护二级三页、全量操作日志检索与上报。</p>
 *
 * <p>所有新增写操作统一记录操作人、时间、IP、界面标识与按钮标识。</p>
 *
 * @author hms
 */
@RestController
@RequestMapping("/admin/v2")
@Tag(name = "V2.0 功能优化", description = "九项功能优化配套接口")
public class V2Controller {

    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyyMMdd");
    private static final long DEFAULT_INST = 1000000000000000001L;
    /** 现场登记主键基数：与清单导入 19 位 ID 区间错开，保证 19 位且不与其它表混淆。 */
    private static final long VISIT_ID_BASE = 2_000_000_000_000_000_000L;
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final org.slf4j.Logger LOGGER = org.slf4j.LoggerFactory.getLogger(V2Controller.class);

    private final SysParamService paramService;
    private final V2DataStore store;
    private final HttpServletRequest request;
    private final JdbcTemplate jdbc;
    private final V2PersistService persist;
    private final V2KbBridgeService kbBridge;
    private final V2PrefService pref;
    /** 数据权限执行层（S2-P1-4）。 */
    private final com.hms.admin.v2.DataScopeService dataScope;
    private final SnowflakeIdWorker idWorker = new SnowflakeIdWorker();

    public V2Controller(SysParamService paramService, V2DataStore store,
                        HttpServletRequest request, JdbcTemplate jdbc, V2PersistService persist,
                        V2KbBridgeService kbBridge, V2PrefService pref,
                        com.hms.admin.v2.DataScopeService dataScope) {
        this.paramService = paramService;
        this.store = store;
        this.request = request;
        this.jdbc = jdbc;
        this.persist = persist;
        this.kbBridge = kbBridge;
        this.pref = pref;
        this.dataScope = dataScope;
    }

    /** 当前登录用户生效的数据范围（供前端提示与越权排查）。 */
    @GetMapping("/data-scope/effective")
    @Operation(summary = "当前用户生效的数据范围")
    public R<Map<String, Object>> dataScopeEffective() {
        return R.ok(dataScope.current().toMap());
    }

    // ==================== 1. 系统参数中心 ====================

    @GetMapping("/param/list")
    @Operation(summary = "参数列表")
    public R<List<Map<String, Object>>> paramList(@RequestParam(required = false) Long institutionId) {
        return R.ok(paramService.list(inst(institutionId)));
    }

    @GetMapping("/param/get")
    @Operation(summary = "读取单个参数")
    public R<Map<String, Object>> paramGet(@RequestParam String key,
                                           @RequestParam(required = false) Long institutionId) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("key", key);
        m.put("value", paramService.get(inst(institutionId), key));
        return R.ok(m);
    }

    @PostMapping("/param/save")
    @Operation(summary = "修改参数并刷新缓存")
    public R<Map<String, Object>> paramSave(@RequestBody Map<String, Object> body) {
        String key = str(body.get("key"), null);
        String value = str(body.get("value"), null);
        Long inst = inst(bdLong(body.get("institutionId")));
        boolean ok = paramService.save(inst, key, value);
        if (ok) persistParam(inst, key, value);
        log(body, "system-param", "param.save", "修改系统参数 " + key + "=" + value);
        return ok ? R.ok(Map.of("key", key, "value", value, "refreshed", true))
                : R.fail(BizCode.PARAM_ERROR, "参数不存在、不可覆盖或参数值非法");
    }

    /**
     * 参数落库：sys_param 以 (institution_id, param_key) 唯一，已存在则更新值。
     *
     * <p>SysParamService 的覆盖表在内存中，落库后由 SysParamBootstrap 在重启时回灌，
     * 保证「导检单版式 / 体检中心名称」这类参数改完重启仍生效。落库失败不影响本次生效。</p>
     */
    private void persistParam(Long inst, String key, String value) {
        if (key == null || value == null) return;
        try {
            Map<String, Object> def = paramService.list(inst).stream()
                    .filter(m -> key.equals(m.get("paramKey"))).findFirst().orElse(null);
            String name = def == null ? key : str(def.get("paramName"), key);
            String group = def == null ? "common" : str(def.get("groupCode"), "common");
            String remark = def == null ? null : str(def.get("remark"), null);
            Integer exists = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM sys_param WHERE institution_id = ? AND param_key = ?", Integer.class, inst, key);
            if (exists != null && exists > 0) {
                jdbc.update("UPDATE sys_param SET param_value = ?, updated_at = NOW() WHERE institution_id = ? AND param_key = ?",
                        value, inst, key);
            } else {
                jdbc.update("INSERT INTO sys_param(institution_id, param_key, param_value, param_type, default_value, overridable, group_code, param_name, remark) "
                                + "VALUES (?, ?, ?, 1, ?, 1, ?, ?, ?)",
                        inst, key, value, value, group, name, remark);
            }
        } catch (Exception e) {
            LOGGER.warn("[SYS-PARAM] 参数 {} 落库失败（内存值已生效）：{}", key, e.getMessage());
        }
    }

    // ==================== 2. 体检类型字典与报告模板联动 ====================

    @GetMapping("/dict/exam-types")
    @Operation(summary = "体检类型字典（四类）")
    public R<List<Map<String, Object>>> examTypes() {
        return R.ok(store.examTypes);
    }

    @PostMapping("/dict/exam-type/save")
    @Operation(summary = "保存体检类型字典项")
    public R<Map<String, Object>> saveExamType(@RequestBody Map<String, Object> body) {
        String code = str(body.get("itemCode"), null);
        if (code == null) return R.fail(BizCode.PARAM_ERROR, "字典项编码不能为空");
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("itemCode", code);
        row.put("itemName", str(body.get("itemName"), code));
        row.put("itemValue", str(body.get("itemValue"), "1"));
        row.put("sortNo", body.get("sortNo") == null ? 99 : body.get("sortNo"));
        row.put("extJson", body.get("extJson"));
        store.examTypes.removeIf(x -> code.equals(x.get("itemCode")));
        store.examTypes.add(row);
        log(body, "exam-type", "examtype.save", "保存体检类型 " + code);
        return R.ok(row);
    }

    @GetMapping("/dict/report-templates")
    @Operation(summary = "报告模板按体检类型联动过滤")
    public R<List<Map<String, Object>>> reportTemplates(@RequestParam(required = false) String examType) {
        // S1：读 report_template_ref（status=1），库空才回退内存演示数据
        List<Map<String, Object>> db = pref.reportTemplates(examType);
        if (!db.isEmpty()) {
            return R.ok(db);
        }
        if (examType == null || examType.isBlank()) {
            List<Map<String, Object>> all = new ArrayList<>();
            store.reportTemplates.values().forEach(all::addAll);
            return R.ok(all);
        }
        return R.ok(store.reportTemplates.getOrDefault(examType, List.of()));
    }

    // ==================== 3. 表格列头筛选配置与条件记忆 ====================

    @GetMapping("/table-filter/config")
    @Operation(summary = "列筛选禁用配置")
    public R<Map<String, Object>> filterConfig(@RequestParam(required = false) String pageCode) {
        // S1：sys_table_filter 落库，库空回退内存
        Set<String> disabled = pref.disabledColumns(pageCode);
        if (disabled.isEmpty()) {
            disabled = new LinkedHashSet<>(store.filterDisabled.getOrDefault("*", Set.of()));
            if (pageCode != null) disabled.addAll(store.filterDisabled.getOrDefault(pageCode, Set.of()));
        }
        return R.ok(Map.of("remember", paramService.getBool(DEFAULT_INST, SysParamService.KEY_TABLE_FILTER_REMEMBER),
                "persist", paramService.get(DEFAULT_INST, SysParamService.KEY_MENU_COLLAPSE_PERSIST),
                "disabledColumns", new ArrayList<>(disabled)));
    }

    @GetMapping("/table-filter/conditions")
    @Operation(summary = "读取用户+页面维度的筛选条件记忆")
    public R<Map<String, Object>> filterConditions(@RequestParam String pageCode,
                                                   @RequestParam(required = false) String userId) {
        if (!paramService.getBool(DEFAULT_INST, SysParamService.KEY_TABLE_FILTER_REMEMBER)) {
            return R.ok(Map.of("enabled", false, "conditions", Map.of()));
        }
        // S1：sys_table_filter_memory 落库，库空回退内存
        Map<String, Object> c = pref.filterMemory(userId, pageCode);
        if (c.isEmpty()) {
            c = store.filterMemory.getOrDefault(key(userId, pageCode), Map.of());
        }
        return R.ok(Map.of("enabled", true, "conditions", c));
    }

    @PostMapping("/table-filter/conditions")
    @Operation(summary = "保存筛选条件（受 table.filter.remember 控制）")
    public R<Boolean> saveFilterConditions(@RequestBody Map<String, Object> body) {
        if (!paramService.getBool(DEFAULT_INST, SysParamService.KEY_TABLE_FILTER_REMEMBER)) {
            return R.ok(false);
        }
        String pageCode = str(body.get("pageCode"), "");
        String userId = str(body.get("userId"), "admin");
        Map<String, Object> cond = mapsAsMap(body.get("conditions"));
        store.filterMemory.put(key(userId, pageCode), cond);
        pref.saveFilterMemory(userId, pageCode, cond);
        return R.ok(true);
    }

    // ==================== 4. 控制台点击统计与常用功能排序 ====================

    @GetMapping("/menu-stat/top")
    @Operation(summary = "常用功能：按个人点击次数排序，用户自定义排序优先")
    public R<List<Map<String, Object>>> menuTop(@RequestParam(required = false) String userId,
                                                @RequestParam(defaultValue = "8") int limit) {
        String uid = str(userId, "admin");
        String prefix = uid + ":";
        List<Map<String, Object>> out = new ArrayList<>();
        // S1：点击次数与自定义排序落 sys_user_menu_sort / sys_menu_click_log，库空回退内存
        List<Map<String, Object>> dbRows = pref.menuRows(uid);
        if (!dbRows.isEmpty()) {
            dbRows.forEach(r -> {
                String code = str(r.get("menuCode"), "");
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("menuCode", code);
                m.put("menuName", store.menuNames.getOrDefault(code, code));
                m.put("clickCount", intVal(r.get("clickCount")));
                m.put("pinned", bool(r.get("pinned")));
                m.put("sortNo", intVal(r.get("sortNo")));
                out.add(m);
            });
        } else {
            store.menuClicks.forEach((k, count) -> {
                if (!k.startsWith(prefix)) return;
                String code = k.substring(prefix.length());
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("menuCode", code);
                m.put("menuName", store.menuNames.getOrDefault(code, code));
                m.put("clickCount", count);
                m.put("pinned", false);
                m.put("sortNo", 0);
                out.add(m);
            });
            List<Map<String, Object>> custom = store.menuSorts.getOrDefault(uid, List.of());
            Map<String, Map<String, Object>> customMap = new HashMap<>();
            custom.forEach(c -> customMap.put(str(c.get("menuCode"), ""), c));
            out.forEach(m -> {
                Map<String, Object> c = customMap.get(str(m.get("menuCode"), ""));
                if (c != null) {
                    m.put("sortNo", c.getOrDefault("sortNo", 0));
                    m.put("pinned", c.getOrDefault("pinned", false));
                }
            });
        }
        out.sort((a, b) -> {
            int p = Boolean.compare(bool(b.get("pinned")), bool(a.get("pinned")));
            if (p != 0) return p;
            int s = Integer.compare(intVal(a.get("sortNo")), intVal(b.get("sortNo")));
            if (s != 0) return s;
            return intVal(b.get("clickCount")) - intVal(a.get("clickCount"));
        });
        return R.ok(out.stream().limit(limit).collect(Collectors.toList()));
    }

    @PostMapping("/menu-stat/click")
    @Operation(summary = "菜单点击写日志（计数持久化，清缓存不丢失）")
    public R<Map<String, Object>> menuClick(@RequestBody Map<String, Object> body) {
        String uid = str(body.get("userId"), "admin");
        String code = str(body.get("menuCode"), "");
        if (!code.isEmpty()) {
            String k = key(uid, code);
            String menuName = str(body.get("menuName"), code);
            String terminal = str(body.get("terminal"), "web");
            store.menuNames.putIfAbsent(code, menuName);
            // S1：计数与流水落库，重启不清零
            int n = pref.addClick(uid, code, menuName, terminal, ip());
            store.menuClicks.merge(k, 1, Integer::sum);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("menuCode", code);
            m.put("clickCount", n);
            m.put("terminal", terminal);
            m.put("ip", ip());
            m.put("createdAt", now());
            return R.ok(m);
        }
        return R.fail(BizCode.PARAM_ERROR, "菜单标识不能为空");
    }

    @PostMapping("/menu-stat/sort")
    @Operation(summary = "保存用户自定义常用功能排序")
    public R<Boolean> menuSort(@RequestBody Map<String, Object> body) {
        String uid = str(body.get("userId"), "admin");
        List<Map<String, Object>> orders = maps(body.get("orders"));
        List<Map<String, Object>> copy = new ArrayList<>();
        for (int i = 0; i < orders.size(); i++) {
            Map<String, Object> o = new LinkedHashMap<>(orders.get(i));
            o.putIfAbsent("sortNo", i);
            copy.add(o);
        }
        store.menuSorts.put(uid, new java.util.concurrent.CopyOnWriteArrayList<>(copy));
        pref.saveSort(uid, copy);
        log(body, "dashboard", "menu.sort", "保存常用功能排序");
        return R.ok(true);
    }

    // ==================== 5. 菜单折叠与自定义图标 ====================

    @GetMapping("/menu-config")
    @Operation(summary = "菜单折叠状态与记忆策略")
    public R<Map<String, Object>> menuConfig(@RequestParam(required = false) String userId) {
        String persist = paramService.get(DEFAULT_INST, SysParamService.KEY_MENU_COLLAPSE_PERSIST);
        // S1：折叠状态与自定义图标落 sys_menu_config，库空回退内存
        Map<String, Map<String, Object>> icons = pref.customIcons();
        boolean collapsed = pref.collapsed(userId);
        if (icons.isEmpty()) icons = store.customIcons;
        if (!collapsed && store.menuCollapse.getOrDefault(str(userId, "admin"), false)) {
            collapsed = true;
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("persist", persist);
        m.put("collapsed", collapsed);
        m.put("customIcons", icons);
        return R.ok(m);
    }

    @PostMapping("/menu-config/collapse")
    @Operation(summary = "保存菜单折叠状态（按参数决定存本地或账号）")
    public R<Map<String, Object>> saveCollapse(@RequestBody Map<String, Object> body) {
        String persist = paramService.get(DEFAULT_INST, SysParamService.KEY_MENU_COLLAPSE_PERSIST);
        boolean collapsed = bool(body.get("collapsed"));
        String uid = str(body.get("userId"), "admin");
        if ("account".equals(persist)) {
            store.menuCollapse.put(uid, collapsed);
            pref.saveCollapsed(uid, collapsed);
        }
        log(body, "layout", "menu.collapse", "切换菜单折叠 " + collapsed);
        return R.ok(Map.of("persist", persist, "collapsed", collapsed, "stored", "account".equals(persist)));
    }

    @PostMapping("/menu-config/icon")
    @Operation(summary = "菜单自定义图标上传与读取")
    public R<Map<String, Object>> saveIcon(@RequestBody Map<String, Object> body) {
        String code = str(body.get("menuCode"), "");
        Map<String, Object> icon = new LinkedHashMap<>();
        icon.put("iconType", intValOr(body.get("iconType"), 1));
        icon.put("iconPath", str(body.get("iconPath"), ""));
        store.customIcons.put(code, icon);
        pref.saveIcon(code, icon);
        log(body, "layout", "menu.icon", "设置菜单自定义图标 " + code);
        return R.ok(icon);
    }

    // ==================== 6. 现场登记必填项与追加组合项目 ====================

    @GetMapping("/visit/required-fields")
    @Operation(summary = "现场登记字段与必填项（读取 register.required.fields，覆盖人员登记表单 31 项）")
    public R<Map<String, Object>> requiredFields(@RequestParam(required = false) Long institutionId) {
        Map<String, String> labels = new LinkedHashMap<>();
        // 一、基本信息（14 项）
        labels.put("examType", "体检类型");
        labels.put("idType", "证件类型");
        labels.put("idCard", "证件号码");
        labels.put("name", "姓名");
        labels.put("gender", "性别");
        labels.put("idValidUntil", "证件有效期限");
        labels.put("birthday", "出生日期");
        labels.put("phone", "联系电话");
        labels.put("age", "年龄");
        labels.put("marriage", "婚姻");
        labels.put("nationality", "国籍");
        labels.put("education", "文化程度");
        labels.put("occupation", "职业");
        labels.put("dept", "部门");
        // 二、工作 / 单位信息（11 项）
        labels.put("companyId", "工作单位");
        labels.put("householdType", "户口类型");
        labels.put("householdAddress", "户籍地址");
        labels.put("homeAddress", "家庭住址");
        labels.put("introducer", "介绍人");
        labels.put("familyContactRoom", "家庭联系室");
        labels.put("deptUnit", "部门（单位）");
        labels.put("userLevel", "用户等级");
        labels.put("identityDesc", "身份说明");
        labels.put("reportReceiveWay", "报告领取方式");
        labels.put("pregnant", "是否怀孕");
        // 三、其他登记信息（6 项）
        labels.put("freeCompanyRemark", "免费单位备注");
        labels.put("archiveType", "档案类型");
        labels.put("dataSource", "数据来源");
        labels.put("usePlace", "使用地点");
        labels.put("remark", "备注");
        labels.put("examNameRemark", "检查名称备注");

        List<String> required = paramService.requiredFields(inst(institutionId));
        List<Map<String, Object>> fields = new ArrayList<>();
        int i = 0;
        for (Map.Entry<String, String> e : labels.entrySet()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("prop", e.getKey());
            m.put("label", e.getValue());
            m.put("group", i < 14 ? "basic" : (i < 25 ? "work" : "other"));
            m.put("required", required.contains(e.getKey()));
            fields.add(m);
            i++;
        }
        return R.ok(Map.of("fields", fields, "required", required, "total", fields.size()));
    }

    @GetMapping("/visit/items")
    @Operation(summary = "本次体检项目（含登记后追加项目）")
    public R<List<Map<String, Object>>> visitItems(@RequestParam(required = false) String visitNo) {
        List<Map<String, Object>> base = new ArrayList<>();
        base.add(itemRow("PKG-001", "入职体检套餐", "2", new BigDecimal("280.00"), true));
        base.add(itemRow("PKG-001-1", "血常规", "1", new BigDecimal("25.00"), true));
        List<Map<String, Object>> added = store.addItems.getOrDefault(str(visitNo, ""), List.of());
        base.addAll(added);
        return R.ok(base);
    }

    @PostMapping("/visit/add-item")
    @Operation(summary = "登记后追加组合项目（仅本次订单生效、含打折标记与操作留痕）")
    public R<Map<String, Object>> addItem(@RequestBody Map<String, Object> body) {
        String visitNo = str(body.get("visitNo"), "");
        if (visitNo.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "体检号不能为空");
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", "ADD-" + store.nextId());
        row.put("visitNo", visitNo);
        row.put("itemName", str(body.get("itemName"), "追加项目"));
        row.put("itemType", intValOr(body.get("itemType"), 2));
        row.put("price", bd(body.get("price")) == null ? BigDecimal.ZERO : bd(body.get("price")));
        row.put("joinDiscount", body.get("joinDiscount") == null || bool(body.get("joinDiscount")));
        row.put("source", "追加（仅本次订单生效，不修改套餐模板）");
        row.put("createdAt", now());
        store.addItems.computeIfAbsent(visitNo, k -> new java.util.concurrent.CopyOnWriteArrayList<>()).add(row);
        log(body, "onsite-register", "visit.add-item", "追加组合项目 " + row.get("itemName"));
        return R.ok(row);
    }

    @PostMapping("/visit/save")
    @Operation(summary = "现场登记保存（生成体检号、按证件号复用档案号、完整字段落库并留痕）")
    public R<Map<String, Object>> visitSave(@RequestBody Map<String, Object> body) {
        String name = str(body.get("name"), "").trim();
        String idCard = str(body.get("idCard"), "").trim();
        if (name.isEmpty() || idCard.isEmpty()) {
            return R.fail(BizCode.PARAM_ERROR, "姓名与证件号码为必填项");
        }
        String regType = "GROUP".equalsIgnoreCase(str(body.get("regType"), "PERSON")) ? "GROUP" : "PERSON";
        String campus = str(body.get("campusId"), "0");
        String examType = str(body.get("examType"), "HEALTH");
        String day = LocalDate.now().format(DAY);
        // BUG-007：同一证件号近 30 天同类体检拦截，防止重复档案与重复计费；forceContinue=true 可强制继续
        try {
            List<Map<String, Object>> dup = jdbc.queryForList(
                    "SELECT visit_no FROM visit_register WHERE id_card=? AND exam_type=? AND is_deleted=0 "
                            + "AND created_at >= DATE_SUB(NOW(), INTERVAL 30 DAY) LIMIT 1", idCard, examType);
            if (!dup.isEmpty() && !"true".equalsIgnoreCase(str(body.get("forceContinue"), "false"))) {
                return R.fail(BizCode.BIZ_ERROR, "该证件号近 30 天已登记体检（" + str(dup.get(0).get("visit_no"), "") + "），请勿重复登记");
            }
        } catch (Exception ignored) { /* 表未就绪时跳过查重 */ }
        // V4：体检号 = 体检类型序号 + 当天年月日 + 4 位流水（0000-9999，按当天登记顺序递增）
        String visitNo;
        try {
            visitNo = generateVisitNo(examType);
        } catch (IllegalStateException e) {
            return R.fail(BizCode.BIZ_ERROR, e.getMessage());
        }
        String seq = visitNo.substring(visitNo.length() - 4);
        String archiveNo = findArchiveNo(idCard);
        boolean reused = archiveNo != null;
        if (!reused) archiveNo = "DA" + day + seq;
        long id = VISIT_ID_BASE + idWorker.nextId();

        String extJson;
        try {
            extJson = MAPPER.writeValueAsString(body);
        } catch (Exception e) {
            extJson = "{}";
        }
        String createdBy = str(body.get("userName"), str(body.get("userId"), "admin"));

        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", Long.toString(id));   // 19 位 ID 转字符串，避免 JS 精度丢失
        row.put("visitNo", visitNo);
        row.put("regType", regType);
        row.put("examType", examType);
        row.put("idType", str(body.get("idType"), "居民身份证"));
        row.put("idCard", idCard);
        row.put("name", name);
        row.put("gender", str(body.get("gender"), ""));
        row.put("birthday", str(body.get("birthday"), ""));
        row.put("phone", str(body.get("phone"), ""));
        row.put("campusId", campus);
        row.put("archiveNo", archiveNo);
        row.put("archiveReused", reused);
        row.put("companyId", str(body.get("companyId"), ""));
        row.put("packageId", str(body.get("packageId"), ""));
        row.put("packageName", str(body.get("packageName"), "入职体检套餐"));
        row.put("templateId", str(body.get("templateId"), ""));
        row.put("extJson", extJson);
        row.put("createdBy", createdBy);
        row.put("createdAt", now());

        boolean persisted = persistVisit(row, body);
        row.put("persisted", persisted);
        if (!persisted) store.registers.add(0, row);
        // BUG-001：个人登记同步写入体检主干（pe_person + pe_exam_order），
        // 使体检号在列表/在检/科室/总检/报告六处一致可见，消除数据分裂。
        Map<String, Object> main = syncToMain(body, row);
        row.put("orderId", main.get("orderId"));
        row.put("personId", main.get("personId"));
        row.put("syncedToMain", main.get("ok"));
        if (main.get("error") != null) { row.put("syncError", main.get("error")); log(body, "onsite-register", "sync.fail", "主干同步失败：" + main.get("error")); }

        log(body, "onsite-register", "register.save",
                "现场登记保存：" + name + "，体检号 " + visitNo
                        + (reused ? "（按证件号复用档案 " + archiveNo + "）" : ""));
        return R.ok(withGuide(row));
    }

    @GetMapping("/visit/next-no")
    @Operation(summary = "预览下一个体检号（不落库、不占用流水）")
    public R<Map<String, Object>> visitNextNo(@RequestParam(defaultValue = "HEALTH") String examType) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("examType", examType);
        out.put("rule", "体检类型序号 + yyyyMMdd + 4 位流水（0000-9999，按当天登记顺序）");
        try {
            out.put("visitNo", generateVisitNo(examType));
        } catch (IllegalStateException e) {
            return R.fail(BizCode.BIZ_ERROR, e.getMessage());
        }
        return R.ok(out);
    }

    /**
     * V4 体检号：体检类型序号（字典 itemValue）+ yyyyMMdd + 4 位流水。
     * 流水从 0000 起按当天登记顺序递增；DB 与内存态取当天最大流水 +1，重启不丢。
     */
    private String generateVisitNo(String examType) {
        String prefix = examTypeSeq(examType) + LocalDate.now().format(DAY);
        int next = 0;
        try {
            List<String> nos = jdbc.queryForList(
                    "SELECT visit_no FROM visit_register WHERE visit_no LIKE ?", String.class, prefix + "____");
            for (String no : nos) next = Math.max(next, tailOf(no, prefix));
        } catch (Exception ignored) {
            // 表未就绪：仅用内存态记录
        }
        for (Map<String, Object> r : store.registers) {
            next = Math.max(next, tailOf(str(r.get("visitNo"), ""), prefix));
        }
        if (next > 9999) throw new IllegalStateException("当日体检号流水已用尽（0000-9999）");
        return prefix + String.format("%04d", next);
    }

    /** 体检类型序号取自体检类型字典 itemValue（健康体检=1 / 职业病=2 / 健康证=3 / 学生=4）。 */
    private String examTypeSeq(String examType) {
        for (Map<String, Object> t : store.examTypes) {
            if (examType.equals(str(t.get("itemCode"), ""))) {
                String v = str(t.get("itemValue"), "");
                return v.matches("\\d+") ? v : String.valueOf(intValOr(t.get("sortNo"), 1));
            }
        }
        return "0";
    }

    /** 解析已有体检号的 4 位流水并返回下一个值；非本规则的历史号忽略。 */
    private static int tailOf(String no, String prefix) {
        if (no == null || !no.startsWith(prefix) || no.length() < prefix.length() + 4) return 0;
        String t = no.substring(prefix.length(), prefix.length() + 4);
        return t.matches("\\d{4}") ? Integer.parseInt(t) + 1 : 0;
    }

    @GetMapping("/visit/list")
    @Operation(summary = "现场登记记录（最近登记，DB 优先 / 内存兜底）")
    public R<List<Map<String, Object>>> visitList(@RequestParam(defaultValue = "20") int limit) {
        int size = Math.min(Math.max(limit, 1), 200);
        List<Map<String, Object>> out = new ArrayList<>();
        try {
            out.addAll(jdbc.queryForList(
                    "SELECT * FROM visit_register WHERE is_deleted=0 ORDER BY created_at DESC LIMIT ?", size));
        } catch (Exception ignored) {
            // visit_register 尚未导入或数据库不可用时，使用内存态记录继续提供联调
        }
        if (out.isEmpty()) {
            out.addAll(store.registers.subList(0, Math.min(size, store.registers.size())));
        }
        return R.ok(out);
    }

    /**
     * BUG-001：个人登记同步写入体检主干，保证登记号（visitNo）在
     * 列表 / 在检 / 科室 / 总检 / 报告六处一致可见。按证件号复用已有人事档案，
     * 幂等：同一 visitNo 已存在订单则跳过，不重复插库。
     */
    private Map<String, Object> syncToMain(Map<String, Object> body, Map<String, Object> row) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", false);
        String visitNo = str(row.get("visitNo"), "");
        String idCard = str(row.get("idCard"), "");
        if (visitNo.isEmpty() || idCard.isEmpty()) return out;
        try {
            // 幂等：主干已存在该体检号则复用
            List<Map<String, Object>> exist = jdbc.queryForList(
                    "SELECT order_id, person_id FROM pe_exam_order WHERE pe_no=? ORDER BY order_id DESC LIMIT 1", visitNo);
            if (!exist.isEmpty()) {
                out.put("ok", true);
                out.put("orderId", exist.get(0).get("order_id"));
                out.put("personId", exist.get(0).get("person_id"));
                return out;
            }
            // 人事档案：按证件号复用，否则新建
            Long personId = null;
            List<Map<String, Object>> ps = jdbc.queryForList(
                    "SELECT person_id FROM pe_person WHERE id_card_no=? ORDER BY person_id DESC LIMIT 1", idCard);
            if (!ps.isEmpty()) personId = ((Number) ps.get(0).get("person_id")).longValue();
            String sexFlag = "女".equals(str(row.get("gender"), "")) ? "2" : "男".equals(str(row.get("gender"), "")) ? "1" : str(body.get("sexFlag"), "");
            // 主干 physical_type_flag / hospital_area_flag 为 varchar(2) 编码列，需把 HEALTH 等枚举映射为短编码
            String examCode = examTypeCode(str(row.get("examType"), "HEALTH"));
            String campusCode = shortCode(str(row.get("campusId"), "0"));
            if (personId == null) {
                personId = insertKey("INSERT INTO pe_person (pe_no,name,sex_flag,id_card_no,birthday,age,phone,"
                        + "work_unit,unit_id,register_date,exam_date,physical_type_flag,hospital_area_flag,"
                        + "archive_no,creator,create_time,person_status,campus_id) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,NOW(),'20',?)",
                        visitNo, str(row.get("name"), ""), sexFlag, idCard,
                        nullIfEmpty(str(row.get("birthday"), "")), bd(body.get("age")), str(row.get("phone"), ""),
                        str(body.get("company"), str(body.get("companyName"), "")), nullIfEmpty(str(body.get("companyId"), "")),
                        // 登记日期＝分配套餐并保存的当天；体检日期按口径留空，等来检确认/首个项目录结果时再写
                        LocalDate.now().toString(), null, examCode,
                        campusCode, str(row.get("archiveNo"), ""),
                        str(row.get("createdBy"), "admin"), dataScope.currentCampusId());
            } else {
                // 复用档案：更新体检号与登记日期，保留历史档案字段
                jdbc.update("UPDATE pe_person SET pe_no=?, register_date=?, modify_time=NOW() WHERE person_id=?",
                        visitNo, LocalDate.now().toString(), personId);
            }
            BigDecimal origin = bd(body.get("originalTotal"));
            BigDecimal receivable = bd(body.get("payable"));
            if (receivable.compareTo(BigDecimal.ZERO) <= 0) receivable = origin;
            Long orderId = insertKey("INSERT INTO pe_exam_order (person_id,pe_no,hospital_area_flag,physical_type_flag,"
                    + "package_id,package_name,total_origin,total_discount,total_receivable,total_paid,status,operator,register_time,source_channel,campus_id) "
                    + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,NOW(),'ONSITE',?)",
                    personId, visitNo, campusCode, examCode,
                    nullIfEmpty(str(body.get("packageId"), "")), str(body.get("packageName"), ""),
                    origin, origin.subtract(receivable).max(BigDecimal.ZERO), receivable, receivable,
                    "1", str(row.get("createdBy"), "admin"), dataScope.currentCampusId());
            // 组合项目明细：从登记表单 items 写入主干订单明细
            Object itemsObj = body.get("items");
            if (itemsObj instanceof List<?> items) {
                int sort = 0;
                for (Object io : items) {
                    if (!(io instanceof Map<?, ?> im)) continue;
                    String name = str(im.get("itemName"), str(im.get("name"), str(im.get("comboName"), "")));
                    if (name.isEmpty()) continue;
                    BigDecimal price = bd(im.get("price"));
                    jdbc.update("INSERT INTO pe_order_item (order_id,item_type,source_type,name_snapshot,"
                            + "dept_name_snapshot,origin_price,unit_price,final_price,qty,sort_no) "
                            + "VALUES (?,'2','MA',?,?,?,?,?,1,?)",
                            orderId, name, str(im.get("deptName"), ""), price, price, price, ++sort);
                }
            }
            out.put("ok", true); out.put("orderId", orderId); out.put("personId", personId);
        } catch (Exception e) {
            // 主干表结构差异不阻断登记主流程，visit_register 仍完整落库
            out.put("error", e.getMessage());
        }
        return out;
    }

    private Long insertKey(String sql, Object... args) {
        org.springframework.jdbc.support.GeneratedKeyHolder kh = new org.springframework.jdbc.support.GeneratedKeyHolder();
        try {
            jdbc.update(conn -> {
                java.sql.PreparedStatement ps = conn.prepareStatement(sql, java.sql.Statement.RETURN_GENERATED_KEYS);
                for (int i = 0; i < args.length; i++) ps.setObject(i + 1, args[i]);
                return ps;
            }, kh);
            Number k = kh.getKey();
            return k == null ? null : k.longValue();
        } catch (Exception e) { return null; }
    }

    private static Object nullIfEmpty(String v) { return v == null || v.isEmpty() ? null : v; }

    /** 体检类型枚举 → 主干两位编码（pe_exam_order.physical_type_flag varchar(2)）。 */
    private static String examTypeCode(String examType) {
        if (examType == null) return "1";
        return switch (examType.toUpperCase()) {
            case "HEALTH", "健康体检" -> "1";
            case "OCCUPATION", "职业健康", "职业体检" -> "2";
            case "STUDENT", "学生体检" -> "3";
            case "CERTIFICATE", "健康证" -> "4";
            default -> examType.matches("\\d{1,2}") ? examType : "1";
        };
    }

    /** 院区标识截断为主干两位编码（varchar(2)）。 */
    private static String shortCode(String v) {
        if (v == null || v.isEmpty()) return "0";
        if (v.matches("\\d{1,2}")) return v;
        return "0";
    }

    /**
     * 写入 visit_register：个人登记表单的全部字段结构化落库（不再只依赖 ext_json），
     * 含证件类型 / 证件读取渠道两个 CHECKBOX 多选列。表未就绪时返回 false，由调用方回落内存态。
     */
    private boolean persistVisit(Map<String, Object> r, Map<String, Object> body) {
        try {
            Object[] args = new Object[] {
                    Long.parseLong(str(r.get("id"), "0")), r.get("visitNo"), r.get("regType"),
                    r.get("examType"), r.get("idType"), jsonOf(body.get("idTypes")),
                    jsonOf(body.get("readChannels")), r.get("idCard"), r.get("name"),
                    str(body.get("nameEn"), ""), r.get("gender"), r.get("birthday"),
                    bd(body.get("age")), str(body.get("ageUnit"), "岁"), r.get("phone"),
                    r.get("campusId"), r.get("archiveNo"), r.get("companyId"), r.get("packageId"),
                    r.get("templateId"), str(body.get("examMethod"), ""),
                    str(body.get("preDate"), ""), str(body.get("preSlot"), ""),
                    str(body.get("marriage"), ""), str(body.get("nationality"), ""),
                    str(body.get("education"), ""), str(body.get("occupation"), ""),
                    str(body.get("pregnant"), ""), str(body.get("dept"), ""),
                    str(body.get("company"), ""), bool(body.get("companyKeep")) ? 1 : 0,
                    str(body.get("householdType"), ""), str(body.get("householdAddress"), ""),
                    str(body.get("homeAddress"), ""), str(body.get("introducer"), ""),
                    str(body.get("introducerDept"), ""), str(body.get("familyContact"), ""),
                    str(body.get("userLevel"), ""), str(body.get("identityDesc"), ""),
                    str(body.get("reportReceiveWay"), ""), str(body.get("freeBreakfast"), ""),
                    str(body.get("campusType"), ""), str(body.get("dataSource"), ""),
                    str(body.get("usePlace"), ""), str(body.get("remark"), ""),
                    str(body.get("packageRemark"), ""),
                    jsonOf(body.get("items")), jsonOf(body.get("fees")),
                    bd(body.get("originalTotal")), bd(body.get("discount")), bd(body.get("payable")),
                    body.containsKey("updateArchive") ? (bool(body.get("updateArchive")) ? 1 : 0) : 1,
                    bool(body.get("photoFlag")) ? 1 : 0,
                    r.get("extJson"), r.get("createdBy"), r.get("createdAt")
            };
            jdbc.update("INSERT INTO visit_register "
                            + "(id,visit_no,reg_type,exam_type,id_type,id_types,read_channels,id_card,name,name_en,"
                            + "gender,birthday,age,age_unit,phone,campus_id,archive_no,company_id,package_id,template_id,"
                            + "exam_method,pre_date,pre_slot,marriage,nationality,education,occupation,pregnant,"
                            + "dept,company_name,company_keep,household_type,household_address,home_address,"
                            + "introducer,introducer_dept,family_contact,user_level,identity_desc,report_receive_way,"
                            + "free_breakfast,campus_type,data_source,use_place,remark,package_remark,"
                            + "items_json,fees_json,original_total,discount,payable,update_archive,photo_flag,"
                            + "ext_json,created_by,created_at,is_deleted) "
                            + "VALUES (?,?,?,?,?,?,?,?,"
                            + "?,?,?,?,?,?,?,?,"
                            + "?,?,?,?,?,?,?,?,"
                            + "?,?,?,?,?,?,?,?,"
                            + "?,?,?,?,?,?,?,?,"
                            + "?,?,?,?,?,?,?,?,"
                            + "?,?,?,?,?,?,?,?,0)",
                    args);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** 多选值 / 项目明细统一序列化为 JSON 字符串存列。 */
    private static String jsonOf(Object o) {
        if (o == null) return null;
        if (o instanceof String s) return s;
        try {
            return MAPPER.writeValueAsString(o);
        } catch (Exception e) {
            return null;
        }
    }

    /** 档案按证件号码复用：先查库，再查内存兜底记录。 */
    private String findArchiveNo(String idCard) {
        try {
            List<String> rows = jdbc.queryForList(
                    "SELECT archive_no FROM visit_register WHERE id_card=? AND is_deleted=0 "
                            + "AND archive_no IS NOT NULL ORDER BY created_at DESC LIMIT 1",
                    String.class, idCard);
            if (!rows.isEmpty()) return rows.get(0);
        } catch (Exception ignored) {
            // 表未就绪
        }
        for (Map<String, Object> m : store.registers) {
            if (idCard.equals(str(m.get("idCard"), "")) && m.get("archiveNo") != null) {
                return str(m.get("archiveNo"), null);
            }
        }
        return null;
    }

    /** 登记成功后附加导检单所需展示数据（与隐藏 iframe 打印模板共用）。 */
    private Map<String, Object> withGuide(Map<String, Object> row) {
        Map<String, Object> out = new LinkedHashMap<>(row);
        out.put("examDate", LocalDate.now().toString());
        String code = str(row.get("campusId"), "0");
        out.put("campusName", switch (code) {
            case "1" -> "东院区";
            case "2" -> "西院区";
            default -> "总院区";
        });
        List<Map<String, Object>> items = new ArrayList<>();
        items.add(Map.of("dept", "检验科", "itemName", "血常规、肝肾功能、血脂血糖", "place", "2F 东侧采血区"));
        items.add(Map.of("dept", "影像科", "itemName", "胸部 DR 正位", "place", "1F 西侧影像区"));
        items.add(Map.of("dept", "心电室", "itemName", "十二导联心电图", "place", "2F 203 室"));
        items.add(Map.of("dept", "内科", "itemName", "内科常规查体", "place", "3F 305 室"));
        out.put("items", items);
        return out;
    }

    // ==================== 7. 结算与折扣、折扣审批 ====================

    @PostMapping("/settlement/calc")
    @Operation(summary = "结算试算：单项/整体互斥、折扣率或直改金额、超限判定")
    public R<Map<String, Object>> settlementCalc(@RequestBody Map<String, Object> body) {
        List<V2RuleService.Item> items = parseItems(body.get("items"));
        boolean overall = bool(body.get("overall"));
        if (V2RuleService.discountConflict(overall, items)) {
            return R.fail(BizCode.PARAM_ERROR, "整体折扣与单项折扣互斥，勾选整体折扣后单项折扣不可用");
        }
        V2RuleService.SettlementResult r = V2RuleService.calc(items, overall,
                bd(body.get("overallDiscount")), bd(body.get("directPayable")), bd(body.get("paidAmount")));
        BigDecimal personalMax = bd(body.get("personalMaxDiscount"));
        if (personalMax == null) personalMax = paramService.getDecimal(DEFAULT_INST, SysParamService.KEY_DISCOUNT_PERSONAL_MAX);
        boolean need = V2RuleService.needApprove(r.effectiveDiscount(), personalMax);
        Map<String, Object> out = resultMap(r);
        out.put("needApprove", need);
        out.put("personalMaxDiscount", personalMax);
        out.put("overallDiscount", bd(body.get("overallDiscount")));
        return R.ok(out);
    }

    @PostMapping("/settlement/submit")
    @Operation(summary = "生成结算单（超个人上限须先审批通过）")
    public R<Map<String, Object>> settlementSubmit(@RequestBody Map<String, Object> body) {
        List<V2RuleService.Item> items = parseItems(body.get("items"));
        boolean overall = bool(body.get("overall"));
        if (V2RuleService.discountConflict(overall, items)) {
            return R.fail(BizCode.PARAM_ERROR, "整体折扣与单项折扣互斥");
        }
        V2RuleService.SettlementResult r = V2RuleService.calc(items, overall,
                bd(body.get("overallDiscount")), bd(body.get("directPayable")), bd(body.get("paidAmount")));
        BigDecimal personalMax = bd(body.get("personalMaxDiscount"));
        if (personalMax == null) personalMax = paramService.getDecimal(DEFAULT_INST, SysParamService.KEY_DISCOUNT_PERSONAL_MAX);
        String visitNo = str(body.get("visitNo"), "");
        if (V2RuleService.needApprove(r.effectiveDiscount(), personalMax)) {
            boolean approved = persist.hasApprovedApply(visitNo);
            if (!approved) {
                return R.fail(BizCode.BIZ_ERROR, "折扣超出个人最大折扣率，请先提交折扣审批并通过后结算");
            }
        }
        Map<String, Object> bill = new LinkedHashMap<>(resultMap(r));
        bill.put("settlementNo", "JS" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMddHHmmss")) + store.nextId());
        bill.put("visitNo", visitNo);
        bill.put("examType", str(body.get("examType"), "HEALTH"));
        bill.put("discountMode", overall ? 2 : 1);
        bill.put("payMethod", str(body.get("payMethod"), "cash"));
        bill.put("status", 1);
        bill.put("statusName", "已结算");
        bill.put("createdAt", now());
        // 先落库再回内存：落库失败直接报错，避免出现「界面说成功、重启就没了」
        persist.insertSettlement(bill, str(body.get("userName"), "系统管理员"), ip(),
                str(body.get("pageCode"), "settlement"), str(body.get("buttonCode"), "settlement.submit"));
        store.settlements.add(0, bill);
        log(body, "settlement", "settlement.submit", "生成结算单 " + bill.get("settlementNo"));
        return R.ok(bill);
    }

    @PostMapping("/settlement/void")
    @Operation(summary = "作废结算（不做权限拦截但必须写操作日志）")
    public R<Boolean> settlementVoid(@RequestBody Map<String, Object> body) {
        String no = str(body.get("settlementNo"), "");
        int hit = persist.voidSettlement(no, str(body.get("reason"), ""));
        if (hit == 0) {
            return R.fail(BizCode.PARAM_NOT_FOUND, "结算单不存在或已作废：" + no);
        }
        for (Map<String, Object> s : store.settlements) {
            if (no.equals(str(s.get("settlementNo"), ""))) {
                s.put("status", 2);
                s.put("statusName", "已作废");
                s.put("voidReason", str(body.get("reason"), ""));
                s.put("voidTime", now());
            }
        }
        log(body, "settlement", "settlement.void", "作废结算 " + no + "，原因：" + str(body.get("reason"), "未填写"));
        return R.ok(true);
    }

    @GetMapping("/settlement/list")
    @Operation(summary = "结算单列表（以 exam_settlement 库表为准，重启不丢）")
    public R<List<Map<String, Object>>> settlementList(@RequestParam(required = false) String visitNo) {
        List<Map<String, Object>> rows = persist.listSettlements(visitNo, 500);
        if (rows.isEmpty() && store.settlements.size() > 0) {
            // 兼容：本进程内刚写入但库未返回（极端情况）时回退内存
            rows = store.settlements.stream()
                    .filter(s -> visitNo == null || visitNo.isBlank() || visitNo.equals(str(s.get("visitNo"), "")))
                    .collect(Collectors.toList());
        }
        return R.ok(rows);
    }

    @GetMapping("/settlement/page")
    @Operation(summary = "结算单分页（服务端分页）")
    public R<Map<String, Object>> settlementPage(@RequestParam(required = false) String visitNo,
                                                 @RequestParam(defaultValue = "1") int current,
                                                 @RequestParam(defaultValue = "10") int size) {
        int cur = Math.max(1, current);
        int sz = Math.min(200, Math.max(1, size));
        List<Map<String, Object>> rows;
        int total;
        try {
            total = persist.countSettlements(visitNo);
            rows = persist.pageSettlements(visitNo, (cur - 1) * sz, sz);
        } catch (Exception e) {
            LOGGER.warn("[V2] 结算单分页失败，回退内存：{}", e.getMessage());
            List<Map<String, Object>> all = store.settlements.stream()
                    .filter(s -> visitNo == null || visitNo.isBlank() || visitNo.equals(str(s.get("visitNo"), "")))
                    .collect(Collectors.toList());
            total = all.size();
            int from = Math.min((cur - 1) * sz, total);
            rows = all.subList(from, Math.min(from + sz, total));
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("records", rows);
        m.put("total", total);
        m.put("current", cur);
        m.put("size", sz);
        return R.ok(m);
    }

    @GetMapping("/discount-apply/list")
    @Operation(summary = "折扣审批单列表（以 sys_discount_apply 库表为准）")
    public R<List<Map<String, Object>>> discountApplyList() {
        List<Map<String, Object>> rows = persist.listDiscountApplies(500);
        return R.ok(rows.isEmpty() ? store.discountApplies : rows);
    }

    @GetMapping("/discount-apply/page")
    @Operation(summary = "折扣审批单分页（服务端分页）")
    public R<Map<String, Object>> discountApplyPage(@RequestParam(defaultValue = "1") int current,
                                                    @RequestParam(defaultValue = "10") int size) {
        int cur = Math.max(1, current);
        int sz = Math.min(200, Math.max(1, size));
        List<Map<String, Object>> rows;
        int total;
        try {
            total = persist.countDiscountApplies();
            rows = persist.pageDiscountApplies((cur - 1) * sz, sz);
        } catch (Exception e) {
            LOGGER.warn("[V2] 折扣审批分页失败，回退内存：{}", e.getMessage());
            total = store.discountApplies.size();
            int from = Math.min((cur - 1) * sz, total);
            rows = store.discountApplies.subList(from, Math.min(from + sz, total));
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("records", rows);
        m.put("total", total);
        m.put("current", cur);
        m.put("size", sz);
        return R.ok(m);
    }

    @GetMapping("/discount-apply/approved")
    @Operation(summary = "该体检号是否已有通过的折扣审批（分页后前端不再依赖整表判断）")
    public R<Boolean> discountApproved(@RequestParam String visitNo) {
        try {
            return R.ok(persist.hasApprovedApply(visitNo));
        } catch (Exception e) {
            LOGGER.warn("[V2] 查询折扣审批通过状态失败 visitNo={}：{}", visitNo, e.getMessage());
            return R.ok(store.discountApplies.stream()
                    .anyMatch(a -> visitNo.equals(str(a.get("visitNo"), "")) && intVal(a.get("approveStatus")) == 1));
        }
    }

    @PostMapping("/discount-apply/create")
    @Operation(summary = "提交折扣申请（推送管理员/主任/护士长审批）")
    public R<Map<String, Object>> discountApplyCreate(@RequestBody Map<String, Object> body) {
        Map<String, Object> apply = new LinkedHashMap<>();
        apply.put("id", String.valueOf(store.nextId()));
        apply.put("visitNo", str(body.get("visitNo"), ""));
        apply.put("applyUserName", str(body.get("applyUserName"), "前台操作员"));
        apply.put("originalAmount", bd(body.get("originalAmount")));
        apply.put("applyDiscount", bd(body.get("applyDiscount")));
        apply.put("applyAmount", bd(body.get("applyAmount")));
        apply.put("applyReason", str(body.get("applyReason"), ""));
        apply.put("approvers", List.of("管理员", "主任", "护士长"));
        apply.put("approveStatus", 0);
        apply.put("approveStatusName", "待审批");
        apply.put("createdAt", now());
        persist.insertDiscountApply(apply);
        store.discountApplies.add(0, apply);
        log(body, "settlement", "discount.apply", "提交折扣审批 " + apply.get("id"));
        return R.ok(apply);
    }

    @PostMapping("/discount-apply/approve")
    @Operation(summary = "审批折扣申请（通过/拒绝，全过程留痕）")
    public R<Map<String, Object>> discountApplyApprove(@RequestBody Map<String, Object> body) {
        String id = str(body.get("id"), "");
        boolean pass = bool(body.get("pass"));
        String approver = str(body.get("approverName"), "管理员");
        String opinion = str(body.get("opinion"), "");
        int hit = 0;
        try {
            hit = persist.approveDiscount(id, pass ? 1 : 2, approver, opinion);
        } catch (Exception e) {
            LOGGER.warn("[V2] 折扣审批更新库失败 id={}：{}", id, e.getMessage());
        }
        for (Map<String, Object> a : store.discountApplies) {
            if (id.equals(str(a.get("id"), ""))) {
                a.put("approveStatus", pass ? 1 : 2);
                a.put("approveStatusName", pass ? "通过" : "拒绝");
                a.put("approverName", approver);
                a.put("approveOpinion", opinion);
                a.put("approveTime", now());
                log(body, "settlement", "discount.approve",
                        (pass ? "通过" : "拒绝") + "折扣审批 " + id);
                return R.ok(a);
            }
        }
        if (hit > 0) {
            Map<String, Object> ok = new LinkedHashMap<>();
            ok.put("id", id);
            ok.put("approveStatus", pass ? 1 : 2);
            ok.put("approveStatusName", pass ? "通过" : "拒绝");
            ok.put("approverName", approver);
            ok.put("approveOpinion", opinion);
            ok.put("approveTime", now());
            log(body, "settlement", "discount.approve", (pass ? "通过" : "拒绝") + "折扣审批 " + id);
            return R.ok(ok);
        }
        return R.fail(BizCode.PARAM_NOT_FOUND, "审批单不存在");
    }

    // ==================== 8. 团体客户与团体合同、名单导入配对 ====================

    @GetMapping("/group-contract/list")
    @Operation(summary = "团体合同列表（支持状态筛选）")
    public R<List<Map<String, Object>>> contractList(@RequestParam(required = false) String companyId,
                                                     @RequestParam(required = false) Integer status,
                                                     @RequestParam(required = false) String keyword) {
        List<Map<String, Object>> rows = persist.listContracts(companyId, status, keyword);
        if (!rows.isEmpty()) {
            return R.ok(rows);
        }
        return R.ok(store.contracts.stream()
                .filter(c -> companyId == null || companyId.isBlank() || companyId.equals(str(c.get("companyId"), "")))
                .filter(c -> status == null || status.equals(intValOr(c.get("status"), 0)))
                .filter(c -> keyword == null || keyword.isBlank()
                        || str(c.get("contractName"), "").contains(keyword)
                        || str(c.get("contractNo"), "").contains(keyword))
                .collect(Collectors.toList()));
    }

    @GetMapping("/group-contract/page")
    @Operation(summary = "团体合同分页（服务端分页 + 列头逐列筛选）")
    public R<Map<String, Object>> contractPage(@RequestParam(required = false) String companyId,
                                               @RequestParam(required = false) Integer status,
                                               @RequestParam(required = false) String keyword,
                                               @RequestParam(required = false) String contractNo,
                                               @RequestParam(required = false) String contractName,
                                               @RequestParam(required = false) String companyName,
                                               @RequestParam(defaultValue = "1") int current,
                                               @RequestParam(defaultValue = "20") int size) {
        int cur = Math.max(1, current);
        int sz = Math.min(200, Math.max(1, size));
        List<Map<String, Object>> rows;
        int total;
        try {
            total = persist.countContracts(companyId, status, keyword, contractNo, contractName, companyName);
            rows = persist.pageContracts(companyId, status, keyword, contractNo, contractName, companyName,
                    (cur - 1) * sz, sz);
        } catch (Exception e) {
            LOGGER.warn("[V2] 合同分页失败，回退内存：{}", e.getMessage());
            List<Map<String, Object>> all = store.contracts.stream()
                    .filter(c -> companyId == null || companyId.isBlank() || companyId.equals(str(c.get("companyId"), "")))
                    .filter(c -> status == null || status.equals(intValOr(c.get("status"), 0)))
                    .filter(c -> keyword == null || keyword.isBlank()
                            || str(c.get("contractName"), "").contains(keyword)
                            || str(c.get("contractNo"), "").contains(keyword))
                    .collect(Collectors.toList());
            total = all.size();
            int from = Math.min((cur - 1) * sz, total);
            rows = all.subList(from, Math.min(from + sz, total));
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("records", rows);
        m.put("total", total);
        m.put("current", cur);
        m.put("size", sz);
        return R.ok(m);
    }

    @GetMapping("/group-contract/{id}")
    @Operation(summary = "合同详情（套餐列表 + 名单，以库表为准）")
    public R<Map<String, Object>> contractDetail(@PathVariable String id) {
        Map<String, Object> detail = persist.contractDetail(id);
        if (detail != null) {
            return R.ok(detail);
        }
        Map<String, Object> c = store.contracts.stream()
                .filter(x -> id.equals(str(x.get("id"), ""))).findFirst().orElse(null);
        if (c == null) return R.fail(BizCode.PARAM_NOT_FOUND, "合同不存在");
        Map<String, Object> fallback = new LinkedHashMap<>(c);
        fallback.put("packages", store.contractPackages.getOrDefault(id, List.of()));
        fallback.put("rosters", store.rosters.getOrDefault(id, List.of()));
        return R.ok(fallback);
    }

    @PostMapping("/group-contract/save")
    @Operation(summary = "新建/编辑团体合同（落 grp_contract）")
    public R<Map<String, Object>> contractSave(@RequestBody Map<String, Object> body) {
        String id = str(body.get("id"), "");
        Map<String, Object> c;
        if (id.isEmpty()) {
            c = new LinkedHashMap<>();
            long newId = store.nextId();
            c.put("id", String.valueOf(newId));
            c.put("contractNo", "HT-" + LocalDateTime.now().getYear() + "-" + newId);
            store.contracts.add(0, c);
        } else {
            c = store.contracts.stream().filter(x -> id.equals(str(x.get("id"), "")))
                    .findFirst().orElse(new LinkedHashMap<>());
            c.put("id", id);
        }
        c.put("contractName", str(body.get("contractName"), "新建团体合同"));
        c.put("companyId", str(body.get("companyId"), "1000000000000000101"));
        c.put("companyName", str(body.get("companyName"), "星辰科技有限公司"));
        c.put("startDate", str(body.get("startDate"), ""));
        c.put("endDate", str(body.get("endDate"), ""));
        c.put("examType", str(body.get("examType"), "HEALTH"));
        int status = intValOr(body.get("status"), 1);
        c.put("status", status);
        c.put("statusName", status == 1 ? "启用" : status == 2 ? "冻结" : "作废");
        try {
            persist.saveContract(c);
        } catch (Exception e) {
            return R.fail(BizCode.BIZ_ERROR, "合同保存失败：" + e.getMessage());
        }
        log(body, "group-contract", "contract.save", "保存团体合同 " + c.get("contractNo"));
        return R.ok(c);
    }

    @PostMapping("/group-contract/status")
    @Operation(summary = "合同状态变更（启用/冻结/作废）")
    public R<Boolean> contractStatus(@RequestBody Map<String, Object> body) {
        String id = str(body.get("id"), "");
        int status = intValOr(body.get("status"), 1);
        int hit = persist.updateContractStatus(id, status);
        for (Map<String, Object> c : store.contracts) {
            if (id.equals(str(c.get("id"), ""))) {
                c.put("status", status);
                c.put("statusName", status == 1 ? "启用" : status == 2 ? "冻结" : "作废");
            }
        }
        if (hit == 0) {
            return R.fail(BizCode.PARAM_NOT_FOUND, "合同不存在：" + id);
        }
        log(body, "group-contract", "contract.status", "变更合同状态 " + id + " -> " + status);
        return R.ok(true);
    }

    @GetMapping("/roster/template")
    @Operation(summary = "名单导入 Excel/CSV 模板")
    public R<Map<String, Object>> rosterTemplate() {
        String csv = "姓名,证件号,手机号,部门,套餐名称\n张三,330101199001011234,13800000001,研发部,入职体检套餐\n";
        return R.ok(Map.of("fileName", "团体名单导入模板.csv", "content", csv,
                "columns", List.of("姓名", "证件号", "手机号", "部门", "套餐名称")));
    }

    @GetMapping("/group-contract/package/list")
    @Operation(summary = "合同套餐列表（读 grp_contract_package）")
    public R<List<Map<String, Object>>> contractPackageList(@RequestParam String contractId) {
        Long cid = asLong(contractId);
        if (cid == null) {
            return R.fail(BizCode.PARAM_ERROR, "contractId 非法");
        }
        return R.ok(persist.listContractPackages(cid));
    }

    @GetMapping("/group-contract/package/options")
    @Operation(summary = "全院可用套餐（合同配套餐、名单手工配对下拉用）")
    public R<List<Map<String, Object>>> contractPackageOptions() {
        List<Map<String, Object>> rows = persist.listActivePackages();
        if (!rows.isEmpty()) {
            return R.ok(rows);
        }
        return R.ok(store.kbPackages.stream()
                .map(p -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("packageId", str(p.get("id"), ""));
                    m.put("packageName", str(p.get("name"), ""));
                    m.put("price", p.get("price"));
                    m.put("examTypeName", str(p.get("examType"), ""));
                    return m;
                }).collect(Collectors.toList()));
    }

    @PostMapping("/group-contract/package/save")
    @Operation(summary = "合同套餐保存（增改，落 grp_contract_package）")
    public R<Map<String, Object>> contractPackageSave(@RequestBody Map<String, Object> body) {
        Map<String, Object> saved;
        try {
            saved = persist.saveContractPackage(body);
        } catch (Exception e) {
            return R.fail(BizCode.BIZ_ERROR, "合同套餐保存失败：" + e.getMessage());
        }
        String contractId = str(body.get("contractId"), "");
        List<Map<String, Object>> list = store.contractPackages.computeIfAbsent(contractId, k -> new ArrayList<>());
        list.removeIf(p -> str(p.get("id"), "").equals(str(saved.get("id"), "")));
        list.add(saved);
        log(body, "group-contract", "contract.package.save",
                "合同 " + contractId + " 保存套餐 " + saved.get("packageName"));
        return R.ok(saved);
    }

    @PostMapping("/group-contract/package/delete")
    @Operation(summary = "合同套餐删除（逻辑删）")
    public R<Boolean> contractPackageDelete(@RequestBody Map<String, Object> body) {
        String id = str(body.get("id"), "");
        int hit = persist.deleteContractPackage(id);
        if (hit == 0) {
            return R.fail(BizCode.PARAM_NOT_FOUND, "套餐行不存在：" + id);
        }
        log(body, "group-contract", "contract.package.delete", "删除合同套餐行 " + id);
        return R.ok(true);
    }

    @PostMapping("/roster/import")
    @Operation(summary = "名单导入：按证件号复用档案，套餐名完全一致自动分配")
    public R<Map<String, Object>> rosterImport(@RequestBody Map<String, Object> body) {
        String contractId = str(body.get("contractId"), "");
        if (contractId.isBlank()) {
            return R.fail(BizCode.PARAM_ERROR, "请先选择合同");
        }
        List<Map<String, Object>> rows = maps(body.get("rows"));
        // 合同套餐以库为准；合同尚未配套餐时回退全院可用套餐名做词典
        List<Map<String, Object>> packages = persist.listContractPackages(asLong(contractId));
        if (packages.isEmpty()) {
            packages = store.contractPackages.getOrDefault(contractId, List.of());
        }
        List<String> names = packages.stream().map(p -> str(p.get("packageName"), ""))
                .filter(s -> !s.isBlank()).collect(Collectors.toList());
        if (names.isEmpty()) {
            names = persist.listActivePackageNames();
        }
        // 已导入名单以库为准（重启不丢）
        List<Map<String, Object>> existingInDb = persist.listRoster(asLong(contractId));
        Set<String> cards = existingInDb.stream().map(r -> str(r.get("idCard"), "")).collect(Collectors.toSet());
        List<Map<String, Object>> inserted = new ArrayList<>();
        int auto = 0, pending = 0, reused = 0;
        for (Map<String, Object> row : rows) {
            String card = str(row.get("idCard"), "");
            String pkgName = str(row.get("packageName"), "");
            V2RuleService.MatchResult m = V2RuleService.matchPackage(pkgName, names);
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("id", String.valueOf(store.nextId()));
            r.put("name", str(row.get("name"), "-"));
            r.put("idCard", card);
            r.put("deptName", str(row.get("deptName"), ""));
            r.put("phone", str(row.get("phone"), ""));
            r.put("packageName", pkgName);
            r.put("matchStatus", m.auto() ? 1 : 3);
            r.put("matchStatusName", m.auto() ? "自动匹配" : "待配对");
            r.put("matchedPackageId", m.auto() ? pkgName : null);
            boolean reuse = !card.isBlank() && cards.contains(card);
            r.put("archiveNo", reuse ? "复用档案" : "DA" + store.nextId());
            r.put("matchUserName", null);
            r.put("matchTime", null);
            inserted.add(r);
            cards.add(card);
            if (m.auto()) auto++; else pending++;
            if (reuse) reused++;
        }
        try {
            persist.insertRosterRows(asLong(contractId), inserted);
        } catch (Exception e) {
            return R.fail(BizCode.BIZ_ERROR, "名单落库失败：" + e.getMessage());
        }
        List<Map<String, Object>> saved = persist.listRoster(asLong(contractId));
        log(body, "group-contract", "roster.import",
                "导入名单 " + rows.size() + " 行，自动匹配 " + auto + "，待配对 " + pending);
        return R.ok(Map.of("total", rows.size(), "autoMatched", auto,
                "pending", pending, "reused", reused, "rows", saved));
    }

    @PostMapping("/roster/match")
    @Operation(summary = "手工配对套餐并记录配对人与时间")
    public R<Map<String, Object>> rosterMatch(@RequestBody Map<String, Object> body) {
        String contractId = str(body.get("contractId"), "");
        String rowId = str(body.get("rowId"), "");
        String pkgName = str(body.get("packageName"), "");
        String userName = str(body.get("userName"), "管理员");
        int hit = persist.matchRosterRow(contractId, rowId, pkgName, userName);
        for (Map<String, Object> r : store.rosters.getOrDefault(contractId, List.of())) {
            if (rowId.equals(str(r.get("id"), ""))) {
                r.put("matchedPackageId", pkgName);
                r.put("matchStatus", 2);
                r.put("matchStatusName", "手工配对");
                r.put("packageName", pkgName);
                r.put("matchUserName", userName);
                r.put("matchTime", now());
            }
        }
        if (hit == 0) {
            return R.fail(BizCode.PARAM_NOT_FOUND, "名单行不存在");
        }
        Map<String, Object> row = persist.listRoster(asLong(contractId)).stream()
                .filter(r -> rowId.equals(str(r.get("id"), ""))).findFirst().orElse(null);
        log(body, "group-contract", "roster.match", "手工配对 " + rowId + " -> " + pkgName);
        return row == null ? R.ok(Map.of("id", rowId, "packageName", pkgName))
                : R.ok(row);
    }

    // ==================== 9. 知识库维护二级三页（按院区权限） ====================

    @GetMapping("/kb/exam-items")
    @Operation(summary = "知识库维护-体检项目（读 pe_exam_item，与主数据一致）")
    public R<List<Map<String, Object>>> kbExamItems(@RequestParam(required = false) String campusName,
                                                    @RequestParam(defaultValue = "2000") int limit) {
        List<Map<String, Object>> rows = kbBridge.listExamItems(limit);
        if (!rows.isEmpty()) {
            return R.ok(filterByCampus(rows, campusName));
        }
        return R.ok(filterByCampus(store.kbExamItems, campusName));
    }

    @GetMapping("/kb/combo-items")
    @Operation(summary = "知识库维护-组合项目（读 pe_combo，包含项取 pe_combo_item）")
    public R<List<Map<String, Object>>> kbComboItems(@RequestParam(required = false) String campusName,
                                                     @RequestParam(defaultValue = "2000") int limit) {
        List<Map<String, Object>> rows = kbBridge.listCombos(limit);
        if (!rows.isEmpty()) {
            return R.ok(filterByCampus(rows, campusName));
        }
        return R.ok(filterByCampus(store.kbComboItems, campusName));
    }

    @GetMapping("/kb/packages")
    @Operation(summary = "知识库维护-套餐维护（读 pe_package，包含组合取 pe_package_combo）")
    public R<List<Map<String, Object>>> kbPackages(@RequestParam(required = false) String campusName,
                                                   @RequestParam(defaultValue = "2000") int limit) {
        List<Map<String, Object>> rows = kbBridge.listPackages(limit);
        if (!rows.isEmpty()) {
            return R.ok(filterByCampus(rows, campusName));
        }
        return R.ok(filterByCampus(store.kbPackages, campusName));
    }

    @PostMapping("/kb/save")
    @Operation(summary = "知识库维护三页通用保存（写正式主数据表）")
    public R<Map<String, Object>> kbSave(@RequestBody Map<String, Object> body) {
        String type = str(body.get("type"), "exam-items");
        Map<String, Object> saved;
        try {
            if ("combo-items".equals(type)) {
                saved = kbBridge.saveCombo(body);
            } else if ("packages".equals(type)) {
                saved = kbBridge.savePackage(body);
            } else {
                saved = kbBridge.saveExamItem(body);
            }
        } catch (Exception e) {
            return R.fail(BizCode.BIZ_ERROR, "保存失败：" + e.getMessage());
        }
        log(body, "kb-maintain", "kb.save", "保存知识库维护数据 " + type + " " + saved.get("name"));
        return R.ok(saved);
    }

    // ==================== 10. 全量操作日志检索与上报 ====================

    @GetMapping("/oper-log/list")
    @Operation(summary = "操作日志检索（按界面与按钮，含 IP/工号/姓名/时间）")
    public R<List<Map<String, Object>>> operLogList(@RequestParam(required = false) String pageCode,
                                                    @RequestParam(required = false) String buttonCode,
                                                    @RequestParam(required = false) String keyword) {
        List<Map<String, Object>> rows = persist.listOperLogs(pageCode, buttonCode, keyword, 500);
        if (!rows.isEmpty()) {
            return R.ok(rows);
        }
        return R.ok(store.operLogs.stream()
                .filter(l -> pageCode == null || pageCode.isBlank() || pageCode.equals(str(l.get("pageCode"), "")))
                .filter(l -> buttonCode == null || buttonCode.isBlank() || buttonCode.equals(str(l.get("buttonCode"), "")))
                .filter(l -> keyword == null || keyword.isBlank() || str(l.get("action"), "").contains(keyword))
                .collect(Collectors.toList()));
    }

    @GetMapping("/oper-log/page")
    @Operation(summary = "操作日志分页检索（服务端分页，万级日志不拖慢首屏）")
    public R<Map<String, Object>> operLogPage(@RequestParam(required = false) String pageCode,
                                              @RequestParam(required = false) String buttonCode,
                                              @RequestParam(required = false) String keyword,
                                              @RequestParam(defaultValue = "1") int current,
                                              @RequestParam(defaultValue = "10") int size) {
        int cur = Math.max(1, current);
        int sz = Math.min(200, Math.max(1, size));
        List<Map<String, Object>> rows;
        int total;
        try {
            total = persist.countOperLogs(pageCode, buttonCode, keyword);
            rows = persist.pageOperLogs(pageCode, buttonCode, keyword, (cur - 1) * sz, sz);
        } catch (Exception e) {
            LOGGER.warn("[V2] 操作日志分页失败，回退内存：{}", e.getMessage());
            List<Map<String, Object>> all = store.operLogs.stream()
                    .filter(l -> pageCode == null || pageCode.isBlank() || pageCode.equals(str(l.get("pageCode"), "")))
                    .filter(l -> buttonCode == null || buttonCode.isBlank() || buttonCode.equals(str(l.get("buttonCode"), "")))
                    .filter(l -> keyword == null || keyword.isBlank() || str(l.get("action"), "").contains(keyword))
                    .collect(Collectors.toList());
            total = all.size();
            int from = Math.min((cur - 1) * sz, total);
            rows = all.subList(from, Math.min(from + sz, total));
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("records", rows);
        m.put("total", total);
        m.put("current", cur);
        m.put("size", sz);
        return R.ok(m);
    }

    @PostMapping("/oper-log/write")
    @Operation(summary = "前端操作日志上报（页面标识、按钮标识、IP、操作人）")
    public R<Boolean> operLogWrite(@RequestBody Map<String, Object> body) {
        log(body, str(body.get("pageCode"), "unknown"), str(body.get("buttonCode"), "unknown"),
                str(body.get("action"), "前端操作"));
        return R.ok(true);
    }

    // ==================== 内部工具方法 ====================

    private Map<String, Object> resultMap(V2RuleService.SettlementResult r) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("originalAmount", r.originalAmount());
        out.put("discountAmount", r.discountAmount());
        out.put("payableAmount", r.payableAmount());
        out.put("paidAmount", r.paidAmount());
        out.put("changeAmount", r.changeAmount());
        out.put("effectiveDiscount", r.effectiveDiscount());
        out.put("overallMode", r.overallMode());
        List<Map<String, Object>> items = new ArrayList<>();
        r.items().forEach(i -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("name", i.name());
            m.put("price", i.price());
            m.put("discountPrice", i.discountPrice());
            items.add(m);
        });
        out.put("items", items);
        return out;
    }

    private Map<String, Object> itemRow(String id, String name, String type, BigDecimal price, boolean join) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("itemName", name);
        m.put("itemType", type);
        m.put("price", price);
        m.put("joinDiscount", join);
        m.put("source", "套餐模板");
        return m;
    }

    private List<V2RuleService.Item> parseItems(Object o) {
        List<V2RuleService.Item> out = new ArrayList<>();
        for (Map<String, Object> m : maps(o)) {
            BigDecimal price = bd(m.get("price"));
            out.add(new V2RuleService.Item(str(m.get("itemName"), str(m.get("name"), "-")),
                    price == null ? BigDecimal.ZERO : price,
                    bd(m.get("itemDiscount")),
                    m.get("joinDiscount") == null || bool(m.get("joinDiscount"))));
        }
        return out;
    }

    private List<Map<String, Object>> filterByCampus(List<Map<String, Object>> rows, String campusName) {
        if (campusName == null || campusName.isBlank()) return new ArrayList<>(rows);
        return rows.stream().filter(r -> intValOr(r.get("shareScope"), 2) == 2
                || campusName.equals(str(r.get("campusName"), ""))).collect(Collectors.toList());
    }

    private void log(Map<String, Object> body, String defaultPage, String defaultButton, String action) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", String.valueOf(store.nextId()));
        m.put("userId", str(body.get("userId"), "admin"));
        m.put("userName", str(body.get("userName"), "系统管理员"));
        m.put("jobNo", str(body.get("jobNo"), "A001"));
        m.put("module", str(body.get("module"), "v2"));
        m.put("pageCode", str(body.get("pageCode"), defaultPage));
        m.put("buttonCode", str(body.get("buttonCode"), defaultButton));
        m.put("action", action);
        m.put("requestUri", request.getRequestURI());
        m.put("requestParam", body.toString());
        m.put("ip", ip());
        m.put("userAgent", str(request.getHeader("User-Agent"), "-"));
        m.put("resultCode", "0");
        m.put("traceId", UUID.randomUUID().toString().replace("-", "").substring(0, 16));
        m.put("createdAt", now());
        store.operLogs.add(0, m);
        // P0-2：操作日志同步落 sys_oper_log，重启后可查（web 上「操作日志」页不再回空）
        persist.insertOperLog(m);
    }

    private String ip() {
        String xf = request.getHeader("X-Forwarded-For");
        if (xf != null && !xf.isBlank()) return xf.split(",")[0].trim();
        return request.getRemoteAddr();
    }

    private String now() {
        return LocalDateTime.now().format(FMT);
    }

    private long inst(Long id) {
        return id == null ? DEFAULT_INST : id;
    }

    /** 字符串 id 转 Long（合同/名单主键），非法返回 null。 */
    private static Long asLong(String s) {
        if (s == null || s.isBlank()) {
            return null;
        }
        try {
            return Long.parseLong(s.trim());
        } catch (Exception e) {
            return null;
        }
    }

    private String key(String a, String b) {
        return str(a, "admin") + ":" + str(b, "");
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

    private static Long bdLong(Object o) {
        if (o == null) return null;
        try {
            return Long.parseLong(String.valueOf(o));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static BigDecimal bd(Object o) {
        if (o == null || String.valueOf(o).isBlank()) return null;
        try {
            return new BigDecimal(String.valueOf(o));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> maps(Object o) {
        if (!(o instanceof List<?> list)) return List.of();
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object x : list) {
            if (x instanceof Map<?, ?> m) out.add((Map<String, Object>) m);
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> mapsAsMap(Object o) {
        if (o instanceof Map<?, ?> m) return new LinkedHashMap<>((Map<String, Object>) m);
        return new LinkedHashMap<>();
    }
}
