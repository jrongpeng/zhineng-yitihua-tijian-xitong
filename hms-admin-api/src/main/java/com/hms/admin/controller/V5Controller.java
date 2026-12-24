package com.hms.admin.controller;

import com.hms.admin.v2.V2DataStore;
import com.hms.common.core.BizCode;
import com.hms.common.core.R;
import com.hms.common.util.SnowflakeIdWorker;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;

/**
 * V5 功能优化接口：两层关系 + 三处双表格。
 *
 * <p>统一挂在 /admin/v2 下（与 V2/V3 具体路径不重叠）：
 *   1) 组合项目 -> 体检项目子项（combo/children）
 *   2) 套餐 -> 组合项目绑定（package/combos）
 *   3) 现场登记订单 -> 组合项目临时选择（order/combo 四个接口）
 * 数据优先取 V2DataStore 内存仓储（演示闭环），写操作统一记录操作人/IP/时间/变更前后明细。</p>
 *
 * @author hms
 */
@RestController
@RequestMapping("/admin/v2")
@Tag(name = "V5 双表格与两层关系", description = "组合项目子项、套餐绑定、现场登记订单组合项目")
public class V5Controller {

    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final long ID_BASE = 5_000_000_000_000_000_000L;

    private final V2DataStore store;
    private final HttpServletRequest request;
    private final SnowflakeIdWorker idWorker = new SnowflakeIdWorker();

    public V5Controller(V2DataStore store, HttpServletRequest request) {
        this.store = store;
        this.request = request;
    }

    // ==================== 1. 组合项目 -> 体检项目子项 ====================

    @GetMapping("/combo/children")
    @Operation(summary = "组合项目已选子项目列表")
    public R<Map<String, Object>> comboChildren(@RequestParam String comboCode) {
        Map<String, Object> combo = findCombo(comboCode);
        if (combo == null) return R.fail(BizCode.PARAM_NOT_FOUND, "组合项目不存在：" + comboCode);
        List<Map<String, Object>> rows = sortByNo(store.comboChildren.getOrDefault(comboCode, List.of()));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("comboCode", comboCode);
        out.put("comboName", str(combo.get("name"), ""));
        out.put("children", rows);
        return R.ok(out);
    }

    /** 全部启用体检项目：供组合项目编辑抽屉左侧表格。 */
    @GetMapping("/combo/exam-items")
    @Operation(summary = "全部启用体检项目（组合项目子项候选）")
    public R<List<Map<String, Object>>> comboExamItems(@RequestParam(required = false) String campusName) {
        List<Map<String, Object>> rows = store.kbExamItems.stream()
                .filter(x -> intVal(x.get("status"), 1) == 1)
                .filter(x -> campusMatch(x, campusName))
                .map(this::viewRow)
                .collect(Collectors.toList());
        return R.ok(rows);
    }

