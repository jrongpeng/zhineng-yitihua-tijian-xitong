package com.hms.admin.controller.ai;

import com.hms.admin.service.ai.AiScheduleService;
import com.hms.common.core.R;
import com.hms.security.annotation.RequiresPerm;
import com.hms.security.context.LoginUser;
import com.hms.security.context.LoginUserContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * AI 能力中心（P2-5）：智能排班建议。
 *
 * <p>接口前缀 {@code /admin/v2/ai/schedule}。生成的是草稿建议，采纳后才写 {@code exam_schedule}；
 * 依据（同星期历史日均、时段曲线来源）都会落到 {@code basis} 里，方便查看「为什么给这个数」。</p>
 *
 * @author hms
 */
@RestController
@RequestMapping("/admin/v2/ai/schedule")
@Tag(name = "AI 智能排班", description = "历史接待量分布、排班建议生成与采纳")
public class AiScheduleController {

    private static final Logger log = LoggerFactory.getLogger(AiScheduleController.class);

    private final AiScheduleService schedule;

    public AiScheduleController(AiScheduleService schedule) {
        this.schedule = schedule;
    }

    @PostConstruct
    public void bootstrap() {
        try {
            schedule.initTables();
            log.info("AI 排班自检完成：ai_schedule_plan 就绪");
        } catch (Exception e) {
            log.warn("AI 排班自检失败：{}", e.getMessage());
        }
    }

    @GetMapping("/history")
    @RequiresPerm("exam:register:list")
    @Operation(summary = "历史接待量分布与时段曲线")
    public R<Map<String, Object>> history() {
        return R.ok(schedule.history());
    }

    @PostMapping("/generate")
    @RequiresPerm("exam:register:list")
    @Operation(summary = "生成排班建议（草稿）")
    public R<Map<String, Object>> generate(@RequestBody(required = false) Map<String, Object> body) {
        try {
            String from = body == null ? null : str(body.get("dateFrom"));
            String to = body == null ? null : str(body.get("dateTo"));
            Integer target = null;
            if (body != null && body.get("target") != null) {
                target = Integer.parseInt(String.valueOf(body.get("target")));
            }
            double factor = 1.10;
            if (body != null && body.get("factor") != null) {
                factor = Double.parseDouble(String.valueOf(body.get("factor")));
            }
            return R.ok(schedule.generate(from, to, target, factor, operator()));
        } catch (IllegalArgumentException e) {
            return R.fail("400", e.getMessage());
        } catch (Exception e) {
            log.error("生成排班建议失败：{}", e.getMessage(), e);
            return R.fail("500", "生成失败：" + e.getMessage());
        }
    }

    @GetMapping("/plan")
    @RequiresPerm("exam:register:list")
    @Operation(summary = "排班建议清单")
    public R<java.util.List<Map<String, Object>>> plan(@RequestParam(required = false) String dateFrom,
                                                       @RequestParam(required = false) String dateTo,
                                                       @RequestParam(required = false) Integer statusFlag) {
        return R.ok(schedule.plans(dateFrom, dateTo, statusFlag));
    }

    @PostMapping("/apply")
    @RequiresPerm("exam:register:list")
    @Operation(summary = "采纳建议（写入号源表）")
    public R<Map<String, Object>> apply(@RequestBody(required = false) Map<String, Object> body) {
        try {
            String from = body == null ? null : str(body.get("dateFrom"));
            String to = body == null ? null : str(body.get("dateTo"));
            return R.ok(schedule.apply(from, to, operator()));
        } catch (Exception e) {
            log.error("采纳排班建议失败：{}", e.getMessage(), e);
            return R.fail("500", "采纳失败：" + e.getMessage());
        }
    }

    @PostMapping("/plan/{planId}/discard")
    @RequiresPerm("exam:register:list")
    @Operation(summary = "废弃一条建议")
    public R<Map<String, Object>> discard(@PathVariable Long planId) {
        return schedule.discard(planId) ? R.ok(Map.of("statusFlag", 9)) : R.fail("404", "建议不存在");
    }

    private String operator() {
        try {
            LoginUser u = LoginUserContext.get();
            if (u != null && u.getUsername() != null) {
                return u.getUsername();
            }
        } catch (Exception ignore) {
            // 无上下文时用系统名兜底
        }
        return "system";
    }

    private String str(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }
}
