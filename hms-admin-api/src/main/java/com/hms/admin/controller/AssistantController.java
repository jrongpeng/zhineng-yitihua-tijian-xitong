package com.hms.admin.controller;

import com.hms.admin.service.AssistantKnowledge;
import com.hms.admin.service.AssistantService;
import com.hms.common.core.R;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 客服机器人接口：问卷推荐套餐、操作指南、主检判读、报告排障、统一对话入口。
 *
 * <p>由前端原型（悬浮球）或 H5 调用。套餐推荐读真实主数据表，知识库来自
 * classpath:assistant/knowledge.json。Rasa 为可选依赖，未配置时全部走本地规则。</p>
 *
 * @author hms
 */
@RestController
@RequestMapping("/admin/assistant")
@Tag(name = "客服机器人", description = "问卷推荐套餐、操作指南、主检判读、报告排障")
public class AssistantController {

    private final AssistantService service;
    private final AssistantKnowledge knowledge;

    public AssistantController(AssistantService service, AssistantKnowledge knowledge) {
        this.service = service;
        this.knowledge = knowledge;
    }

    @PostMapping("/chat")
    @Operation(summary = "统一对话入口（意图识别 + 分派）")
    public R<Map<String, Object>> chat(@RequestBody Map<String, Object> body) {
        String text = body.get("text") == null ? "" : String.valueOf(body.get("text"));
        String sessionId = body.get("sessionId") == null ? null : String.valueOf(body.get("sessionId"));
        return R.ok(service.chat(text, sessionId));
    }

    @PostMapping("/package/recommend")
    @Operation(summary = "问卷推荐套餐（读 pe_package 真实数据打分）")
    public R<Map<String, Object>> recommend(@RequestBody Map<String, Object> quiz) {
        return R.ok(service.recommend(quiz));
    }

    @GetMapping("/guide")
    @Operation(summary = "操作指南检索")
    public R<Map<String, Object>> guide(@RequestParam(required = false) String q) {
        return R.ok(service.guide(q));
    }

    @GetMapping("/guide/{id}")
    @Operation(summary = "按模块取操作指南")
    public R<Map<String, Object>> guideById(@org.springframework.web.bind.annotation.PathVariable String id) {
        return R.ok(knowledge.guideById(id));
    }

    @PostMapping("/doctor/interpret")
    @Operation(summary = "主检结果判读（A/B/C 分级）")
    public R<Map<String, Object>> interpret(@RequestBody Map<String, Object> body) {
        String text = body.get("text") == null ? "" : String.valueOf(body.get("text"));
        return R.ok(service.interpret(text));
    }

    @GetMapping("/report/trouble")
    @Operation(summary = "报告问题排障")
    public R<Map<String, Object>> trouble(@RequestParam(required = false) String q) {
        return R.ok(service.trouble(q));
    }

    @GetMapping("/knowledge/guide")
    @Operation(summary = "全部指南条目（前端首屏用）")
    public R<List<Map<String, Object>>> allGuide() {
        return R.ok(knowledge.guide());
    }

    @GetMapping("/knowledge/trouble")
    @Operation(summary = "全部排障条目（前端首屏用）")
    public R<List<Map<String, Object>>> allTrouble() {
        return R.ok(knowledge.trouble());
    }

    @GetMapping("/knowledge/doctor")
    @Operation(summary = "主检判读规则清单（前端首屏用）")
    public R<List<Map<String, Object>>> allDoctor() {
        return R.ok(knowledge.doctor());
    }

    @PostMapping("/reload")
    @Operation(summary = "重载知识库并清套餐缓存")
    public R<Map<String, Object>> reload() {
        knowledge.reload();
        service.clearPackageCache();
        return R.ok(Map.of("guide", knowledge.guide().size(),
                "trouble", knowledge.trouble().size(),
                "doctor", knowledge.doctor().size()));
    }
}