    @PostMapping("/combo/children/save")
    @Operation(summary = "保存组合项目基础信息 + 子项目集合（含二次校验与变更前后日志）")
    public R<Map<String, Object>> comboChildrenSave(@RequestBody Map<String, Object> body) {
        String comboCode = str(body.get("comboCode"), "").trim();
        if (comboCode.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "组合项目编码不能为空");
        Map<String, Object> combo = findCombo(comboCode);
        if (combo == null) return R.fail(BizCode.PARAM_NOT_FOUND, "组合项目不存在：" + comboCode);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> children = body.get("children") instanceof List ? (List<Map<String, Object>>) body.get("children") : List.of();

        // 二次校验：项目存在、启用状态、院区匹配、重复
        String campus = str(body.get("campusName"), str(combo.get("campusName"), ""));
        Set<String> seen = new HashSet<>();
        List<Map<String, Object>> valid = new ArrayList<>();
        int sort = 1;
        for (Map<String, Object> c : children) {
            String itemCode = str(c.get("itemCode"), str(c.get("code"), str(c.get("id"), ""))).trim();
            if (itemCode.isEmpty()) continue;
            if (!seen.add(itemCode)) return R.fail(BizCode.BIZ_ERROR, "体检项目重复：" + itemCode);
            Map<String, Object> item = store.kbExamItems.stream()
                    .filter(x -> itemCode.equals(str(x.get("id"), ""))).findFirst().orElse(null);
            if (item == null) return R.fail(BizCode.BIZ_ERROR, "体检项目不存在：" + itemCode);
            if (intVal(item.get("status"), 1) != 1) return R.fail(BizCode.BIZ_ERROR, "体检项目已停用，不可加入：" + itemCode);
            if (!campusMatch(item, campus)) return R.fail(BizCode.BIZ_ERROR,
                    "体检项目「" + str(item.get("name"), itemCode) + "」不在当前院区适用范围：" + campus);
            Map<String, Object> r = viewRow(item);
            r.put("sortNo", sort++);
            valid.add(r);
        }

        List<Map<String, Object>> before = sortByNo(store.comboChildren.getOrDefault(comboCode, List.of()));
        store.comboChildren.put(comboCode, new CopyOnWriteArrayList<>(valid));

        // 基础信息写回（名称/单价/科室/启用/院区适用/备注）
        updateIfPresent(combo, "name", body.get("name"));
        updateIfPresent(combo, "price", body.get("price"));
        updateIfPresent(combo, "deptName", body.get("deptName"));
        updateIfPresent(combo, "status", body.get("status"));
        updateIfPresent(combo, "campusName", str(body.get("campusName"), "").isEmpty() ? null : body.get("campusName"));
        updateIfPresent(combo, "shareScope", body.get("shareScope"));
        updateIfPresent(combo, "remark", body.get("remark"));
        combo.put("children", valid.stream().map(x -> str(x.get("id"), "")).collect(Collectors.joining(",")));

        String diff = "变更前子项=[" + codesOf(before) + "] 变更后子项=[" + codesOf(valid) + "]";
        log(body, "kb-combo-items", "combo.children.save",
                "保存组合项目「" + str(combo.get("name"), comboCode) + "」(" + comboCode + ") " + diff);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("comboCode", comboCode);
        out.put("children", valid);
        out.put("diff", diff);
        return R.ok(out);
    }

    // ==================== 2. 套餐 -> 组合项目绑定 ====================

    @GetMapping("/package/combos")
    @Operation(summary = "套餐已选组合项目列表")
    public R<Map<String, Object>> packageCombos(@RequestParam String packageCode) {
        Map<String, Object> pkg = findPackage(packageCode);
        if (pkg == null) return R.fail(BizCode.PARAM_NOT_FOUND, "套餐不存在：" + packageCode);
        List<Map<String, Object>> rows = sortByNo(store.packageCombos.getOrDefault(packageCode, List.of()));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("packageCode", packageCode);
        out.put("packageName", str(pkg.get("name"), ""));
        out.put("combos", rows);
        return R.ok(out);
    }

    /** 全部可用组合项目：供套餐编辑双表格左侧（院区过滤、启用状态）。 */
    @GetMapping("/package/combo-candidates")
    @Operation(summary = "全部可用组合项目（套餐绑定候选）")
    public R<List<Map<String, Object>>> packageComboCandidates(@RequestParam(required = false) String campusName) {
        List<Map<String, Object>> rows = store.kbComboItems.stream()
                .filter(x -> intVal(x.get("status"), 1) == 1)
                .filter(x -> campusMatch(x, campusName))
                .map(this::viewRow)
                .collect(Collectors.toList());
        return R.ok(rows);
    }

