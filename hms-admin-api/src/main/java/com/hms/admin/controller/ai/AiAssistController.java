package com.hms.admin.controller.ai;

import com.hms.admin.service.AssistantKnowledge;
import com.hms.admin.service.ai.AiInterpretService;
import com.hms.common.core.R;
import com.hms.security.annotation.RequiresPerm;
import com.hms.security.context.LoginUser;
import com.hms.security.context.LoginUserContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * AI 能力中心（P2-5）：报告辅助解读 + 解读知识条目维护 + 客服助手状态。
 *
 * <p>接口前缀 {@code /admin/v2/ai}。解读只使用本次真实报告材料（总检结论 / 科室阳性 / 危急值），
 * 未命中知识条目时如实复述，不虚构结论。</p>
 *
 * <p>OCR 报告结构化与智能排班建议见 {@code AiOcrController}、{@code AiScheduleController}。</p>
 *
 * @author hms
 */
@RestController
@RequestMapping("/admin/v2/ai")
@Tag(name = "AI 能力中心", description = "报告辅助解读、解读规则维护、客服助手状态")
public class AiAssistController {

    private static final Logger log = LoggerFactory.getLogger(AiAssistController.class);

    private final JdbcTemplate jdbc;
    private final AiInterpretService interpret;
    private final AssistantKnowledge knowledge;

    public AiAssistController(JdbcTemplate jdbc, AiInterpretService interpret, AssistantKnowledge knowledge) {
        this.jdbc = jdbc;
        this.interpret = interpret;
        this.knowledge = knowledge;
    }

