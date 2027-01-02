package com.hms.admin.controller;

import com.hms.admin.v2.DataScopeService;
import com.hms.common.core.R;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * N1 室内质控（IQC）：质控品靶值/标准差、每日质控点录入、Westgard 多规则判读、
 * Levey-Jennings 控制图数据、失控处理与看板 KPI。
 *
 * <p>规则口径（Westgard）：{@code 1-2s} 警告；{@code 1-3s / 2-2s / R-4s / 4-1s / 10x}
 * 判为失控。判读使用该质控品最近 11 个点（按质控日期、主键升序）拼上当前点，
 * 因此录入历史点时也会按录入顺序重新判读。</p>
 *
 * <p>数据权限沿用 S2-P1-4：denied 直接空集，指定院区按 {@code campus_id} 过滤。</p>
 */
@RestController
@RequestMapping("/admin/v2/qc")
@Tag(name = "室内质控 IQC", description = "质控品、质控点、Westgard 规则判读、L-J 控制图、失控处理")
public class QcController {

    private static final Logger log = LoggerFactory.getLogger(QcController.class);

    /** 判读窗口：当前点 + 最近 10 个历史点。 */
    private static final int JUDGE_WINDOW = 11;

    /** 失控规则（命中任一即失控）；1-2s 只作警告。 */
    private static final Set<String> REJECT_RULES = Set.of("1-3s", "2-2s", "R-4s", "4-1s", "10x");

    private final JdbcTemplate jdbc;
    private final DataScopeService dataScope;

    public QcController(JdbcTemplate jdbc, DataScopeService dataScope) {
        this.jdbc = jdbc;
        this.dataScope = dataScope;
    }

    // ==================== 看板 ====================

    /** 质控 KPI：质控品数、本月质控点数、失控点数、待处理失控、在控率。 */
    @GetMapping("/summary")
    @Operation(summary = "质控看板统计")
    public R<Map<String, Object>> summary() {
        Map<String, Object> out = new LinkedHashMap<>();
        DataScopeService.Scope scope = dataScope.current();
        if (scope.denied()) {
            out.put("materialCount", 0);
            out.put("monthPoints", 0);
            out.put("monthOut", 0);
            out.put("pendingHandle", 0);
            out.put("inControlRate", 0);
            out.put("dataScope", scope.toMap());
            return R.ok(out);
        }
        String cw = campusWhere(scope);
        int materialCount = count("SELECT COUNT(*) FROM qc_material WHERE is_deleted=0 AND IFNULL(enable_flag,1)=1" + cw);
        int monthPoints = count("SELECT COUNT(*) FROM qc_point WHERE is_deleted=0 "
                + "AND DATE_FORMAT(point_date,'%Y-%m')=DATE_FORMAT(CURDATE(),'%Y-%m')" + cw);
        int monthOut = count("SELECT COUNT(*) FROM qc_point WHERE is_deleted=0 AND status='OUT_OF_CONTROL' "
                + "AND DATE_FORMAT(point_date,'%Y-%m')=DATE_FORMAT(CURDATE(),'%Y-%m')" + cw);
        int pendingHandle = count("SELECT COUNT(*) FROM qc_point WHERE is_deleted=0 AND status='OUT_OF_CONTROL' "
                + "AND IFNULL(handle_status,'')=''" + cw);
        out.put("materialCount", materialCount);
        out.put("monthPoints", monthPoints);
        out.put("monthOut", monthOut);
        out.put("pendingHandle", pendingHandle);
        out.put("inControlRate", monthPoints == 0 ? 0
                : Math.round((monthPoints - monthOut) * 1000.0 / monthPoints) / 10.0);
        out.put("dataScope", scope.toMap());
        return R.ok(out);
    }

    // ==================== 质控品 ====================

