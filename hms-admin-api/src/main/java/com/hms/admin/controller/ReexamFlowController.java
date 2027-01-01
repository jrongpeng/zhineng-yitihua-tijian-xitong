package com.hms.admin.controller;

import com.hms.admin.service.ReexamFlowService;
import com.hms.common.core.BizCode;
import com.hms.common.core.R;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * 复检流程接口：申请单（带异常指征）→ 签章 → 通知留痕 → 预约 → 到检核验/项目放行
 * → 结果回写 → 补充结论（报告升版）→ 交付，另带逾期扫描与质控统计。
 *
 * <p>与 {@link ReexamController} 的分工：那边管「轮次与对照」（体检号不变、round_no+1、
 * 原值快照、复查报告），这边管「谁在什么时候因为什么开了哪几项复检、有没有告知到人」。</p>
 *
 * <p>启动时幂等执行 classpath:reexam-flow-upgrade.sql。</p>
 *
 * @author hms
 */
@RestController
@RequestMapping("/admin/v2/reexam/flow")
@Tag(name = "复检流程", description = "复检申请单、通知、预约、核验放行、质控统计")
public class ReexamFlowController {

    private static final Logger LOGGER = LoggerFactory.getLogger(ReexamFlowController.class);

    private final JdbcTemplate jdbc;
    private final ReexamFlowService flow;

    public ReexamFlowController(JdbcTemplate jdbc, ReexamFlowService flow) {
        this.jdbc = jdbc;
        this.flow = flow;
    }

    /** 启动自举：建复检申请单/明细/通知/窗口期表，并给复查批次补关联列（幂等）。 */
    @PostConstruct
    public void bootstrapReexamFlow() {
        for (String file : new String[]{"reexam-flow-upgrade.sql", "reexam-lab-upgrade.sql"}) {
            runScript(file);
        }
    }