    @PostMapping("/package/combos/save")
    @Operation(summary = "保存套餐基础信息 + 组合项目绑定（不影响历史订单）")
    public R<Map<String, Object>> packageCombosSave(@RequestBody Map<String, Object> body) {
        String packageCode = str(body.get("packageCode"), "").trim();
        if (packageCode.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "套餐编码不能为空");
        Map<String, Object> pkg = findPackage(packageCode);
        if (pkg == null) return R.fail(BizCode.PARAM_NOT_FOUND, "套餐不存在：" + packageCode);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> combos = body.get("combos") instanceof List ? (List<Map<String, Object>>) body.get("combos") : List.of();
        String campus = str(body.get("campusName"), str(pkg.get("campusName"), ""));
        Set<String> seen = new HashSet<>();
        List<Map<String, Object>> valid = new ArrayList<>();
        int sort = 1;
        for (Map<String, Object> c : combos) {
            String comboCode = str(c.get("comboCode"), str(c.get("code"), str(c.get("id"), ""))).trim();
            if (comboCode.isEmpty()) continue;
            if (!seen.add(comboCode)) return R.fail(BizCode.BIZ_ERROR, "组合项目重复绑定：" + comboCode);
            Map<String, Object> combo = findCombo(comboCode);
            if (combo == null) return R.fail(BizCode.BIZ_ERROR, "组合项目不存在：" + comboCode);
            if (intVal(combo.get("status"), 1) != 1) return R.fail(BizCode.BIZ_ERROR, "组合项目已停用：" + comboCode);
            if (!campusMatch(combo, campus)) return R.fail(BizCode.BIZ_ERROR,
                    "组合项目「" + str(combo.get("name"), comboCode) + "」不在当前院区适用范围：" + campus);
            Map<String, Object> r = viewRow(combo);
            r.put("sortNo", sort++);
            valid.add(r);
        }

        List<Map<String, Object>> before = sortByNo(store.packageCombos.getOrDefault(packageCode, List.of()));
        store.packageCombos.put(packageCode, new CopyOnWriteArrayList<>(valid));
        updateIfPresent(pkg, "name", body.get("name"));
        updateIfPresent(pkg, "price", body.get("price"));
        updateIfPresent(pkg, "campusName", str(body.get("campusName"), "").isEmpty() ? null : body.get("campusName"));
        updateIfPresent(pkg, "shareScope", body.get("shareScope"));
        updateIfPresent(pkg, "description", body.get("remark"));
        pkg.put("children", valid.stream().map(x -> str(x.get("id"), "")).collect(Collectors.joining(",")));

        String diff = "变更前绑定=[" + codesOf(before) + "] 变更后绑定=[" + codesOf(valid) + "]";
        log(body, "kb-packages", "package.combos.save",
                "保存套餐「" + str(pkg.get("name"), packageCode) + "」(" + packageCode + ") " + diff
                        + "；历史体检订单不受影响");

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("packageCode", packageCode);
        out.put("combos", valid);
        out.put("diff", diff);
        return R.ok(out);
    }

    // ==================== 3. 现场登记订单 -> 组合项目（4 接口） ====================

    /** 接口1：全部组合项目列表（院区过滤 + 订单已添加标记 + 分页筛选由前端列头完成）。 */
    @GetMapping("/order/combo/all")
    @Operation(summary = "全部组合项目（院区过滤 + 是否已在订单中标记）")
    public R<List<Map<String, Object>>> orderComboAll(@RequestParam(required = false) String campusName,
                                                      @RequestParam(required = false) String visitNo) {
        Set<String> added = orderComboCodes(visitNo);
        List<Map<String, Object>> rows = store.kbComboItems.stream()
                .filter(x -> intVal(x.get("status"), 1) == 1)
                .filter(x -> campusMatch(x, campusName))
                .map(this::viewRow)
                .peek(r -> r.put("added", added.contains(str(r.get("id"), ""))))
                .collect(Collectors.toList());
        return R.ok(rows);
    }

    /** 接口2：订单已选组合项目列表（来源标识：套餐带入 / 手动追加）。 */
    @GetMapping("/order/combo/selected")
    @Operation(summary = "订单已选组合项目（含来源标识）")
    public R<List<Map<String, Object>>> orderComboSelected(@RequestParam String visitNo) {
        return R.ok(sortByNo(store.visitCombos.getOrDefault(visitNo, List.of())));
    }

