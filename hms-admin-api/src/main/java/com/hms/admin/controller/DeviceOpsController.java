package com.hms.admin.controller;

import com.hms.common.core.R;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * N3 设备维保与校准：工单生成、执行回写设备周期、停机登记与影响留痕。
 *
 * <p>与 P1-8 的 {@code AssetController}（设备台账 / 校准维保记录 / 临期提醒）配套：
 * 台账里维护周期与下次日期，这里按「到期前 N 天」批量生成工单；工单完成时写
 * {@code pe_device_record} 并回填 {@code pe_device.last_*}/{@code next_*}，
 * 同时把同设备同类型更早的待办工单收口，避免重复催办。</p>
 */
@RestController
@RequestMapping("/admin/v2/device-ops")
@Tag(name = "设备维保工单", description = "校准/维保工单、执行回写、停机登记")
public class DeviceOpsController {

    private static final Logger log = LoggerFactory.getLogger(DeviceOpsController.class);

    private final JdbcTemplate jdbc;

    public DeviceOpsController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // ==================== 看板 ====================

    @GetMapping("/overview")
    @Operation(summary = "设备维保看板")
    public R<Map<String, Object>> overview() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("inUse", count("SELECT COUNT(*) FROM pe_device WHERE is_deleted=0 AND status=1"));
        out.put("repairing", count("SELECT COUNT(*) FROM pe_device WHERE is_deleted=0 AND status=3"));
        out.put("stopped", count("SELECT COUNT(*) FROM pe_device WHERE is_deleted=0 AND status=2"));
        out.put("scrapped", count("SELECT COUNT(*) FROM pe_device WHERE is_deleted=0 AND status=4"));
        out.put("dueCalibrate", count("SELECT COUNT(*) FROM pe_device WHERE is_deleted=0 AND status IN (1,3) "
                + "AND next_calibrate_date IS NOT NULL AND next_calibrate_date<=DATE_ADD(CURDATE(), INTERVAL 30 DAY)"));
        out.put("dueMaintain", count("SELECT COUNT(*) FROM pe_device WHERE is_deleted=0 AND status IN (1,3) "
                + "AND next_maintain_date IS NOT NULL AND next_maintain_date<=DATE_ADD(CURDATE(), INTERVAL 30 DAY)"));
        out.put("openOrders", count("SELECT COUNT(*) FROM pe_device_workorder WHERE status='OPEN'"));
        out.put("overdueOrders", count("SELECT COUNT(*) FROM pe_device_workorder WHERE status='OPEN' "
                + "AND plan_date<CURDATE()"));
        out.put("activeDowntime", count("SELECT COUNT(*) FROM pe_device_downtime WHERE end_time IS NULL"));
        return R.ok(out);
    }

    // ==================== 工单 ====================

    @GetMapping("/workorder/list")
    @Operation(summary = "维保工单清单")
    public R<Map<String, Object>> orderList(@RequestParam(required = false) String status,
                                            @RequestParam(required = false) String type,
                                            @RequestParam(required = false) String keyword,
                                            @RequestParam(defaultValue = "1") int page,
                                            @RequestParam(defaultValue = "20") int size) {
        List<Object> args = new ArrayList<>();
        StringBuilder where = new StringBuilder(" WHERE 1=1");
        if (status != null && !status.isEmpty()) { where.append(" AND w.status=?"); args.add(status); }
        if (type != null && !type.isEmpty()) { where.append(" AND w.order_type=?"); args.add(type); }
        if (keyword != null && !keyword.trim().isEmpty()) {
            where.append(" AND (w.device_name LIKE ? OR w.device_code LIKE ? OR w.order_no LIKE ? OR w.dept_name LIKE ?)");
            String k = "%" + keyword.trim() + "%";
            args.add(k); args.add(k); args.add(k); args.add(k);
        }
        Integer t = jdbc.queryForObject("SELECT COUNT(*) FROM pe_device_workorder w" + where, Integer.class, args.toArray());
        int p = Math.max(1, page);
        int s = Math.min(Math.max(1, size), 200);
        args.add((p - 1) * s);
        args.add(s);
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT w.order_id AS orderId, w.order_no AS orderNo, "
                + "w.device_id AS deviceId, w.device_code AS deviceCode, w.device_name AS deviceName, "
                + "w.dept_name AS deptName, w.order_type AS orderType, "
                + "DATE_FORMAT(w.plan_date,'%Y-%m-%d') AS planDate, DATEDIFF(CURDATE(), w.plan_date) AS overdueDays, "
                + "w.status AS status, w.priority AS priority, w.assignee AS assignee, w.record_id AS recordId, "
                + "DATE_FORMAT(w.done_date,'%Y-%m-%d') AS doneDate, w.result AS result, w.cost AS cost, w.remark AS remark "
                + "FROM pe_device_workorder w" + where
                + " ORDER BY (w.status='OPEN') DESC, w.plan_date ASC, w.order_id DESC LIMIT ?, ?", args.toArray());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("list", rows);
        out.put("total", t == null ? 0 : t);
        out.put("page", p);
        out.put("size", s);
        return R.ok(out);
    }

    /**
     * 按设备台账的下次校准/维保日期批量生成工单。
     * 幂等：同一设备 + 类型 + 计划日期已存在则跳过（唯一键兜底）。
     */
    @PostMapping("/workorder/generate")
    @Operation(summary = "按计划生成维保工单")
    public R<Map<String, Object>> orderGenerate(@RequestBody(required = false) Map<String, Object> body) {
        int days = 30;
        if (body != null && body.get("days") != null) {
            try {
                days = Math.min(Math.max(1, Integer.parseInt(String.valueOf(body.get("days")).trim())), 365);
            } catch (NumberFormatException ignored) {
                // 用默认 30 天
            }
        }
        LocalDate limit = LocalDate.now().plusDays(days);
        List<Map<String, Object>> devices = jdbc.queryForList("SELECT device_id, device_code, device_name, dept_name, "
                + "manager, next_calibrate_date, next_maintain_date FROM pe_device "
                + "WHERE is_deleted=0 AND status IN (1,3)");
        int created = 0;
        int skipped = 0;
        for (Map<String, Object> d : devices) {
            Long id = ((Number) d.get("device_id")).longValue();
            String code = str(d.get("device_code"));
            String name = str(d.get("device_name"));
            String dept = str(d.get("dept_name"));
            String manager = str(d.get("manager"));
            Object cal = d.get("next_calibrate_date");
            Object mnt = d.get("next_maintain_date");
            if (cal instanceof java.sql.Date cd && !cd.toLocalDate().isAfter(limit)) {
                if (createOne(id, code, name, dept, manager, "CALIBRATE", cd.toLocalDate())) created++;
                else skipped++;
            }
            if (mnt instanceof java.sql.Date md && !md.toLocalDate().isAfter(limit)) {
                if (createOne(id, code, name, dept, manager, "MAINTAIN", md.toLocalDate())) created++;
                else skipped++;
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("created", created);
        out.put("skipped", skipped);
        out.put("days", days);
        return R.ok(out);
    }

    /** 完成工单：写校准/维保记录 + 回填设备下次日期 + 收口更早的同类型待办。 */
    @PostMapping("/workorder/complete")
    @Operation(summary = "完成维保工单")
    public R<Map<String, Object>> orderComplete(@RequestBody Map<String, Object> body) {
        Long orderId = longOf(body.get("orderId"));
        if (orderId == null) return R.fail("40000", "缺少 orderId");
        List<Map<String, Object>> os = jdbc.queryForList("SELECT w.order_id, w.device_id, w.order_type, w.status "
                + "FROM pe_device_workorder w WHERE w.order_id=?", orderId);
        if (os.isEmpty()) return R.fail("40400", "工单不存在");
        Map<String, Object> o = os.get(0);
        if ("DONE".equals(str(o.get("status")))) return R.fail("40000", "该工单已完成");
        if ("CANCELLED".equals(str(o.get("status")))) return R.fail("40000", "该工单已取消");

        Long deviceId = ((Number) o.get("device_id")).longValue();
        String type = str(o.get("order_type"));
        String recordDate = str(body.get("recordDate"));
        if (recordDate.isEmpty()) recordDate = LocalDate.now().toString();
        String result = str(body.get("result"));
        if (result.isEmpty()) result = "合格";
        BigDecimal cost = num(body.get("cost"));

        Long recordId = nextId();
        jdbc.update("INSERT INTO pe_device_record (record_id, device_id, record_type, record_date, next_date, operator, "
                        + "certificate_no, result, cost, remark) VALUES (?,?,?,?,?,?,?,?,?,?)",
                recordId, deviceId, type, recordDate, null, str(body.get("operator")),
                str(body.get("certificateNo")), result, cost, str(body.get("remark")));

        // 回填设备周期；不合格 → 设备转「维修中」
        List<Map<String, Object>> ds = jdbc.queryForList("SELECT calibrate_cycle_days, maintain_cycle_days "
                + "FROM pe_device WHERE device_id=?", deviceId);
        int calCycle = 365;
        int mntCycle = 180;
        if (!ds.isEmpty()) {
            calCycle = ds.get(0).get("calibrate_cycle_days") == null ? 365
                    : ((Number) ds.get(0).get("calibrate_cycle_days")).intValue();
            mntCycle = ds.get(0).get("maintain_cycle_days") == null ? 180
                    : ((Number) ds.get(0).get("maintain_cycle_days")).intValue();
        }
        LocalDate done = LocalDate.parse(recordDate);
        boolean pass = !"不合格".equals(result);
        if ("CALIBRATE".equals(type)) {
            jdbc.update("UPDATE pe_device SET last_calibrate_date=?, next_calibrate_date=?, update_time=NOW() "
                    + "WHERE device_id=?", recordDate, done.plusDays(calCycle).toString(), deviceId);
        } else if ("MAINTAIN".equals(type)) {
            jdbc.update("UPDATE pe_device SET last_maintain_date=?, next_maintain_date=?, update_time=NOW() "
                    + "WHERE device_id=?", recordDate, done.plusDays(mntCycle).toString(), deviceId);
        }
        if (!pass) {
            jdbc.update("UPDATE pe_device SET status=3, update_time=NOW() WHERE device_id=? AND is_deleted=0", deviceId);
        } else if ("REPAIR".equals(type)) {
            jdbc.update("UPDATE pe_device SET status=1, update_time=NOW() WHERE device_id=? AND is_deleted=0 "
                    + "AND status=3", deviceId);
        }
        // 记录的下次日期（与设备一致，便于台账查询）
        jdbc.update("UPDATE pe_device_record SET next_date = (SELECT CASE WHEN ?='CALIBRATE' THEN next_calibrate_date "
                + "ELSE next_maintain_date END FROM pe_device WHERE device_id=?) WHERE record_id=?",
                type, deviceId, recordId);

        jdbc.update("UPDATE pe_device_workorder SET status='DONE', done_date=?, result=?, cost=?, record_id=?, "
                + "assignee=IFNULL(NULLIF(?,''), assignee), remark=IFNULL(NULLIF(?,''), remark), update_time=NOW() "
                + "WHERE order_id=?", recordDate, result, cost, recordId, str(body.get("operator")),
                str(body.get("remark")), orderId);

        // 同设备同类型、计划日期更早且仍待办的工单收口（避免重复催办）
        String doneOrderNo = "";
        try {
            doneOrderNo = jdbc.queryForObject("SELECT order_no FROM pe_device_workorder WHERE order_id=?",
                    String.class, orderId);
        } catch (Exception e) {
            log.warn("[DEV-OPS] 取工单号失败: {}", e.getMessage());
        }
        int closed = jdbc.update("UPDATE pe_device_workorder SET status='CANCELLED', "
                        + "remark=CONCAT(IFNULL(remark,''), ?), update_time=NOW() "
                        + "WHERE device_id=? AND order_type=? AND status='OPEN' AND order_id<>? AND plan_date<=?",
                " [已由工单 " + doneOrderNo + " 完成]", deviceId, type, orderId, recordDate);

        // 同类型待处理提醒收口
        try {
            String alertType = "CALIBRATE".equals(type) ? "DEVICE_CALIBRATE" : "DEVICE_MAINTAIN";
            jdbc.update("UPDATE pe_asset_alert SET status=1, handled_by=?, handled_time=NOW(), "
                    + "remark='维保工单完成自动收口' WHERE alert_type=? AND ref_type='DEVICE' AND ref_id=? AND status=0",
                    str(body.get("operator")), alertType, deviceId);
        } catch (Exception e) {
            log.warn("[DEV-OPS] 提醒收口失败: {}", e.getMessage());
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("recordId", recordId);
        out.put("closedOrders", closed);
        out.put("deviceStatus", pass ? null : "维修中");
        return R.ok(out);
    }

    @PostMapping("/workorder/cancel")
    @Operation(summary = "取消维保工单")
    public R<Map<String, Object>> orderCancel(@RequestBody Map<String, Object> body) {
        Long orderId = longOf(body.get("orderId"));
        if (orderId == null) return R.fail("40000", "缺少 orderId");
        String remark = str(body.get("remark"));
        if (remark.isEmpty()) return R.fail("40000", "请填写取消原因");
        int n = jdbc.update("UPDATE pe_device_workorder SET status='CANCELLED', remark=?, update_time=NOW() "
                + "WHERE order_id=? AND status='OPEN'", remark, orderId);
        if (n == 0) return R.fail("40000", "工单不存在或已不是待办状态");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("cancelled", n);
        return R.ok(out);
    }

    // ==================== 停机 ====================

    @GetMapping("/downtime/list")
    @Operation(summary = "停机记录清单")
    public R<Map<String, Object>> downtimeList(@RequestParam(required = false) String activeOnly,
                                               @RequestParam(required = false) String keyword,
                                               @RequestParam(defaultValue = "1") int page,
                                               @RequestParam(defaultValue = "20") int size) {
        List<Object> args = new ArrayList<>();
        StringBuilder where = new StringBuilder(" WHERE 1=1");
        if ("1".equals(activeOnly) || "true".equalsIgnoreCase(activeOnly)) where.append(" AND d.end_time IS NULL");
        if (keyword != null && !keyword.trim().isEmpty()) {
            where.append(" AND (d.device_name LIKE ? OR d.device_code LIKE ? OR d.reason LIKE ?)");
            String k = "%" + keyword.trim() + "%";
            args.add(k); args.add(k); args.add(k);
        }
        Integer t = jdbc.queryForObject("SELECT COUNT(*) FROM pe_device_downtime d" + where, Integer.class, args.toArray());
        int p = Math.max(1, page);
        int s = Math.min(Math.max(1, size), 200);
        args.add((p - 1) * s);
        args.add(s);
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT d.downtime_id AS downtimeId, d.device_id AS deviceId, "
                + "d.device_code AS deviceCode, d.device_name AS deviceName, d.dept_name AS deptName, "
                + "DATE_FORMAT(d.start_time,'%Y-%m-%d %H:%i') AS startTime, "
                + "DATE_FORMAT(d.end_time,'%Y-%m-%d %H:%i') AS endTime, d.hours AS hours, d.reason AS reason, "
                + "d.affected_items AS affectedItems, d.impact AS impact, d.operator AS operator "
                + "FROM pe_device_downtime d" + where + " ORDER BY (d.end_time IS NULL) DESC, d.start_time DESC LIMIT ?, ?",
                args.toArray());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("list", rows);
        out.put("total", t == null ? 0 : t);
        out.put("page", p);
        out.put("size", s);
        return R.ok(out);
    }

    /** 登记停机：设备必填、开始时间默认当前、结束时间可空（= 停机中）。 */
    @PostMapping("/downtime/save")
    @Operation(summary = "登记设备停机")
    public R<Map<String, Object>> downtimeSave(@RequestBody Map<String, Object> body) {
        Long deviceId = longOf(body.get("deviceId"));
        if (deviceId == null) return R.fail("40000", "请选择设备");
        String reason = str(body.get("reason"));
        if (reason.isEmpty()) return R.fail("40000", "请填写停机原因");
        List<Map<String, Object>> ds = jdbc.queryForList("SELECT device_code, device_name, dept_name, status "
                + "FROM pe_device WHERE device_id=? AND is_deleted=0", deviceId);
        if (ds.isEmpty()) return R.fail("40400", "设备不存在");
        Map<String, Object> d = ds.get(0);

        String start = str(body.get("startTime"));
        if (start.isEmpty()) start = java.time.LocalDateTime.now().withSecond(0).withNano(0)
                .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"));
        String end = str(body.get("endTime"));
        Double hours = null;
        if (!end.isEmpty()) {
            try {
                java.time.LocalDateTime s1 = java.time.LocalDateTime.parse(start.replace(" ", "T"));
                java.time.LocalDateTime s2 = java.time.LocalDateTime.parse(end.replace(" ", "T"));
                long mins = ChronoUnit.MINUTES.between(s1, s2);
                if (mins < 0) return R.fail("40000", "结束时间不能早于开始时间");
                hours = Math.round(mins / 60.0 * 100) / 100.0;
            } catch (Exception e) {
                return R.fail("40000", "时间格式应为 yyyy-MM-dd HH:mm");
            }
        }
        int st = d.get("status") == null ? 1 : ((Number) d.get("status")).intValue();
        double hoursVal = hours == null ? 0 : hours;
        jdbc.update("INSERT INTO pe_device_downtime (device_id, device_code, device_name, dept_name, start_time, "
                        + "end_time, hours, reason, prev_status, affected_items, impact, operator) "
                        + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",
                deviceId, str(d.get("device_code")), str(d.get("device_name")), str(d.get("dept_name")),
                start, end.isEmpty() ? null : end, BigDecimal.valueOf(hoursVal),
                reason, Integer.valueOf(st), str(body.get("affectedItems")), str(body.get("impact")),
                str(body.get("operator")));
        // 停机中 + 设备在用 → 转「维修中」（停用/报废不动）
        if (end.isEmpty() && st == 1) {
            jdbc.update("UPDATE pe_device SET status=3, update_time=NOW() WHERE device_id=?", deviceId);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("hours", hours);
        out.put("deviceStatusChanged", end.isEmpty() && st == 1);
        return R.ok(out);
    }

    /** 结束停机：回填结束时间与时长，设备回到在用。 */
    @PostMapping("/downtime/end")
    @Operation(summary = "结束设备停机")
    public R<Map<String, Object>> downtimeEnd(@RequestBody Map<String, Object> body) {
        Long id = longOf(body.get("downtimeId"));
        if (id == null) return R.fail("40000", "缺少 downtimeId");
        List<Map<String, Object>> ds = jdbc.queryForList("SELECT device_id, start_time, end_time "
                + "FROM pe_device_downtime WHERE downtime_id=?", id);
        if (ds.isEmpty()) return R.fail("40400", "停机记录不存在");
        if (ds.get(0).get("end_time") != null) return R.fail("40000", "该停机记录已结束");
        Long deviceId = ((Number) ds.get(0).get("device_id")).longValue();
        String end = str(body.get("endTime"));
        if (end.isEmpty()) end = java.time.LocalDateTime.now().withSecond(0).withNano(0)
                .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"));
        Object st = ds.get(0).get("start_time");
        double hours = 0;
        try {
            java.time.LocalDateTime s1 = toLocalDateTime(st);
            java.time.LocalDateTime s2 = java.time.LocalDateTime.parse(end.replace(" ", "T"));
            long mins = ChronoUnit.MINUTES.between(s1, s2);
            if (mins < 0) return R.fail("40000", "结束时间不能早于开始时间");
            hours = Math.round(mins / 60.0 * 100) / 100.0;
        } catch (Exception e) {
            log.warn("[DEV-OPS] 停机时长计算失败: {}", e.getMessage());
            return R.fail("40000", "时间格式应为 yyyy-MM-dd HH:mm");
        }
        jdbc.update("UPDATE pe_device_downtime SET end_time=?, hours=? WHERE downtime_id=?",
                end, BigDecimal.valueOf(hours), id);
        // 只把「因本次停机转为维修中」的设备恢复为在用，原本维修中的不动
        Object prev = jdbc.queryForObject("SELECT prev_status FROM pe_device_downtime WHERE downtime_id=?",
                Object.class, id);
        int prevStatus = prev == null ? 0 : ((Number) prev).intValue();
        int restored = 0;
        if (prevStatus == 1) {
            restored = jdbc.update("UPDATE pe_device SET status=1, update_time=NOW() "
                    + "WHERE device_id=? AND is_deleted=0 AND status=3", deviceId);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("hours", hours);
        out.put("deviceRestored", restored);
        return R.ok(out);
    }

    // ==================== 内部 ====================

    /** 建一条工单；唯一键冲突（同设备+类型+计划日已存在）返回 false。 */
    private boolean createOne(Long deviceId, String code, String name, String dept, String manager,
                              String type, LocalDate planDate) {
        try {
            String orderNo = "WO-" + LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE) + "-"
                    + String.format("%04d", count("SELECT COUNT(*) FROM pe_device_workorder") + 1);
            String priority = planDate.isBefore(LocalDate.now()) ? "URGENT" : "NORMAL";
            jdbc.update("INSERT INTO pe_device_workorder (order_no, device_id, device_code, device_name, dept_name, "
                            + "order_type, plan_date, status, priority, assignee, remark) VALUES (?,?,?,?,?,?,?,'OPEN',?,?,?)",
                    orderNo, deviceId, code, name, dept, type, planDate.toString(), priority, manager,
                    "按设备台账下次" + ("CALIBRATE".equals(type) ? "校准" : "维保") + "日期自动生成");
            return true;
        } catch (Exception e) {
            log.debug("[DEV-OPS] 工单已存在跳过 device={} type={} plan={}", deviceId, type, planDate);
            return false;
        }
    }

    /** JDBC 取 DATETIME 的类型随驱动/配置而异（Timestamp / LocalDateTime），统一转成 LocalDateTime。 */
    private static java.time.LocalDateTime toLocalDateTime(Object o) {
        if (o instanceof java.sql.Timestamp ts) return ts.toLocalDateTime();
        if (o instanceof java.time.LocalDateTime ldt) return ldt;
        if (o instanceof java.time.OffsetDateTime odt) return odt.toLocalDateTime();
        if (o instanceof java.util.Date d) return java.time.LocalDateTime.ofInstant(d.toInstant(), java.time.ZoneId.systemDefault());
        return java.time.LocalDateTime.parse(String.valueOf(o).trim().replace(' ', 'T'));
    }

    private int count(String sql) {        try {
            Integer n = jdbc.queryForObject(sql, Integer.class);
            return n == null ? 0 : n;
        } catch (Exception e) {
            log.warn("[DEV-OPS] 计数失败: {}", e.getMessage());
            return 0;
        }
    }

    private static long nextId() {
        return System.currentTimeMillis() * 100000L + (long) (Math.random() * 100000);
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
