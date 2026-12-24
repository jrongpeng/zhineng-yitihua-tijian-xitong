package com.hms.admin.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.hms.common.core.R;
import com.hms.dao.entity.ExamPositiveNodule;
import com.hms.dao.entity.ExamPositiveRule;
import com.hms.dao.entity.ExamResult;
import com.hms.dao.mapper.ExamPositiveNoduleMapper;
import com.hms.dao.mapper.ExamPositiveRuleMapper;
import com.hms.dao.mapper.ExamResultMapper;
import com.hms.service.rule.PositiveRuleService;
import com.hms.service.rule.RuleVerdict;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 阳性判定规则维护与试算。
 *
 * <p>规则分两类：LAB（检验，倍数/切点/定性）与 IMG（影像，结节尺寸与 TIRADS/BI-RADS 分级）。
 * 改动后自动热刷新引擎，无需重启。</p>
 */
@RestController
@RequestMapping("/admin/v2/positive-rule")
@Tag(name = "阳性判定规则", description = "检验异常分级与影像结节规则：列表、保存、删除、试算、重载、结节明细")
public class PositiveRuleController {

    private static final Logger log = LoggerFactory.getLogger(PositiveRuleController.class);

    private final ExamPositiveRuleMapper ruleMapper;
    private final ExamPositiveNoduleMapper noduleMapper;
    private final ExamResultMapper resultMapper;
    private final PositiveRuleService ruleService;
    private final JdbcTemplate jdbc;

    public PositiveRuleController(ExamPositiveRuleMapper ruleMapper, ExamPositiveNoduleMapper noduleMapper,
                                  ExamResultMapper resultMapper, PositiveRuleService ruleService,
                                  JdbcTemplate jdbc) {
        this.ruleMapper = ruleMapper;
        this.noduleMapper = noduleMapper;
        this.resultMapper = resultMapper;
        this.ruleService = ruleService;
        this.jdbc = jdbc;
    }

    /** 规则列表：按范围筛选，关键字匹配名称/编码/别名。 */
    @GetMapping("/list")
    @Operation(summary = "规则列表")
    public R<Map<String, Object>> list(@RequestParam(required = false) String scope,
                                       @RequestParam(required = false) String keyword) {
        LambdaQueryWrapper<ExamPositiveRule> w = new LambdaQueryWrapper<ExamPositiveRule>()
                .eq(ExamPositiveRule::getIsDeleted, 0);
        if (scope != null && !scope.isBlank()) {
            w.eq(ExamPositiveRule::getRuleScope, scope.toUpperCase());
        }
        if (keyword != null && !keyword.isBlank()) {
            w.and(q -> q.like(ExamPositiveRule::getRuleName, keyword)
                    .or().like(ExamPositiveRule::getRuleCode, keyword)
                    .or().like(ExamPositiveRule::getAliases, keyword));
        }
        w.orderByAsc(ExamPositiveRule::getRuleScope).orderByAsc(ExamPositiveRule::getPriority);
        List<ExamPositiveRule> rows = ruleMapper.selectList(w);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", rows.size());
        out.put("version", ruleService.version());
        out.put("loadedAt", ruleService.loadedAt());
        out.put("list", rows);
        return R.ok(out);
    }

    /** 保存规则（无 id 新增，有 id 更新），保存后热刷新。 */
    @PostMapping("/save")
    @Operation(summary = "保存规则")
    public R<ExamPositiveRule> save(@RequestBody ExamPositiveRule rule) {
        if (rule.getRuleName() == null || rule.getRuleName().isBlank()) {
            return R.fail("PARAM", "规则名称不能为空");
        }
        if (rule.getRuleScope() == null || rule.getRuleScope().isBlank()) {
            rule.setRuleScope("LAB");
        }
        rule.setRuleScope(rule.getRuleScope().toUpperCase());
        if (rule.getEnabled() == null) {
            rule.setEnabled(1);
        }
        if (rule.getPriority() == null) {
            rule.setPriority(100);
        }
        if (rule.getIsDeleted() == null) {
            rule.setIsDeleted(0);
        }
        rule.setUpdatedAt(LocalDateTime.now());
        if (rule.getRuleId() == null) {
            rule.setCreatedAt(LocalDateTime.now());
            ruleMapper.insert(rule);
        } else {
            ruleMapper.updateById(rule);
        }
        ruleService.reload();
        return R.ok(rule);
    }

    /** 逻辑删除规则。 */
    @PostMapping("/delete")
    @Operation(summary = "删除规则")
    public R<Void> delete(@RequestParam Long ruleId) {
        ExamPositiveRule rule = ruleMapper.selectById(ruleId);
        if (rule == null) {
            return R.fail("NOT_FOUND", "规则不存在");
        }
        rule.setIsDeleted(1);
        rule.setUpdatedAt(LocalDateTime.now());
        ruleMapper.updateById(rule);
        ruleService.reload();
        return R.ok();
    }

    /** 启用/停用。 */
    @PostMapping("/toggle")
    @Operation(summary = "启用停用")
    public R<Void> toggle(@RequestParam Long ruleId, @RequestParam Integer enabled) {
        ExamPositiveRule rule = ruleMapper.selectById(ruleId);
        if (rule == null) {
            return R.fail("NOT_FOUND", "规则不存在");
        }
        rule.setEnabled(enabled == null || enabled == 0 ? 0 : 1);
        rule.setUpdatedAt(LocalDateTime.now());
        ruleMapper.updateById(rule);
        ruleService.reload();
        return R.ok();
    }