    /** 接口3：追加组合项目（仅本次订单，前后端双重校验 + 日志）。 */
    @PostMapping("/order/combo/add")
    @Operation(summary = "追加组合项目到本次订单（重复拦截 + 操作日志）")
    public R<Map<String, Object>> orderComboAdd(@RequestBody Map<String, Object> body) {
        String visitNo = str(body.get("visitNo"), "").trim();
        String comboCode = str(body.get("comboCode"), str(body.get("id"), "")).trim();
        if (visitNo.isEmpty() || comboCode.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "体检号与组合项目编码不能为空");

        Map<String, Object> combo = findCombo(comboCode);
        if (combo == null) return R.fail(BizCode.BIZ_ERROR, "组合项目不存在：" + comboCode);
        if (intVal(combo.get("status"), 1) != 1) return R.fail(BizCode.BIZ_ERROR, "组合项目已停用，不可追加");

        String campus = str(body.get("campusName"), "");
        String userCampus = str(body.get("campusIdName"), "");
        if (!campus.isEmpty() && !campusMatch(combo, campus)) return R.fail(BizCode.BIZ_ERROR, "组合项目不在当前院区权限范围");

        List<Map<String, Object>> rows = store.visitCombos.computeIfAbsent(visitNo, k -> new CopyOnWriteArrayList<>());
        if (rows.stream().anyMatch(r -> comboCode.equals(str(r.get("comboCode"), "")))) {
            return R.fail(BizCode.BIZ_ERROR, "该组合项目已在本次订单中，请勿重复添加");
        }

        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", "OC-" + idWorker.nextId());
        row.put("visitNo", visitNo);
        row.put("comboCode", comboCode);
        row.put("comboName", str(combo.get("name"), comboCode));
        row.put("price", body.get("price") == null ? combo.get("price") : body.get("price"));
        row.put("source", "MANUAL");
        row.put("sourceName", "手动追加");
        row.put("joinDiscount", body.get("joinDiscount") == null || bool(body.get("joinDiscount")));
        row.put("sortNo", rows.size() + 1);
        row.put("operatorId", str(body.get("operatorId"), str(body.get("userId"), "admin")));
        row.put("createdAt", now());
        rows.add(row);

        log(body, "onsite-register", "order.combo.add",
                "订单 " + visitNo + " 追加组合项目「" + row.get("comboName") + "」(" + comboCode + ")，参与折扣=" + row.get("joinDiscount"));
        return R.ok(row);
    }

    /** 接口4：移除组合项目（套餐自带项按规则控制、日志）。 */
    @PostMapping("/order/combo/remove")
    @Operation(summary = "移除订单组合项目（套餐自带按规则控制 + 日志）")
    public R<Map<String, Object>> orderComboRemove(@RequestBody Map<String, Object> body) {
        String visitNo = str(body.get("visitNo"), "").trim();
        String comboCode = str(body.get("comboCode"), str(body.get("id"), "")).trim();
        if (visitNo.isEmpty() || comboCode.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "体检号与组合项目编码不能为空");

        List<Map<String, Object>> rows = store.visitCombos.get(visitNo);
        if (rows == null) return R.fail(BizCode.BIZ_ERROR, "订单未找到已选组合项目：" + visitNo);
        Map<String, Object> target = rows.stream()
                .filter(r -> comboCode.equals(str(r.get("comboCode"), ""))).findFirst().orElse(null);
        if (target == null) return R.fail(BizCode.BIZ_ERROR, "该组合项目不在本次订单中");
        boolean packageItem = "PACKAGE".equals(str(target.get("source"), ""));
        if (packageItem && !bool(body.get("force"))) {
            return R.fail(BizCode.BIZ_ERROR, "套餐带入的组合项目默认不可移除；如业务允许请在界面勾选强制移除");
        }
        rows.remove(target);
        for (int i = 0; i < rows.size(); i++) rows.get(i).put("sortNo", i + 1);

        log(body, "onsite-register", "order.combo.remove",
                "订单 " + visitNo + " 移除组合项目「" + str(target.get("comboName"), comboCode) + "」(" + comboCode
                        + ")，来源=" + str(target.get("sourceName"), str(target.get("source"), "")) + "；仅本次订单生效，不改套餐模板");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("removed", comboCode);
        out.put("visitNo", visitNo);
        out.put("remain", rows.size());
        return R.ok(out);
    }

