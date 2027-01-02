package com.hms.admin.controller;

import com.hms.common.core.R;
import com.hms.service.v2.SysParamService;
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
 * C 端（受检者自助）报告解读：提交问题 → 医生答复 → 受检者查看。
 *
 * <p>与「危急值」「阳性随访」不同，解读不是医疗处置，而是把「报告看不懂」这类诉求
 * 变成一个可见的工单：受检者提交后在 C 端能看到进度，医生在管理端「报告解读」页面
 * 答复，答复内容直接回显给受检者，全程留痕（{@code pe_c_interpret}）。</p>
 *
 * <p>口径：</p>
 * <ul>
 *   <li>必须持有 {@code /c/report/auth} 令牌，体检号取自令牌，不接受请求体里的体检号；</li>
 *   <li>报告未出的受检者也可提问（例如「什么时候出报告」），但答复口径由医生把握；</li>
 *   <li>同一体检号 24 小时内最多 3 条待答复问题，防止刷单；</li>
 *   <li>开关参数 {@code c.interpret.enabled} 关闭时直接拦截。</li>
 * </ul>
 */
@RestController
@RequestMapping("/c/interpret")
@Tag(name = "C 端报告解读", description = "受检者自助：提交解读问题、查看答复")
public class CInterpretController {

    private static final Logger log = LoggerFactory.getLogger(CInterpretController.class);
    private static final int MAX_PENDING_PER_DAY = 3;

    private final JdbcTemplate jdbc;
    private final com.hms.admin.service.cend.CReportTokenStore tokenStore;
    private final SysParamService params;

    public CInterpretController(JdbcTemplate jdbc,
                                com.hms.admin.service.cend.CReportTokenStore tokenStore,
                                SysParamService params) {
        this.jdbc = jdbc;
        this.tokenStore = tokenStore;
        this.params = params;
    }

    /** 提交解读申请。 */
    @PostMapping("/apply")
    @Operation(summary = "C 端提交报告解读")
    public R<Map<String, Object>> apply(@RequestBody Map<String, Object> body) {
        if (!enabled()) return R.fail("40901", "报告解读服务暂未开放，请致电体检中心前台");
        String no = tokenStore.noOf(str(body.get("token")));
        if (no == null) return R.fail("40110", "登录已超时，请重新验证身份");
        String question = str(body.get("question"));
        if (question.length() < 5) return R.fail("40000", "请把想咨询的问题描述清楚（至少 5 个字）");
        if (question.length() > 1000) return R.fail("40000", "问题太长，请精简到 1000 字以内");

        Long pending = jdbc.queryForObject(
                "SELECT COUNT(*) FROM pe_c_interpret WHERE no=? AND status=0 AND ask_time >= DATE_SUB(NOW(), INTERVAL 1 DAY)",
                Long.class, no);
        if (pending != null && pending >= MAX_PENDING_PER_DAY) {
            return R.fail("42900", "今天提交的解读问题较多，请等待医生答复后再提问");
        }

        Map<String, Object> person = personOf(no);
        String name = person == null ? "" : str(person.get("name"));
        String phone = person == null ? "" : str(person.get("phone"));
        String reportNo = str(body.get("reportNo"));
        if (reportNo.isEmpty() && person != null) reportNo = latestReportNo(no);
        String channel = str(body.get("channel"));
        if (channel.isEmpty()) channel = "H5";

        jdbc.update("INSERT INTO pe_c_interpret (institution_id, no, report_no, name, phone, question, status, "
                        + "channel, ask_time, create_time, update_time) VALUES (?,?,?,?,?,?,0,?,NOW(),NOW(),NOW())",
                1000000000000000001L, no, reportNo, name, phone, question, channel);
        Long id = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
        log.info("[C-INTERPRET] 新解读申请 id={} 体检号 {} 渠道 {}", id, no, channel);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", id);
        out.put("message", "已提交，医生一般 1 个工作日内答复");
        return R.ok(out);
    }

    /** 我的解读：申请与答复。 */
    @GetMapping("/mine")
    @Operation(summary = "C 端我的报告解读")
    public R<Map<String, Object>> mine(@RequestParam String token) {
        String no = tokenStore.noOf(token);
        if (no == null) return R.fail("40110", "登录已超时，请重新验证身份");
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, IFNULL(report_no,'') AS reportNo, question, IFNULL(answer,'') AS answer, status, "
                        + "DATE_FORMAT(ask_time,'%Y-%m-%d %H:%i') AS askTime, "
                        + "IFNULL(DATE_FORMAT(reply_time,'%Y-%m-%d %H:%i'),'') AS replyTime, "
                        + "IFNULL(reply_by,'') AS replyBy FROM pe_c_interpret WHERE no=? ORDER BY id DESC LIMIT 20", no);
        List<Map<String, Object>> list = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            Map<String, Object> m = new LinkedHashMap<>(r);
            int st = intOfLenient(r.get("status"));
            m.put("statusName", st == 1 ? "已答复" : (st == 2 ? "已关闭" : "待答复"));
            list.add(m);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("list", list);
        out.put("total", list.size());
        out.put("enabled", enabled());
        return R.ok(out);
    }

    // ---------------------------------------------------------------- 内部

    private boolean enabled() {
        String v = params.get(SysParamService.DEFAULT_INSTITUTION_ID, SysParamService.KEY_CEND_INTERPRET_ENABLED);
        return v == null || "true".equalsIgnoreCase(v) || "1".equals(v);
    }

    private Map<String, Object> personOf(String no) {
        List<Map<String, Object>> ps = jdbc.queryForList(
                "SELECT pe_no, name, phone FROM pe_person WHERE pe_no=? AND IFNULL(is_deleted,0)=0 "
                        + "ORDER BY person_id DESC LIMIT 1", no);
        return ps.isEmpty() ? null : ps.get(0);
    }

    private String latestReportNo(String no) {
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT IFNULL(report_no,'') AS reportNo FROM pe_report_dispatch WHERE pe_no=? "
                            + "AND IFNULL(report_no,'')<>'' ORDER BY id DESC LIMIT 1", no);
            return rows.isEmpty() ? "" : str(rows.get(0).get("reportNo"));
        } catch (Exception e) {
            return "";
        }
    }

    private static int intOfLenient(Object o) {
        try {
            return o == null ? 0 : Integer.parseInt(String.valueOf(o).trim());
        } catch (Exception e) {
            return 0;
        }
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }
}