    /** 手动重载规则。 */
    @PostMapping("/reload")
    @Operation(summary = "重载规则")
    public R<Map<String, Object>> reload() {
        ruleService.reload();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("version", ruleService.version());
        out.put("loadedAt", ruleService.loadedAt());
        return R.ok(out);
    }

    /**
     * 规则试算：不走库，直接看某条结果会被判成什么。
     *
     * <p>请求示例：{"itemName":"谷丙转氨酶","resultText":"120","refText":"9-50"}、
     * {"itemName":"甲状腺彩超","reportText":"右侧叶见12×9mm低回声结节","resultType":4}</p>
     */
    @PostMapping("/test")
    @Operation(summary = "规则试算")
    public R<Map<String, Object>> test(@RequestBody Map<String, Object> body) {
        String itemName = str(body.get("itemName"));
        String resultText = str(body.get("resultText"));
        String refText = str(body.get("refText"));
        String reportText = str(body.get("reportText"));
        Integer resultType = body.get("resultType") == null ? 1 : Integer.valueOf(str(body.get("resultType")));
        RuleVerdict v = ruleService.test(itemName, resultText, refText, reportText, resultType);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("level", v.level);
        out.put("levelName", RuleVerdict.levelName(v.level));
        out.put("hitRule", v.hitRule);
        out.put("reason", v.reason);
        out.put("ratio", v.ratio);
        out.put("fallback", v.fallback);
        List<Map<String, Object>> fs = new ArrayList<>();
        if (v.findings != null) {
            for (var f : v.findings) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("organ", f.organ);
                m.put("site", f.site);
                m.put("echo", f.echo);
                m.put("sizeText", f.sizeText);
                m.put("maxMm", f.maxMm);
                m.put("sizeCount", f.sizeCount);
                m.put("gradeSystem", f.gradeSystem);
                m.put("gradeValue", f.gradeValue);
                m.put("level", f.level);
                m.put("patternId", f.patternId);
                m.put("negated", f.negated);
                m.put("sentence", f.sentence);
                fs.add(m);
            }
        }
        out.put("findings", fs);
        return R.ok(out);
    }

    /** 影像结节明细：按结果或就诊查。 */
    @GetMapping("/nodule")
    @Operation(summary = "结节明细")
    public R<List<ExamPositiveNodule>> nodule(@RequestParam(required = false) Long resultId,
                                             @RequestParam(required = false) Long visitId,
                                             @RequestParam(required = false) String organ) {
        LambdaQueryWrapper<ExamPositiveNodule> w = new LambdaQueryWrapper<>();
        if (resultId != null) {
            w.eq(ExamPositiveNodule::getResultId, resultId);
        }
        if (visitId != null) {
            w.eq(ExamPositiveNodule::getVisitId, visitId);
        }
        if (organ != null && !organ.isBlank()) {
            w.eq(ExamPositiveNodule::getOrgan, organ);
        }
        w.orderByDesc(ExamPositiveNodule::getSizeMaxMm);
        return R.ok(noduleMapper.selectList(w.last("LIMIT 200")));
    }

    /**
     * 存量结果按新规则重算：逐条重判并刷新结节明细，返回分级汇总。
     *
     * <p>用于规则调整后回溯历史数据，不改动已闭环阳性记录的等级。</p>
     */
    @PostMapping("/rescan")
    @Operation(summary = "存量结果重算")
    public R<Map<String, Object>> rescan(@RequestParam Long visitId) {
        List<ExamResult> results = resultMapper.selectList(new LambdaQueryWrapper<ExamResult>()
                .eq(ExamResult::getVisitId, visitId));
        int hit = 0;
        Map<String, Integer> dist = new LinkedHashMap<>();
        List<Map<String, Object>> detail = new ArrayList<>();
        for (ExamResult r : results) {
            RuleVerdict v = ruleService.evaluate(r);
            if (v == null || v.level.isEmpty()) {
                continue;
            }
            hit++;
            dist.merge(v.level, 1, Integer::sum);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("resultId", r.getId());
            m.put("itemName", r.getItemName());
            m.put("level", v.level);
            m.put("reason", v.reason);
            detail.add(m);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("visitId", visitId);
        out.put("scanned", results.size());
        out.put("positives", hit);
        out.put("distribution", dist);
        out.put("detail", detail);
        return R.ok(out);
    }

    /** 规则未命中统计：哪些项目还在走兜底，用于持续补规则。 */    @GetMapping("/unmatched")
    @Operation(summary = "未命中统计")
    public R<List<Map<String, Object>>> unmatched(@RequestParam(defaultValue = "30") Integer limit) {
        List<Map<String, Object>> list = new ArrayList<>();
        try {
            list = jdbc.queryForList("SELECT * FROM v_positive_rule_unmatched LIMIT ?",
                    Math.min(Math.max(limit == null ? 30 : limit, 1), 200));
        } catch (Exception e) {
            log.warn("[POSITIVE-RULE] 未命中统计查询失败: {}", e.getMessage());
        }
        return R.ok(list);
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o);
    }
}