    /** 质控品清单：项目名/编码/批号/专业组模糊搜索，分页。 */
    @GetMapping("/material/list")
    @Operation(summary = "质控品清单")
    public R<Map<String, Object>> materialList(@RequestParam(required = false) String keyword,
                                               @RequestParam(defaultValue = "1") int page,
                                               @RequestParam(defaultValue = "20") int size) {
        DataScopeService.Scope scope = dataScope.current();
        if (scope.denied()) return R.ok(pageOf(List.of(), 0, page, size));
        String cw = campusWhere(scope);
        List<Object> args = new ArrayList<>();
        StringBuilder where = new StringBuilder(" WHERE m.is_deleted=0");
        if (keyword != null && !keyword.trim().isEmpty()) {
            where.append(" AND (m.item_name LIKE ? OR m.item_code LIKE ? OR m.batch_no LIKE ? OR m.dept_name LIKE ?)");
            String k = "%" + keyword.trim() + "%";
            args.add(k); args.add(k); args.add(k); args.add(k);
        }
        where.append(cw.replace("campus_id", "m.campus_id"));
        int total = jdbc.queryForObject("SELECT COUNT(*) FROM qc_material m" + where, Integer.class, args.toArray());
        int p = Math.max(1, page);
        int s = Math.min(Math.max(1, size), 200);
        args.add((p - 1) * s);
        args.add(s);
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT m.id, m.dept_name AS deptName, m.item_code AS itemCode, "
                + "m.item_name AS itemName, m.batch_no AS batchNo, m.level AS level, "
                + "m.target_value AS targetValue, m.sd_value AS sdValue, m.unit AS unit, "
                + "DATE_FORMAT(m.expire_date,'%Y-%m-%d') AS expireDate, "
                + "(SELECT COUNT(*) FROM qc_point pt WHERE pt.material_id=m.id AND pt.is_deleted=0) AS pointCount, "
                + "(SELECT COUNT(*) FROM qc_point pt WHERE pt.material_id=m.id AND pt.is_deleted=0 AND pt.status='OUT_OF_CONTROL') AS outCount, "
                + "(SELECT DATE_FORMAT(MAX(pt.point_date),'%Y-%m-%d') FROM qc_point pt WHERE pt.material_id=m.id AND pt.is_deleted=0) AS lastPointDate "
                + "FROM qc_material m" + where + " ORDER BY m.id DESC LIMIT ?, ?", args.toArray());
        return R.ok(pageOf(rows, total, p, s));
    }

    /** 新增 / 修改质控品：靶值与标准差必填且 SD 必须大于 0。 */
    @PostMapping("/material/save")
    @Operation(summary = "保存质控品")
    public R<Map<String, Object>> materialSave(@RequestBody Map<String, Object> body) {
        DataScopeService.Scope scope = dataScope.current();
        if (scope.denied()) return R.fail("40300", "无权维护质控品");

        String itemName = str(body.get("itemName"));
        if (itemName.isEmpty()) return R.fail("40000", "请填写项目名称");
        BigDecimal target = num(body.get("targetValue"));
        BigDecimal sd = num(body.get("sdValue"));
        if (target == null) return R.fail("40000", "请填写靶值");
        if (sd == null || sd.compareTo(BigDecimal.ZERO) <= 0) return R.fail("40000", "标准差必须大于 0");

        Long id = longOf(body.get("id"));
        String level = str(body.get("level"));
        if (level.isEmpty()) level = "2";
        String expire = str(body.get("expireDate"));
        Long campusId = pickCampus(scope, longOf(body.get("campusId")));

        if (id == null) {
            id = nextId();
            jdbc.update("INSERT INTO qc_material (id, campus_id, dept_name, item_code, item_name, batch_no, level, "
                            + "target_value, sd_value, unit, expire_date, enable_flag, is_deleted, create_time, update_time) "
                            + "VALUES (?,?,?,?,?,?,?,?,?,?,?,1,0,NOW(),NOW())",
                    id, campusId, str(body.get("deptName")), str(body.get("itemCode")), itemName,
                    str(body.get("batchNo")), level, target, sd, str(body.get("unit")),
                    expire.isEmpty() ? null : expire);
        } else {
            int n = jdbc.update("UPDATE qc_material SET dept_name=?, item_code=?, item_name=?, batch_no=?, level=?, "
                            + "target_value=?, sd_value=?, unit=?, expire_date=?, update_time=NOW() "
                            + "WHERE id=? AND is_deleted=0" + campusWhereForUpdate(scope),
                    str(body.get("deptName")), str(body.get("itemCode")), itemName, str(body.get("batchNo")),
                    level, target, sd, str(body.get("unit")), expire.isEmpty() ? null : expire, id);
            if (n == 0) return R.fail("40300", "质控品不存在或无权修改");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", id);
        return R.ok(out);
    }

    /** 删除质控品（软删）；已录质控点保留，用于历史追溯。 */
    @PostMapping("/material/delete")
    @Operation(summary = "删除质控品")
    public R<Map<String, Object>> materialDelete(@RequestBody Map<String, Object> body) {
        DataScopeService.Scope scope = dataScope.current();
        if (scope.denied()) return R.fail("40300", "无权删除质控品");
        Long id = longOf(body.get("id"));
        if (id == null) return R.fail("40000", "缺少 id");
        int n = jdbc.update("UPDATE qc_material SET is_deleted=1, update_time=NOW() WHERE id=? AND is_deleted=0"
                + campusWhereForUpdate(scope), id);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("removed", n);
        return R.ok(out);
    }

    // ==================== 质控点 ====================

    /** 质控点清单：按质控品、日期区间过滤，分页。 */
    @GetMapping("/point/list")
    @Operation(summary = "质控点清单")
    public R<Map<String, Object>> pointList(@RequestParam(required = false) Long materialId,
                                            @RequestParam(required = false) String from,
                                            @RequestParam(required = false) String to,
                                            @RequestParam(required = false) String status,
                                            @RequestParam(defaultValue = "1") int page,
                                            @RequestParam(defaultValue = "20") int size) {
        DataScopeService.Scope scope = dataScope.current();
        if (scope.denied()) return R.ok(pageOf(List.of(), 0, page, size));
        List<Object> args = new ArrayList<>();
        StringBuilder where = new StringBuilder(" WHERE p.is_deleted=0");
        if (materialId != null) { where.append(" AND p.material_id=?"); args.add(materialId); }
        if (from != null && !from.isEmpty()) { where.append(" AND p.point_date>=?"); args.add(from); }
        if (to != null && !to.isEmpty()) { where.append(" AND p.point_date<=?"); args.add(to); }
        if (status != null && !status.isEmpty()) { where.append(" AND p.status=?"); args.add(status); }
        where.append(campusWhere(scope).replace("campus_id", "p.campus_id"));
        int total = jdbc.queryForObject("SELECT COUNT(*) FROM qc_point p" + where, Integer.class, args.toArray());
        int p = Math.max(1, page);
        int s = Math.min(Math.max(1, size), 500);
        args.add((p - 1) * s);
        args.add(s);
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT p.id, p.material_id AS materialId, "
                + "DATE_FORMAT(p.point_date,'%Y-%m-%d') AS pointDate, p.point_value AS pointValue, "
                + "p.z_score AS zScore, p.status AS status, p.hit_rules AS hitRules, p.operator AS operator, "
                + "p.remark AS remark, IFNULL(p.handle_status,'') AS handleStatus, p.handle_action AS handleAction, "
                + "p.handle_by AS handleBy, DATE_FORMAT(p.handle_time,'%Y-%m-%d %H:%i') AS handleTime, "
                + "m.item_name AS itemName, m.unit AS unit, m.target_value AS targetValue, m.sd_value AS sdValue "
                + "FROM qc_point p LEFT JOIN qc_material m ON m.id=p.material_id" + where
                + " ORDER BY p.point_date DESC, p.id DESC LIMIT ?, ?", args.toArray());
        return R.ok(pageOf(rows, total, p, s));
    }

    /** 录入质控点：实时算 Z 分数、跑 Westgard 规则，写入判读结果。 */
    @PostMapping("/point/save")
    @Operation(summary = "录入质控点并判读")
    public R<Map<String, Object>> pointSave(@RequestBody Map<String, Object> body) {
        DataScopeService.Scope scope = dataScope.current();
        if (scope.denied()) return R.fail("40300", "无权录入质控点");
        Long materialId = longOf(body.get("materialId"));
        if (materialId == null) return R.fail("40000", "请选择质控品");
        BigDecimal value = num(body.get("pointValue"));
        if (value == null) return R.fail("40000", "请填写质控实测值");

        List<Map<String, Object>> ms = jdbc.queryForList("SELECT id, item_name, target_value, sd_value, campus_id "
                + "FROM qc_material WHERE id=? AND is_deleted=0", materialId);
        if (ms.isEmpty()) return R.fail("40400", "质控品不存在");
        Map<String, Object> m = ms.get(0);
        BigDecimal target = num(m.get("target_value"));
        BigDecimal sd = num(m.get("sd_value"));
        if (target == null || sd == null || sd.compareTo(BigDecimal.ZERO) <= 0) {
            return R.fail("40000", "质控品未配置有效靶值/标准差，请先维护");
        }
        double z = value.subtract(target).divide(sd, 6, RoundingMode.HALF_UP).doubleValue();

        String date = str(body.get("pointDate"));
        if (date.isEmpty()) date = null;

        // 历史点（按日期、主键升序）拼上当前点一起判读
        List<Map<String, Object>> hist = jdbc.queryForList("SELECT z_score FROM qc_point "
                + "WHERE material_id=? AND is_deleted=0" + (date == null ? "" : " AND point_date<=?")
                + " ORDER BY point_date DESC, id DESC LIMIT ?",
                date == null ? new Object[]{materialId, JUDGE_WINDOW - 1} : new Object[]{materialId, date, JUDGE_WINDOW - 1});
        List<Double> zs = new ArrayList<>();
        for (int i = hist.size() - 1; i >= 0; i--) {
            BigDecimal hz = num(hist.get(i).get("z_score"));
            zs.add(hz == null ? 0d : hz.doubleValue());
        }
        zs.add(z);

        Set<String> hits = judgeWestgard(zs);
        String status = "IN_CONTROL";
        if (hits.stream().anyMatch(REJECT_RULES::contains)) status = "OUT_OF_CONTROL";
        else if (hits.contains("1-2s")) status = "WARNING";

        long id = nextId();
        // 院区：优先跟随质控品所属院区，其次落到当前授权院区；全院权限则留空（不拆箱，避免 NPE）
        Long campusId = null;
        if (m.get("campus_id") != null) campusId = ((Number) m.get("campus_id")).longValue();
        else campusId = pickCampus(scope, null);
        jdbc.update("INSERT INTO qc_point (id, campus_id, material_id, point_date, point_value, z_score, status, "
                        + "hit_rules, operator, remark, handle_status, is_deleted, create_time) "
                        + "VALUES (?,?,?,?,?,?,?,?,?,?,'',0,NOW())",
                id, campusId, materialId, date == null ? today() : date, value,
                BigDecimal.valueOf(z).setScale(3, RoundingMode.HALF_UP), status,
                String.join(",", hits), str(body.get("operator")), str(body.get("remark")));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", id);
        out.put("zScore", BigDecimal.valueOf(z).setScale(3, RoundingMode.HALF_UP));
        out.put("status", status);
        out.put("hitRules", String.join(",", hits));
        out.put("itemName", m.get("item_name"));
        if ("OUT_OF_CONTROL".equals(status)) {
            out.put("handleTip", "本次质控判为失控，请按 SOP 做原因调查（试剂/校准/质控品/操作）并在「失控处理」登记。");
        } else if ("WARNING".equals(status)) {
            out.put("handleTip", "1-2s 警告：本次在控但需关注趋势，若连续出现请排查系统误差。");
        }
        return R.ok(out);
    }

    /** 失控处理：登记原因与措施，闭环该质控点。 */
    @PostMapping("/point/handle")
    @Operation(summary = "失控处理登记")
    public R<Map<String, Object>> pointHandle(@RequestBody Map<String, Object> body) {
        DataScopeService.Scope scope = dataScope.current();
        if (scope.denied()) return R.fail("40300", "无权处理质控失控");
        Long id = longOf(body.get("id"));
        if (id == null) return R.fail("40000", "缺少 id");
        String action = str(body.get("handleAction"));
        if (action.isEmpty()) return R.fail("40000", "请填写处理措施（原因分析 + 纠正措施）");
        int n = jdbc.update("UPDATE qc_point SET handle_status='HANDLED', handle_action=?, handle_by=?, handle_time=NOW() "
                + "WHERE id=? AND is_deleted=0 AND status='OUT_OF_CONTROL' AND IFNULL(handle_status,'')=''"
                + campusWhereForUpdate(scope),
                action, str(body.get("handleBy")), id);
        if (n == 0) {
            // 可能已处理：给出可读原因而不是静默成功
            int exists;
            try {
                Integer c = jdbc.queryForObject("SELECT COUNT(*) FROM qc_point WHERE id=? AND is_deleted=0"
                        + campusWhere(scope), Integer.class, id);
                exists = c == null ? 0 : c;
            } catch (Exception e) {
                exists = 0;
            }
            if (exists == 0) return R.fail("40300", "质控点不存在或无权处理");
            return R.fail("40000", "该质控点已处理或不是失控状态");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("handled", n);
        return R.ok(out);
    }

    /** Levey-Jennings 控制图数据：靶值线与 ±1/2/3 SD 线 + 按日期升序的质控点。 */
    @GetMapping("/chart")
    @Operation(summary = "L-J 控制图数据")
    public R<Map<String, Object>> chart(@RequestParam Long materialId,
                                        @RequestParam(defaultValue = "30") int days) {
        DataScopeService.Scope scope = dataScope.current();
        Map<String, Object> out = new LinkedHashMap<>();
        if (scope.denied()) {
            out.put("points", List.of());
            return R.ok(out);
        }
        List<Map<String, Object>> ms = jdbc.queryForList("SELECT m.id, m.item_name AS itemName, m.unit AS unit, "
                + "m.target_value AS targetValue, m.sd_value AS sdValue, m.batch_no AS batchNo, m.dept_name AS deptName "
                + "FROM qc_material m WHERE m.id=? AND m.is_deleted=0"
                + campusWhere(scope).replace("campus_id", "m.campus_id"), materialId);
        if (ms.isEmpty()) return R.fail("40400", "质控品不存在或无权查看");
        Map<String, Object> m = ms.get(0);
        BigDecimal target = num(m.get("targetValue"));
        BigDecimal sd = num(m.get("sdValue"));
        double t = target == null ? 0 : target.doubleValue();
        double s = sd == null ? 1 : sd.doubleValue();
        if (s <= 0) s = 1;

        int d = Math.min(Math.max(1, days), 365);
        List<Map<String, Object>> pts = jdbc.queryForList("SELECT DATE_FORMAT(p.point_date,'%m-%d') AS label, "
                + "DATE_FORMAT(p.point_date,'%Y-%m-%d') AS pointDate, p.point_value AS pointValue, "
                + "p.z_score AS zScore, p.status AS status, p.hit_rules AS hitRules, p.id AS id, "
                + "p.handle_status AS handleStatus, p.handle_action AS handleAction, p.handle_by AS handleBy, "
                + "p.handle_time AS handleTime, p.operator AS operator, p.remark AS remark "
                + "FROM qc_point p WHERE p.material_id=? AND p.is_deleted=0 AND p.point_date>=DATE_SUB(CURDATE(), INTERVAL ? DAY)"
                + campusWhere(scope).replace("campus_id", "p.campus_id")
                + " ORDER BY p.point_date, p.id", materialId, d);

        Map<String, Object> matOut = new LinkedHashMap<>();
        matOut.put("id", m.get("id"));
        matOut.put("itemName", m.get("itemName"));
        matOut.put("unit", m.get("unit"));
        matOut.put("batchNo", m.get("batchNo"));
        matOut.put("deptName", m.get("deptName"));
        matOut.put("target", round3(t));
        matOut.put("sd", round3(s));
        out.put("material", matOut);
        out.put("lines", Map.of(
                "target", round3(t),
                "plus1", round3(t + s), "minus1", round3(t - s),
                "plus2", round3(t + 2 * s), "minus2", round3(t - 2 * s),
                "plus3", round3(t + 3 * s), "minus3", round3(t - 3 * s)));
        out.put("points", pts);
        return R.ok(out);
    }

    // ==================== 室间质评 EQA ====================

    /** EQA 看板：本年批次数、不满意数、待整改数、合格率。 */
    @GetMapping("/eqa/summary")
    @Operation(summary = "室间质评统计")
    public R<Map<String, Object>> eqaSummary() {
        Map<String, Object> out = new LinkedHashMap<>();
        DataScopeService.Scope scope = dataScope.current();
        if (scope.denied()) {
            out.put("batchCount", 0);
            out.put("yearCount", 0);
            out.put("unsatisfactory", 0);
            out.put("pendingRectify", 0);
            out.put("passRate", 0);
            return R.ok(out);
        }
        String cw = campusWhere(scope);
        int batchCount = count("SELECT COUNT(*) FROM qc_eqa_batch WHERE is_deleted=0" + cw);
        int yearCount = count("SELECT COUNT(*) FROM qc_eqa_batch WHERE is_deleted=0 AND batch_year=YEAR(CURDATE())" + cw);
        int sat = count("SELECT COUNT(*) FROM qc_eqa_batch WHERE is_deleted=0 AND evaluation='SATISFACTORY'" + cw);
        int unsat = count("SELECT COUNT(*) FROM qc_eqa_batch WHERE is_deleted=0 AND evaluation='UNSATISFACTORY'" + cw);
        int pendingRectify = count("SELECT COUNT(*) FROM qc_eqa_batch WHERE is_deleted=0 AND evaluation='UNSATISFACTORY'"
                + " AND IFNULL(rectify_status,'')=''" + cw);
        out.put("batchCount", batchCount);
        out.put("yearCount", yearCount);
        out.put("unsatisfactory", unsat);
        out.put("pendingRectify", pendingRectify);
        out.put("passRate", sat + unsat == 0 ? 0 : Math.round(sat * 1000.0 / (sat + unsat)) / 10.0);
        return R.ok(out);
    }

    /** EQA 批次清单：项目/组织单位/样本号模糊，按年度与评价过滤。 */
    @GetMapping("/eqa/list")
    @Operation(summary = "室间质评批次清单")
    public R<Map<String, Object>> eqaList(@RequestParam(required = false) String keyword,
                                          @RequestParam(required = false) Integer year,
                                          @RequestParam(required = false) String evaluation,
                                          @RequestParam(defaultValue = "1") int page,
                                          @RequestParam(defaultValue = "20") int size) {
        DataScopeService.Scope scope = dataScope.current();
        if (scope.denied()) return R.ok(pageOf(List.of(), 0, page, size));
        List<Object> args = new ArrayList<>();
        StringBuilder where = new StringBuilder(" WHERE is_deleted=0");
        if (keyword != null && !keyword.trim().isEmpty()) {
            where.append(" AND (item_name LIKE ? OR item_code LIKE ? OR provider LIKE ? OR sample_no LIKE ?)");
            String k = "%" + keyword.trim() + "%";
            args.add(k); args.add(k); args.add(k); args.add(k);
        }
        if (year != null) { where.append(" AND batch_year=?"); args.add(year); }
        if (evaluation != null && !evaluation.isEmpty()) { where.append(" AND evaluation=?"); args.add(evaluation); }
        where.append(campusWhere(scope));
        Integer t = jdbc.queryForObject("SELECT COUNT(*) FROM qc_eqa_batch" + where, Integer.class, args.toArray());
        int p = Math.max(1, page);
        int s = Math.min(Math.max(1, size), 200);
        args.add((p - 1) * s);
        args.add(s);
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT id, dept_name AS deptName, item_code AS itemCode, "
                + "item_name AS itemName, provider AS provider, batch_year AS batchYear, round_no AS roundNo, "
                + "sample_no AS sampleNo, target_value AS targetValue, sd_value AS sdValue, my_value AS myValue, "
                + "tea AS tea, sdi AS sdi, bias_pct AS biasPct, pt_score AS ptScore, evaluation AS evaluation, "
                + "DATE_FORMAT(report_date,'%Y-%m-%d') AS reportDate, IFNULL(rectify_status,'') AS rectifyStatus, "
                + "rectify_action AS rectifyAction, operator AS operator, remark AS remark "
                + "FROM qc_eqa_batch" + where + " ORDER BY batch_year DESC, round_no DESC, id DESC LIMIT ?, ?", args.toArray());
        return R.ok(pageOf(rows, t == null ? 0 : t, p, s));
    }

    /** 登记 EQA 结果：有 TEa 按偏差百分比判、无 TEa 有 SD 按 |SDI|≤2 判，都没有则待评价。 */
    @PostMapping("/eqa/save")
    @Operation(summary = "保存室间质评结果")
    public R<Map<String, Object>> eqaSave(@RequestBody Map<String, Object> body) {
        DataScopeService.Scope scope = dataScope.current();
        if (scope.denied()) return R.fail("40300", "无权维护室间质评");
        String itemName = str(body.get("itemName"));
        if (itemName.isEmpty()) return R.fail("40000", "请填写项目名称");

        BigDecimal target = num(body.get("targetValue"));
        BigDecimal sd = num(body.get("sdValue"));
        BigDecimal mine = num(body.get("myValue"));
        BigDecimal tea = num(body.get("tea"));

        BigDecimal sdi = null;
        BigDecimal biasPct = null;
        BigDecimal ptScore = null;
        String evaluation = str(body.get("evaluation")).toUpperCase();
        if (mine != null && target != null && target.compareTo(BigDecimal.ZERO) != 0) {
            biasPct = mine.subtract(target).abs()
                    .multiply(BigDecimal.valueOf(100))
                    .divide(target.abs(), 3, RoundingMode.HALF_UP);
        }
        if (mine != null && target != null && sd != null && sd.compareTo(BigDecimal.ZERO) > 0) {
            sdi = mine.subtract(target).divide(sd, 3, RoundingMode.HALF_UP);
        }
        if (!"SATISFACTORY".equals(evaluation) && !"UNSATISFACTORY".equals(evaluation)) {
            if (biasPct != null && tea != null && tea.compareTo(BigDecimal.ZERO) > 0) {
                boolean ok = biasPct.compareTo(tea) <= 0;
                evaluation = ok ? "SATISFACTORY" : "UNSATISFACTORY";
                // 成绩：偏差为 0 得 100 分，偏差达到 TEa 得 60 分（及格线），2 倍 TEa 得 20 分，再大归 0
                double ratio = biasPct.doubleValue() / tea.doubleValue();
                double score = ratio <= 1 ? 100 - 40 * ratio : Math.max(0, 60 - 40 * (ratio - 1));
                ptScore = BigDecimal.valueOf(Math.round(score * 100) / 100.0);
            } else if (sdi != null) {
                boolean ok = sdi.abs().compareTo(BigDecimal.valueOf(2)) <= 0;
                evaluation = ok ? "SATISFACTORY" : "UNSATISFACTORY";
                ptScore = BigDecimal.valueOf(Math.max(0, Math.round((100 - 20 * Math.abs(sdi.doubleValue())) * 100) / 100.0));
            } else {
                evaluation = "PENDING";
            }
        }

        Long id = longOf(body.get("id"));
        int yearNum = java.time.LocalDate.now().getYear();
        String yearStr = str(body.get("batchYear"));
        if (!yearStr.isEmpty()) {
            try {
                yearNum = (int) Math.round(Double.parseDouble(yearStr));
            } catch (NumberFormatException ignored) {
                // 保留当前年度
            }
        }
        Integer year = yearNum;
        String reportDate = str(body.get("reportDate"));
        Long campusId = pickCampus(scope, longOf(body.get("campusId")));

        if (id == null) {
            // 同一组织单位 + 年度 + 轮次 + 样本号 + 项目 只允许一条，避免重复回报
            List<Object> dupArgs = new ArrayList<>();
            StringBuilder dup = new StringBuilder(" WHERE is_deleted=0 AND item_name=? AND batch_year=?");
            dupArgs.add(itemName); dupArgs.add(year);
            dup.append(" AND IFNULL(provider,'')=?"); dupArgs.add(str(body.get("provider")));
            dup.append(" AND IFNULL(round_no,'')=?"); dupArgs.add(str(body.get("roundNo")));
            dup.append(" AND IFNULL(sample_no,'')=?"); dupArgs.add(str(body.get("sampleNo")));
            dup.append(campusWhere(scope));
            Integer dupN = jdbc.queryForObject("SELECT COUNT(*) FROM qc_eqa_batch" + dup, Integer.class, dupArgs.toArray());
            if (dupN != null && dupN > 0) return R.fail("40000", "该批次样本已登记，请直接编辑原记录");

            id = nextId();
            jdbc.update("INSERT INTO qc_eqa_batch (id, campus_id, dept_name, item_code, item_name, provider, batch_year, "
                            + "round_no, sample_no, target_value, sd_value, my_value, tea, sdi, bias_pct, pt_score, "
                            + "evaluation, report_date, rectify_status, operator, remark, is_deleted, create_time, update_time) "
                            + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,'',?,?,0,NOW(),NOW())",
                    id, campusId, str(body.get("deptName")), str(body.get("itemCode")), itemName,
                    str(body.get("provider")), year, str(body.get("roundNo")), str(body.get("sampleNo")),
                    target, sd, mine, tea, sdi, biasPct, ptScore, evaluation,
                    reportDate.isEmpty() ? null : reportDate, str(body.get("operator")), str(body.get("remark")));
        } else {
            int n = jdbc.update("UPDATE qc_eqa_batch SET dept_name=?, item_code=?, item_name=?, provider=?, batch_year=?, "
                            + "round_no=?, sample_no=?, target_value=?, sd_value=?, my_value=?, tea=?, sdi=?, bias_pct=?, "
                            + "pt_score=?, evaluation=?, report_date=?, operator=?, remark=?, update_time=NOW() "
                            + "WHERE id=? AND is_deleted=0" + campusWhereForUpdate(scope),
                    str(body.get("deptName")), str(body.get("itemCode")), itemName, str(body.get("provider")), year,
                    str(body.get("roundNo")), str(body.get("sampleNo")), target, sd, mine, tea, sdi, biasPct,
                    ptScore, evaluation, reportDate.isEmpty() ? null : reportDate,
                    str(body.get("operator")), str(body.get("remark")), id);
            if (n == 0) return R.fail("40300", "室间质评记录不存在或无权修改");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", id);
        out.put("sdi", sdi);
        out.put("biasPct", biasPct);
        out.put("ptScore", ptScore);
        out.put("evaluation", evaluation);
        return R.ok(out);
    }

    /** 删除 EQA 记录（软删）。 */
    @PostMapping("/eqa/delete")
    @Operation(summary = "删除室间质评记录")
    public R<Map<String, Object>> eqaDelete(@RequestBody Map<String, Object> body) {
        DataScopeService.Scope scope = dataScope.current();
        if (scope.denied()) return R.fail("40300", "无权删除室间质评记录");
        Long id = longOf(body.get("id"));
        if (id == null) return R.fail("40000", "缺少 id");
        int n = jdbc.update("UPDATE qc_eqa_batch SET is_deleted=1, update_time=NOW() WHERE id=? AND is_deleted=0"
                + campusWhereForUpdate(scope), id);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("removed", n);
        return R.ok(out);
    }

    /** 不满意批次的整改登记（CAPA）。 */
    @PostMapping("/eqa/rectify")
    @Operation(summary = "室间质评整改登记")
    public R<Map<String, Object>> eqaRectify(@RequestBody Map<String, Object> body) {
        DataScopeService.Scope scope = dataScope.current();
        if (scope.denied()) return R.fail("40300", "无权登记整改");
        Long id = longOf(body.get("id"));
        if (id == null) return R.fail("40000", "缺少 id");
        String action = str(body.get("rectifyAction"));
        if (action.isEmpty()) return R.fail("40000", "请填写整改措施");
        int n = jdbc.update("UPDATE qc_eqa_batch SET rectify_status='RECTIFIED', rectify_action=?, operator=?, "
                + "update_time=NOW() WHERE id=? AND is_deleted=0 AND evaluation='UNSATISFACTORY'"
                + " AND IFNULL(rectify_status,'')=''" + campusWhereForUpdate(scope), action, str(body.get("operator")), id);
        if (n == 0) return R.fail("40000", "该记录不是不满意批次或已登记整改");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("rectified", n);
        return R.ok(out);
    }

    // ==================== 报告质量缺陷 ====================

    /** 缺陷看板：总数、本月、待整改、严重缺陷、按类型分布。 */
    @GetMapping("/defect/summary")
    @Operation(summary = "报告质量缺陷统计")
    public R<Map<String, Object>> defectSummary() {
        Map<String, Object> out = new LinkedHashMap<>();
        DataScopeService.Scope scope = dataScope.current();
        if (scope.denied()) {
            out.put("total", 0);
            out.put("monthCount", 0);
            out.put("openCount", 0);
            out.put("criticalCount", 0);
            out.put("byType", List.of());
            return R.ok(out);
        }
        String cw = campusWhere(scope);
        out.put("total", count("SELECT COUNT(*) FROM qc_defect WHERE is_deleted=0" + cw));
        out.put("monthCount", count("SELECT COUNT(*) FROM qc_defect WHERE is_deleted=0 "
                + "AND DATE_FORMAT(found_time,'%Y-%m')=DATE_FORMAT(CURDATE(),'%Y-%m')" + cw));
        out.put("openCount", count("SELECT COUNT(*) FROM qc_defect WHERE is_deleted=0 AND status='OPEN'" + cw));
        out.put("criticalCount", count("SELECT COUNT(*) FROM qc_defect WHERE is_deleted=0 "
                + "AND defect_level='CRITICAL' AND status='OPEN'" + cw));
        out.put("rectifiedCount", count("SELECT COUNT(*) FROM qc_defect WHERE is_deleted=0 AND status='RECTIFIED'" + cw));
        List<Map<String, Object>> byType = jdbc.queryForList("SELECT defect_type AS type, COUNT(*) AS cnt "
                + "FROM qc_defect WHERE is_deleted=0" + cw + " GROUP BY defect_type ORDER BY cnt DESC");
        out.put("byType", byType);
        return R.ok(out);
    }

    /** 缺陷清单：体检号/姓名/科室模糊，按类型、状态、日期区间过滤。 */
    @GetMapping("/defect/list")
    @Operation(summary = "报告质量缺陷清单")
    public R<Map<String, Object>> defectList(@RequestParam(required = false) String keyword,
                                             @RequestParam(required = false) String type,
                                             @RequestParam(required = false) String status,
                                             @RequestParam(required = false) String from,
                                             @RequestParam(required = false) String to,
                                             @RequestParam(defaultValue = "1") int page,
                                             @RequestParam(defaultValue = "20") int size) {
        DataScopeService.Scope scope = dataScope.current();
        if (scope.denied()) return R.ok(pageOf(List.of(), 0, page, size));
        List<Object> args = new ArrayList<>();
        StringBuilder where = new StringBuilder(" WHERE is_deleted=0");
        if (keyword != null && !keyword.trim().isEmpty()) {
            where.append(" AND (pe_no LIKE ? OR person_name LIKE ? OR dept_name LIKE ?)");
            String k = "%" + keyword.trim() + "%";
            args.add(k); args.add(k); args.add(k);
        }
        if (type != null && !type.isEmpty()) { where.append(" AND defect_type=?"); args.add(type); }
        if (status != null && !status.isEmpty()) { where.append(" AND status=?"); args.add(status); }
        if (from != null && !from.isEmpty()) { where.append(" AND found_time>=?"); args.add(from); }
        if (to != null && !to.isEmpty()) { where.append(" AND found_time<=?"); args.add(to + " 23:59:59"); }
        where.append(campusWhere(scope));
        Integer t = jdbc.queryForObject("SELECT COUNT(*) FROM qc_defect" + where, Integer.class, args.toArray());
        int p = Math.max(1, page);
        int s = Math.min(Math.max(1, size), 200);
        args.add((p - 1) * s);
        args.add(s);
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT id, pe_no AS peNo, person_name AS personName, "
                + "dept_name AS deptName, defect_type AS defectType, defect_level AS defectLevel, found_by AS foundBy, "
                + "DATE_FORMAT(found_time,'%Y-%m-%d %H:%i') AS foundTime, status AS status, action AS action, "
                + "handle_by AS handleBy, DATE_FORMAT(handle_time,'%Y-%m-%d %H:%i') AS handleTime, remark AS remark "
                + "FROM qc_defect" + where + " ORDER BY found_time DESC, id DESC LIMIT ?, ?", args.toArray());
        return R.ok(pageOf(rows, t == null ? 0 : t, p, s));
    }

    /** 登记缺陷：只要求类型，体检号/科室可空（支持科室级汇总缺陷）。 */
    @PostMapping("/defect/save")
    @Operation(summary = "登记报告质量缺陷")
    public R<Map<String, Object>> defectSave(@RequestBody Map<String, Object> body) {
        DataScopeService.Scope scope = dataScope.current();
        if (scope.denied()) return R.fail("40300", "无权登记缺陷");
        String type = str(body.get("defectType")).toUpperCase();
        if (type.isEmpty()) return R.fail("40000", "请选择缺陷类型");
        String peNo = str(body.get("peNo"));
        String personName = str(body.get("personName"));
        String deptName = str(body.get("deptName"));
        if (peNo.isEmpty() && deptName.isEmpty()) return R.fail("40000", "请填写体检号或责任科室（至少一项便于定位）");
        if (!peNo.isEmpty() && personName.isEmpty()) {
            // pe_person 的姓名列是 name（不是 person_name），且无 is_deleted 列，别照抄其它表
            List<Map<String, Object>> ps;
            try {
                ps = jdbc.queryForList("SELECT name FROM pe_person WHERE pe_no=? LIMIT 1", peNo);
            } catch (Exception e) {
                log.warn("[QC] 体检号回填姓名失败: {}", e.getMessage());
                return R.fail("50000", "体检号校验失败，请重试或手填姓名");
            }
            if (ps.isEmpty()) return R.fail("40400", "体检号不存在：" + peNo);
            personName = str(ps.get(0).get("name"));
        }
        String level = str(body.get("defectLevel")).toUpperCase();
        if (level.isEmpty()) level = "MINOR";
        String foundTime = str(body.get("foundTime"));
        Long campusId = pickCampus(scope, longOf(body.get("campusId")));
        long id = nextId();
        jdbc.update("INSERT INTO qc_defect (id, campus_id, pe_no, person_name, dept_name, defect_type, defect_level, "
                        + "found_by, found_time, status, remark, is_deleted, create_time, update_time) "
                        + "VALUES (?,?,?,?,?,?,?,?,?,'OPEN',?,0,NOW(),NOW())",
                id, campusId, peNo, personName, deptName, type, level, str(body.get("foundBy")),
                foundTime.isEmpty() ? new java.sql.Timestamp(System.currentTimeMillis()) : foundTime, str(body.get("remark")));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", id);
        out.put("personName", personName);
        return R.ok(out);
    }

    /** 缺陷整改：登记整改措施并关闭。 */
    @PostMapping("/defect/handle")
    @Operation(summary = "缺陷整改登记")
    public R<Map<String, Object>> defectHandle(@RequestBody Map<String, Object> body) {
        DataScopeService.Scope scope = dataScope.current();
        if (scope.denied()) return R.fail("40300", "无权整改缺陷");
        Long id = longOf(body.get("id"));
        if (id == null) return R.fail("40000", "缺少 id");
        String action = str(body.get("action"));
        if (action.isEmpty()) return R.fail("40000", "请填写整改措施");
        int n = jdbc.update("UPDATE qc_defect SET status='RECTIFIED', action=?, handle_by=?, handle_time=NOW(), "
                + "update_time=NOW() WHERE id=? AND is_deleted=0 AND status='OPEN'" + campusWhereForUpdate(scope),
                action, str(body.get("handleBy")), id);
        if (n == 0) return R.fail("40000", "该缺陷已整改或已关闭");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("rectified", n);
        return R.ok(out);
    }

    // ==================== 内部 ====================

    /**
     * Westgard 多规则判读：返回命中规则集合（含 1-2s 警告）。
     * {@code zs} 按时间升序，最后一个元素是当前点。
     */
    static Set<String> judgeWestgard(List<Double> zs) {
        Set<String> hits = new LinkedHashSet<>();
        int n = zs.size();
        if (n == 0) return hits;
        double last = zs.get(n - 1);
        if (Math.abs(last) > 3) hits.add("1-3s");
        else if (Math.abs(last) > 2) hits.add("1-2s");
        if (n >= 2) {
            double prev = zs.get(n - 2);
            boolean sameSide = (prev > 0 && last > 0) || (prev < 0 && last < 0);
            if (sameSide && Math.abs(prev) > 2 && Math.abs(last) > 2) hits.add("2-2s");
            if (!sameSide && Math.abs(prev - last) > 4) hits.add("R-4s");
        }
        if (n >= 4) {
            boolean all = true;
            for (int i = n - 4; i < n; i++) {
                double z = zs.get(i);
                if (!((z > 0 && last > 0) || (z < 0 && last < 0)) || Math.abs(z) <= 1) { all = false; break; }
            }
            if (all) hits.add("4-1s");
        }
        if (n >= 10) {
            boolean all = true;
            for (int i = n - 10; i < n; i++) {
                double z = zs.get(i);
                if (!((z > 0 && last > 0) || (z < 0 && last < 0))) { all = false; break; }
            }
            if (all) hits.add("10x");
        }
        return hits;
    }

    /** 查询用院区过滤片段（ID 来自授权集合，不接外部输入）。 */
    private String campusWhere(DataScopeService.Scope scope) {
        if (scope == null || scope.allCampus()) return "";
        StringBuilder sb = new StringBuilder(" AND campus_id IN (");
        for (int i = 0; i < scope.campusIds.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(scope.campusIds.get(i));
        }
        return sb.append(')').toString();
    }

    /** UPDATE 语句里的院区过滤（不带 AND 前缀重复问题，复用同一片段）。 */
    private String campusWhereForUpdate(DataScopeService.Scope scope) {
        return campusWhere(scope);
    }

    private Long pickCampus(DataScopeService.Scope scope, Long given) {
        if (given != null) return given;
        if (scope == null || scope.allCampus()) return null;
        return scope.campusIds.isEmpty() ? null : scope.campusIds.get(0);
    }

    private int count(String sql) {
        try {
            Integer n = jdbc.queryForObject(sql, Integer.class);
            return n == null ? 0 : n;
        } catch (Exception e) {
            log.warn("[QC] 计数失败: {}", e.getMessage());
            return 0;
        }
    }

    private static Map<String, Object> pageOf(List<Map<String, Object>> list, int total, int page, int size) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("list", list);
        out.put("total", total);
        out.put("page", page);
        out.put("size", size);
        return out;
    }

    private static String today() {
        return java.time.LocalDate.now().toString();
    }

    private static long nextId() {
        return System.currentTimeMillis() * 100000L + (long) (Math.random() * 100000);
    }

    private static double round3(double v) {
        return Math.round(v * 1000d) / 1000d;
    }

    private static BigDecimal num(Object o) {
        if (o == null) return null;
        if (o instanceof BigDecimal b) return b;
        if (o instanceof Number n) return BigDecimal.valueOf(n.doubleValue());
        String s = String.valueOf(o).trim();
        if (s.isEmpty()) return null;
        try {
            return new BigDecimal(s);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Long longOf(Object o) {
        if (o == null) return null;
        if (o instanceof Number n) return n.longValue();
        String s = String.valueOf(o).trim();
        if (s.isEmpty()) return null;
        try {
            return Long.valueOf(s);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }
}