    /** 套餐选择后：按套餐绑定关系回填订单已选组合项目（覆盖套餐带入项，保留手动追加项）。 */
    @PostMapping("/order/combo/apply-package")
    @Operation(summary = "选择套餐后自动带入组合项目（覆盖套餐带入、保留手动追加）")
    public R<Map<String, Object>> orderApplyPackage(@RequestBody Map<String, Object> body) {
        String visitNo = str(body.get("visitNo"), "").trim();
        String packageCode = str(body.get("packageCode"), "").trim();
        if (packageCode.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "套餐编码不能为空");
        Map<String, Object> pkg = findPackage(packageCode);
        if (pkg == null) return R.fail(BizCode.BIZ_ERROR, "套餐不存在：" + packageCode);

        List<Map<String, Object>> rows = visitNo.isEmpty() ? new CopyOnWriteArrayList<>()
                : store.visitCombos.computeIfAbsent(visitNo, k -> new CopyOnWriteArrayList<>());
        List<Map<String, Object>> bound = sortByNo(store.packageCombos.getOrDefault(packageCode, List.of()));
        Set<String> boundCodes = bound.stream().map(c -> str(c.get("id"), str(c.get("comboCode"), "")))
                .filter(s -> !s.isEmpty()).collect(Collectors.toSet());
        // 覆盖：移除旧套餐带入项，以及被新套餐包含的同名手动项；不在套餐中的手动项保留
        rows.removeIf(r -> "PACKAGE".equals(str(r.get("source"), ""))
                || boundCodes.contains(str(r.get("comboCode"), "")));
        List<Map<String, Object>> keptManual = sortByNo(rows); // 剩下的均为手动项
        List<Map<String, Object>> fresh = new CopyOnWriteArrayList<>();
        int sort = 1;
        for (Map<String, Object> c : bound) {
            String comboCode = str(c.get("id"), str(c.get("comboCode"), ""));
            if (comboCode.isEmpty()) continue;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", "OC-" + idWorker.nextId());
            row.put("visitNo", visitNo);
            row.put("comboCode", comboCode);
            row.put("comboName", str(c.get("name"), comboCode));
            row.put("price", c.get("price"));
            row.put("source", "PACKAGE");
            row.put("sourceName", "套餐带入");
            row.put("joinDiscount", true);
            row.put("sortNo", sort++);
            row.put("operatorId", str(body.get("userId"), "admin"));
            row.put("createdAt", now());
            fresh.add(row);
        }
        for (Map<String, Object> r : keptManual) { r.put("sortNo", sort++); fresh.add(r); }
        rows.clear();
        rows.addAll(fresh);
        log(body, "onsite-register", "order.combo.apply-package",
                "订单 " + visitNo + " 选择套餐「" + str(pkg.get("name"), packageCode) + "」，自动带入组合项目 "
                        + bound.size() + " 项（同名项以套餐带入覆盖）；套餐外手动追加项保留");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("selected", sortByNo(rows));
        out.put("packageCode", packageCode);
        out.put("brought", bound.size());
        return R.ok(out);
    }

    // ==================== 内部工具 ====================

    private Map<String, Object> findCombo(String code) {
        return store.kbComboItems.stream().filter(x -> code.equals(str(x.get("id"), ""))).findFirst().orElse(null);
    }

