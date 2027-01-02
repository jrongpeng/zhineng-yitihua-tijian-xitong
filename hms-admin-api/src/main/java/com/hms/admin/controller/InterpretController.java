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
 * 报告解读（管理端）：C 端受检者提交的解读问题在这里排队 → 医生答复 → 受检者在 C 端可见。
 *
 * <p>这是 N8「C 端闭环」的最后一环：预约、报告都能在 C 端自助完成，唯独「报告看不懂」
 * 只能打电话。这里把它做成工单：待答复 / 已答复 / 已关闭三个状态，
 * 答复即刻回显给受检者（{@code pe_c_interpret.answer}），全程留答复人与时间。</p>
 */
@RestController
@RequestMapping("/admin/v2/interpret")
@Tag(name = "报告解读", description = "C 端解读问题排队、医生答复与关闭")
public class InterpretController {

    private static final Logger log = LoggerFactory.getLogger(InterpretController.class);

    private final JdbcTemplate jdbc;
    private final com.hms.service.v2.SysParamService params;

    public InterpretController(JdbcTemplate jdbc, com.hms.service.v2.SysParamService params) {
        this.jdbc = jdbc;
        this.params = params;
    }

    @GetMapping("/summary")
    @Operation(summary = "解读概览")
    public R<Map<String, Object>> summary() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", count("SELECT COUNT(*) FROM pe_c_interpret"));
        out.put("pending", count("SELECT COUNT(*) FROM pe_c_interpret WHERE status=0"));
        out.put("replied", count("SELECT COUNT(*) FROM pe_c_interpret WHERE status=1"));
        out.put("closed", count("SELECT COUNT(*) FROM pe_c_interpret WHERE status=2"));
        out.put("todayAsk", count("SELECT COUNT(*) FROM pe_c_interpret WHERE DATE(ask_time)=CURDATE()"));
        out.put("todayReply", count("SELECT COUNT(*) FROM pe_c_interpret WHERE DATE(reply_time)=CURDATE()"));
        out.put("avgMinutes", avgReplyMinutes());
        out.put("enabled", params.getBool(com.hms.service.v2.SysParamService.DEFAULT_INSTITUTION_ID,
                com.hms.service.v2.SysParamService.KEY_CEND_INTERPRET_ENABLED));
        return R.ok(out);
    }

    @GetMapping("/list")
    @Operation(summary = "解读列表")
    public R<Map<String, Object>> list(@RequestParam(required = false) Integer status,
                                       @RequestParam(required = false) String keyword,
                                       @RequestParam(defaultValue = "1") int page,
                                       @RequestParam(defaultValue = "20") int size) {
        StringBuilder w = new StringBuilder(" WHERE 1=1 ");
        List<Object> args = new ArrayList<>();
        if (status != null && status >= 0) {
            w.append(" AND status=? ");
            args.add(status);
        }
        if (keyword != null && !keyword.trim().isEmpty()) {
            w.append(" AND (no LIKE ? OR name LIKE ? OR question LIKE ? OR IFNULL(phone,'') LIKE ? OR IFNULL(report_no,'') LIKE ?) ");
            String like = "%" + keyword.trim() + "%";
            args.add(like);
            args.add(like);
            args.add(like);
            args.add(like);
            args.add(like);
        }
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM pe_c_interpret" + w, Long.class, args.toArray());
        int p = Math.max(1, page);
        int s = Math.min(Math.max(1, size), 200);
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add((p - 1) * s);
        pageArgs.add(s);
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, no AS visitNo, IFNULL(report_no,'') AS reportNo, IFNULL(name,'') AS name, "
                        + "IFNULL(phone,'') AS phone, question, IFNULL(answer,'') AS answer, status, "
                        + "DATE_FORMAT(ask_time,'%Y-%m-%d %H:%i') AS askTime, "
                        + "IFNULL(DATE_FORMAT(reply_time,'%Y-%m-%d %H:%i'),'') AS replyTime, "
                        + "IFNULL(reply_by,'') AS replyBy, IFNULL(channel,'H5') AS channel, "
                        + "IFNULL(remark,'') AS remark "
                        + "FROM pe_c_interpret" + w + " ORDER BY status ASC, id DESC LIMIT ?, ?", pageArgs.toArray());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("list", rows);
        out.put("total", total == null ? 0 : total);
        out.put("page", p);
        out.put("size", s);
        return R.ok(out);
    }

    @GetMapping("/detail")
    @Operation(summary = "解读详情")
    public R<Map<String, Object>> detail(@RequestParam Long id) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, no AS visitNo, IFNULL(report_no,'') AS reportNo, IFNULL(name,'') AS name, "
                        + "IFNULL(phone,'') AS phone, question, IFNULL(answer,'') AS answer, status, "
                        + "DATE_FORMAT(ask_time,'%Y-%m-%d %H:%i') AS askTime, "
                        + "IFNULL(DATE_FORMAT(reply_time,'%Y-%m-%d %H:%i'),'') AS replyTime, "
                        + "IFNULL(reply_by,'') AS replyBy, IFNULL(channel,'H5') AS channel, "
                        + "IFNULL(remark,'') AS remark "
                        + "FROM pe_c_interpret WHERE id=?", id);
        if (rows.isEmpty()) return R.fail("40400", "解读记录不存在");
        return R.ok(rows.get(0));
    }

    /** 答复：写答复人与时间，状态转「已答复」。 */
    @PostMapping("/reply")
    @Operation(summary = "答复解读")
    public R<Map<String, Object>> reply(@RequestBody Map<String, Object> body) {
        Long id = lng(body.get("id"));
        if (id == null || id <= 0) return R.fail("40000", "缺少解读记录 id");
        String answer = str(body.get("answer"));
        if (answer.length() < 2) return R.fail("40000", "请填写答复内容");
        if (answer.length() > 2000) return R.fail("40000", "答复内容请精简到 2000 字以内");
        String by = str(body.get("replyBy"));
        if (by.isEmpty()) by = "总检医师";

        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT status FROM pe_c_interpret WHERE id=?", id);
        if (rows.isEmpty()) return R.fail("40400", "解读记录不存在");
        int st = intOf(rows.get(0).get("status"));
        if (st == 2) return R.fail("40900", "该解读已关闭，不能答复");

        jdbc.update("UPDATE pe_c_interpret SET answer=?, status=1, reply_by=?, reply_time=NOW(), update_time=NOW() "
                + "WHERE id=?", answer, by, id);
        log.info("[INTERPRET] 答复解读 id={} by={}", id, by);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", id);
        out.put("status", 1);
        out.put("message", "已答复，受检者在 C 端即可看到");
        return R.ok(out);
    }

    /** 关闭：无需答复或不适合在线答复时关闭，受检者看到「已关闭」。 */
    @PostMapping("/close")
    @Operation(summary = "关闭解读")
    public R<Map<String, Object>> close(@RequestBody Map<String, Object> body) {
        Long id = lng(body.get("id"));
        if (id == null || id <= 0) return R.fail("40000", "缺少解读记录 id");
        String remark = str(body.get("remark"));
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT status FROM pe_c_interpret WHERE id=?", id);
        if (rows.isEmpty()) return R.fail("40400", "解读记录不存在");
        if (intOf(rows.get(0).get("status")) == 2) return R.fail("40900", "该解读已关闭");
        jdbc.update("UPDATE pe_c_interpret SET status=2, remark=?, update_time=NOW() WHERE id=?", remark, id);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", id);
        out.put("status", 2);
        return R.ok(out);
    }

    // ---------------------------------------------------------------- 内部

    private Long count(String sql) {
        try {
            Long c = jdbc.queryForObject(sql, Long.class);
            return c == null ? 0L : c;
        } catch (Exception e) {
            log.warn("[INTERPRET] 统计失败 {}: {}", sql, e.getMessage());
            return 0L;
        }
    }

    private Long avgReplyMinutes() {
        try {
            Long m = jdbc.queryForObject(
                    "SELECT ROUND(AVG(TIMESTAMPDIFF(MINUTE, ask_time, reply_time))) FROM pe_c_interpret "
                            + "WHERE reply_time IS NOT NULL", Long.class);
            return m == null ? 0L : m;
        } catch (Exception e) {
            return 0L;
        }
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }

    private static int intOf(Object o) {
        try {
            return o == null ? 0 : Integer.parseInt(String.valueOf(o).trim());
        } catch (Exception e) {
            return 0;
        }
    }

    private static Long lng(Object o) {
        if (o == null) return null;
        String s = String.valueOf(o).trim();
        if (s.isEmpty()) return null;
        try {
            return Long.parseLong(s);
        } catch (Exception e) {
            return null;
        }
    }
}
