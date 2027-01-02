package com.hms.admin.controller;

import com.hms.common.core.R;
import com.hms.service.v2.SysParamService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * C 端（受检者自助）预约：选套餐 → 选号源 → 提交 / 取消。
 *
 * <p>与管理端 {@code AppointmentController} 共用 {@code exam_schedule} 号源与
 * {@code exam_appointment} 预约单，不另建一套数据；差别只在入口与权限：
 * C 端所有写操作都必须持有 {@code /c/report/auth} 签发的一次性令牌，
 * 体检号从令牌取，不从请求体取，避免越权替他人预约。</p>
 *
 * <p>口径：</p>
 * <ul>
 *   <li>套餐只列 {@code pe_package.status_flag=1} 且性别适配（{@code sex_flag=0} 通用）；</li>
 *   <li>号源剩余量真实扣减：占用时 {@code used_count+1}，取消时释放，与管理端同源；</li>
 *   <li>同一体检号同一日期时段只允许一条未取消的预约，重复提交直接返回已有单号；</li>
 *   <li>开关参数 {@code c.appoint.enabled} 关闭时，查询返回 {@code enabled=false}，写操作被拦。</li>
 * </ul>
 */
@RestController
@RequestMapping("/c/appoint")
@Tag(name = "C 端预约", description = "受检者自助：套餐、号源、提交与取消预约")
public class CAppointController {

    private static final Logger log = LoggerFactory.getLogger(CAppointController.class);
    private static final DateTimeFormatter D = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final DateTimeFormatter D8 = DateTimeFormatter.ofPattern("yyyyMMdd");

    /** 预约状态（与 exam_appointment.appoint_status 一致）。 */
    private static final int ST_BOOKED = 1;
    private static final int ST_CANCEL = 9;

    private final JdbcTemplate jdbc;
    private final com.hms.admin.service.cend.CReportTokenStore tokenStore;
    private final SysParamService params;

    public CAppointController(JdbcTemplate jdbc,
                              com.hms.admin.service.cend.CReportTokenStore tokenStore,
                              SysParamService params) {
        this.jdbc = jdbc;
        this.tokenStore = tokenStore;
        this.params = params;
    }

