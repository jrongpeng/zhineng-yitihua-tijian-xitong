package com.hms.admin.controller;

import com.hms.common.core.R;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 危急值（A/B 级重要异常）闭环处置。
 *
 * <p>业务口径见 {@code docs/体检系统功能补全方案.md} 的 P0-3：
 * A 级（危急值）发现后 30 分钟内必须电话告知并签收，B 级 24 小时内告知；
 * 超过截止时间仍未签收的自动升级到科主任/总检，全流程写入 {@code pe_critical_action} 时间轴。
 * 一个「体检号 + 项目」只保留一条有效工单，多来源（科室/总检/接口/阳性同步）重复上报走幂等。</p>
 *
 * <p>表结构：{@code sql/critical-value.sql}。</p>
 */
@RestController
@RequestMapping("/admin/v2/critical")
@Tag(name = "危急值闭环", description = "A/B 级重要异常：看板统计、工单列表、告知、签收、转诊、超时升级、时间轴")
public class CriticalValueController {

    private static final Logger log = LoggerFactory.getLogger(CriticalValueController.class);

    /** A 级（危急值）告知时限：30 分钟 */
    private static final int SLA_A_MINUTES = 30;
    /** B 级（重要异常）告知时限：24 小时 */
    private static final int SLA_B_MINUTES = 24 * 60;

    /** 待告知 / 已告知 两个状态属于「未闭环」，参与超时与升级判定 */
    private static final String STATUS_WAIT = "WAIT_NOTIFY";
    private static final String STATUS_NOTIFIED = "NOTIFIED";
    private static final String STATUS_ACKED = "ACKED";
    private static final String STATUS_REFERRED = "REFERRED";
    private static final String STATUS_CLOSED = "CLOSED";

    private final JdbcTemplate jdbc;
    /** 数据权限执行层（S2-P1-4）：不可查看直接空集，指定院区按 campus_id 过滤。 */
    private final com.hms.admin.v2.DataScopeService dataScope;

    public CriticalValueController(JdbcTemplate jdbc, com.hms.admin.v2.DataScopeService dataScope) {
        this.jdbc = jdbc;
        this.dataScope = dataScope;
    }

    // ==================== 看板 ====================

    /** 顶部 KPI：待告知、超时未闭环、今日 A 级、已签收率。进入看板先跑一次超时升级。 */
    @GetMapping("/summary")
    @Operation(summary = "危急值看板统计")
    public R<Map<String, Object>> summary() {
        int escalated = escalateOverdue(null, null, null);
        Map<String, Object> out = new LinkedHashMap<>();
        // S2-P1-4 数据权限：不可查看看板全 0；指定院区只看本院区的危急值
        com.hms.admin.v2.DataScopeService.Scope scope = dataScope.current();
        if (scope.denied()) {
            out.put("waitNotify", 0);
            out.put("notified", 0);
            out.put("overdue", 0);
            out.put("todayA", 0);
            out.put("total", 0);
            out.put("acked", 0);
            out.put("referred", 0);
            out.put("ackedRate", 0);
            out.put("justEscalated", escalated);
            out.put("dataScope", scope.toMap());
            return R.ok(out);
        }
        String cw = campusWhere(scope);
        int wait = count("SELECT COUNT(*) FROM pe_critical_value WHERE is_deleted = 0 AND status = '" + STATUS_WAIT + "'" + cw);
        int notified = count("SELECT COUNT(*) FROM pe_critical_value WHERE is_deleted = 0 AND status = '" + STATUS_NOTIFIED + "'" + cw);
        int overdue = count("SELECT COUNT(*) FROM pe_critical_value WHERE is_deleted = 0 "
                + "AND status IN ('" + STATUS_WAIT + "','" + STATUS_NOTIFIED + "') AND deadline_at < NOW()" + cw);
        int todayA = count("SELECT COUNT(*) FROM pe_critical_value WHERE is_deleted = 0 "
                + "AND critical_level = 'A' AND DATE(found_at) = CURDATE()" + cw);
        int total = count("SELECT COUNT(*) FROM pe_critical_value WHERE is_deleted = 0" + cw);
        int acked = count("SELECT COUNT(*) FROM pe_critical_value WHERE is_deleted = 0 "
                + "AND status IN ('" + STATUS_ACKED + "','" + STATUS_REFERRED + "','" + STATUS_CLOSED + "')" + cw);
        int referred = count("SELECT COUNT(*) FROM pe_critical_value WHERE is_deleted = 0 AND status = '" + STATUS_REFERRED + "'" + cw);
        out.put("waitNotify", wait);
        out.put("notified", notified);
        out.put("overdue", overdue);
        out.put("todayA", todayA);
        out.put("total", total);
        out.put("acked", acked);
        out.put("referred", referred);
        out.put("ackedRate", total == 0 ? 0 : Math.round(acked * 1000.0 / total) / 10.0);
        out.put("justEscalated", escalated);
        out.put("dataScope", scope.toMap());
        return R.ok(out);
    }

