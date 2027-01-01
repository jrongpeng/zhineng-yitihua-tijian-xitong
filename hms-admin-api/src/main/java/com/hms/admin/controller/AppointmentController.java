package com.hms.admin.controller;

import com.hms.common.core.R;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * 预约与排期中心（P0-1）。
 *
 * <p>两件事：①号源管理（{@code exam_schedule}：院区 × 日期 × 时段 × 容量，可批量排一周/一月）；
 * ②预约单生命周期（{@code exam_appointment}）：
 * 预约(BOOKED=1) → 到检(CHECKED=2) / 爽约(NOSHOW=3) / 取消(CANCEL=4)，改约是「释放旧号源 + 占用新号源 + 留痕」。</p>
 *
 * <p>号源占用口径：{@code used_count} 由本控制器统一维护（预约 +1、取消/爽约/改约释放 -1，下限 0），
 * 不依赖任何业务库触发器；同一时段并发预约靠 {@code UPDATE ... WHERE used_count + ? <= capacity} 的
 * 条件更新兜住，更新行数为 0 即视作余量不足。</p>
 *
 * <p>与现场登记联动：{@link #checkinByCard} 支持「身份证/预约号到检核销」，核销后把体检号回写到预约单，
 * 现场登记页只需拿返回结果带出姓名/套餐继续登记，避免二次录入。</p>
 */
@RestController
@RequestMapping("/admin/v2/appointment")
@Tag(name = "预约与排期", description = "号源排期（批量排期/停用）、预约单（预约/改约/取消/爽约/到检核销）、可约日历")
public class AppointmentController {

    private static final Logger log = LoggerFactory.getLogger(AppointmentController.class);

    /** 预约状态：1 待检 2 已到检 3 爽约 4 已取消 */
    /** 状态口径与既有表注释一致：1 待检 2 已到检 3 已改约(保留) 4 已取消 5 爽约。改约后回到 1 待检，次数看 move_count。 */
    public static final int ST_BOOKED = 1;
    public static final int ST_CHECKED = 2;
    public static final int ST_CANCEL = 4;
    public static final int ST_NOSHOW = 5;

    /** 默认时段（30 分钟一格，上午 4 格半 + 下午 4 格） */
    public static final List<String> DEFAULT_SLOTS = List.of(
            "07:30-08:00", "08:00-08:30", "08:30-09:00", "09:00-09:30", "09:30-10:00",
            "10:00-10:30", "10:30-11:00", "13:30-14:00", "14:00-14:30", "14:30-15:00",
            "15:00-15:30", "15:30-16:00");

    private static final DateTimeFormatter D = DateTimeFormatter.ofPattern("yyyy-MM-dd");

    private final JdbcTemplate jdbc;

    public AppointmentController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @PostConstruct
    public void bootstrap() {
        try {
            ClassPathResource res = new ClassPathResource("appointment-upgrade.sql");
            String text = new String(res.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            int ok = 0, total = 0;
            for (String st : text.split(";")) {
                String s = st.replaceAll("(?m)^\\s*--.*$", "").trim();
                if (s.isEmpty()) continue;
                total++;
                try { jdbc.execute(s); ok++; } catch (Exception e) { log.warn("[APPT-DDL] 跳过: {}", e.getMessage()); }
            }
            log.info("[APPT-DDL] 预约排期表就绪，执行 {}/{} 条语句", ok, total);
        } catch (Exception e) {
            log.warn("[APPT-DDL] 自举失败（可手动执行 sql/appointment.sql）: {}", e.getMessage());
        }
        // exam_schedule 补列
        ensureColumn("exam_schedule", "remark", "remark VARCHAR(255) NULL COMMENT '备注（停用原因等）'");
        ensureColumn("exam_schedule", "created_by", "created_by VARCHAR(64) NULL COMMENT '排期人'");
        ensureColumn("exam_schedule", "created_at", "created_at DATETIME NULL DEFAULT CURRENT_TIMESTAMP COMMENT '排期时间'");
        ensureColumn("exam_schedule", "updated_at", "updated_at DATETIME NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间'");
        // exam_appointment 补列（状态机 / 到检核销 / 改约留痕 / 快照）
        ensureColumn("exam_appointment", "visit_no", "visit_no VARCHAR(32) NULL COMMENT '到检后关联的体检号'");
        ensureColumn("exam_appointment", "pkg_name", "pkg_name VARCHAR(200) NULL COMMENT '套餐名称快照'");
        ensureColumn("exam_appointment", "company_name", "company_name VARCHAR(200) NULL COMMENT '单位名称快照'");
        ensureColumn("exam_appointment", "source", "source VARCHAR(16) NULL DEFAULT 'WEB' COMMENT '来源 WEB/PERSON/UNIT/ONSITE/MINIAPP'");
        ensureColumn("exam_appointment", "checkin_at", "checkin_at DATETIME NULL COMMENT '到检核销时间'");
        ensureColumn("exam_appointment", "checkin_by", "checkin_by VARCHAR(64) NULL COMMENT '核销操作人'");
        ensureColumn("exam_appointment", "move_count", "move_count INT NULL DEFAULT 0 COMMENT '累计改约次数'");
        ensureColumn("exam_appointment", "move_log", "move_log TEXT NULL COMMENT '改约留痕'");
        ensureColumn("exam_appointment", "remark", "remark VARCHAR(255) NULL COMMENT '备注'");
        relaxLegacy();
    }

    /**
     * 早期原型建表时 id 是应用侧雪花号（无 AUTO_INCREMENT），且一堆字段是 NOT NULL，
     * 与「排期/预约由本控制器直接写入」不兼容。两表当时均为空，这里就地改成自增 + 放宽必填，
     * 重复执行结果一致（MODIFY 幂等）。
     */
    private void relaxLegacy() {
        try {
            jdbc.execute("ALTER TABLE exam_schedule MODIFY id BIGINT NOT NULL AUTO_INCREMENT");
            jdbc.execute("ALTER TABLE exam_schedule MODIFY institution_id BIGINT NULL DEFAULT 0, MODIFY campus_id BIGINT NULL DEFAULT 0");
            jdbc.execute("ALTER TABLE exam_appointment MODIFY id BIGINT NOT NULL AUTO_INCREMENT");
            jdbc.execute("ALTER TABLE exam_appointment MODIFY institution_id BIGINT NULL DEFAULT 0, "
                    + "MODIFY campus_id BIGINT NULL DEFAULT 0, MODIFY gender TINYINT NULL, MODIFY phone VARCHAR(32) NULL, "
                    + "MODIFY package_id BIGINT NULL, MODIFY package_snapshot JSON NULL, MODIFY schedule_id BIGINT NULL, "
                    + "MODIFY appoint_status TINYINT NULL DEFAULT 1, MODIFY created_by BIGINT NULL");
            log.info("[APPT-DDL] exam_schedule / exam_appointment 主键改自增、必填已放宽");
        } catch (Exception e) {
            log.warn("[APPT-DDL] 主键/必填调整跳过: {}", e.getMessage());
        }
    }

    private void ensureColumn(String table, String col, String ddl) {
        try {
            Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.COLUMNS "
                    + "WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ? AND COLUMN_NAME = ?", Integer.class, table, col);
            if (n != null && n > 0) return;
            jdbc.execute("ALTER TABLE " + table + " ADD COLUMN " + ddl);
            log.info("[APPT-DDL] {}.{} 已补齐", table, col);
        } catch (Exception e) {
            log.warn("[APPT-DDL] {}.{} 跳过: {}", table, col, e.getMessage());
        }
    }

    // ==================== 看板 ====================

    /** 顶部 KPI：当日预约/到检/爽约/待检、号源使用率、未来 7 日排期与待办。 */
    @GetMapping("/summary")
    @Operation(summary = "预约看板：当日状态分布、号源使用率、未来7日负载")
    public R<Map<String, Object>> summary(@RequestParam(required = false) String date) {
        LocalDate d = date == null || date.isEmpty() ? LocalDate.now() : LocalDate.parse(date, D);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("date", d.format(D));
        int booked = count("SELECT COUNT(*) FROM exam_appointment WHERE appoint_date = ? AND appoint_status = ? AND IFNULL(is_deleted,0)=0", d.format(D), ST_BOOKED);
        int checked = count("SELECT COUNT(*) FROM exam_appointment WHERE appoint_date = ? AND appoint_status = ? AND IFNULL(is_deleted,0)=0", d.format(D), ST_CHECKED);
        int noshow = count("SELECT COUNT(*) FROM exam_appointment WHERE appoint_date = ? AND appoint_status = ? AND IFNULL(is_deleted,0)=0", d.format(D), ST_NOSHOW);
        int cancel = count("SELECT COUNT(*) FROM exam_appointment WHERE appoint_date = ? AND appoint_status = ? AND IFNULL(is_deleted,0)=0", d.format(D), ST_CANCEL);
        int capacity = count("SELECT IFNULL(SUM(capacity),0) FROM exam_schedule WHERE schedule_date = ? AND IFNULL(status,1)=1", d.format(D));
        int used = count("SELECT IFNULL(SUM(used_count),0) FROM exam_schedule WHERE schedule_date = ? AND IFNULL(status,1)=1", d.format(D));
        out.put("booked", booked);
        out.put("checked", checked);
        out.put("noshow", noshow);
        out.put("cancel", cancel);
        out.put("capacity", capacity);
        out.put("used", used);
        out.put("rate", capacity == 0 ? 0 : Math.round(used * 1000.0 / capacity) / 10.0);
        // 逾期未到检（约定日期已过仍是待检）
        out.put("overdue", count("SELECT COUNT(*) FROM exam_appointment WHERE appoint_date < ? AND appoint_status = ? AND IFNULL(is_deleted,0)=0",
                d.format(D), ST_BOOKED));
        // 未来 7 天负载（含今天）
        List<Map<String, Object>> next = new ArrayList<>();
        for (int i = 0; i < 7; i++) {
            LocalDate x = d.plusDays(i);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("date", x.format(D));
            m.put("weekday", "周" + "一二三四五六日".charAt(x.getDayOfWeek().getValue() - 1));
            m.put("capacity", count("SELECT IFNULL(SUM(capacity),0) FROM exam_schedule WHERE schedule_date = ? AND IFNULL(status,1)=1", x.format(D)));
            m.put("used", count("SELECT IFNULL(SUM(used_count),0) FROM exam_schedule WHERE schedule_date = ? AND IFNULL(status,1)=1", x.format(D)));
            m.put("booked", count("SELECT COUNT(*) FROM exam_appointment WHERE appoint_date = ? AND appoint_status = ? AND IFNULL(is_deleted,0)=0", x.format(D), ST_BOOKED));
            next.add(m);
        }
        out.put("next7", next);
        return R.ok(out);
    }

    /** 排期看板：某日期区间的「时段 × 容量 / 已约 / 剩余」。 */
    @GetMapping("/board")
    @Operation(summary = "排期看板：时段容量、已约与剩余号源")
    public R<Map<String, Object>> board(@RequestParam(required = false) String date,
                                        @RequestParam(required = false) String dateTo,
                                        @RequestParam(required = false) Long campusId) {
        LocalDate from = date == null || date.isEmpty() ? LocalDate.now() : LocalDate.parse(date, D);
        LocalDate to = dateTo == null || dateTo.isEmpty() ? from : LocalDate.parse(dateTo, D);
        long campus = campusId == null ? 0L : campusId;
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, IFNULL(campus_id,0) campus_id, schedule_date, time_slot, IFNULL(capacity,0) capacity, "
                        + "IFNULL(used_count,0) used_count, IFNULL(status,1) status, remark, "
                        + "(IFNULL(capacity,0) - IFNULL(used_count,0)) remain "
                        + "FROM exam_schedule WHERE schedule_date BETWEEN ? AND ? AND IFNULL(campus_id,0) = ? "
                        + "ORDER BY schedule_date, time_slot", from.format(D), to.format(D), campus);
        List<Map<String, Object>> list = new ArrayList<>();
        Map<String, Map<String, Object>> byDate = new LinkedHashMap<>();
        for (Map<String, Object> r : rows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r.get("id"));
            m.put("campusId", r.get("campus_id"));
            m.put("date", String.valueOf(r.get("schedule_date")));
            m.put("slot", r.get("time_slot"));
            m.put("capacity", r.get("capacity"));
            m.put("used", r.get("used_count"));
            m.put("remain", r.get("remain"));
            m.put("status", r.get("status"));
            m.put("statusText", numEq(r.get("status"), 0) ? "已停用" : "开放");
            m.put("remark", r.get("remark"));
            String day = m.get("date").toString();
            m.put("booked", count("SELECT COUNT(*) FROM exam_appointment WHERE appoint_date = ? AND time_slot = ? "
                    + "AND appoint_status = 1 AND IFNULL(is_deleted,0)=0", day, m.get("slot")));
            m.put("checked", count("SELECT COUNT(*) FROM exam_appointment WHERE appoint_date = ? AND time_slot = ? "
                    + "AND appoint_status = 2 AND IFNULL(is_deleted,0)=0", day, m.get("slot")));
            list.add(m);
            Map<String, Object> agg = byDate.computeIfAbsent(day, k -> {
                Map<String, Object> a = new LinkedHashMap<>();
                a.put("date", k);
                a.put("capacity", 0);
                a.put("used", 0);
                a.put("slots", 0);
                return a;
            });
            agg.put("capacity", (int) agg.get("capacity") + (numEq(m.get("status"), 1) ? intOf(m.get("capacity")) : 0));
            agg.put("used", (int) agg.get("used") + (numEq(m.get("status"), 1) ? intOf(m.get("used")) : 0));
            agg.put("slots", (int) agg.get("slots") + 1);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("date", from.format(D));
        out.put("dateTo", to.format(D));
        out.put("rows", list);
        out.put("days", new ArrayList<>(byDate.values()));
        out.put("defaultSlots", DEFAULT_SLOTS);
        return R.ok(out);
    }

    /** 可约日历（个人端/前台）：未来 N 天，每个时段剩余可约数。 */
    @GetMapping("/available")
    @Operation(summary = "可约日历：未来 N 天各时段剩余号源")
    public R<Map<String, Object>> available(@RequestParam(required = false) Integer days,
                                            @RequestParam(required = false) Long campusId) {
        int n = days == null || days <= 0 ? 14 : Math.min(days, 60);
        long campus = campusId == null ? 0L : campusId;
        LocalDate from = LocalDate.now();
        LocalDate to = from.plusDays(n - 1L);
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT schedule_date, time_slot, IFNULL(capacity,0) capacity, IFNULL(used_count,0) used_count, "
                        + "(IFNULL(capacity,0) - IFNULL(used_count,0)) remain "
                        + "FROM exam_schedule WHERE schedule_date BETWEEN ? AND ? AND IFNULL(campus_id,0) = ? AND IFNULL(status,1)=1 "
                        + "ORDER BY schedule_date, time_slot", from.format(D), to.format(D), campus);
        Map<String, Map<String, Object>> byDate = new LinkedHashMap<>();
        for (Map<String, Object> r : rows) {
            String day = String.valueOf(r.get("schedule_date"));
            Map<String, Object> d = byDate.computeIfAbsent(day, k -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("date", k);
                LocalDate ld = LocalDate.parse(k, D);
                m.put("weekday", "周" + "一二三四五六日".charAt(ld.getDayOfWeek().getValue() - 1));
                m.put("slots", new ArrayList<Map<String, Object>>());
                return m;
            });
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> slots = (List<Map<String, Object>>) d.get("slots");
            Map<String, Object> s = new LinkedHashMap<>();
            s.put("slot", r.get("time_slot"));
            s.put("capacity", r.get("capacity"));
            s.put("used", r.get("used_count"));
            s.put("remain", r.get("remain"));
            s.put("enabled", intOf(r.get("remain")) > 0);
            slots.add(s);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("from", from.format(D));
        out.put("to", to.format(D));
        out.put("days", new ArrayList<>(byDate.values()));
        return R.ok(out);
    }

    // ==================== 预约单 ====================

    /** 预约列表（分页）。 */
    @GetMapping("/list")
    @Operation(summary = "预约列表：按日期/状态/关键字分页")
    public R<Map<String, Object>> list(@RequestParam(required = false) String dateFrom,
                                       @RequestParam(required = false) String dateTo,
                                       @RequestParam(required = false) Integer status,
                                       @RequestParam(required = false) String keyword,
                                       @RequestParam(required = false) String source,
                                       @RequestParam(required = false) String timeSlot,
                                       @RequestParam(defaultValue = "1") int page,
                                       @RequestParam(defaultValue = "20") int size) {
        StringBuilder w = new StringBuilder(" WHERE IFNULL(is_deleted,0)=0 ");
        List<Object> args = new ArrayList<>();
        if (dateFrom != null && !dateFrom.isEmpty()) { w.append(" AND appoint_date >= ? "); args.add(dateFrom); }
        if (dateTo != null && !dateTo.isEmpty()) { w.append(" AND appoint_date <= ? "); args.add(dateTo); }
        if (status != null && status > 0) { w.append(" AND appoint_status = ? "); args.add(status); }
        if (source != null && !source.isEmpty()) { w.append(" AND IFNULL(source,'WEB') = ? "); args.add(source); }
        if (timeSlot != null && !timeSlot.isEmpty()) { w.append(" AND time_slot = ? "); args.add(timeSlot); }
        if (keyword != null && !keyword.trim().isEmpty()) {
            w.append(" AND (name LIKE ? OR id_card_no LIKE ? OR phone LIKE ? OR appointment_no LIKE ? OR IFNULL(pkg_name,'') LIKE ? OR IFNULL(company_name,'') LIKE ?) ");
            String k = "%" + keyword.trim() + "%";
            for (int i = 0; i < 6; i++) args.add(k);
        }
        int total = jdbc.queryForObject("SELECT COUNT(*) FROM exam_appointment" + w, Integer.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(Math.max(1, size));
        pageArgs.add((Math.max(1, page) - 1) * Math.max(1, size));
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, appointment_no, name, gender, birthday, id_card_no, phone, package_id, pkg_name, "
                        + "company_name, appoint_date, time_slot, visit_no, appoint_status, source, checkin_at, checkin_by, "
                        + "move_count, move_log, cancel_reason, remark, created_at, IFNULL(campus_id,0) campus_id "
                        + "FROM exam_appointment" + w + " ORDER BY appoint_date DESC, time_slot, id DESC LIMIT ? OFFSET ?",
                pageArgs.toArray());
        List<Map<String, Object>> list = new ArrayList<>();
        for (Map<String, Object> r : rows) list.add(vo(r));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("list", list);
        out.put("total", total);
        out.put("page", page);
        out.put("size", size);
        return R.ok(out);
    }

    /** 单条预约（改约/核销弹窗回显）。 */
    @GetMapping("/detail")
    @Operation(summary = "预约详情")
    public R<Map<String, Object>> detail(@RequestParam(required = false) Long id,
                                         @RequestParam(required = false) String appointmentNo) {
        Map<String, Object> r = findOne(id, appointmentNo);
        if (r == null) return R.fail("40400", "预约单不存在");
        return R.ok(vo(r));
    }

    /** 新建预约（余量不足直接拒绝，不会出现超卖）。 */
    @PostMapping("/book")
    @Operation(summary = "新建预约：校验号源余量并占用")
    @Transactional
    public R<Map<String, Object>> book(@RequestBody Map<String, Object> body) {
        String name = str(body.get("name"), "").trim();
        String date = str(body.get("appointDate"), "").trim();
        String slot = str(body.get("timeSlot"), "").trim();
        if (name.isEmpty()) return R.fail("40000", "请填写预约人姓名");
        if (date.isEmpty() || slot.isEmpty()) return R.fail("40000", "请选择预约日期与时段");
        LocalDate d;
        try { d = LocalDate.parse(date, D); } catch (Exception e) { return R.fail("40000", "预约日期格式不正确：" + date); }
        if (d.isBefore(LocalDate.now())) return R.fail("40000", "预约日期不能早于今天");
        long campus = body.get("campusId") == null ? 0L : Long.parseLong(String.valueOf(body.get("campusId")));
        String idCard = str(body.get("idCardNo"), null);
        if (idCard != null && !idCard.isEmpty()) {
            int dup = count("SELECT COUNT(*) FROM exam_appointment WHERE appoint_date = ? AND id_card_no = ? "
                    + "AND appoint_status IN (1,2) AND IFNULL(is_deleted,0)=0", date, idCard.trim());
            if (dup > 0) return R.fail("40900", "该证件号当天已有有效预约，请勿重复预约");
        }
        String capacityErr = occupy(campus, date, slot, 1);
        if (capacityErr != null) return R.fail("40900", capacityErr);
        String no = nextNo(date);
        String operator = str(body.get("operator"), "前台");
        try {
            jdbc.update("INSERT INTO exam_appointment (institution_id, campus_id, appointment_no, archive_id, name, gender, birthday, "
                            + "id_card_no, phone, package_id, pkg_name, schedule_id, appoint_date, time_slot, company_id, company_name, "
                            + "budget_used, pay_status, notice_read, appoint_status, source, move_count, remark, created_at, is_deleted) "
                            + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,NOW(),0)",
                    body.get("institutionId") == null ? null : Long.parseLong(String.valueOf(body.get("institutionId"))),
                    campus,
                    no,
                    body.get("archiveId") == null ? null : Long.parseLong(String.valueOf(body.get("archiveId"))),
                    name,
                    body.get("gender") == null ? null : Integer.parseInt(String.valueOf(body.get("gender"))),
                    str(body.get("birthday"), null),
                    idCard,
                    str(body.get("phone"), null),
                    body.get("packageId") == null ? null : Long.parseLong(String.valueOf(body.get("packageId"))),
                    str(body.get("pkgName"), null),
                    slotId(campus, date, slot),
                    date, slot,
                    body.get("companyId") == null ? null : Long.parseLong(String.valueOf(body.get("companyId"))),
                    str(body.get("companyName"), null),
                    body.get("budgetUsed") == null ? null : new java.math.BigDecimal(String.valueOf(body.get("budgetUsed"))),
                    body.get("payStatus") == null ? 0 : Integer.parseInt(String.valueOf(body.get("payStatus"))),
                    0, ST_BOOKED,
                    str(body.get("source"), "WEB"),
                    0,
                    str(body.get("remark"), null));
        } catch (Exception e) {
            log.warn("[APPT] 建预约失败: {}", e.getMessage());
            return R.fail("50000", "预约创建失败：" + e.getMessage());
        }
        log.info("[APPT] 预约 {} {} {} {} 操作人 {}", no, name, date, slot, operator);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("appointmentNo", no);
        out.put("id", jdbc.queryForObject("SELECT id FROM exam_appointment WHERE appointment_no = ?", Long.class, no));
        out.put("appointDate", date);
        out.put("timeSlot", slot);
        return R.ok(out);
    }

    /** 取消预约（释放号源）。 */
    @PostMapping("/cancel")
    @Operation(summary = "取消预约")
    @Transactional
    public R<Boolean> cancel(@RequestBody Map<String, Object> body) {
        Map<String, Object> r = findOne(lng(body.get("id")), str(body.get("appointmentNo"), null));
        if (r == null) return R.fail("40400", "预约单不存在");
        int st = intOf(r.get("appoint_status"));
        if (st == ST_CANCEL) return R.fail("40900", "该预约已取消，无需重复操作");
        if (st == ST_CHECKED) return R.fail("40900", "该预约已到检核销，不能取消（如需作废请走退费/登记作废）");
        String reason = str(body.get("reason"), "客户取消");
        String operator = str(body.get("operator"), "前台");
        jdbc.update("UPDATE exam_appointment SET appoint_status = ?, cancel_reason = ?, updated_at = NOW(), "
                + "remark = CONCAT(IFNULL(remark,''), IF(IFNULL(remark,'')='','',';'), ?) WHERE id = ?",
                ST_CANCEL, reason, operator + " 取消：" + reason, r.get("id"));
        release(campusOf(r.get("campus_id")), String.valueOf(r.get("appoint_date")), str(r.get("time_slot"), null), 1);
        return R.ok(true);
    }

    /** 改约（释放旧号源 → 占用新号源 → 留痕）。 */
    @PostMapping("/move")
    @Operation(summary = "改约：换日期/时段")
    @Transactional
    public R<Map<String, Object>> move(@RequestBody Map<String, Object> body) {
        Map<String, Object> r = findOne(lng(body.get("id")), str(body.get("appointmentNo"), null));
        if (r == null) return R.fail("40400", "预约单不存在");
        int st = intOf(r.get("appoint_status"));
        if (st == ST_CANCEL) return R.fail("40900", "该预约已取消，请重新预约");
        if (st == ST_CHECKED) return R.fail("40900", "该预约已到检核销，不能改约");
        if (st == ST_NOSHOW) return R.fail("40900", "该预约已记爽约，请重新预约");
        String date = str(body.get("appointDate"), "").trim();
        String slot = str(body.get("timeSlot"), "").trim();
        if (date.isEmpty() || slot.isEmpty()) return R.fail("40000", "请选择新的日期与时段");
        if (date.equals(String.valueOf(r.get("appoint_date"))) && slot.equals(str(r.get("time_slot"), "")))
            return R.fail("40000", "新日期时段与原预约相同，无需改约");
        long campus = r.get("campus_id") == null ? 0L : Long.parseLong(String.valueOf(r.get("campus_id")));
        String err = occupy(campus, date, slot, 1);
        if (err != null) return R.fail("40900", err);
        String operator = str(body.get("operator"), "前台");
        String logText = new SimpleDateFormat("yyyy-MM-dd HH:mm").format(new Date()) + "|"
                + r.get("appoint_date") + " " + str(r.get("time_slot"), "") + " → " + date + " " + slot + "|" + operator;
        jdbc.update("UPDATE exam_appointment SET appoint_date = ?, time_slot = ?, schedule_id = ?, "
                        + "move_count = IFNULL(move_count,0) + 1, move_log = CONCAT(IFNULL(move_log,''), ?), "
                        + "appoint_status = ?, updated_at = NOW() WHERE id = ?",
                date, slot, slotId(campus, date, slot), logText + "\n", ST_BOOKED, r.get("id"));
        release(campus, String.valueOf(r.get("appoint_date")), str(r.get("time_slot"), null), 0);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", r.get("id"));
        out.put("appointDate", date);
        out.put("timeSlot", slot);
        out.put("moveCount", intOf(r.get("move_count")) + 1);
        return R.ok(out);
    }

    /** 记爽约（释放号源，保留爽约痕迹用于名单与统计）。 */
    @PostMapping("/noshow")
    @Operation(summary = "标记爽约")
    @Transactional
    public R<Boolean> noshow(@RequestBody Map<String, Object> body) {
        Map<String, Object> r = findOne(lng(body.get("id")), str(body.get("appointmentNo"), null));
        if (r == null) return R.fail("40400", "预约单不存在");
        if (intOf(r.get("appoint_status")) != ST_BOOKED) return R.fail("40900", "只有「待检」的预约才能记爽约");
        String operator = str(body.get("operator"), "前台");
        String reason = str(body.get("reason"), "未按时到检");
        jdbc.update("UPDATE exam_appointment SET appoint_status = ?, cancel_reason = ?, updated_at = NOW(), "
                        + "remark = CONCAT(IFNULL(remark,''), IF(IFNULL(remark,'')='','',';'), ?) WHERE id = ?",
                ST_NOSHOW, reason, operator + " 记爽约：" + reason, r.get("id"));
        release(r.get("campus_id") == null ? 0L : Long.parseLong(String.valueOf(r.get("campus_id"))),
                String.valueOf(r.get("appoint_date")), str(r.get("time_slot"), null), 1);
        return R.ok(true);
    }

    /** 到检核销（按预约单 ID / 预约号 / 身份证）。 */
    @PostMapping("/checkin")
    @Operation(summary = "到检核销：预约转为已到检，可回写体检号")
    @Transactional
    public R<Map<String, Object>> checkin(@RequestBody Map<String, Object> body) {
        Map<String, Object> r = findOne(lng(body.get("id")), str(body.get("appointmentNo"), null));
        if (r == null) {
            String card = str(body.get("idCardNo"), "");
            if (!card.isEmpty()) r = findOneByCard(card.trim());
            if (r == null) return R.fail("40400", "未找到待核销的预约（可按预约号、身份证查询）");
        }
        int st = intOf(r.get("appoint_status"));
        if (st == ST_CHECKED) {
            Map<String, Object> out = vo(r);
            out.put("alreadyChecked", true);
            out.put("message", "该预约已于 " + str(r.get("checkin_at"), "") + " 核销");
            return R.ok(out);
        }
        if (st == ST_CANCEL) return R.fail("40900", "该预约已取消，不能核销（请走现场登记）");
        if (st == ST_NOSHOW) return R.fail("40900", "该预约已记爽约，请走现场登记并说明原因");
        String operator = str(body.get("operator"), "登记台");
        String visitNo = str(body.get("visitNo"), null);
        jdbc.update("UPDATE exam_appointment SET appoint_status = ?, checkin_at = NOW(), checkin_by = ?, "
                + "visit_no = IFNULL(?, visit_no), updated_at = NOW() WHERE id = ?", ST_CHECKED, operator, visitNo, r.get("id"));
        Map<String, Object> fresh = findOne(lng(r.get("id")), null);
        Map<String, Object> out = vo(fresh == null ? r : fresh);
        out.put("alreadyChecked", false);
        return R.ok(out);
    }

    /** 身份证/预约号到检核销的便捷入口（现场登记页可直接调）。 */
    @GetMapping("/checkin/by-card")
    @Operation(summary = "按身份证查当日预约（现场登记带出）")
    public R<Map<String, Object>> checkinByCard(@RequestParam String idCardNo) {
        if (idCardNo == null || idCardNo.trim().isEmpty()) return R.fail("40000", "缺少身份证号");
        Map<String, Object> r = findOneByCard(idCardNo.trim());
        if (r == null) return R.ok(null);
        return R.ok(vo(r));
    }

    // ==================== 号源排期 ====================

    /** 单条排期（新增/改容量/停用）。 */
    @PostMapping("/slots/save")
    @Operation(summary = "排期：单个时段新增/改容量/停用")
    public R<Map<String, Object>> saveSlot(@RequestBody Map<String, Object> body) {
        String date = str(body.get("scheduleDate"), "").trim();
        String slot = str(body.get("timeSlot"), "").trim();
        if (date.isEmpty() || slot.isEmpty()) return R.fail("40000", "请选择日期与时段");
        long campus = body.get("campusId") == null ? 0L : Long.parseLong(String.valueOf(body.get("campusId")));
        int capacity = body.get("capacity") == null ? 30 : Integer.parseInt(String.valueOf(body.get("capacity")));
        int status = body.get("status") == null ? 1 : Integer.parseInt(String.valueOf(body.get("status")));
        if (capacity < 0) return R.fail("40000", "容量不能为负数");
        String operator = str(body.get("operator"), "排期员");
        List<Map<String, Object>> ex = jdbc.queryForList(
                "SELECT id, IFNULL(used_count,0) used_count FROM exam_schedule WHERE schedule_date = ? AND time_slot = ? AND IFNULL(campus_id,0) = ?",
                date, slot, campus);
        if (ex.isEmpty()) {
            jdbc.update("INSERT INTO exam_schedule (institution_id, campus_id, schedule_date, time_slot, capacity, used_count, status, remark, created_by, created_at) "
                            + "VALUES (?,?,?,?,?,0,?,?,?,NOW())",
                    body.get("institutionId") == null ? null : Long.parseLong(String.valueOf(body.get("institutionId"))),
                    campus, date, slot, capacity, status, str(body.get("remark"), null), operator);
        } else {
            Map<String, Object> row = ex.get(0);
            int used = intOf(row.get("used_count"));
            if (status == 1 && capacity < used)
                return R.fail("40900", "该时段已约 " + used + " 人，容量不能小于已约数");
            jdbc.update("UPDATE exam_schedule SET capacity = ?, status = ?, remark = ?, updated_at = NOW() WHERE id = ?",
                    capacity, status, str(body.get("remark"), null), row.get("id"));
        }
        return R.ok(slotRow(campus, date, slot));
    }

    /** 批量排期（按日期区间 + 星期几 + 时段清单一次铺开）。 */
    @PostMapping("/slots/batch")
    @Operation(summary = "批量排期：日期区间 × 星期 × 时段 × 容量")
    @Transactional
    public R<Map<String, Object>> batchSlot(@RequestBody Map<String, Object> body) {
        String from = str(body.get("dateFrom"), "").trim();
        String to = str(body.get("dateTo"), "").trim();
        if (from.isEmpty()) return R.fail("40000", "请选择开始日期");
        if (to.isEmpty()) to = from;
        LocalDate d0 = LocalDate.parse(from, D), d1 = LocalDate.parse(to, D);
        if (d1.isBefore(d0)) return R.fail("40000", "结束日期不能早于开始日期");
        if (d0.plusDays(365).isBefore(d1)) return R.fail("40000", "一次最多排 365 天");
        long campus = body.get("campusId") == null ? 0L : Long.parseLong(String.valueOf(body.get("campusId")));
        int capacity = body.get("capacity") == null ? 30 : Integer.parseInt(String.valueOf(body.get("capacity")));
        if (capacity < 0) return R.fail("40000", "容量不能为负数");
        List<String> slots = new ArrayList<>();
        Object rawSlots = body.get("timeSlots");
        if (rawSlots instanceof List<?> l) for (Object o : l) if (o != null && !String.valueOf(o).isBlank()) slots.add(String.valueOf(o).trim());
        if (slots.isEmpty()) slots.addAll(DEFAULT_SLOTS);
        Set<Integer> weekdays = new HashSet<>();
        Object rawWd = body.get("weekdays");
        if (rawWd instanceof List<?> l) for (Object o : l) { try { weekdays.add(Integer.parseInt(String.valueOf(o))); } catch (Exception ignore) {} }
        boolean skipExists = !Boolean.FALSE.equals(body.get("skipExists"));
        boolean skipWeekend = Boolean.TRUE.equals(body.get("skipWeekend"));
        String operator = str(body.get("operator"), "排期员");
        int created = 0, updated = 0, skipped = 0;
        for (LocalDate d = d0; !d.isAfter(d1); d = d.plusDays(1)) {
            int dow = d.getDayOfWeek().getValue(); // 1=周一
            if (!weekdays.isEmpty() && !weekdays.contains(dow)) continue;
            if (skipWeekend && (dow == 6 || dow == 7)) continue;
            for (String slot : slots) {
                List<Map<String, Object>> ex = jdbc.queryForList(
                        "SELECT id FROM exam_schedule WHERE schedule_date = ? AND time_slot = ? AND IFNULL(campus_id,0) = ?",
                        d.format(D), slot, campus);
                if (!ex.isEmpty()) {
                    if (skipExists) { skipped++; continue; }
                    jdbc.update("UPDATE exam_schedule SET capacity = ?, status = 1, updated_at = NOW() WHERE id = ?", capacity, ex.get(0).get("id"));
                    updated++;
                } else {
                    jdbc.update("INSERT INTO exam_schedule (campus_id, schedule_date, time_slot, capacity, used_count, status, created_by, created_at) "
                            + "VALUES (?,?,?,?,0,1,?,NOW())", campus, d.format(D), slot, capacity, operator);
                    created++;
                }
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("created", created);
        out.put("updated", updated);
        out.put("skipped", skipped);
        out.put("total", created + updated + skipped);
        return R.ok(out);
    }

    // ==================== 内部工具 ====================

    /** 占用号源：成功返回 null，失败返回中文原因。条件更新兜住并发。 */
    private String occupy(long campus, String date, String slot, int n) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, IFNULL(capacity,0) capacity, IFNULL(used_count,0) used_count, IFNULL(status,1) status "
                        + "FROM exam_schedule WHERE schedule_date = ? AND time_slot = ? AND IFNULL(campus_id,0) = ?", date, slot, campus);
        if (rows.isEmpty()) {
            // 未排期时段：按默认容量 30 自动建槽，避免前台因排期漏配而无法预约
            jdbc.update("INSERT INTO exam_schedule (campus_id, schedule_date, time_slot, capacity, used_count, status, remark, created_by, created_at) "
                    + "VALUES (?,?,?,30,0,1,?, '预约时自动建槽', NOW())", campus, date, slot, "容量默认 30，可在排期页调整");
        } else if (intOf(rows.get(0).get("status")) == 0) {
            return "该时段已停用（" + date + " " + slot + "），请另选时段";
        }
        int updated = jdbc.update("UPDATE exam_schedule SET used_count = IFNULL(used_count,0) + ?, updated_at = NOW() "
                        + "WHERE schedule_date = ? AND time_slot = ? AND IFNULL(campus_id,0) = ? AND IFNULL(status,1) = 1 "
                        + "AND IFNULL(used_count,0) + ? <= IFNULL(capacity,0)",
                n, date, slot, campus, n);
        if (updated == 0) {
            Integer cap = jdbc.queryForObject("SELECT IFNULL(capacity,0) FROM exam_schedule WHERE schedule_date = ? AND time_slot = ? AND IFNULL(campus_id,0) = ?",
                    Integer.class, date, slot, campus);
            return "该时段号源已约满（容量 " + cap + "），请另选时段";
        }
        return null;
    }

    private void release(long campus, String date, String slot, int keepNoshow) {
        if (slot == null || slot.isEmpty()) return;
        try {
            jdbc.update("UPDATE exam_schedule SET used_count = GREATEST(IFNULL(used_count,0) - 1, 0), updated_at = NOW() "
                    + "WHERE schedule_date = ? AND time_slot = ? AND IFNULL(campus_id,0) = ?", date, slot, campus);
        } catch (Exception e) {
            log.warn("[APPT] 释放号源失败 {} {} {}: {}", date, slot, campus, e.getMessage());
        }
    }

    private Long slotId(long campus, String date, String slot) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id FROM exam_schedule WHERE schedule_date = ? AND time_slot = ? AND IFNULL(campus_id,0) = ?", date, slot, campus);
        return rows.isEmpty() ? null : Long.parseLong(String.valueOf(rows.get(0).get("id")));
    }

    private String nextNo(String date) {
        String prefix = "AP" + date.replace("-", "");
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM exam_appointment WHERE appoint_date = ?", Integer.class, date);
        int seq = (n == null ? 0 : n) + 1;
        for (int i = 0; i < 999; i++) {
            String no = prefix + String.format("%04d", seq + i);
            Integer c = jdbc.queryForObject("SELECT COUNT(*) FROM exam_appointment WHERE appointment_no = ?", Integer.class, no);
            if (c == null || c == 0) return no;
        }
        return prefix + System.currentTimeMillis() % 10000;
    }

    private Map<String, Object> findOne(Long id, String appointmentNo) {
        List<Map<String, Object>> rows;
        if (id != null) {
            rows = jdbc.queryForList("SELECT * FROM exam_appointment WHERE id = ?", id);
        } else if (appointmentNo != null && !appointmentNo.isEmpty()) {
            rows = jdbc.queryForList("SELECT * FROM exam_appointment WHERE appointment_no = ?", appointmentNo);
        } else {
            return null;
        }
        return rows.isEmpty() ? null : rows.get(0);
    }

    private Map<String, Object> findOneByCard(String card) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT * FROM exam_appointment WHERE id_card_no = ? AND appoint_status = 1 AND IFNULL(is_deleted,0)=0 "
                        + "AND appoint_date BETWEEN DATE_SUB(CURDATE(), INTERVAL 7 DAY) AND DATE_ADD(CURDATE(), INTERVAL 1 DAY) "
                        + "ORDER BY appoint_date LIMIT 1", card);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private Map<String, Object> slotRow(long campus, String date, String slot) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, IFNULL(capacity,0) capacity, IFNULL(used_count,0) used_count, IFNULL(status,1) status, remark "
                        + "FROM exam_schedule WHERE schedule_date = ? AND time_slot = ? AND IFNULL(campus_id,0) = ?", date, slot, campus);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("date", date);
        out.put("slot", slot);
        if (!rows.isEmpty()) {
            out.put("id", rows.get(0).get("id"));
            out.put("capacity", rows.get(0).get("capacity"));
            out.put("used", rows.get(0).get("used_count"));
            out.put("remain", intOf(rows.get(0).get("capacity")) - intOf(rows.get(0).get("used_count")));
            out.put("status", rows.get(0).get("status"));
        }
        return out;
    }

    private Map<String, Object> vo(Map<String, Object> r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", r.get("id"));
        m.put("appointmentNo", r.get("appointment_no"));
        m.put("name", r.get("name"));
        int g = intOf(r.get("gender"));
        m.put("gender", g);
        m.put("sex", g);
        m.put("sexText", g == 1 ? "男" : g == 2 ? "女" : "");
        m.put("birthday", r.get("birthday") == null ? "" : String.valueOf(r.get("birthday")));
        m.put("age", ageOf(r.get("birthday")));
        m.put("idCardNo", r.get("id_card_no"));
        m.put("phone", r.get("phone"));
        m.put("packageId", r.get("package_id"));
        m.put("pkgName", r.get("pkg_name"));
        m.put("companyName", r.get("company_name"));
        m.put("appointDate", r.get("appoint_date") == null ? "" : String.valueOf(r.get("appoint_date")));
        m.put("timeSlot", r.get("time_slot"));
        m.put("visitNo", r.get("visit_no"));
        m.put("campusId", r.get("campus_id") == null ? 0 : r.get("campus_id"));
        int st = intOf(r.get("appoint_status"));
        m.put("status", st);
        m.put("statusText", statusText(st));
        m.put("source", r.get("source") == null ? "WEB" : r.get("source"));
        m.put("sourceText", sourceText(str(r.get("source"), "WEB")));
        m.put("checkinAt", dtStr(r.get("checkin_at")));
        m.put("checkinBy", r.get("checkin_by"));
        m.put("moveCount", intOf(r.get("move_count")));
        m.put("moveLog", r.get("move_log"));
        m.put("cancelReason", r.get("cancel_reason"));
        m.put("remark", r.get("remark"));
        m.put("createdAt", dtStr(r.get("created_at")));
        return m;
    }

    /** 时间列统一成 yyyy-MM-dd HH:mm，避免 LocalDateTime 序列化成带 T 的 ISO 串。 */
    private String dtStr(Object o) {
        if (o == null) return "";
        String s;
        if (o instanceof java.time.LocalDateTime ldt) s = ldt.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"));
        else s = String.valueOf(o).replace('T', ' ');
        if (s.length() > 16) s = s.substring(0, 16);
        return s;
    }

    private String statusText(int st) {
        return switch (st) {
            case ST_BOOKED -> "待检";
            case ST_CHECKED -> "已到检";
            case 3 -> "已改约";
            case ST_CANCEL -> "已取消";
            case ST_NOSHOW -> "爽约";
            default -> "未知";
        };
    }

    private String sourceText(String s) {
        return switch (s == null ? "" : s) {
            case "PERSON" -> "个人预约";
            case "UNIT" -> "单位批次";
            case "ONSITE" -> "现场预约";
            case "MINIAPP" -> "小程序";
            case "WEB" -> "系统录入";
            default -> s;
        };
    }

    private Integer ageOf(Object birthday) {
        if (birthday == null) return null;
        try {
            LocalDate b = LocalDate.parse(String.valueOf(birthday).substring(0, 10), D);
            return java.time.Period.between(b, LocalDate.now()).getYears();
        } catch (Exception e) {
            return null;
        }
    }

    private int count(String sql, Object... args) {
        Integer n = jdbc.queryForObject(sql, Integer.class, args);
        return n == null ? 0 : n;
    }

    private int intOf(Object o) {
        if (o == null) return 0;
        try { return Integer.parseInt(String.valueOf(o)); } catch (Exception e) { return 0; }
    }

    private boolean numEq(Object o, int v) { return intOf(o) == v; }

    private long campusOf(Object campus) { return campus == null ? 0L : Long.parseLong(String.valueOf(campus)); }

    private Long lng(Object o) {
        if (o == null) return null;
        try { return Long.parseLong(String.valueOf(o)); } catch (Exception e) { return null; }
    }

    private String str(Object o, String def) {
        if (o == null) return def;
        String s = String.valueOf(o);
        return s.isEmpty() ? def : s;
    }
}