    /** 套餐列表：按性别与关键字过滤，C 端只展示必要字段（不暴露内部编码）。 */
    @GetMapping("/packages")
    @Operation(summary = "C 端可预约套餐")
    public R<Map<String, Object>> packages(@RequestParam(required = false) String sex,
                                           @RequestParam(required = false) String keyword,
                                           @RequestParam(defaultValue = "1") int page,
                                           @RequestParam(defaultValue = "50") int size) {
        if (!enabled()) return R.fail("40901", "体检中心暂未开放自助预约，请联系前台");
        List<Object> args = new ArrayList<>();
        StringBuilder w = new StringBuilder(" WHERE IFNULL(status_flag,0)=1 ");
        String sf = "2".equals(sex) ? "2" : ("1".equals(sex) ? "1" : "");
        if (!sf.isEmpty()) {
            w.append(" AND IFNULL(sex_flag,'0') IN ('0', ?) ");
            args.add(sf);
        }
        if (keyword != null && !keyword.trim().isEmpty()) {
            w.append(" AND package_name LIKE ? ");
            args.add("%" + keyword.trim() + "%");
        }
        long total = 0;
        try {
            Long c = jdbc.queryForObject("SELECT COUNT(*) FROM pe_package" + w, Long.class, args.toArray());
            total = c == null ? 0 : c;
        } catch (Exception e) {
            log.warn("[C-APPOINT] 套餐计数失败: {}", e.getMessage());
        }
        int p = Math.max(1, page);
        int s = Math.min(Math.max(1, size), 200);
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, package_name AS name, IFNULL(sex_flag,'0') AS sexFlag, "
                        + "package_price AS price, original_price AS originalPrice, "
                        + "IFNULL(exam_category_name,'') AS category, IFNULL(exam_type_name,'') AS crowd, "
                        + "IFNULL(description,'') AS intro "
                        + "FROM pe_package" + w + " ORDER BY sort_no, id LIMIT ?, ?",
                appendArgs(args, (p - 1) * s, s));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("list", rows);
        out.put("total", total);
        out.put("page", p);
        out.put("size", s);
        return R.ok(out);
    }

    /** 可约日历：未来 N 天各时段剩余量。 */
    @GetMapping("/available")
    @Operation(summary = "C 端可约日历")
    public R<Map<String, Object>> available(@RequestParam(required = false) Integer days) {
        if (!enabled()) return R.fail("40901", "体检中心暂未开放自助预约，请联系前台");
        int n = days == null || days <= 0 ? daysParam() : days;
        n = Math.min(Math.max(1, n), 60);
        LocalDate from = LocalDate.now();
        LocalDate to = from.plusDays(n - 1L);
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT DATE_FORMAT(schedule_date,'%Y-%m-%d') AS d, time_slot AS slot, "
                        + "IFNULL(capacity,0) AS capacity, IFNULL(used_count,0) AS used, "
                        + "(IFNULL(capacity,0) - IFNULL(used_count,0)) AS remain "
                        + "FROM exam_schedule WHERE schedule_date BETWEEN ? AND ? AND IFNULL(status,1)=1 "
                        + "ORDER BY schedule_date, time_slot", from.format(D), to.format(D));
        Map<String, Map<String, Object>> byDate = new LinkedHashMap<>();
        for (Map<String, Object> r : rows) {
            String d = str(r.get("d"));
            Map<String, Object> day = byDate.computeIfAbsent(d, k -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("date", k);
                m.put("slots", new ArrayList<Map<String, Object>>());
                return m;
            });
            int remain = intOf(r.get("remain"), 0);
            Map<String, Object> slot = new LinkedHashMap<>();
            slot.put("timeSlot", str(r.get("slot")));
            slot.put("capacity", intOf(r.get("capacity"), 0));
            slot.put("used", intOf(r.get("used"), 0));
            slot.put("remain", Math.max(0, remain));
            slot.put("full", remain <= 0);
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> slots = (List<Map<String, Object>>) day.get("slots");
            slots.add(slot);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("days", new ArrayList<>(byDate.values()));
        out.put("from", from.format(D));
        out.put("to", to.format(D));
        return R.ok(out);
    }

    /** 提交预约：令牌 → 体检号；校验号源余量后占用。 */
    @PostMapping("/book")
    @Operation(summary = "C 端提交预约")
    @Transactional
    public R<Map<String, Object>> book(@RequestBody Map<String, Object> body) {
        if (!enabled()) return R.fail("40901", "体检中心暂未开放自助预约，请联系前台");
        String token = str(body.get("token"));
        String no = tokenStore.noOf(token);
        if (no == null) return R.fail("40110", "登录已超时，请重新验证身份");

        String date = str(body.get("appointDate"));
        String slot = str(body.get("timeSlot"));
        if (date.isEmpty() || slot.isEmpty()) return R.fail("40000", "请选择预约日期与时段");
        LocalDate d;
        try {
            d = LocalDate.parse(date, D);
        } catch (Exception e) {
            return R.fail("40000", "预约日期格式不正确：" + date);
        }
        if (d.isBefore(LocalDate.now())) return R.fail("40000", "预约日期不能早于今天");
        if (d.isAfter(LocalDate.now().plusDays(60))) return R.fail("40000", "最多可预约未来 60 天");

        Map<String, Object> person = personOf(no);
        if (person == null) return R.fail("40400", "未找到体检记录，请确认体检号");

        // 同一体检号同日期时段已有未取消预约 → 直接返回原单，避免重复占号
        List<Map<String, Object>> dup = jdbc.queryForList(
                "SELECT appointment_no FROM exam_appointment WHERE visit_no=? AND appoint_date=? AND time_slot=? "
                        + "AND appoint_status<>? AND IFNULL(is_deleted,0)=0 ORDER BY id DESC LIMIT 1",
                no, date, slot, ST_CANCEL);
        if (!dup.isEmpty()) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("appointmentNo", str(dup.get(0).get("appointment_no")));
            out.put("duplicated", true);
            out.put("message", "该时段已预约成功，无需重复提交");
            return R.ok(out);
        }

        // 号源校验：无该时段记录视为不可约
        List<Map<String, Object>> sch = jdbc.queryForList(
                "SELECT id, IFNULL(capacity,0) AS capacity, IFNULL(used_count,0) AS used "
                        + "FROM exam_schedule WHERE schedule_date=? AND time_slot=? AND IFNULL(status,1)=1 "
                        + "ORDER BY id LIMIT 1", date, slot);
        if (sch.isEmpty()) return R.fail("40902", "该时段未开放预约，请选择其他时段");
        long scheduleId = lng(sch.get(0).get("id"), 0L);
        int capacity = intOf(sch.get(0).get("capacity"), 0);
        int used = intOf(sch.get(0).get("used"), 0);
        if (used >= capacity) return R.fail("40903", "该时段号源已约满，请选择其他时段");

        Long packageId = longOrNull(body.get("packageId"));
        String pkgName = "";
        if (packageId != null) {
            List<Map<String, Object>> pk = jdbc.queryForList(
                    "SELECT package_name FROM pe_package WHERE id=? LIMIT 1", packageId);
            if (pk.isEmpty()) return R.fail("40400", "所选套餐不存在或已下架");
            pkgName = str(pk.get(0).get("package_name"));
        }

        String appointmentNo = nextNo();
        final String fNo = appointmentNo;
        final String fName = str(person.get("name"));
        final String fPhone = str(person.get("phone"));
        final String fIdCard = str(person.get("idCardNo"));
        final Object fGender = person.get("gender");
        final Object fBirthday = person.get("birthday");
        final Long fPkgId = packageId;
        final String fPkgName = pkgName;
        final String fVisitNo = no;
        final long fScheduleId = scheduleId;
        final String fRemark = str(body.get("remark"));
        KeyHolder kh = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement(
                    "INSERT INTO exam_appointment (institution_id, campus_id, appointment_no, name, gender, birthday, "
                            + "id_card_no, phone, package_id, schedule_id, appoint_date, time_slot, pkg_name, visit_no, "
                            + "source, appoint_status, pay_status, notice_read, remark, is_deleted, created_at, updated_at) "
                            + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,0,NOW(),NOW())",
                    Statement.RETURN_GENERATED_KEYS);
            int i = 1;
            ps.setLong(i++, 1000000000000000001L);
            ps.setLong(i++, 0L);
            ps.setString(i++, fNo);
            ps.setString(i++, fName);
            if (fGender == null) ps.setNull(i++, java.sql.Types.TINYINT); else ps.setInt(i++, intOf(fGender, 0));
            if (fBirthday == null) ps.setNull(i++, java.sql.Types.DATE);
            else ps.setDate(i++, java.sql.Date.valueOf(str(fBirthday)));
            ps.setString(i++, fIdCard);
            ps.setString(i++, fPhone);
            if (fPkgId == null) ps.setNull(i++, java.sql.Types.BIGINT); else ps.setLong(i++, fPkgId);
            ps.setLong(i++, fScheduleId);
            ps.setString(i++, date);
            ps.setString(i++, slot);
            ps.setString(i++, fPkgName);
            ps.setString(i++, fVisitNo);
            ps.setString(i++, "C");
            ps.setInt(i++, ST_BOOKED);
            ps.setInt(i++, 0);
            ps.setInt(i++, 0);
            ps.setString(i++, fRemark);
            return ps;
        }, kh);
        Number key = kh == null ? null : kh.getKey();
        jdbc.update("UPDATE exam_schedule SET used_count = IFNULL(used_count,0) + 1, updated_at = NOW() WHERE id=?",
                scheduleId);
        log.info("[C-APPOINT] 提交预约 {} 体检号 {} {} {} 套餐 {}", appointmentNo, no, date, slot, pkgName);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("appointmentNo", appointmentNo);
        out.put("id", key == null ? null : key.longValue());
        out.put("appointDate", date);
        out.put("timeSlot", slot);
        out.put("pkgName", pkgName);
        out.put("duplicated", false);
        out.put("message", "预约成功，请按时到检");
        return R.ok(out);
    }

    /** 我的预约：按令牌里的体检号查最近 20 条。 */
    @GetMapping("/mine")
    @Operation(summary = "C 端我的预约")
    public R<Map<String, Object>> mine(@RequestParam String token) {
        String no = tokenStore.noOf(token);
        if (no == null) return R.fail("40110", "登录已超时，请重新验证身份");
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT appointment_no AS appointmentNo, DATE_FORMAT(appoint_date,'%Y-%m-%d') AS appointDate, "
                        + "time_slot AS timeSlot, IFNULL(pkg_name,'') AS pkgName, appoint_status AS status, "
                        + "IFNULL(cancel_reason,'') AS cancelReason, IFNULL(remark,'') AS remark, "
                        + "DATE_FORMAT(created_at,'%Y-%m-%d %H:%i') AS createdAt, "
                        + "IFNULL(DATE_FORMAT(checkin_at,'%Y-%m-%d %H:%i'),'') AS checkinAt "
                        + "FROM exam_appointment WHERE visit_no=? AND IFNULL(is_deleted,0)=0 "
                        + "ORDER BY appoint_date DESC, id DESC LIMIT 20", no);
        List<Map<String, Object>> list = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            int st = intOf(r.get("status"), 0);
            Map<String, Object> m = new LinkedHashMap<>(r);
            m.put("statusName", statusName(st));
            m.put("cancellable", st == ST_BOOKED);
            list.add(m);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("list", list);
        out.put("total", list.size());
        out.put("enabled", enabled());
        return R.ok(out);
    }

    /** 取消预约：只能取消自己的未到检预约。 */
    @PostMapping("/cancel")
    @Operation(summary = "C 端取消预约")
    @Transactional
    public R<Map<String, Object>> cancel(@RequestBody Map<String, Object> body) {
        String no = tokenStore.noOf(str(body.get("token")));
        if (no == null) return R.fail("40110", "登录已超时，请重新验证身份");
        String appointmentNo = str(body.get("appointmentNo"));
        if (appointmentNo.isEmpty()) return R.fail("40000", "请指定要取消的预约单");
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, visit_no, IFNULL(appoint_status,0) AS st, DATE_FORMAT(appoint_date,'%Y-%m-%d') AS d, "
                        + "time_slot, IFNULL(campus_id,0) AS campusId, IFNULL(checkin_at,'') AS checkinAt "
                        + "FROM exam_appointment WHERE appointment_no=? AND IFNULL(is_deleted,0)=0 LIMIT 1", appointmentNo);
        if (rows.isEmpty()) return R.fail("40400", "预约单不存在");
        Map<String, Object> r = rows.get(0);
        if (!no.equals(str(r.get("visit_no")))) return R.fail("40300", "只能取消本人的预约");
        int st = intOf(r.get("st"), 0);
        if (st == ST_CANCEL) return R.fail("40900", "该预约已取消，无需重复操作");
        if (st != ST_BOOKED) return R.fail("40900", "该预约已到检或已变更，无法自助取消，请联系前台");
        String reason = str(body.get("reason"));
        if (reason.isEmpty()) reason = "受检者自助取消";

        jdbc.update("UPDATE exam_appointment SET appoint_status=?, cancel_reason=?, updated_at=NOW(), "
                + "remark=CONCAT(IFNULL(remark,''), IF(IFNULL(remark,'')='','',';'), ?) WHERE id=?",
                ST_CANCEL, reason, "C 端取消：" + reason, r.get("id"));
        jdbc.update("UPDATE exam_schedule SET used_count=GREATEST(IFNULL(used_count,0)-1,0), updated_at=NOW() "
                + "WHERE schedule_date=? AND time_slot=? AND IFNULL(campus_id,0)=?",
                str(r.get("d")), str(r.get("time_slot")), lng(r.get("campusId"), 0L));
        log.info("[C-APPOINT] 取消预约 {} 体检号 {} 原因 {}", appointmentNo, no, reason);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("appointmentNo", appointmentNo);
        out.put("cancelled", true);
        return R.ok(out);
    }

    // ------------------------------------------------------------------ 内部

    private boolean enabled() {
        String v = params.get(SysParamService.DEFAULT_INSTITUTION_ID, SysParamService.KEY_CEND_APPOINT_ENABLED);
        return v == null || "true".equalsIgnoreCase(v) || "1".equals(v);
    }

    private int daysParam() {
        String v = params.get(SysParamService.DEFAULT_INSTITUTION_ID, SysParamService.KEY_CEND_APPOINT_DAYS);
        try {
            int n = Integer.parseInt(str(v));
            return n <= 0 ? 14 : Math.min(n, 60);
        } catch (Exception e) {
            return 14;
        }
    }

    private Map<String, Object> personOf(String no) {
        List<Map<String, Object>> ps = jdbc.queryForList(
                "SELECT pe_no, name, phone, IFNULL(id_card_no,'') AS idCardNo, sex_flag, age, exam_date, "
                        + "IFNULL(birthday, exam_date) AS birthday, " 
                        + "CASE sex_flag WHEN '2' THEN 2 ELSE 1 END AS gender "
                        + "FROM pe_person WHERE pe_no=? AND IFNULL(is_deleted,0)=0 ORDER BY person_id DESC LIMIT 1", no);
        return ps.isEmpty() ? null : ps.get(0);
    }

    private String nextNo() {
        String day = LocalDate.now().format(D8);
        String prefix = "AP" + day;
        Long c = jdbc.queryForObject(
                "SELECT COUNT(*) FROM exam_appointment WHERE appointment_no LIKE ?", Long.class, prefix + "%");
        long seq = (c == null ? 0 : c) + 1;
        String no = prefix + String.format("%03d", seq);
        // 兜底：并发下号段可能撞号，撞了就往后找
        for (int i = 0; i < 50; i++) {
            Long exists = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM exam_appointment WHERE appointment_no=?", Long.class, no);
            if (exists == null || exists == 0) return no;
            seq++;
            no = prefix + String.format("%03d", seq);
        }
        return prefix + System.currentTimeMillis() % 100000;
    }

    private static String statusName(int st) {
        return switch (st) {
            case 1 -> "已预约";
            case 2 -> "已改约";
            case 3 -> "已到检";
            case 4 -> "已过期";
            case 9 -> "已取消";
            default -> "未知";
        };
    }

    private static Object[] appendArgs(List<Object> args, Object... more) {
        List<Object> all = new ArrayList<>(args);
        for (Object o : more) all.add(o);
        return all.toArray();
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }

    private static int intOf(Object o, int def) {
        try {
            return o == null ? def : Integer.parseInt(String.valueOf(o).trim());
        } catch (Exception e) {
            return def;
        }
    }

    private static long lng(Object o, long def) {
        try {
            return o == null ? def : Long.parseLong(String.valueOf(o).trim());
        } catch (Exception e) {
            return def;
        }
    }

    private static Long longOrNull(Object o) {
        if (o == null) return null;
        String s = String.valueOf(o).trim();
        if (s.isEmpty() || "null".equalsIgnoreCase(s)) return null;
        try {
            return Long.parseLong(s);
        } catch (Exception e) {
            return null;
        }
    }
}

