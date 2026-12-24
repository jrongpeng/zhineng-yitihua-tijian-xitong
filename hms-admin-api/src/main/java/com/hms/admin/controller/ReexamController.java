package com.hms.admin.controller;

import com.hms.admin.service.ReexamSupport;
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
import java.util.stream.Collectors;

/**
 * 复查（复检）轮次接口：体检号不变，按 round_no 区分初检与各次复查。
 *
 * <p>启动时幂等执行 classpath:reexam-upgrade.sql，保证 pe_reexam_batch 与
 * pe_dept_combo / pe_dept_combo_item 的轮次、原值快照列存在。</p>
 *
 * @author hms
 */
@RestController
@RequestMapping("/admin/v2/reexam")
@Tag(name = "复查轮次", description = "复查批次、轮次清单、复查报告对照与状态")
public class ReexamController {

    private static final Logger LOGGER = LoggerFactory.getLogger(ReexamController.class);

    private final JdbcTemplate jdbc;
    private final ReexamSupport reexam;

    public ReexamController(JdbcTemplate jdbc, ReexamSupport reexam) {
        this.jdbc = jdbc;
        this.reexam = reexam;
    }

    /** 启动自举：建复查批次表 + 补轮次与原值快照列（幂等）。 */
    @PostConstruct
    public void bootstrapReexam() {
        try {
            ClassPathResource res = new ClassPathResource("reexam-upgrade.sql");
            String text = new String(res.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            List<String> statements = Arrays.stream(text.split(";"))
                    .map(x -> x.replaceAll("(?m)^\\s*--.*$", "").trim())
                    .filter(x -> !x.isEmpty()).collect(Collectors.toList());
            int ok = 0;
            for (String stmt : statements) {
                try { jdbc.execute(stmt); ok++; } catch (Exception ignore) { /* 已存在即跳过 */ }
            }
            LOGGER.info("[REEXAM-DDL] 复查轮次表就绪，执行 {}/{} 条", ok, statements.size());
        } catch (Exception e) {
            LOGGER.warn("[REEXAM-DDL] 自举失败（可手动执行 sql/reexam-upgrade.sql）: {}", e.getMessage());
        }
    }

    /** 轮次清单：初检 + 各次复查（供科室体检页「复查轮次」下拉）。 */
    @GetMapping("/rounds")
    @Operation(summary = "体检号下的轮次清单")
    public R<Map<String, Object>> rounds(@RequestParam String no) {
        if (no == null || no.isBlank()) return R.fail(BizCode.PARAM_ERROR, "缺少体检号");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("visitNo", no);
        out.put("current", reexam.currentRound(no));
        out.put("rounds", reexam.rounds(no));
        return R.ok(out);
    }

    /** 新建复查批次：下一轮次 + 把上一轮组合项目带原值快照复制过来。 */
    @PostMapping("/batch/create")
    @Operation(summary = "新建复查批次（体检号不变，轮次+1）")
    public R<Map<String, Object>> create(@RequestBody Map<String, Object> body) {
        String no = str(body.get("no"), str(body.get("visitNo"), ""));
        if (no.isBlank()) return R.fail(BizCode.PARAM_ERROR, "缺少体检号");
        String reason = str(body.get("reason"), "");
        String planDate = str(body.get("planDate"), "");
        String originReportNo = str(body.get("originReportNo"), "");
        String doctor = str(body.get("userName"), str(body.get("doctor"), ""));
        List<String> codes = new ArrayList<>();
        if (body.get("itemCodes") instanceof List<?> l) {
            for (Object o : l) if (o != null && !String.valueOf(o).isBlank()) codes.add(String.valueOf(o).trim());
        }
        try {
            return R.ok(reexam.createBatch(no, reason, planDate, originReportNo, codes, doctor));
        } catch (IllegalArgumentException e) {
            return R.fail(BizCode.PARAM_ERROR, e.getMessage());
        } catch (Exception e) {
            LOGGER.warn("[REEXAM] 新建复查批次失败 {}: {}", no, e.getMessage());
            return R.fail(BizCode.BIZ_ERROR, "新建复查批次失败：" + e.getMessage());
        }
    }

    /** 复查报告对照：本次值 / 原值 / 变化判定 + 统计。 */
    @GetMapping("/compare")
    @Operation(summary = "复查对照数据（原值快照 + 变化判定）")
    public R<Map<String, Object>> compare(@RequestParam String no,
                                          @RequestParam(required = false) Integer round) {
        if (no == null || no.isBlank()) return R.fail(BizCode.PARAM_ERROR, "缺少体检号");
        int r = round == null || round < 1 ? reexam.currentRound(no) : round;
        return R.ok(reexam.compare(no, r));
    }

    /** 复查批次状态/结论回写：2 已检 / 3 已出复查报告 / 4 作废。 */
    @PostMapping("/batch/status")
    @Operation(summary = "更新复查批次状态与结论")
    public R<Map<String, Object>> status(@RequestBody Map<String, Object> body) {
        String no = str(body.get("no"), str(body.get("visitNo"), ""));
        int round = (int) ReexamSupport.num(body.get("round"), 0);
        String status = str(body.get("status"), "");
        if (no.isBlank() || round < 1 || status.isBlank()) return R.fail(BizCode.PARAM_ERROR, "缺少体检号/轮次/状态");
        reexam.closeBatch(no, round, status, str(body.get("conclusion"), ""), str(body.get("doctor"), ""));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("visitNo", no);
        out.put("roundNo", round);
        out.put("status", status);
        out.put("statusName", ReexamSupport.batchStatusName(status));
        return R.ok(out);
    }

    /** 复查报告数据：三段式（复查原因与原结论 / 逐项对照 / 复查结论与建议）。 */
    @GetMapping("/report")
    @Operation(summary = "复查报告数据（三段式）")
    public R<Map<String, Object>> report(@RequestParam String no, @RequestParam(required = false) Integer round) {
        if (no == null || no.isBlank()) return R.fail(BizCode.PARAM_ERROR, "缺少体检号");
        int r = round == null || round < 1 ? reexam.currentRound(no) : round;
        if (r <= 1) return R.fail(BizCode.PARAM_ERROR, "初检不生成复查报告，请指定复查轮次");
        Map<String, Object> data = reexam.compare(no, r);
        Map<String, Object> head = new LinkedHashMap<>();
        try {
            List<Map<String, Object>> ps = jdbc.queryForList(
                    "SELECT p.pe_no, p.name, CASE p.sex_flag WHEN '2' THEN '女' ELSE '男' END AS sex, p.age,"
                            + " IFNULL(p.work_unit,'') AS unit, DATE_FORMAT(p.exam_date,'%Y-%m-%d') AS exam_date"
                            + " FROM pe_person p WHERE p.pe_no=? LIMIT 1", no);
            if (!ps.isEmpty()) head.putAll(ps.get(0));
        } catch (Exception ignore) { }
        data.put("person", head);
        return R.ok(data);
    }

    private static String str(Object o, String d) { return o == null || String.valueOf(o).isBlank() ? d : String.valueOf(o).trim(); }
}
