package com.hms.admin.controller;

import com.hms.common.core.R;
import com.hms.service.job.BaseJobHandler;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * P2-2 定时任务中心：把「预约提醒 / 报告 TAT 超时 / 危急值超时升级 / 试剂临期 / 合同到期」
 * 从「人工盯或前端轮询」改成「到点自动跑」。
 *
 * <p>刻意不依赖 XXL-JOB 调度中心：客户现场常常只有一个 jar，装调度中心是额外负担。
 * 这里用 Spring 的 {@link Scheduled} 直接跑（容器已有 {@code @EnableScheduling}），
 * 只管「按时执行 + 结果留痕 + 可手动补跑」。任务开关与运行日志复用已有的
 * {@code sys_job_switch} / {@code sys_job_log}（{@link BaseJobHandler}）。</p>
 *
 * <p>每个任务都必须是真业务 SQL，不允许写死返回 0；条数就是本次真正被处理的记录数。</p>
 */
@RestController
@RequestMapping("/admin/v2/job")
@Tag(name = "定时任务", description = "预约提醒 / 报告TAT / 危急值升级 / 试剂临期 / 合同到期")
public class JobCenterController {

    private static final Logger log = LoggerFactory.getLogger(JobCenterController.class);
    private static final DateTimeFormatter MINUTE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private static final String CODE_APPT = "appt_remind";
    private static final String CODE_TAT = "report_tat";
    private static final String CODE_CRITICAL = "critical_escalate";
    private static final String CODE_REAGENT = "reagent_expiry";
    private static final String CODE_CONTRACT = "contract_expiry";
    private static final String CODE_BACKUP = "db_backup";

    /** 任务定义：code / name / cron / desc */
    private static final List<Map<String, Object>> DEFS = new ArrayList<>();

    static {
        DEFS.add(def(CODE_APPT, "预约提醒", "每日 08:00", "把次日预约且未提醒的记录标记为已提醒（站内）",
                "exam_appointment 中 appoint_date=明天、appoint_status=1、notice_read=0"));
        DEFS.add(def(CODE_TAT, "报告 TAT 超时", "每小时整点", "统计「已生成待发放」超过 48 小时仍未发放的报告",
                "pe_report_dispatch 中 report_status='1' 且 create_time < NOW()-48h"));
        DEFS.add(def(CODE_CRITICAL, "危急值超时升级", "每 5 分钟", "未闭环且已过截止时间的危急值自动升级到科主任并留痕",
                "pe_critical_value 中 escalated=0、status∈(WAIT_NOTIFY,NOTIFIED) 且 deadline_at < NOW()"));
        DEFS.add(def(CODE_REAGENT, "试剂临期刷新", "每日 07:30", "按有效期刷新批号状态（过期 / 30 天内临期 / 在库）",
                "pe_reagent_batch.expire_date 与当天比较"));
        DEFS.add(def(CODE_CONTRACT, "合同到期预警", "每月 1 日 09:00", "统计 30 天内到期且仍生效的体检合同",
                "grp_contract 中 status=1 且 end_date 在 [今天, 今天+30天]"));
        DEFS.add(def(CODE_BACKUP, "数据库自动备份", "每日 23:30", "mysqldump 全库导出到备份目录，并清理超期备份文件",
                "backup.dir 目录；保留天数取参数 backup.keep.days"));
    }

    private final JdbcTemplate jdbc;
    private final BaseJobHandler base;
    private final BackupController backup;

    public JobCenterController(JdbcTemplate jdbc, BaseJobHandler base, BackupController backup) {
        this.jdbc = jdbc;
        this.base = base;
        this.backup = backup;
    }

    // ==================== 定时入口 ====================

    /** 每日 08:00 预约提醒。 */
    @Scheduled(cron = "0 0 8 * * ?")
    public void apptRemindJob() {
        if (!base.isEnabled(CODE_APPT)) return;
        run(CODE_APPT, 1);
    }

    /** 每小时整点扫报告 TAT。 */
    @Scheduled(cron = "0 0 * * * ?")
    public void reportTatJob() {
        if (!base.isEnabled(CODE_TAT)) return;
        run(CODE_TAT, 1);
    }