    /** 院区过滤片段（已转义为常数 ID，来自数据权限授权集合，不接外部输入）。 */
    private String campusWhere(com.hms.admin.v2.DataScopeService.Scope scope) {
        if (scope.allCampus()) return "";
        StringBuilder sb = new StringBuilder(" AND campus_id IN (");
        for (int i = 0; i < scope.campusIds.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(scope.campusIds.get(i));
        }
        return sb.append(')').toString();
    }

    // ==================== 工单列表 ====================

    /**
     * 工单清单。
     *
     * @param keyword  体检号 / 姓名 / 项目模糊匹配
     * @param status   WAIT_NOTIFY / NOTIFIED / ACKED / REFERRED / CLOSED；空=未闭环优先
     * @param level    A / B
     * @param overdue  1=只看已超时
     * @param dateFrom 发现起始日期 yyyy-MM-dd
     * @param dateTo   发现截止日期 yyyy-MM-dd
     */
    @GetMapping("/list")
    @Operation(summary = "危急值工单列表（分页）")
    public R<Map<String, Object>> list(@RequestParam(required = false) String keyword,
                                       @RequestParam(required = false) String status,
                                       @RequestParam(required = false) String level,
                                       @RequestParam(required = false) Integer overdue,
                                       @RequestParam(required = false) String dateFrom,
                                       @RequestParam(required = false) String dateTo,
                                       @RequestParam(defaultValue = "1") Integer pageNum,
                                       @RequestParam(defaultValue = "20") Integer pageSize) {
        int page = Math.max(pageNum == null ? 1 : pageNum, 1);
        int size = Math.min(Math.max(pageSize == null ? 20 : pageSize, 1), 200);
        // S2-P1-4 数据权限：不可查看直接空集；指定院区按 campus_id 过滤
        com.hms.admin.v2.DataScopeService.Scope scope = dataScope.current();
        if (scope.denied()) {
            Map<String, Object> empty = new LinkedHashMap<>();
            empty.put("list", new ArrayList<>());
            empty.put("total", 0);
            empty.put("pageNum", page);
            empty.put("pageSize", size);
            empty.put("dataScope", scope.toMap());
            return R.ok(empty);
        }
        StringBuilder where = new StringBuilder(" WHERE c.is_deleted = 0 ");
        List<Object> args = new ArrayList<>();
        if (!scope.allCampus()) {
            StringBuilder in = new StringBuilder();
            for (Long cid : scope.campusIds) {
                if (in.length() > 0) in.append(',');
                in.append('?');
                args.add(cid);
            }
            where.append(" AND c.campus_id IN (").append(in).append(')');
        }
        if (has(keyword)) {
            where.append(" AND (c.visit_no LIKE ? OR c.person_name LIKE ? OR c.item_name LIKE ?) ");
            String k = "%" + keyword.trim() + "%";
            args.add(k);
            args.add(k);
            args.add(k);
        }
        if (has(status)) {
            String st = status.trim().toUpperCase();
            if ("OPEN".equals(st)) {
                // 未闭环 = 待告知 + 已告知（看板默认视图）
                where.append(" AND c.status IN ('" + STATUS_WAIT + "','" + STATUS_NOTIFIED + "') ");
            } else {
                where.append(" AND c.status = ? ");
                args.add(st);
            }
        }
        if (has(level)) {
            where.append(" AND c.critical_level = ? ");
            args.add(level.trim().toUpperCase());
        }
        if (overdue != null && overdue == 1) {
            where.append(" AND c.status IN ('" + STATUS_WAIT + "','" + STATUS_NOTIFIED + "') AND c.deadline_at < NOW() ");
        }
        if (has(dateFrom)) {
            where.append(" AND c.found_at >= ? ");
            args.add(dateFrom.trim() + " 00:00:00");
        }
        if (has(dateTo)) {
            where.append(" AND c.found_at <= ? ");
            args.add(dateTo.trim() + " 23:59:59");
        }
        int total = 0;
        try {
            Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM pe_critical_value c" + where, Integer.class, args.toArray());
            total = n == null ? 0 : n;
        } catch (Exception e) {
            log.warn("[CRITICAL] 统计工单失败: {}", e.getMessage());
        }
        List<Map<String, Object>> list = new ArrayList<>();
        try {
            List<Object> pageArgs = new ArrayList<>(args);
            pageArgs.add(size);
            pageArgs.add((page - 1) * size);
            String sql = "SELECT c.*, o.person_id AS order_person_id "
                    + "FROM pe_critical_value c "
                    + "LEFT JOIN pe_exam_order o ON o.pe_no = c.visit_no "
                    + where
                    + " ORDER BY (c.status IN ('" + STATUS_WAIT + "','" + STATUS_NOTIFIED + "') AND c.deadline_at < NOW()) DESC,"
                    + " c.deadline_at ASC, c.id DESC LIMIT ? OFFSET ?";
            for (Map<String, Object> r : jdbc.queryForList(sql, pageArgs.toArray())) {
                list.add(toVO(r));
            }
        } catch (Exception e) {
            log.warn("[CRITICAL] 查询工单失败: {}", e.getMessage());
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("list", list);
        out.put("total", total);
        out.put("pageNum", page);
        out.put("pageSize", size);
        out.put("dataScope", scope.toMap());
        return R.ok(out);
    }

    /** 工单详情：主记录（姓名不脱敏，供电话告知使用）+ 处置时间轴。 */
    @GetMapping("/detail")
    @Operation(summary = "危急值工单详情 + 时间轴")
    public R<Map<String, Object>> detail(@RequestParam Long id) {
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT c.* FROM pe_critical_value c WHERE c.id = ? AND c.is_deleted = 0", id);
            if (rows.isEmpty()) return R.fail("40400", "危急值工单不存在");
            // S2-P1-4：不在本人院区范围内则拒绝（防止绕过列表直接看详情）
            com.hms.admin.v2.DataScopeService.Scope dscope = dataScope.current();
            if (dscope.denied()) return R.fail("40300", "当前账号不具备危急值查看权限");
            Object cidObj = rows.get(0).get("campus_id");
            if (!dscope.allCampus() && cidObj != null
                    && !dscope.campusIds.contains(((Number) cidObj).longValue())) {
                return R.fail("40300", "无权查看该院区的危急值");
            }
            Map<String, Object> row = rows.get(0);
            Map<String, Object> vo = toVO(row);
            vo.put("nameRaw", str(row.get("person_name"), ""));
            vo.put("notifyNote", str(row.get("notify_note"), ""));
            vo.put("ackNote", str(row.get("ack_note"), ""));
            vo.put("referNote", str(row.get("refer_note"), ""));
            vo.put("closeNote", str(row.get("close_note"), ""));
            vo.put("remark", str(row.get("remark"), ""));
            vo.put("escalateTo", str(row.get("escalate_to"), ""));
            List<Map<String, Object>> actions = new ArrayList<>();
            for (Map<String, Object> a : jdbc.queryForList(
                    "SELECT action_type, action_at, operator, content FROM pe_critical_action "
                            + "WHERE critical_id = ? ORDER BY action_at ASC, id ASC", id)) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("type", str(a.get("action_type"), ""));
                m.put("time", fmt(a.get("action_at")));
                m.put("operator", str(a.get("operator"), ""));
                m.put("content", str(a.get("content"), ""));
                actions.add(m);
            }
            vo.put("actions", actions);
            return R.ok(vo);
        } catch (Exception e) {
            return R.fail("50000", "查询详情失败：" + e.getMessage());
        }
    }

    // ==================== 上报 ====================

    /**
     * 手工登记（科室/总检发现后上报）。同一「体检号 + 项目」已存在未删除工单时直接返回原工单，避免重复。
     */
    @PostMapping("/create")
    @Operation(summary = "手工登记危急值")
    public R<Map<String, Object>> create(@RequestBody Map<String, Object> body) {
        String visitNo = str(body.get("visitNo"), "").trim();
        String itemName = str(body.get("itemName"), "").trim();
        if (visitNo.isEmpty() || itemName.isEmpty()) return R.fail("40000", "体检号与项目名称必填");
        Integer exist = firstId(visitNo, itemName);
        if (exist != null) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("id", exist);
            out.put("duplicated", true);
            return R.ok(out);
        }
        String level = "B".equalsIgnoreCase(str(body.get("level"), "A")) ? "B" : "A";
        int sla = intOf(body.get("slaMinutes"), "A".equals(level) ? SLA_A_MINUTES : SLA_B_MINUTES);
        String operator = str(body.get("operator"), "system");
        String placeholder = "P" + System.currentTimeMillis() + (int) (Math.random() * 900 + 100);
        try {
            jdbc.update("INSERT INTO pe_critical_value "
                            + "(critical_no, visit_no, person_name, sex, age, item_code, item_name, result_value, unit, ref_range, "
                            + "critical_level, rule_id, source, found_at, found_by, sla_minutes, deadline_at, status, remark, "
                            + "institution_id, campus_id) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NOW(), ?, ?, DATE_ADD(NOW(), INTERVAL ? MINUTE), ?, ?, 1, 1)",
                    placeholder, visitNo, str(body.get("name"), null), str(body.get("sex"), null),
                    intOf(body.get("age"), null), str(body.get("itemCode"), null), itemName,
                    str(body.get("resultValue"), null), str(body.get("unit"), null), str(body.get("refRange"), null),
                    level, longOf(body.get("ruleId")), str(body.get("source"), "MANUAL"), operator, sla, sla,
                    STATUS_WAIT, str(body.get("remark"), null));
            Long id = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
            if (id == null) return R.fail("50000", "登记失败：未取得工单号");
            String no = "CV" + String.format("%06d", id);
            jdbc.update("UPDATE pe_critical_value SET critical_no = ? WHERE id = ?", no, id);
            addAction(id, "CREATE", operator,
                    "登记" + level + "级重要异常：" + itemName + " " + str(body.get("resultValue"), "")
                            + "（要求 " + sla + " 分钟内告知）");
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("id", id);
            out.put("criticalNo", no);
            out.put("duplicated", false);
            return R.ok(out);
        } catch (Exception e) {
            log.warn("[CRITICAL] 登记失败: {}", e.getMessage());
            return R.fail("50000", "登记失败：" + e.getMessage());
        }
    }

    /**
     * 从阳性提醒同步生成 A 级工单：来源 {@code pe_positive_notice} 中 level = 'A' 且尚未生成工单的记录。
     * 幂等：已存在「体检号 + 项目」工单的跳过。
     */
    @PostMapping("/sync")
    @Operation(summary = "从阳性提醒同步 A 级工单")
    public R<Map<String, Object>> sync() {
        int created = 0;
        try {
            String sql = """
                    INSERT INTO pe_critical_value
                        (critical_no, visit_no, person_name, item_name, result_value, critical_level, source,
                         found_at, found_by, sla_minutes, deadline_at, status, institution_id, campus_id)
                    SELECT CONCAT('P', REPLACE(UUID(), '-', '')), n.visit_no, n.person_name,
                           IFNULL(NULLIF(n.item_name, ''), '重要异常'), n.result_value, 'A', 'SYNC',
                           n.created_at, '阳性提醒同步', 30, DATE_ADD(n.created_at, INTERVAL 30 MINUTE),
                           'WAIT_NOTIFY', 1, 1
                    FROM pe_positive_notice n
                    WHERE n.is_deleted = 0 AND n.level = 'A'
                      AND NOT EXISTS (SELECT 1 FROM pe_critical_value c
                                      WHERE c.visit_no = n.visit_no
                                        AND c.item_name = IFNULL(NULLIF(n.item_name, ''), '重要异常')
                                        AND c.is_deleted = 0)
                    """;
            created = jdbc.update(sql);
            if (created > 0) {
                List<Long> ids = new ArrayList<>();
                for (Map<String, Object> r : jdbc.queryForList(
                        "SELECT id FROM pe_critical_value WHERE critical_no LIKE 'P%' AND is_deleted = 0")) {
                    Long id = longOf(r.get("id"));
                    if (id != null) ids.add(id);
                }
                for (Long id : ids) {
                    jdbc.update("UPDATE pe_critical_value SET critical_no = ? WHERE id = ?",
                            "CV" + String.format("%06d", id), id);
                    String item = str(jdbc.queryForObject(
                            "SELECT item_name FROM pe_critical_value WHERE id = ?", String.class, id), "");
                    addAction(id, "CREATE", "系统同步", "由阳性提醒（A 级）同步生成：" + item + "，要求 30 分钟内告知");
                }
            }
        } catch (Exception e) {
            log.warn("[CRITICAL] 同步阳性提醒失败: {}", e.getMessage());
            return R.fail("50000", "同步失败：" + e.getMessage());
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("created", created);
        return R.ok(out);
    }

    // ==================== 处置动作 ====================

    /** 登记告知：记录方式、被叫方、关系、反馈内容，状态转「已告知」。 */
    @PostMapping("/notify")
    @Operation(summary = "登记告知")
    public R<Boolean> notify(@RequestBody Map<String, Object> body) {
        Long id = longOf(body.get("id"));
        if (id == null) return R.fail("40000", "缺少工单ID");
        Map<String, Object> row = find(id);
        if (row == null) return R.fail("40400", "工单不存在");
        String status = str(row.get("status"), STATUS_WAIT);
        if (!STATUS_WAIT.equals(status) && !STATUS_NOTIFIED.equals(status)) {
            return R.fail("40900", "当前状态为「" + statusText(status) + "」，不能再登记告知");
        }
        String way = str(body.get("notifyWay"), "电话");
        String to = str(body.get("notifyTo"), "").trim();
        if (to.isEmpty()) return R.fail("40000", "被叫方必填");
        String operator = str(body.get("operator"), "system");
        String relation = str(body.get("notifyRelation"), "本人");
        String note = str(body.get("note"), "");
        try {
            jdbc.update("UPDATE pe_critical_value SET status = ?, notify_at = NOW(), notify_way = ?, notify_by = ?, "
                            + "notify_to = ?, notify_relation = ?, notify_note = ?, escalated = 0 WHERE id = ?",
                    STATUS_NOTIFIED, way, operator, to, relation, note, id);
            long overMin = minutesBetween(row.get("deadline_at"), null);
            addAction(id, "NOTIFY", operator,
                    "以「" + way + "」告知 " + to + "（" + relation + "）"
                            + (overMin > 0 ? "，已超时 " + overMin + " 分钟" : "，时限内")
                            + (note.isEmpty() ? "" : "；反馈：" + note));
            return R.ok(true);
        } catch (Exception e) {
            return R.fail("50000", "登记告知失败：" + e.getMessage());
        }
    }

    /** 签收：被叫方确认已知悉，状态转「已签收」。 */
    @PostMapping("/ack")
    @Operation(summary = "签收")
    public R<Boolean> ack(@RequestBody Map<String, Object> body) {
        Long id = longOf(body.get("id"));
        if (id == null) return R.fail("40000", "缺少工单ID");
        Map<String, Object> row = find(id);
        if (row == null) return R.fail("40400", "工单不存在");
        String status = str(row.get("status"), STATUS_WAIT);
        if (STATUS_ACKED.equals(status) || STATUS_REFERRED.equals(status) || STATUS_CLOSED.equals(status)) {
            return R.fail("40900", "工单已闭环（" + statusText(status) + "），无需重复签收");
        }
        String ackBy = str(body.get("ackBy"), "").trim();
        if (ackBy.isEmpty()) return R.fail("40000", "签收人必填");
        String operator = str(body.get("operator"), "system");
        String relation = str(body.get("ackRelation"), "本人");
        String note = str(body.get("note"), "");
        try {
            jdbc.update("UPDATE pe_critical_value SET status = ?, ack_at = NOW(), ack_by = ?, ack_relation = ?, "
                            + "ack_note = ?, escalated = 0 WHERE id = ?",
                    STATUS_ACKED, ackBy, relation, note, id);
            addAction(id, "ACK", operator, ackBy + "（" + relation + "）已签收" + (note.isEmpty() ? "" : "；" + note));
            return R.ok(true);
        } catch (Exception e) {
            return R.fail("50000", "签收失败：" + e.getMessage());
        }
    }

    /** 转诊：登记转诊去向与说明，状态转「已转诊」。 */
    @PostMapping("/refer")
    @Operation(summary = "转诊")
    public R<Boolean> refer(@RequestBody Map<String, Object> body) {
        Long id = longOf(body.get("id"));
        if (id == null) return R.fail("40000", "缺少工单ID");
        Map<String, Object> row = find(id);
        if (row == null) return R.fail("40400", "工单不存在");
        if (STATUS_CLOSED.equals(str(row.get("status"), ""))) return R.fail("40900", "工单已关闭，不能再转诊");
        String referTo = str(body.get("referTo"), "").trim();
        if (referTo.isEmpty()) return R.fail("40000", "转诊去向必填");
        String operator = str(body.get("operator"), "system");
        String note = str(body.get("note"), "");
        try {
            jdbc.update("UPDATE pe_critical_value SET status = ?, refer_at = NOW(), refer_to = ?, refer_note = ?, "
                    + "escalated = 0 WHERE id = ?", STATUS_REFERRED, referTo, note, id);
            addAction(id, "REFER", operator, "转诊至 " + referTo + (note.isEmpty() ? "" : "；" + note));
            return R.ok(true);
        } catch (Exception e) {
            return R.fail("50000", "转诊失败：" + e.getMessage());
        }
    }

    /** 关闭：填写原因后关闭工单（如受检者拒检、无法联系等）。 */
    @PostMapping("/close")
    @Operation(summary = "关闭工单")
    public R<Boolean> close(@RequestBody Map<String, Object> body) {
        Long id = longOf(body.get("id"));
        if (id == null) return R.fail("40000", "缺少工单ID");
        Map<String, Object> row = find(id);
        if (row == null) return R.fail("40400", "工单不存在");
        if (STATUS_CLOSED.equals(str(row.get("status"), ""))) return R.ok(true);
        String operator = str(body.get("operator"), "system");
        String note = str(body.get("note"), "").trim();
        if (note.isEmpty()) return R.fail("40000", "关闭原因必填");
        try {
            jdbc.update("UPDATE pe_critical_value SET status = ?, closed_at = NOW(), closed_by = ?, close_note = ? WHERE id = ?",
                    STATUS_CLOSED, operator, note, id);
            addAction(id, "CLOSE", operator, "关闭工单：" + note);
            return R.ok(true);
        } catch (Exception e) {
            return R.fail("50000", "关闭失败：" + e.getMessage());
        }
    }

    /** 人工升级：单条传给 id，不传则扫描全部超时工单。 */
    @PostMapping("/escalate")
    @Operation(summary = "超时升级（单条或全量扫描）")
    public R<Map<String, Object>> escalate(@RequestBody(required = false) Map<String, Object> body) {
        Long id = body == null ? null : longOf(body.get("id"));
        String to = body == null ? "科主任/总检" : str(body.get("escalateTo"), "科主任/总检");
        String operator = body == null ? "system" : str(body.get("operator"), "system");
        int n = escalateOverdue(id == null ? null : new Long[]{id}, to, operator);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("escalated", n);
        return R.ok(out);
    }

    // ==================== 内部方法 ====================

    /**
     * 超时升级：把「未闭环且已过截止时间」的工单标记升级并留痕。
     *
     * @param only     只升级指定工单；null 表示全量扫描
     * @param escalateTo 升级接收人
     * @param operator 操作人
     * @return 本次升级条数
     */
    private int escalateOverdue(Long[] only, String escalateTo, String operator) {
        String to = has(escalateTo) ? escalateTo : "科主任/总检";
        String op = has(operator) ? operator : "system";
        StringBuilder sql = new StringBuilder("SELECT id, critical_no, visit_no, item_name, critical_level, deadline_at "
                + "FROM pe_critical_value WHERE is_deleted = 0 AND escalated = 0 "
                + "AND status IN ('" + STATUS_WAIT + "','" + STATUS_NOTIFIED + "') AND deadline_at < NOW() ");
        List<Object> args = new ArrayList<>();
        if (only != null && only.length > 0) {
            sql.append(" AND id IN (");
            for (int i = 0; i < only.length; i++) {
                if (i > 0) sql.append(',');
                sql.append('?');
                args.add(only[i]);
            }
            sql.append(") ");
        }
        int n = 0;
        try {
            for (Map<String, Object> r : jdbc.queryForList(sql.toString(), args.toArray())) {
                Long id = longOf(r.get("id"));
                if (id == null) continue;
                long over = minutesBetween(r.get("deadline_at"), null);
                jdbc.update("UPDATE pe_critical_value SET escalated = 1, escalate_at = NOW(), escalate_to = ? WHERE id = ?",
                        to, id);
                addAction(id, "ESCALATE", op,
                        "超时 " + over + " 分钟未签收，自动升级至 " + to + "（" + str(r.get("critical_no"), "") + "）");
                n++;
            }
        } catch (Exception e) {
            log.warn("[CRITICAL] 超时升级失败: {}", e.getMessage());
        }
        return n;
    }

    private void addAction(Long criticalId, String type, String operator, String content) {
        try {
            jdbc.update("INSERT INTO pe_critical_action (critical_id, action_type, action_at, operator, content) "
                    + "VALUES (?, ?, NOW(), ?, ?)", criticalId, type, operator, content);
        } catch (Exception e) {
            log.warn("[CRITICAL] 写处置时间轴失败: {}", e.getMessage());
        }
    }

    private Map<String, Object> find(Long id) {
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT * FROM pe_critical_value WHERE id = ? AND is_deleted = 0", id);
            return rows.isEmpty() ? null : rows.get(0);
        } catch (Exception e) {
            return null;
        }
    }

    private Integer firstId(String visitNo, String itemName) {
        try {
            return jdbc.queryForObject("SELECT id FROM pe_critical_value WHERE visit_no = ? AND item_name = ? "
                    + "AND is_deleted = 0 LIMIT 1", Integer.class, visitNo, itemName);
        } catch (Exception e) {
            return null;
        }
    }

    private Map<String, Object> toVO(Map<String, Object> r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", longOf(r.get("id")));
        m.put("criticalNo", str(r.get("critical_no"), ""));
        m.put("examNo", str(r.get("visit_no"), ""));
        m.put("name", maskName(str(r.get("person_name"), "")));
        m.put("sex", str(r.get("sex"), ""));
        m.put("age", r.get("age") == null ? "" : String.valueOf(r.get("age")));
        m.put("itemName", str(r.get("item_name"), ""));
        m.put("resultValue", str(r.get("result_value"), ""));
        m.put("unit", str(r.get("unit"), ""));
        m.put("refRange", str(r.get("ref_range"), ""));
        m.put("level", str(r.get("critical_level"), "A"));
        m.put("source", str(r.get("source"), ""));
        m.put("status", str(r.get("status"), STATUS_WAIT));
        m.put("statusText", statusText(str(r.get("status"), STATUS_WAIT)));
        m.put("foundAt", fmt(r.get("found_at")));
        m.put("deadlineAt", fmt(r.get("deadline_at")));
        m.put("notifyAt", fmt(r.get("notify_at")));
        m.put("notifyWay", str(r.get("notify_way"), ""));
        m.put("notifyTo", str(r.get("notify_to"), ""));
        m.put("ackAt", fmt(r.get("ack_at")));
        m.put("ackBy", str(r.get("ack_by"), ""));
        m.put("referTo", str(r.get("refer_to"), ""));
        m.put("escalated", "1".equals(str(r.get("escalated"), "0")));
        m.put("escalateAt", fmt(r.get("escalate_at")));
        String status = str(r.get("status"), STATUS_WAIT);
        boolean open = STATUS_WAIT.equals(status) || STATUS_NOTIFIED.equals(status);
        long elapsed = minutesBetween(r.get("found_at"), null);
        m.put("elapsedMin", elapsed);
        m.put("elapsed", elapsed < 60 ? elapsed + " 分钟" : (elapsed / 60) + " 小时 " + (elapsed % 60) + " 分");
        m.put("overdue", open && minutesBetween(r.get("deadline_at"), null) > 0);
        return m;
    }

    private static String statusText(String s) {
        switch (s == null ? "" : s) {
            case STATUS_WAIT: return "待告知";
            case STATUS_NOTIFIED: return "已告知";
            case STATUS_ACKED: return "已签收";
            case STATUS_REFERRED: return "已转诊";
            case STATUS_CLOSED: return "已关闭";
            default: return s;
        }
    }

    /**
     * 从 from 到 to（to 为空取当前时间）的分钟数；to 晚于 from 时返回正数。
     */
    private static long minutesBetween(Object from, Object to) {
        if (from == null) return 0;
        try {
            java.time.LocalDateTime f = toLocal(from);
            java.time.LocalDateTime t = to == null ? java.time.LocalDateTime.now() : toLocal(to);
            return java.time.Duration.between(f, t).toMinutes();
        } catch (Exception e) {
            return 0;
        }
    }

    private static java.time.LocalDateTime toLocal(Object v) {
        if (v instanceof java.time.LocalDateTime) return (java.time.LocalDateTime) v;
        if (v instanceof java.sql.Timestamp) return ((java.sql.Timestamp) v).toLocalDateTime();
        if (v instanceof java.util.Date) return ((java.util.Date) v).toInstant()
                .atZone(java.time.ZoneId.systemDefault()).toLocalDateTime();
        String s = String.valueOf(v).replace('T', ' ');
        if (s.length() > 19) s = s.substring(0, 19);
        return java.time.LocalDateTime.parse(s.replace(' ', 'T'));
    }

    private int count(String sql) {
        try {
            Integer n = jdbc.queryForObject(sql, Integer.class);
            return n == null ? 0 : n;
        } catch (Exception e) {
            return 0;
        }
    }

    /** 姓名脱敏：冯****璐 / 张***三 / 李**。 */
    private static String maskName(String name) {
        if (name == null || name.isEmpty()) return "***";
        int len = name.length();
        if (len == 1) return name + "**";
        if (len == 2) return name.charAt(0) + "***" + name.charAt(1);
        return name.charAt(0) + "****" + name.substring(len - 1);
    }

    private static boolean has(String v) {
        return v != null && !v.trim().isEmpty();
    }

    private static String str(Object v, String def) {
        if (v == null) return def;
        String s = String.valueOf(v);
        return s.isEmpty() ? def : s;
    }

    private static String fmt(Object v) {
        if (v == null) return "";
        String s = String.valueOf(v).replace('T', ' ');
        return s.length() >= 19 ? s.substring(0, 19) : s;
    }

    private static Long longOf(Object v) {
        if (v == null) return null;
        try {
            return Long.parseLong(String.valueOf(v).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Integer intOf(Object v, Integer def) {
        if (v == null) return def;
        try {
            return (int) Double.parseDouble(String.valueOf(v).trim());
        } catch (NumberFormatException e) {
            return def;
        }
    }
}