    private Map<String, Object> findPackage(String code) {
        return store.kbPackages.stream().filter(x -> code.equals(str(x.get("id"), ""))).findFirst().orElse(null);
    }

    private Set<String> orderComboCodes(String visitNo) {
        if (visitNo == null || visitNo.isBlank()) return Set.of();
        return store.visitCombos.getOrDefault(visitNo, List.of()).stream()
                .map(r -> str(r.get("comboCode"), "")).collect(Collectors.toSet());
    }

    /** 视图行：统一输出 id/code/name/deptName/price/status 等标准字段。 */
    private Map<String, Object> viewRow(Map<String, Object> src) {
        Map<String, Object> r = new LinkedHashMap<>(src);
        String code = str(src.get("id"), "");
        r.put("id", code);
        r.put("code", code);
        r.put("name", str(src.get("name"), code));
        r.put("deptName", str(src.get("deptName"), ""));
        r.put("price", src.get("price") == null ? 0 : src.get("price"));
        r.put("status", src.get("status") == null ? 1 : src.get("status"));
        return r;
    }

    private List<Map<String, Object>> sortByNo(List<Map<String, Object>> rows) {
        return rows.stream().sorted(Comparator.comparingInt(r -> intVal(r.get("sortNo"), 0)))
                .collect(Collectors.toList());
    }

    private static String codesOf(List<Map<String, Object>> rows) {
        return rows.stream().map(r -> str(r.get("id"), str(r.get("comboCode"), str(r.get("code"), ""))))
                .filter(s -> !s.isEmpty()).collect(Collectors.joining(","));
    }

    private static void updateIfPresent(Map<String, Object> target, String key, Object value) {
        if (value != null) target.put(key, value);
    }

    /** 院区匹配：全院共享(shareScope=2) 或 未指定院区 或 院区名一致。 */
    private static boolean campusMatch(Map<String, Object> row, String campusName) {
        if (campusName == null || campusName.isBlank()) return true;
        if (intVal(row.get("shareScope"), 2) == 2) return true;
        String own = str(row.get("campusName"), "");
        return own.isEmpty() || campusName.equals(own);
    }

    private void log(Map<String, Object> body, String defaultPage, String defaultButton, String action) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", String.valueOf(ID_BASE + idWorker.nextId()));
        m.put("userId", str(body.get("userId"), "admin"));
        m.put("userName", str(body.get("userName"), "系统管理员"));
        m.put("jobNo", str(body.get("jobNo"), "A001"));
        m.put("module", "v5");
        m.put("pageCode", str(body.get("pageCode"), defaultPage));
        m.put("buttonCode", str(body.get("buttonCode"), defaultButton));
        m.put("action", action);
        m.put("requestUri", request.getRequestURI());
        m.put("ip", ip());
        m.put("userAgent", str(request.getHeader("User-Agent"), "-"));
        m.put("resultCode", "0");
        m.put("traceId", UUID.randomUUID().toString().replace("-", "").substring(0, 16));
        m.put("createdAt", now());
        store.operLogs.add(0, m);
    }

    private String ip() {
        String xf = request.getHeader("X-Forwarded-For");
        if (xf != null && !xf.isBlank()) return xf.split(",")[0].trim();
        return request.getRemoteAddr();
    }

    private static String now() {
        return LocalDateTime.now().format(FMT);
    }

    private static String str(Object o, String d) {
        return o == null ? d : String.valueOf(o);
    }

    private static boolean bool(Object o) {
        return o != null && (Boolean.TRUE.equals(o) || "true".equalsIgnoreCase(String.valueOf(o))
                || "1".equals(String.valueOf(o)));
    }

    private static int intVal(Object o, int d) {
        if (o == null) return d;
        if (o instanceof Number n) return n.intValue();
        try {
            return Integer.parseInt(String.valueOf(o));
        } catch (NumberFormatException e) {
            return d;
        }
    }
}