    private void runScript(String file) {
        try {
            ClassPathResource res = new ClassPathResource(file);
            String text = new String(res.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            List<String> statements = Arrays.stream(text.split(";"))
                    .map(x -> x.replaceAll("(?m)^\\s*--.*$", "").trim())
                    .filter(x -> !x.isEmpty()).collect(Collectors.toList());
            int ok = 0;
            for (String stmt : statements) {
                try {
                    jdbc.execute(stmt);
                    ok++;
                } catch (Exception ignore) {
                    /* 已存在即跳过 */
                }
            }
            LOGGER.info("[REEXAM-FLOW-DDL] {} 就绪，执行 {}/{} 条", file, ok, statements.size());
        } catch (Exception e) {
            LOGGER.warn("[REEXAM-FLOW-DDL] {} 自举失败（可手动执行 sql/）: {}", file, e.getMessage());
        }
    }

    // ------------------------------------------------------------------ 开单与流转

    @PostMapping("/apply")
    @Operation(summary = "开复检申请单（每个项目必须带异常指征，A类不得开单）")
    public R<Map<String, Object>> apply(@RequestBody Map<String, Object> body) {
        return run("开复检单", () -> flow.apply(body));
    }

    @PostMapping("/{id}/sign")
    @Operation(summary = "签章（须副主任医师以上）")
    public R<Map<String, Object>> sign(@PathVariable long id, @RequestBody(required = false) Map<String, Object> body) {
        return run("复检签章", () -> flow.sign(id, body == null ? new HashMap<>() : body));
    }

    @PostMapping("/{id}/notice")
    @Operation(summary = "登记通知留痕（电话/短信/微信/纸质/当面）")
    public R<Map<String, Object>> notice(@PathVariable long id, @RequestBody Map<String, Object> body) {
        return run("复检通知", () -> flow.notice(id, body));
    }

    @PostMapping("/{id}/appoint")
    @Operation(summary = "预约复检时段（空腹项目只能约上午）")
    public R<Map<String, Object>> appoint(@PathVariable long id, @RequestBody Map<String, Object> body) {
        return run("复检预约", () -> flow.appoint(id, body));
    }

    @PostMapping("/{id}/verify")
    @Operation(summary = "到检核验（身份证/人脸/人工），通过后自动建复查批次")
    public R<Map<String, Object>> verify(@PathVariable long id, @RequestBody Map<String, Object> body) {
        return run("复检到检核验", () -> flow.verify(id, body));
    }

    @PostMapping("/{id}/start")
    @Operation(summary = "开始检查")
    public R<Map<String, Object>> start(@PathVariable long id, @RequestBody(required = false) Map<String, Object> body) {
        return run("开始检查", () -> flow.start(id, body == null ? new HashMap<>() : body));
    }

    @PostMapping("/{id}/result")
    @Operation(summary = "检验科录入原管复测/同标本加项结果（L1/L3，不经过科室体检）")
    public R<Map<String, Object>> result(@PathVariable long id, @RequestBody Map<String, Object> body) {
        return run("录入复测结果", () -> flow.recordResult(id, body));
    }

    @PostMapping("/{id}/finish")
    @Operation(summary = "结果回写（从本轮科室结果回填并判定变化）")
    public R<Map<String, Object>> finish(@PathVariable long id, @RequestBody(required = false) Map<String, Object> body) {
        return run("复检结果回写", () -> flow.finish(id, body == null ? new HashMap<>() : body));
    }

    @PostMapping("/{id}/conclusion")
    @Operation(summary = "补充/修订结论（报告升版，初检V1不覆盖）")
    public R<Map<String, Object>> conclusion(@PathVariable long id, @RequestBody Map<String, Object> body) {
        return run("复检补充结论", () -> flow.conclusion(id, body));
    }

    @PostMapping("/{id}/deliver")
    @Operation(summary = "报告交付（闭环）")
    public R<Map<String, Object>> deliver(@PathVariable long id, @RequestBody(required = false) Map<String, Object> body) {
        return run("复检交付", () -> flow.deliver(id, body == null ? new HashMap<>() : body));
    }

    @PostMapping("/{id}/cancel")
    @Operation(summary = "作废申请单（必须填理由）")
    public R<Map<String, Object>> cancel(@PathVariable long id, @RequestBody Map<String, Object> body) {
        return run("复检作废", () -> flow.cancel(id, body));
    }

    // ------------------------------------------------------------------ 查询与打印

    @GetMapping("/{id}")
    @Operation(summary = "申请单详情（含明细与通知记录）")
    public R<Map<String, Object>> detail(@PathVariable long id) {
        return run("读取复检单", () -> flow.detail(id));
    }

    @GetMapping("/{id}/notice-slip")
    @Operation(summary = "复检通知单打印数据")
    public R<Map<String, Object>> noticeSlip(@PathVariable long id) {
        return run("复检通知单", () -> flow.noticeSlip(id));
    }

    @GetMapping("/pending")
    @Operation(summary = "现场登记调取待办复检单（按体检号或身份证）")
    public R<Map<String, Object>> pending(@RequestParam(required = false) String visitNo,
                                          @RequestParam(required = false) String idCardNo) {
        return run("待办复检单", () -> flow.pending(nvl(visitNo), nvl(idCardNo)));
    }

    @GetMapping("/apply/current")
    @Operation(summary = "该体检号当前在办复检单（复检页回显已生成状态）")
    public R<Map<String, Object>> current(@RequestParam String visitNo) {
        return run("当前复检单", () -> flow.currentByVisit(nvl(visitNo)));
    }

    @GetMapping("/gate")
    @Operation(summary = "项目放行校验：无单或不在授权清单则拒绝")
    public R<Map<String, Object>> gate(@RequestParam String visitNo, @RequestParam String itemCode) {
        return run("复检放行校验", () -> flow.gate(nvl(visitNo), nvl(itemCode)));
    }

    @PostMapping("/list")
    @Operation(summary = "复检台账分页查询")
    public R<Map<String, Object>> list(@RequestBody(required = false) Map<String, Object> query) {
        return run("复检台账", () -> flow.list(query == null ? new HashMap<>() : query));
    }

    @GetMapping("/stats")
    @Operation(summary = "质控统计：及时率/完成率/失访率/告知及时率")
    public R<Map<String, Object>> stats(@RequestParam(required = false) String dateFrom,
                                        @RequestParam(required = false) String dateTo) {
        return run("复检质控统计", () -> flow.stats(nvl(dateFrom), nvl(dateTo)));
    }

    @PostMapping("/overdue/scan")
    @Operation(summary = "逾期扫描：过了承诺日仍未到检的置为逾期失访")
    public R<Map<String, Object>> overdueScan() {
        return run("复检逾期扫描", flow::overdueScan);
    }

    @GetMapping("/windows")
    @Operation(summary = "复检窗口期字典")
    public R<List<Map<String, Object>>> windows(@RequestParam(required = false) String keyword) {
        return run("复检窗口期字典", () -> flow.windows(keyword));
    }

    @PostMapping("/windows")
    @Operation(summary = "维护复检窗口期（按项目编码 upsert）")
    public R<Map<String, Object>> saveWindow(@RequestBody Map<String, Object> body) {
        return run("维护复检窗口期", () -> flow.saveWindow(body));
    }

    // ------------------------------------------------------------------ 内部

    private <T> R<T> run(String op, Supplier<T> supplier) {
        try {
            return R.ok(supplier.get());
        } catch (ReexamFlowService.FlowException e) {
            return R.fail(e.getCode(), e.getMessage());
        } catch (IllegalArgumentException e) {
            return R.fail(BizCode.PARAM_ERROR, e.getMessage());
        } catch (Exception e) {
            LOGGER.warn("[REEXAM-FLOW] {} 失败: {}", op, e.getMessage(), e);
            return R.fail(BizCode.BIZ_ERROR, op + "失败：" + e.getMessage());
        }
    }

    private static String nvl(String s) {
        return s == null ? "" : s.trim();
    }
}
