package com.hms.admin.controller;

import com.hms.common.core.R;
import com.hms.service.v2.SysParamService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * N7 套餐版本化与价格审批。
 *
 * <p>套餐价在体检机构里是个高频争议点：业务员说「客户去年买的 688，今年凭什么涨到 888」，
 * 系统却只能给出一个当前价 —— 因为 {@code pe_package} 只有一行，改了就覆盖，没有任何留痕。
 * 这一版给套餐加了「版本」这一维度：</p>
 *
 * <ul>
 *   <li>快照：把当前价 + 组合明细定格成一个版本（combo_snapshot 存 JSON），版本号从 1 递增；</li>
 *   <li>审批：改价不直接落库，先出 {@code PA-yyyyMMdd-000n} 申请单，审批通过才写回套餐并自动生成新版本；</li>
 *   <li>还原：历史订单可以按「下单那天生效的版本」算价，不再被新价污染。</li>
 * </ul>
 *
 * <p>参数 {@code pkg.price.audit=true} 时改价必须走审批；改成 false 后 {@code apply/save} 直接生效，
 * 适合小机构老板一句话就改价的场景，但版本快照照旧留痕。</p>
 */
@RestController
@RequestMapping("/admin/v2/pkg")
@Tag(name = "套餐版本与改价审批", description = "套餐版本快照 / 改价申请 / 审批 / 按日期还原历史价格")
public class PkgVersionController {

    private static final Logger log = LoggerFactory.getLogger(PkgVersionController.class);
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final DateTimeFormatter MINUTE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final JdbcTemplate jdbc;
    private final SysParamService params;

    public PkgVersionController(JdbcTemplate jdbc, SysParamService params) {
        this.jdbc = jdbc;
        this.params = params;
    }

    // ==================== 概览 ====================

    private Long inst() {
        return SysParamService.DEFAULT_INSTITUTION_ID;
    }