    /** 每 5 分钟扫危急值超时。 */
    @Scheduled(cron = "0 */5 * * * ?")
    public void criticalEscalateJob() {
        if (!base.isEnabled(CODE_CRITICAL)) return;
        run(CODE_CRITICAL, 1);
    }

    /** 每日 07:30 刷新试剂临期状态。 */
    @Scheduled(cron = "0 30 7 * * ?")
    public void reagentExpiryJob() {
        if (!base.isEnabled(CODE_REAGENT)) return;
        run(CODE_REAGENT, 1);
    }

    /** 每月 1 日 09:00 合同到期预警。 */
    @Scheduled(cron = "0 0 9 1 * ?")
    public void contractExpiryJob() {
        if (!base.isEnabled(CODE_CONTRACT)) return;
        run(CODE_CONTRACT, 1);
    }

    /** 每日 23:30 全库备份（含超期清理）。 */
    @Scheduled(cron = "0 30 23 * * ?")
    public void dbBackupJob() {
        if (!base.isEnabled(CODE_BACKUP)) return;
        run(CODE_BACKUP, 1);
    }

    // ==================== 对外接口 ====================

    @GetMapping("/list")
    @Operation(summary = "任务定义 + 开关 + 最近一次运行")
    public R<List<Map<String, Object>>> list() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> d : DEFS) {
            String code = String.valueOf(d.get("code"));
            Map<String, Object> m = new LinkedHashMap<>(d);
            m.put("enabled", base.isEnabled(code) ? 1 : 0);
            Map<String, Object> last = null;
            try {
                List<Map<String, Object>> rows = jdbc.queryForList(
                        "SELECT start_time, end_time, total_count, success_count, fail_count, error_summary "
                                + "FROM sys_job_log WHERE job_name = ? ORDER BY id DESC LIMIT 1", code);
                if (!rows.isEmpty()) last = rows.get(0);
            } catch (Exception ignore) {
                // 首次部署日志表可能尚未建，忽略
            }
            if (last != null) {
                m.put("lastRunAt", fmt(last.get("start_time")));
                m.put("lastTotal", last.get("total_count"));
                m.put("lastSuccess", last.get("success_count"));
                m.put("lastFail", last.get("fail_count"));
                m.put("lastError", last.get("error_summary"));
            } else {
                m.put("lastRunAt", "");
                m.put("lastTotal", 0);
                m.put("lastSuccess", 0);
                m.put("lastFail", 0);
                m.put("lastError", null);
            }
            out.add(m);
        }
        return R.ok(out);
    }

    @GetMapping("/log")
    @Operation(summary = "运行日志分页")
    public R<Map<String, Object>> log(@RequestParam(required = false) String code,
                                      @RequestParam(defaultValue = "1") Integer page,
                                      @RequestParam(defaultValue = "20") Integer size) {
        StringBuilder w = new StringBuilder(" WHERE 1=1");
        List<Object> args = new ArrayList<>();
        if (code != null && !code.isEmpty()) { w.append(" AND job_name = ?"); args.add(code); }
        int p = page == null || page < 1 ? 1 : page;
        int s = size == null || size < 1 ? 20 : Math.min(size, 200);
        long total = jdbc.queryForObject("SELECT COUNT(*) FROM sys_job_log" + w, Long.class, args.toArray());
        List<Object> la = new ArrayList<>(args);
        la.add(s);
        la.add((p - 1) * s);
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, job_name, start_time, end_time, total_count, success_count, fail_count, error_summary, "
                        + "CAST(IFNULL(TIMESTAMPDIFF(MICROSECOND, start_time, end_time) / 1000, 0) AS SIGNED) AS duration_ms "
                        + "FROM sys_job_log" + w + " ORDER BY id DESC LIMIT ? OFFSET ?", la.toArray());
        List<Map<String, Object>> list = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r.get("id"));
            m.put("jobCode", r.get("job_name"));
            m.put("jobName", nameOf(String.valueOf(r.get("job_name"))));
            m.put("startTime", fmt(r.get("start_time")));
            m.put("endTime", fmt(r.get("end_time")));
            m.put("total", r.get("total_count"));
            m.put("success", r.get("success_count"));
            m.put("fail", r.get("fail_count"));
            m.put("error", r.get("error_summary"));
            Object d = r.get("duration_ms");
            m.put("durationMs", d == null ? 0 : new java.math.BigDecimal(String.valueOf(d)).longValue());
            list.add(m);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("list", list);
        out.put("total", total);
        out.put("page", p);
        out.put("size", s);
        return R.ok(out);
    }

    @PostMapping("/run")
    @Operation(summary = "立即执行一次（补跑）")
    public R<Map<String, Object>> runNow(@RequestBody Map<String, Object> body) {
        String code = str(body.get("code"));
        boolean force = body.get("force") != null && Boolean.parseBoolean(String.valueOf(body.get("force")));
        if (!known(code)) return R.fail("40000", "未知任务：" + code);
        if (!force && !base.isEnabled(code)) return R.fail("40000", "任务已停用，请先启用或选择强制运行");
        return R.ok(run(code, 2));
    }

    @PostMapping("/toggle")
    @Operation(summary = "启用/停用任务")
    public R<Map<String, Object>> toggle(@RequestBody Map<String, Object> body) {
        String code = str(body.get("code"));
        if (!known(code)) return R.fail("40000", "未知任务：" + code);
        int enabled = body.get("enabled") == null || Boolean.parseBoolean(String.valueOf(body.get("enabled"))) ? 1 : 0;
        try {
            Integer c = jdbc.queryForObject("SELECT COUNT(*) FROM sys_job_switch WHERE job_name = ?", Integer.class, code);
            if (c != null && c > 0) {
                jdbc.update("UPDATE sys_job_switch SET enabled = ? WHERE job_name = ?", enabled, code);
            } else {
                jdbc.update("INSERT INTO sys_job_switch (job_name, enabled, remark) VALUES (?, ?, '任务中心')", code, enabled);
            }
        } catch (Exception e) {
            return R.fail("50000", "保存失败：" + e.getMessage());
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("code", code);
        out.put("enabled", enabled);
        return R.ok(out);
    }

    // ==================== 执行内核 ====================

    /**
     * 跑一个任务：计时、执行、留痕。异常不抛出，写进日志的 error_summary。
     *
     * @param code    任务编码
     * @param runType 1 自动 / 2 手动
     */
    private Map<String, Object> run(String code, int runType) {
        LocalDateTime start = LocalDateTime.now();
        int total = 0, success = 0, fail = 0;
        String error = null;
        try {
            switch (code) {
                case CODE_APPT: total = success = apptRemind(); break;
                case CODE_TAT: total = success = reportTat(); break;
                case CODE_CRITICAL: {
                    int[] r = criticalEscalate();
                    total = r[0]; success = r[1]; fail = r[2];
                    break;
                }
                case CODE_REAGENT: total = success = reagentExpiry(); break;
                case CODE_CONTRACT: total = success = contractExpiry(); break;
                case CODE_BACKUP: {
                    R<Map<String, Object>> r = backup.run(new java.util.HashMap<>(Map.of("backupType", "AUTO")));
                    boolean ok = r != null && "0".equals(r.getCode());
                    total = 1;
                    success = ok ? 1 : 0;
                    fail = ok ? 0 : 1;
                    if (!ok) error = r == null ? "备份未返回结果" : r.getMessage();
                    break;
                }
                default: throw new IllegalArgumentException("未知任务：" + code);
            }
        } catch (Exception e) {
            fail = Math.max(fail, 1);
            error = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            log.error("[JOB] {} 执行失败: {}", code, error);
        }
        base.logResult(code, start, total, success, fail, error);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("code", code);
        out.put("runType", runType);
        out.put("total", total);
        out.put("success", success);
        out.put("fail", fail);
        out.put("error", error);
        out.put("costMs", java.time.Duration.between(start, LocalDateTime.now()).toMillis());
        return out;
    }

    /** 次日预约未提醒 → 标记已提醒，返回条数。 */
    private int apptRemind() {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM exam_appointment WHERE is_deleted = 0 "
                + "AND appoint_status = 1 AND notice_read = 0 "
                + "AND appoint_date = DATE_ADD(CURDATE(), INTERVAL 1 DAY)", Integer.class);
        int c = n == null ? 0 : n;
        if (c > 0) {
            jdbc.update("UPDATE exam_appointment SET notice_read = 1, updated_at = NOW() WHERE is_deleted = 0 "
                    + "AND appoint_status = 1 AND notice_read = 0 "
                    + "AND appoint_date = DATE_ADD(CURDATE(), INTERVAL 1 DAY)");
        }
        return c;
    }

    /** 已生成待发放、超 48 小时未发放的报告数。 */
    private int reportTat() {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM pe_report_dispatch WHERE report_status = '1' "
                + "AND create_time < DATE_SUB(NOW(), INTERVAL 48 HOUR) AND void_time IS NULL", Integer.class);
        return n == null ? 0 : n;
    }

    /** 危急值未闭环且过截止时间 → 升级 + 留痕，返回 [总数, 成功, 失败]。 */
    private int[] criticalEscalate() {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, critical_no, deadline_at, TIMESTAMPDIFF(MINUTE, deadline_at, NOW()) AS over_min "
                        + "FROM pe_critical_value WHERE is_deleted = 0 AND escalated = 0 "
                        + "AND status IN ('WAIT_NOTIFY','NOTIFIED') AND deadline_at < NOW() ORDER BY id");
        int ok = 0, bad = 0;
        for (Map<String, Object> r : rows) {
            Long id = r.get("id") == null ? null : Long.parseLong(String.valueOf(r.get("id")));
            if (id == null) { bad++; continue; }
            try {
                long over = r.get("over_min") == null ? 0 : Long.parseLong(String.valueOf(r.get("over_min")));
                jdbc.update("UPDATE pe_critical_value SET escalated = 1, escalate_at = NOW(), escalate_to = ? WHERE id = ?",
                        "科主任/总检", id);
                jdbc.update("INSERT INTO pe_critical_action (critical_id, action_type, action_at, operator, content) "
                                + "VALUES (?, 'ESCALATE', NOW(), 'system', ?)",
                        id, "超时 " + over + " 分钟未签收，自动升级至 科主任/总检（" + str(r.get("critical_no")) + "）");
                ok++;
            } catch (Exception e) {
                bad++;
                log.warn("[JOB] 危急值 {} 升级失败: {}", id, e.getMessage());
            }
        }
        return new int[]{rows.size(), ok, bad};
    }

    /** 按有效期刷新批号状态，返回被刷新的批号数。 */
    private int reagentExpiry() {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT batch_id, expire_date, status, qty FROM pe_reagent_batch WHERE qty > 0");
        int n = 0;
        for (Map<String, Object> r : rows) {
            Object exp = r.get("expire_date");
            if (exp == null) continue;
            java.time.LocalDate d = ((java.sql.Date) exp).toLocalDate();
            java.time.LocalDate today = java.time.LocalDate.now();
            int want = d.isBefore(today) ? 3 : (d.isBefore(today.plusDays(31)) ? 2 : 1);
            int cur = r.get("status") == null ? 1 : Integer.parseInt(String.valueOf(r.get("status")));
            if (want == cur) continue;
            jdbc.update("UPDATE pe_reagent_batch SET status = ? WHERE batch_id = ?", want, r.get("batch_id"));
            n++;
        }
        return n;
    }

    /** 30 天内到期且仍生效的合同数。 */
    private int contractExpiry() {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM grp_contract WHERE is_deleted = 0 AND status = 1 "
                + "AND end_date BETWEEN CURDATE() AND DATE_ADD(CURDATE(), INTERVAL 30 DAY)", Integer.class);
        return n == null ? 0 : n;
    }

    // ==================== 小工具 ====================

    private static Map<String, Object> def(String code, String name, String cron, String desc, String rule) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("code", code);
        m.put("name", name);
        m.put("cronText", cron);
        m.put("desc", desc);
        m.put("rule", rule);
        return m;
    }

    private static boolean known(String code) {
        if (code == null || code.isEmpty()) return false;
        return DEFS.stream().anyMatch(d -> code.equals(d.get("code")));
    }

    private static String nameOf(String code) {
        return DEFS.stream().filter(d -> code.equals(d.get("code")))
                .map(d -> String.valueOf(d.get("name"))).findFirst().orElse(code);
    }

    private static String fmt(Object o) {
        if (o == null) return "";
        if (o instanceof java.sql.Timestamp ts) return ts.toLocalDateTime().format(MINUTE);
        if (o instanceof LocalDateTime t) return t.format(MINUTE);
        return String.valueOf(o);
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }
}