    /** 启动自愈：幂等建表 + 规则种子。 */
    @PostConstruct
    public void bootstrap() {
        try {
            if (!tableExists("ai_interpret_rule")) {
                jdbc.update("CREATE TABLE ai_interpret_rule ("
                        + " rule_id BIGINT NOT NULL AUTO_INCREMENT,"
                        + " keyword VARCHAR(120) NOT NULL COMMENT '诊断/项目关键词',"
                        + " match_type TINYINT NOT NULL DEFAULT 1 COMMENT '1包含 2正则',"
                        + " category VARCHAR(40) NULL COMMENT '归类',"
                        + " title VARCHAR(120) NULL COMMENT '通俗标题',"
                        + " explain_text TEXT NULL, cause TEXT NULL, advice TEXT NULL, lifestyle TEXT NULL,"
                        + " risk_level TINYINT NOT NULL DEFAULT 1 COMMENT '1低 2中 3高',"
                        + " status_flag TINYINT NOT NULL DEFAULT 1 COMMENT '1启用 9停用',"
                        + " sort_no INT NOT NULL DEFAULT 0,"
                        + " created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,"
                        + " updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,"
                        + " PRIMARY KEY (rule_id), KEY idx_ai_rule_status (status_flag, sort_no)"
                        + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='AI 报告辅助解读知识条目'");
            }
            if (!tableExists("ai_interpret_task")) {
                jdbc.update("CREATE TABLE ai_interpret_task ("
                        + " task_id BIGINT NOT NULL AUTO_INCREMENT,"
                        + " task_no VARCHAR(32) NOT NULL COMMENT '解读编号 IT+yyyyMMdd+4位',"
                        + " pe_no VARCHAR(20) NOT NULL, name VARCHAR(50) NULL, sex_name VARCHAR(8) NULL,"
                        + " age INT NULL, unit_name VARCHAR(200) NULL, pkg_name VARCHAR(200) NULL,"
                        + " exam_date DATE NULL,"
                        + " diag_cnt INT NOT NULL DEFAULT 0, positive_cnt INT NOT NULL DEFAULT 0,"
                        + " critical_cnt INT NOT NULL DEFAULT 0,"
                        + " risk_level TINYINT NOT NULL DEFAULT 1, risk_label VARCHAR(16) NULL,"
                        + " summary VARCHAR(1000) NULL, sections_json LONGTEXT NULL, advice_json TEXT NULL,"
                        + " caveat VARCHAR(600) NULL,"
                        + " source VARCHAR(16) NOT NULL DEFAULT 'RULE', model VARCHAR(80) NULL,"
                        + " cost_ms INT NOT NULL DEFAULT 0, raw_json LONGTEXT NULL, operator VARCHAR(64) NULL,"
                        + " created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,"
                        + " PRIMARY KEY (task_id), UNIQUE KEY uk_ai_task_no (task_no),"
                        + " KEY idx_ai_task_pe (pe_no, created_at), KEY idx_ai_task_created (created_at)"
                        + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='AI 报告辅助解读任务'");
            }
            int seeded = interpret.seedRules();
            log.info("AI 能力中心自检完成：解读规则 {} 条（本次新增 {}）", interpret.rules().size(), seeded);
        } catch (Exception e) {
            log.warn("AI 能力中心自检失败：{}", e.getMessage());
        }
    }

    /* ===================== 看板 ===================== */

    @GetMapping("/overview")
    @RequiresPerm("exam:register:list")
    @Operation(summary = "AI 能力看板")
    public R<Map<String, Object>> overview() {
        Map<String, Object> out = new LinkedHashMap<>(interpret.overview());
        out.put("assistant", assistantStatus());
        return R.ok(out);
    }

    /** 客服助手（既有能力）状态：知识条目数 + Rasa 是否配置。 */
    private Map<String, Object> assistantStatus() {
        Map<String, Object> m = new LinkedHashMap<>();
        try {
            m.put("guideCount", knowledge.guide().size());
            m.put("troubleCount", knowledge.trouble().size());
            m.put("doctorCount", knowledge.doctor().size());
            m.put("pkgRuleCount", knowledge.pkgTagRules().size());
        } catch (Exception e) {
            log.warn("读取客服知识库统计失败：{}", e.getMessage());
        }
        Integer chat = 0;
        try {
            chat = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM sys_message_log WHERE biz_type = 'ASSISTANT_CHAT'", Integer.class);
        } catch (Exception ignore) {
            // 该表可能没有该业务类型，统计为 0 即可
        }
        m.put("chatCount", chat == null ? 0 : chat);
        m.put("panel", "/prototypes/assistant-bot-panel.html");
        return m;
    }

    /* ===================== 报告辅助解读 ===================== */

    @GetMapping("/interpret/candidates")
    @RequiresPerm("exam:register:list")
    @Operation(summary = "可解读人员（已有总检结论）")
    public R<List<Map<String, Object>>> candidates(@RequestParam(required = false) String keyword,
                                                   @RequestParam(defaultValue = "50") Integer limit) {
        return R.ok(interpret.candidates(keyword, limit == null ? 50 : limit));
    }

    @GetMapping("/interpret/person")
    @RequiresPerm("exam:register:list")
    @Operation(summary = "解读原材料（人员·结论·阳性·危急值·历史解读）")
    public R<Map<String, Object>> person(@RequestParam String peNo) {
        return R.ok(interpret.detail(peNo));
    }

    @PostMapping("/interpret/{peNo}")
    @RequiresPerm("exam:register:list")
    @Operation(summary = "生成一份报告辅助解读")
    public R<Map<String, Object>> generate(@PathVariable String peNo) {
        try {
            return R.ok(interpret.interpret(peNo, operator()));
        } catch (IllegalArgumentException | IllegalStateException e) {
            return R.fail("400", e.getMessage());
        } catch (Exception e) {
            log.error("生成解读失败：{}", e.getMessage(), e);
            return R.fail("500", "生成解读失败：" + e.getMessage());
        }
    }

    @GetMapping("/interpret/page")
    @RequiresPerm("exam:register:list")
    @Operation(summary = "解读台账")
    public R<Map<String, Object>> page(@RequestParam(required = false) String keyword,
                                       @RequestParam(required = false) Integer riskLevel,
                                       @RequestParam(required = false) String dateFrom,
                                       @RequestParam(required = false) String dateTo,
                                       @RequestParam(defaultValue = "1") Integer page,
                                       @RequestParam(defaultValue = "20") Integer size) {
        return R.ok(interpret.page(keyword, riskLevel, dateFrom, dateTo,
                page == null ? 1 : page, size == null ? 20 : size));
    }

    @GetMapping("/interpret/task/{taskId}")
    @RequiresPerm("exam:register:list")
    @Operation(summary = "解读详情")
    public R<Map<String, Object>> task(@PathVariable String taskId) {
        return R.ok(interpret.task(taskId));
    }

    @DeleteMapping("/interpret/task/{taskId}")
    @RequiresPerm("exam:register:list")
    @Operation(summary = "删除解读记录")
    public R<Map<String, Object>> remove(@PathVariable String taskId) {
        return interpret.remove(taskId) ? R.ok(Map.of("deleted", 1)) : R.fail("404", "记录不存在");
    }

    /* ===================== 解读知识条目 ===================== */

    @GetMapping("/rule/list")
    @RequiresPerm("exam:register:list")
    @Operation(summary = "解读规则清单")
    public R<List<Map<String, Object>>> rules(@RequestParam(required = false) String keyword,
                                              @RequestParam(required = false) Integer statusFlag) {
        String kw = keyword == null ? "" : keyword.trim();
        String sql = "SELECT rule_id AS ruleId, keyword, match_type AS matchType, category, title,"
                + " explain_text AS explainText,"
                + " cause, advice, lifestyle, risk_level AS riskLevel, status_flag AS statusFlag,"
                + " sort_no AS sortNo, updated_at AS updatedAt FROM ai_interpret_rule WHERE 1=1";
        java.util.List<Object> args = new java.util.ArrayList<>();
        if (!kw.isEmpty()) {
            sql += " AND (keyword LIKE ? OR title LIKE ? OR category LIKE ?)";
            args.add("%" + kw + "%");
            args.add("%" + kw + "%");
            args.add("%" + kw + "%");
        }
        if (statusFlag != null && statusFlag > 0) {
            sql += " AND status_flag = ?";
            args.add(statusFlag);
        }
        sql += " ORDER BY sort_no, rule_id";
        return R.ok(jdbc.queryForList(sql, args.toArray()));
    }

    @PostMapping("/rule/save")
    @RequiresPerm("exam:register:list")
    @Operation(summary = "新增或修改解读规则")
    public R<Map<String, Object>> saveRule(@RequestBody Map<String, Object> body) {
        try {
            return R.ok(interpret.saveRule(body));
        } catch (IllegalArgumentException e) {
            return R.fail("400", e.getMessage());
        }
    }

    @PostMapping("/rule/{ruleId}/status")
    @RequiresPerm("exam:register:list")
    @Operation(summary = "启用/停用解读规则")
    public R<Map<String, Object>> ruleStatus(@PathVariable Long ruleId, @RequestBody(required = false) Map<String, Object> body) {
        int status = 9;
        if (body != null && body.get("statusFlag") != null) {
            status = Integer.parseInt(String.valueOf(body.get("statusFlag")));
        }
        return interpret.toggleRule(ruleId, status) ? R.ok(Map.of("statusFlag", status)) : R.fail("404", "规则不存在");
    }

    @PostMapping("/rule/seed")
    @RequiresPerm("exam:register:list")
    @Operation(summary = "写入内置解读规则（仅空表时生效）")
    public R<Map<String, Object>> seed() {
        return R.ok(Map.of("seeded", interpret.seedRules(), "total", interpret.rules().size()));
    }

    /* ===================== 工具 ===================== */

    private boolean tableExists(String table) {
        Integer c = jdbc.queryForObject(
                "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE() AND table_name = ?",
                Integer.class, table);
        return c != null && c > 0;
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
}