    @GetMapping("/summary")
    @Operation(summary = "套餐版本概览")
    public R<Map<String, Object>> summary() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("packageCount", count("SELECT COUNT(*) FROM pe_package"));
        out.put("versionedCount", count("SELECT COUNT(DISTINCT package_code) FROM pe_package_version"));
        out.put("versionCount", count("SELECT COUNT(*) FROM pe_package_version"));
        out.put("applyPending", count("SELECT COUNT(*) FROM pe_pkg_price_apply WHERE status = 1"));
        out.put("applyPassed", count("SELECT COUNT(*) FROM pe_pkg_price_apply WHERE status = 2"));
        out.put("applyRejected", count("SELECT COUNT(*) FROM pe_pkg_price_apply WHERE status = 3"));
        out.put("priceAudit", params.getBool(inst(), SysParamService.KEY_PKG_PRICE_AUDIT) ? "需审批" : "直接生效");
        out.put("lastSnapshotAt", str("SELECT DATE_FORMAT(MAX(create_time), '%Y-%m-%d %H:%i') FROM pe_package_version"));
        out.put("noVersionCount", count("SELECT COUNT(*) FROM pe_package p WHERE NOT EXISTS "
                + "(SELECT 1 FROM pe_package_version v WHERE v.package_code = p.package_code)"));
        return R.ok(out);
    }

    // ==================== 版本 ====================

    @GetMapping("/version/list")
    @Operation(summary = "版本列表（按套餐或全部）")
    public R<Map<String, Object>> versionList(@RequestParam(required = false) String packageCode,
                                             @RequestParam(required = false) String keyword,
                                             @RequestParam(defaultValue = "1") int page,
                                             @RequestParam(defaultValue = "20") int size) {
        StringBuilder where = new StringBuilder(" WHERE 1=1");
        List<Object> args = new ArrayList<>();
        if (packageCode != null && !packageCode.isEmpty()) {
            where.append(" AND v.package_code = ?");
            args.add(packageCode.trim());
        }
        if (keyword != null && !keyword.isEmpty()) {
            where.append(" AND (v.package_code LIKE ? OR v.package_name LIKE ?)");
            String k = "%" + keyword.trim() + "%";
            args.add(k); args.add(k);
        }
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM pe_package_version v" + where, Long.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(Math.max(0, (Math.max(1, page) - 1) * size));
        pageArgs.add(Math.max(1, size));
        List<Map<String, Object>> list = jdbc.queryForList(
                // 列名统一用 camelCase 别名，前端按驼峰取值（与项目其它 v2 接口一致）
                "SELECT v.id AS id, v.package_code AS packageCode, v.package_name AS packageName, v.version_no AS versionNo,"
                        + " v.package_price AS packagePrice, v.original_price AS originalPrice, v.discount AS discount,"
                        + " v.combo_count AS comboCount, v.effective_date AS effectiveDate, v.status_flag AS statusFlag,"
                        + " v.memo AS memo, v.creator AS creator,"
                        + " DATE_FORMAT(v.create_time, '%Y-%m-%d %H:%i') AS createTime"
                        + " FROM pe_package_version v" + where
                        + " ORDER BY v.package_code, v.version_no DESC LIMIT ?, ?", pageArgs.toArray());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("list", list);
        out.put("total", total);
        return R.ok(out);
    }

    @PostMapping("/version/snapshot")
    @Operation(summary = "把当前套餐定格成新版本")
    public R<Map<String, Object>> snapshot(@RequestBody Map<String, Object> body) {
        String code = s(body.get("packageCode"));
        if (code == null) return R.fail("40000", "请指定套餐编码");
        String memo = s(body.get("memo"));
        String eff = s(body.get("effectiveDate"));
        List<Map<String, Object>> pkgs = jdbc.queryForList(
                "SELECT package_code, package_name, package_price, original_price, discount FROM pe_package WHERE package_code = ?", code);
        if (pkgs.isEmpty()) return R.fail("40000", "套餐不存在：" + code);
        Map<String, Object> p = pkgs.get(0);

        Integer lastNo = jdbc.queryForObject("SELECT IFNULL(MAX(version_no), 0) FROM pe_package_version WHERE package_code = ?",
                Integer.class, code);
        int nextNo = (lastNo == null ? 0 : lastNo) + 1;

        List<Map<String, Object>> combos = jdbc.queryForList(
                "SELECT pc.combo_code AS comboCode, c.combo_name AS comboName, pc.qty, pc.unit_price AS unitPrice,"
                        + " pc.optional_flag AS optionalFlag FROM pe_package_combo pc"
                        + " LEFT JOIN pe_combo c ON c.combo_code = pc.combo_code"
                        + " WHERE pc.package_code = ? ORDER BY pc.sort_no, pc.combo_code", code);
        String json = toJson(combos);

        // 新版本生效即把同套餐旧版本标记为历史，保证「一个套餐只有一版是当前版」
        jdbc.update("UPDATE pe_package_version SET status_flag = 0 WHERE package_code = ?", code);
        jdbc.update("INSERT INTO pe_package_version (package_code, package_name, version_no, package_price, original_price,"
                        + " discount, combo_count, combo_snapshot, effective_date, status_flag, memo, creator)"
                        + " VALUES (?,?,?,?,?,?,?,?,?,1,?,?)",
                code, p.get("package_name"), nextNo, p.get("package_price"), p.get("original_price"),
                p.get("discount"), combos.size(), json,
                eff == null ? LocalDate.now().toString() : eff, memo, "admin");
        Long id = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", id);
        out.put("versionNo", nextNo);
        out.put("comboCount", combos.size());
        out.put("message", "已生成 v" + nextNo + "（" + combos.size() + " 个组合）");
        log.info("套餐 {} 生成版本 v{}，组合 {}", code, nextNo, combos.size());
        return R.ok(out);
    }

    @GetMapping("/version/detail")
    @Operation(summary = "版本明细（含组合快照）")
    public R<Map<String, Object>> versionDetail(@RequestParam Long id) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id AS id, package_code AS packageCode, package_name AS packageName, version_no AS versionNo,"
                        + " package_price AS packagePrice, original_price AS originalPrice, discount AS discount,"
                        + " combo_count AS comboCount, combo_snapshot AS combo_snapshot, effective_date AS effectiveDate,"
                        + " status_flag AS statusFlag, memo AS memo, creator AS creator,"
                        + " DATE_FORMAT(create_time, '%Y-%m-%d %H:%i') AS createTime"
                        + " FROM pe_package_version WHERE id = ?", id);
        if (rows.isEmpty()) return R.fail("40000", "版本不存在");
        Map<String, Object> v = rows.get(0);
        List<Map<String, Object>> combos = parseJson(s(v.get("combo_snapshot")));
        Map<String, Object> out = new LinkedHashMap<>(v);
        out.put("combos", combos);
        return R.ok(out);
    }

    @PostMapping("/version/activate")
    @Operation(summary = "把某个历史版本回滚为当前价")
    public R<Map<String, Object>> activate(@RequestBody Map<String, Object> body) {
        Long id = l(body.get("id"));
        if (id == null) return R.fail("40000", "请指定版本 ID");
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT package_code, version_no, package_price FROM pe_package_version WHERE id = ?", id);
        if (rows.isEmpty()) return R.fail("40000", "版本不存在");
        Map<String, Object> v = rows.get(0);
        String code = s(v.get("package_code"));
        BigDecimal price = (BigDecimal) v.get("package_price");
        jdbc.update("UPDATE pe_package SET package_price = ?,"
                + " discount = CASE WHEN original_price > 0 THEN ROUND(? / original_price, 2) ELSE 1 END"
                + " WHERE package_code = ?", price, price, code);
        jdbc.update("UPDATE pe_package_version SET status_flag = 0 WHERE package_code = ?", code);
        jdbc.update("UPDATE pe_package_version SET status_flag = 1 WHERE id = ?", id);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("packageCode", code);
        out.put("versionNo", v.get("version_no"));
        out.put("packagePrice", price);
        out.put("message", "套餐 " + code + " 已回滚到 v" + v.get("version_no") + "，现价 " + price);
        return R.ok(out);
    }

    @GetMapping("/version/asof")
    @Operation(summary = "按日期取当时生效的版本价（历史订单还原）")
    public R<Map<String, Object>> asOf(@RequestParam String packageCode, @RequestParam(required = false) String date) {
        LocalDate d = date == null || date.isEmpty() ? LocalDate.now() : LocalDate.parse(date);
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, version_no, package_price, effective_date, combo_count,"
                        + " DATE_FORMAT(create_time, '%Y-%m-%d') AS createTime"
                        + " FROM pe_package_version WHERE package_code = ? AND effective_date <= ?"
                        + " ORDER BY status_flag DESC, effective_date DESC, version_no DESC LIMIT 1", packageCode, d.toString());
        if (rows.isEmpty()) return R.fail("40000", d + " 之前该套餐没有任何版本记录，建议先做一次快照");
        return R.ok(rows.get(0));
    }

    // ==================== 改价审批 ====================

    @GetMapping("/apply/list")
    @Operation(summary = "改价申请列表")
    public R<Map<String, Object>> applyList(@RequestParam(required = false) Integer status,
                                            @RequestParam(required = false) String keyword,
                                            @RequestParam(defaultValue = "1") int page,
                                            @RequestParam(defaultValue = "20") int size) {
        StringBuilder where = new StringBuilder(" WHERE 1=1");
        List<Object> args = new ArrayList<>();
        if (status != null && status > 0) {
            where.append(" AND a.status = ?");
            args.add(status);
        }
        if (keyword != null && !keyword.isEmpty()) {
            where.append(" AND (a.apply_no LIKE ? OR a.package_code LIKE ? OR a.package_name LIKE ?)");
            String k = "%" + keyword.trim() + "%";
            args.add(k); args.add(k); args.add(k);
        }
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM pe_pkg_price_apply a" + where, Long.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(Math.max(0, (Math.max(1, page) - 1) * size));
        pageArgs.add(Math.max(1, size));
        List<Map<String, Object>> list = jdbc.queryForList(
                "SELECT a.id AS id, a.apply_no AS applyNo, a.package_code AS packageCode, a.package_name AS packageName,"
                        + " a.old_price AS oldPrice, a.new_price AS newPrice, a.old_original_price AS oldOriginalPrice,"
                        + " a.reason AS reason, a.applicant AS applicant, DATE_FORMAT(a.apply_time, '%Y-%m-%d %H:%i') AS applyTime,"
                        + " a.status AS status, a.approver AS approver, DATE_FORMAT(a.audit_time, '%Y-%m-%d %H:%i') AS auditTime,"
                        + " a.audit_note AS auditNote, a.version_id AS versionId,"
                        + " CASE WHEN a.old_price > 0 THEN ROUND((a.new_price - a.old_price) / a.old_price * 100, 1) ELSE NULL END AS changePct"
                        + " FROM pe_pkg_price_apply a" + where
                        + " ORDER BY a.status ASC, a.id DESC LIMIT ?, ?", pageArgs.toArray());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("list", list);
        out.put("total", total);
        return R.ok(out);
    }

    @PostMapping("/apply/save")
    @Operation(summary = "提交改价申请（参数关闭审批时直接生效）")
    public R<Map<String, Object>> applySave(@RequestBody Map<String, Object> body) {
        String code = s(body.get("packageCode"));
        BigDecimal newPrice = dec(body.get("newPrice"));
        if (code == null) return R.fail("40000", "请选择套餐");
        if (newPrice == null || newPrice.compareTo(BigDecimal.ZERO) < 0) return R.fail("40000", "新价格式不正确");
        List<Map<String, Object>> pkgs = jdbc.queryForList(
                "SELECT package_code, package_name, package_price, original_price FROM pe_package WHERE package_code = ?", code);
        if (pkgs.isEmpty()) return R.fail("40000", "套餐不存在：" + code);
        Map<String, Object> p = pkgs.get(0);
        BigDecimal oldPrice = (BigDecimal) p.get("package_price");
        if (oldPrice != null && oldPrice.compareTo(newPrice) == 0) return R.fail("40000", "新价与当前价相同，无需改价");

        boolean needAudit = params.getBool(inst(), SysParamService.KEY_PKG_PRICE_AUDIT);
        String applyNo = nextApplyNo();
        String reason = s(body.get("reason"));
        if (reason == null) return R.fail("40000", "请填写改价理由（审批要有依据）");

        jdbc.update("INSERT INTO pe_pkg_price_apply (apply_no, package_code, package_name, old_price, new_price,"
                        + " old_original_price, reason, applicant, status) VALUES (?,?,?,?,?,?,?,?,?)",
                applyNo, code, p.get("package_name"), oldPrice, newPrice, p.get("original_price"),
                reason, s(body.get("applicant")) == null ? "admin" : s(body.get("applicant")),
                needAudit ? 1 : 2);
        Long applyId = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("applyNo", applyNo);
        out.put("applyId", applyId);
        out.put("needAudit", needAudit);
        if (needAudit) {
            out.put("message", "已提交审批：" + applyNo);
            return R.ok(out);
        }
        // 免审批：直接生效并生成版本
        Map<String, Object> r = doPass(applyId, "admin", "免审批直接生效");
        out.putAll(r);
        out.put("message", "已直接生效并生成版本：" + r.get("versionNo"));
        return R.ok(out);
    }

    @PostMapping("/apply/audit")
    @Operation(summary = "审批改价申请（pass=true 通过）")
    public R<Map<String, Object>> audit(@RequestBody Map<String, Object> body) {
        Long id = l(body.get("id"));
        if (id == null) return R.fail("40000", "请指定申请单");
        Boolean pass = body.get("pass") == null ? null : Boolean.valueOf(String.valueOf(body.get("pass")));
        if (pass == null) return R.fail("40000", "请明确通过或驳回");
        String note = s(body.get("auditNote"));
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT status FROM pe_pkg_price_apply WHERE id = ?", id);
        if (rows.isEmpty()) return R.fail("40000", "申请单不存在");
        int st = ((Number) rows.get(0).get("status")).intValue();
        if (st != 1) return R.fail("40000", "该申请已处理过，不能重复审批");
        String who = s(body.get("approver")) == null ? "admin" : s(body.get("approver"));

        if (!pass) {
            if (note == null) return R.fail("40000", "驳回请填写原因");
            jdbc.update("UPDATE pe_pkg_price_apply SET status = 3, approver = ?, audit_time = NOW(), audit_note = ? WHERE id = ?",
                    who, note, id);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("status", 3);
            out.put("message", "已驳回");
            return R.ok(out);
        }
        Map<String, Object> r = doPass(id, who, note);
        r.put("status", 2);
        r.put("message", "已通过，套餐价更新为 " + r.get("newPrice") + "，生成版本 v" + r.get("versionNo"));
        return R.ok(r);
    }

    /** 审批通过（或免审批）的统一动作：写回套餐价 → 标记申请单 → 定格新版本。 */
    private Map<String, Object> doPass(Long applyId, String who, String note) {
        Map<String, Object> a = jdbc.queryForMap(
                "SELECT id, package_code, new_price, old_price FROM pe_pkg_price_apply WHERE id = ?", applyId);
        String code = s(a.get("package_code"));
        BigDecimal newPrice = (BigDecimal) a.get("new_price");
        jdbc.update("UPDATE pe_package SET package_price = ?,"
                + " discount = CASE WHEN original_price > 0 THEN ROUND(? / original_price, 2) ELSE 1 END"
                + " WHERE package_code = ?", newPrice, newPrice, code);
        jdbc.update("UPDATE pe_pkg_price_apply SET status = 2, approver = ?, audit_time = NOW(), audit_note = ? WHERE id = ?",
                who, note, applyId);

        Integer lastNo = jdbc.queryForObject("SELECT IFNULL(MAX(version_no), 0) FROM pe_package_version WHERE package_code = ?",
                Integer.class, code);
        int nextNo = (lastNo == null ? 0 : lastNo) + 1;
        List<Map<String, Object>> combos = jdbc.queryForList(
                "SELECT pc.combo_code AS comboCode, c.combo_name AS comboName, pc.qty, pc.unit_price AS unitPrice,"
                        + " pc.optional_flag AS optionalFlag FROM pe_package_combo pc"
                        + " LEFT JOIN pe_combo c ON c.combo_code = pc.combo_code"
                        + " WHERE pc.package_code = ? ORDER BY pc.sort_no, pc.combo_code", code);
        Map<String, Object> p = jdbc.queryForMap(
                "SELECT package_name, original_price, discount FROM pe_package WHERE package_code = ?", code);
        jdbc.update("UPDATE pe_package_version SET status_flag = 0 WHERE package_code = ?", code);
        jdbc.update("INSERT INTO pe_package_version (package_code, package_name, version_no, package_price, original_price,"
                        + " discount, combo_count, combo_snapshot, effective_date, status_flag, memo, creator)"
                        + " VALUES (?,?,?,?,?,?,?,?,?,1,?,?)",
                code, p.get("package_name"), nextNo, newPrice, p.get("original_price"), p.get("discount"),
                combos.size(), toJson(combos), LocalDate.now().toString(),
                "改价审批通过（" + who + "）", who);
        Long vid = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
        jdbc.update("UPDATE pe_pkg_price_apply SET version_id = ? WHERE id = ?", vid, applyId);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("versionId", vid);
        out.put("versionNo", nextNo);
        out.put("newPrice", newPrice);
        out.put("packageCode", code);
        return out;
    }

    // ==================== 工具 ====================

    private String nextApplyNo() {
        String day = LocalDate.now().format(DateTimeFormatter.ofPattern("yyyyMMdd"));
        String prefix = "PA-" + day + "-";
        Long n = jdbc.queryForObject("SELECT COUNT(*) FROM pe_pkg_price_apply WHERE apply_no LIKE ?", Long.class, prefix + "%");
        int seq = (n == null ? 0 : n.intValue()) + 1;
        String no = prefix + String.format("%04d", seq);
        while (!jdbc.queryForList("SELECT 1 FROM pe_pkg_price_apply WHERE apply_no = ?", no).isEmpty()) {
            seq++;
            no = prefix + String.format("%04d", seq);
        }
        return no;
    }

    private Long count(String sql) {
        try {
            Long v = jdbc.queryForObject(sql, Long.class);
            return v == null ? 0L : v;
        } catch (Exception e) {
            return 0L;
        }
    }

    private String str(String sql) {
        try {
            return jdbc.queryForObject(sql, String.class);
        } catch (Exception e) {
            return null;
        }
    }

    private static String s(Object o) {
        if (o == null) return null;
        String v = String.valueOf(o).trim();
        return v.isEmpty() ? null : v;
    }

    private static Long l(Object o) {
        if (o == null) return null;
        try {
            return Long.valueOf(String.valueOf(o).trim());
        } catch (Exception e) {
            return null;
        }
    }

    private static BigDecimal dec(Object o) {
        if (o == null) return null;
        try {
            return new BigDecimal(String.valueOf(o).trim()).setScale(2, RoundingMode.HALF_UP);
        } catch (Exception e) {
            return null;
        }
    }

    /** 轻量 JSON 序列化：只处理 List&lt;Map&lt;String,Object&gt;&gt;，避免为一个快照引入额外依赖。 */
    @SuppressWarnings("unchecked")
    private static String toJson(List<Map<String, Object>> rows) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < rows.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append('{');
            int j = 0;
            for (Map.Entry<String, Object> e : rows.get(i).entrySet()) {
                if (j++ > 0) sb.append(',');
                sb.append('"').append(e.getKey()).append("\":");
                Object v = e.getValue();
                if (v == null) {
                    sb.append("null");
                } else if (v instanceof Number) {
                    sb.append(v);
                } else {
                    sb.append('"').append(String.valueOf(v).replace("\\", "\\\\").replace("\"", "\\\"")).append('"');
                }
            }
            sb.append('}');
        }
        return sb.append(']').toString();
    }

    /** 轻量 JSON 解析：版本快照是自己写的固定结构，按对象数组解析即可。 */
    private static List<Map<String, Object>> parseJson(String json) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (json == null || json.length() < 3) return out;
        int i = json.indexOf('[');
        int end = json.lastIndexOf(']');
        if (i < 0 || end <= i) return out;
        String body = json.substring(i + 1, end);
        int idx = 0;
        while (true) {
            int s = body.indexOf('{', idx);
            if (s < 0) break;
            int e = body.indexOf('}', s);
            if (e < 0) break;
            Map<String, Object> m = new LinkedHashMap<>();
            for (String kv : splitTop(body.substring(s + 1, e))) {
                int c = kv.indexOf(':');
                if (c <= 0) continue;
                String k = kv.substring(0, c).trim().replace("\"", "");
                String v = kv.substring(c + 1).trim();
                if (v.startsWith("\"")) {
                    v = v.substring(1, v.length() - 1).replace("\\\"", "\"").replace("\\\\", "\\");
                    m.put(k, v);
                } else if ("null".equals(v)) {
                    m.put(k, null);
                } else {
                    try {
                        m.put(k, new BigDecimal(v));
                    } catch (Exception ex) {
                        m.put(k, v);
                    }
                }
            }
            out.add(m);
            idx = e + 1;
        }
        return out;
    }

    private static List<String> splitTop(String s) {
        List<String> out = new ArrayList<>();
        boolean inStr = false;
        StringBuilder cur = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"' && (i == 0 || s.charAt(i - 1) != '\\')) inStr = !inStr;
            if (c == ',' && !inStr) {
                out.add(cur.toString());
                cur.setLength(0);
            } else {
                cur.append(c);
            }
        }
        if (cur.length() > 0) out.add(cur.toString());
        return out;
    }
}
