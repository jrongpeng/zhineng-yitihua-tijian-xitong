package com.hms.admin.controller;

import com.hms.common.core.R;
import com.hms.service.v2.SysParamService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * C 端满意度评价入口（扫码 / 短信链接）。
 *
 * <p>管理端「满意度与投诉」发起评价后会生成 {@code FB-yyyyMMdd-000n} 并给出
 * {@code /c-feedback.html?no=FB...} 链接；此前该页面并不存在，扫码只会 404。
 * 这里补上匿名入口：凭单号读摘要（姓名脱敏、科室、是否已评、是否过期），
 * 提交时复用管理端同一套口径（含「低分自动转投诉」），避免两处逻辑各写一遍。</p>
 */
@RestController
@RequestMapping("/c/feedback")
@Tag(name = "C 端满意度评价", description = "扫码评价：读评价单、提交评分")
public class CFeedbackController {

    private final JdbcTemplate jdbc;
    private final FeedbackController feedback;
    private final SysParamService params;

    public CFeedbackController(JdbcTemplate jdbc, FeedbackController feedback, SysParamService params) {
        this.jdbc = jdbc;
        this.feedback = feedback;
        this.params = params;
    }

    /** 评价单摘要：姓名脱敏，只给评价需要的字段。 */
    @GetMapping("/ticket")
    @Operation(summary = "C 端读取评价单")
    public R<Map<String, Object>> ticket(@RequestParam String no) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT feedback_no, IFNULL(visit_no,'') AS visitNo, IFNULL(person_name,'') AS personName, "
                        + "IFNULL(dept_name,'') AS deptName, status, IFNULL(score,0) AS score, "
                        + "IFNULL(DATE_FORMAT(expire_at,'%Y-%m-%d %H:%i'),'') AS expireAt, "
                        + "DATE_FORMAT(expire_at,'%Y-%m-%d %H:%i') <= DATE_FORMAT(NOW(),'%Y-%m-%d %H:%i') AS expired "
                        + "FROM pe_feedback_score WHERE feedback_no=? LIMIT 1", no);
        if (rows.isEmpty()) return R.fail("40400", "评价单不存在，请核对二维码是否有效");
        Map<String, Object> r = rows.get(0);
        int st = intOf(r.get("status"));
        boolean expired = Boolean.TRUE.equals(toBool(r.get("expired")));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("feedbackNo", str(r.get("feedback_no")));
        out.put("nameMasked", maskName(str(r.get("personName"))));
        out.put("deptName", str(r.get("deptName")));
        out.put("submitted", st == 2);
        out.put("expired", expired);
        out.put("score", intOf(r.get("score")));
        out.put("expireAt", str(r.get("expireAt")));
        out.put("centerName", nz(params.get(SysParamService.DEFAULT_INSTITUTION_ID, SysParamService.KEY_CENTER_NAME)));
        out.put("lowThreshold", lowThreshold());
        return R.ok(out);
    }

    /** 提交评分：转调管理端同一实现（评分校验、标签、低分转投诉都在那里）。 */
    @PostMapping("/submit")
    @Operation(summary = "C 端提交评分")
    public R<Map<String, Object>> submit(@RequestBody Map<String, Object> body) {
        String no = str(body.get("feedbackNo"));
        if (no.isEmpty()) return R.fail("40000", "缺少评价单号");
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT status, expire_at FROM pe_feedback_score WHERE feedback_no=? LIMIT 1", no);
        if (rows.isEmpty()) return R.fail("40400", "评价单不存在，请核对二维码是否有效");
        int st = intOf(rows.get(0).get("status"));
        if (st == 2) return R.fail("40000", "这份评价已经提交过了，谢谢您");
        Object exp = rows.get(0).get("expire_at");
        if (exp instanceof java.sql.Timestamp ts && ts.toLocalDateTime().isBefore(java.time.LocalDateTime.now())) {
            return R.fail("40000", "评价链接已过期，如仍需反馈请联系体检中心前台");
        }
        return feedback.submitScore(body);
    }

    private int lowThreshold() {
        try {
            String v = params.get(SysParamService.DEFAULT_INSTITUTION_ID, SysParamService.KEY_FEEDBACK_LOW_THRESHOLD);
            return v == null || v.isEmpty() ? 2 : Integer.parseInt(v.trim());
        } catch (Exception e) {
            return 2;
        }
    }

    private static String maskName(String name) {
        if (name == null || name.isEmpty()) return "受检者";
        if (name.length() == 1) return name + "*";
        StringBuilder sb = new StringBuilder().append(name.charAt(0));
        for (int i = 1; i < name.length(); i++) sb.append('*');
        return sb.toString();
    }

    private static Boolean toBool(Object o) {
        if (o == null) return Boolean.FALSE;
        String s = String.valueOf(o).trim();
        return "1".equals(s) || "true".equalsIgnoreCase(s);
    }

    private static int intOf(Object o) {
        try {
            return o == null ? 0 : Integer.parseInt(String.valueOf(o).trim());
        } catch (Exception e) {
            return 0;
        }
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }

    private static String nz(String s) {
        return s == null || s.isEmpty() ? "" : s;
    }
}
