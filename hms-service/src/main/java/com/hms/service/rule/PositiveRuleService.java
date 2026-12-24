package com.hms.service.rule;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hms.dao.entity.ExamPositiveNodule;
import com.hms.dao.entity.ExamPositiveRule;
import com.hms.dao.entity.ExamResult;
import com.hms.dao.mapper.ExamPositiveNoduleMapper;
import com.hms.dao.mapper.ExamPositiveRuleMapper;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 阳性判定规则服务：从 exam_positive_rule 装载规则，缓存引擎，判定检验与影像结果。
 *
 * <p>规则热更新：调用 {@link #reload()}（管理端改完规则会自动调用），无需重启。</p>
 *
 * @author hms
 */
@Slf4j
@Service
public class PositiveRuleService {

    /** 影像结果类型：4=影像所见 */
    private static final int RESULT_TYPE_IMAGE = 4;

    private final ExamPositiveRuleMapper ruleMapper;
    private final ExamPositiveNoduleMapper noduleMapper;
    private final ObjectMapper objectMapper;

    private volatile PositiveRuleEngine engine = emptyEngine();
    private volatile String ruleVersion = "";
    private volatile LocalDateTime loadedAt;

    /**
     * 构造服务。
     *
     * @param ruleMapper   规则表
     * @param noduleMapper 结节明细表
     * @param objectMapper JSON 解析
     */
    public PositiveRuleService(ExamPositiveRuleMapper ruleMapper, ExamPositiveNoduleMapper noduleMapper,
                               ObjectMapper objectMapper) {
        this.ruleMapper = ruleMapper;
        this.noduleMapper = noduleMapper;
        this.objectMapper = objectMapper;
    }

    /** 启动装载；表为空时只保留默认兜底，不阻断启动。 */
    @PostConstruct
    public void init() {
        try {
            reload();
        } catch (Exception e) {
            log.warn("[POSITIVE-RULE] 规则装载失败，暂用默认兜底：{}", e.getMessage());
        }
    }

    /**
     * 重新装载规则。
     */
    public synchronized void reload() {
        List<ExamPositiveRule> rows = ruleMapper.selectList(new LambdaQueryWrapper<ExamPositiveRule>()
                .eq(ExamPositiveRule::getEnabled, 1)
                .eq(ExamPositiveRule::getIsDeleted, 0));
        List<LabRule> labs = new ArrayList<>();
        List<OrganRule> organs = new ArrayList<>();
        for (ExamPositiveRule row : rows) {
            if ("IMG".equalsIgnoreCase(row.getRuleScope()) || "nodule".equalsIgnoreCase(row.getMode())) {
                OrganRule organ = parseOrgan(row);
                if (organ != null) {
                    organs.add(organ);
                }
            } else {
                LabRule lab = parseLab(row);
                if (lab != null) {
                    labs.add(lab);
                }
            }
        }
        engine = new PositiveRuleEngine(labs, defaultConfig(), organs);
        loadedAt = LocalDateTime.now();
        ruleVersion = "DB-" + rows.size();
        log.info("[POSITIVE-RULE] 规则装载完成：检验 {} 条，影像器官 {} 条", labs.size(), organs.size());
    }

    /** 当前引擎。 */
    public PositiveRuleEngine engine() {
        return engine;
    }

    /** 规则版本说明。 */
    public String version() {
        return ruleVersion;
    }

    /** 装载时间。 */
    public LocalDateTime loadedAt() {
        return loadedAt;
    }

    /**
     * 判定一条结果（检验按项目规则，影像按结节规则），影像会落结节明细。
     *
     * @param result 结果记录（需已落库，有 id）
     * @return 判定结果；规则表为空时返回兜底结果
     */
    @Transactional(rollbackFor = Exception.class)
    public RuleVerdict evaluate(ExamResult result) {
        if (result == null) {
            return new RuleVerdict();
        }
        boolean image = result.getResultType() != null && result.getResultType() == RESULT_TYPE_IMAGE;
        RuleVerdict verdict;
        if (image) {
            String text = result.getReportText() != null && !result.getReportText().isEmpty()
                    ? result.getReportText() : result.getRawText();
            verdict = engine.scanImaging(result.getItemCode(), result.getItemName(), text);
            saveNoduleFindings(result, verdict);
        } else {
            Double numeric = result.getStdValue() != null ? result.getStdValue().doubleValue()
                    : (result.getValueDecimal() != null ? result.getValueDecimal().doubleValue() : null);
            verdict = engine.gradeLab(result.getItemCode(), result.getItemName(), result.getRawText(),
                    numeric, null, null, result.getRefRange());
        }
        return verdict;
    }

    /**
     * 试算接口用：不落库，直接给结果。
     *
     * @param itemName  项目名
     * @param resultText 结果原文
     * @param refText   参考范围原文
     * @param reportText 影像所见
     * @param resultType 结果类型 1数值 2定性 3文本 4影像
     * @return 判定结果
     */
    public RuleVerdict test(String itemName, String resultText, String refText, String reportText, Integer resultType) {
        if (resultType != null && resultType == RESULT_TYPE_IMAGE) {
            return engine.scanImaging("", itemName, reportText == null ? resultText : reportText);
        }
        return engine.gradeLab("", itemName, resultText, null, null, null, refText);
    }

    /** 影像结节明细落库：同一结果先删后插，保证幂等。 */
    private void saveNoduleFindings(ExamResult result, RuleVerdict verdict) {
        if (verdict == null || verdict.findings.isEmpty()) {
            return;
        }
        noduleMapper.delete(new LambdaQueryWrapper<ExamPositiveNodule>()
                .eq(ExamPositiveNodule::getResultId, result.getId()));
        for (NoduleFinding f : verdict.findings) {
            if (f.negated) {
                continue;
            }
            ExamPositiveNodule row = new ExamPositiveNodule();
            row.setInstitutionId(result.getInstitutionId());
            row.setCampusId(result.getCampusId());
            row.setVisitId(result.getVisitId());
            row.setResultId(result.getId());
            row.setItemCode(result.getItemCode());
            row.setItemName(result.getItemName());
            row.setOrgan(f.organ);
            row.setSite(f.site);
            row.setEcho(f.echo);
            row.setSizeText(f.sizeText);
            row.setSizeMaxMm(f.maxMm > 0 ? BigDecimal.valueOf(f.maxMm) : null);
            row.setSizeCount(f.sizeCount);
            row.setGradeSystem(f.gradeSystem);
            row.setGradeValue(f.gradeValue);
            row.setLevel(f.level);
            row.setPatternId(f.patternId);
            row.setNegated(0);
            row.setSentence(f.sentence.length() > 500 ? f.sentence.substring(0, 500) : f.sentence);
            row.setScanVersion(ruleVersion);
            row.setCreatedAt(LocalDateTime.now());
            noduleMapper.insert(row);
        }
    }

    // ---------------- 规则解析 ----------------

    /** 检验规则行 → LabRule。 */
    private LabRule parseLab(ExamPositiveRule row) {
        try {
            LabRule r = new LabRule();
            r.name = row.getRuleName();
            r.mode = row.getMode();
            r.unit = row.getUnit() == null ? "" : row.getUnit();
            r.norefLevel = row.getNorefLevel() == null ? "" : row.getNorefLevel();
            r.level = row.getLevel() == null ? "" : row.getLevel();
            r.code = row.getRuleCode() == null ? "" : row.getRuleCode();
            r.evidence = row.getEvidence() == null ? "" : row.getEvidence();
            r.priority = row.getPriority() == null ? 100 : row.getPriority();
            if (row.getAliases() != null && !row.getAliases().isBlank()) {
                for (String a : row.getAliases().split(",")) {
                    if (!a.trim().isEmpty()) {
                        r.aliases.add(a.trim());
                    }
                }
            }
            JsonNode node = objectMapper.readTree(row.getTiersJson() == null ? "{}" : row.getTiersJson());
            if (node.has("tiers")) {
                r.tiers = readTiers(node.get("tiers"));
            }
            if (node.has("low")) {
                r.low = readTiers(node.get("low"));
            }
            if (node.has("high")) {
                r.high = readTiers(node.get("high"));
            }
            if (node.has("level") && r.level.isEmpty()) {
                r.level = node.get("level").asText();
            }
            return r;
        } catch (Exception e) {
            log.warn("[POSITIVE-RULE] 检验规则解析失败 {}：{}", row.getRuleName(), e.getMessage());
            return null;
        }
    }

    /** 影像规则行 → OrganRule。 */
    private OrganRule parseOrgan(ExamPositiveRule row) {
        try {
            OrganRule r = new OrganRule();
            r.organ = row.getRuleName();
            JsonNode node = objectMapper.readTree(row.getTiersJson() == null ? "{}" : row.getTiersJson());
            if (node.has("items")) {
                node.get("items").forEach(n -> r.items.add(n.asText()));
            }
            if (node.has("lesionWords")) {
                node.get("lesionWords").forEach(n -> r.lesionWords.add(n.asText()));
            }
            r.gradeSystem = node.path("gradeSystem").asText("");
            r.defaultLevel = node.path("defaultLevel").asText("D");
            r.evidence = row.getEvidence() == null ? "" : row.getEvidence();
            if (node.has("gradeMap")) {
                node.get("gradeMap").fields().forEachRemaining(e ->
                        r.gradeMap.put(e.getKey(), e.getValue().asText()));
            }
            if (node.has("sizeTiers")) {
                r.sizeTiers = readTiers(node.get("sizeTiers"));
            }
            if (node.has("upgrade")) {
                for (JsonNode u : node.get("upgrade")) {
                    OrganRule.UpgradeRule up = new OrganRule.UpgradeRule();
                    if (u.has("grades")) {
                        u.get("grades").forEach(n -> up.grades.add(n.asText()));
                    }
                    if (u.has("echoes")) {
                        u.get("echoes").forEach(n -> up.echoes.add(n.asText()));
                    }
                    up.minSize = u.path("minSize").asDouble(0);
                    up.level = u.path("level").asText("");
                    r.upgrade.add(up);
                }
            }
            return r;
        } catch (Exception e) {
            log.warn("[POSITIVE-RULE] 影像规则解析失败 {}：{}", row.getRuleName(), e.getMessage());
            return null;
        }
    }

    private List<RuleTier> readTiers(JsonNode arr) {
        List<RuleTier> list = new ArrayList<>();
        for (JsonNode t : arr) {
            RuleTier tier = new RuleTier();
            if (t.has("min")) {
                tier.setMin(t.get("min").asDouble());
            }
            if (t.has("max")) {
                tier.setMax(t.get("max").asDouble());
            }
            if (t.has("level")) {
                tier.setLevel(t.get("level").asText());
            }
            if (t.has("pattern")) {
                tier.setPattern(t.get("pattern").asText());
            }
            list.add(tier);
        }
        return list;
    }

    /** 默认兜底（与 positive-rules-seed.json 的 labDefaults 一致）。 */
    private PositiveRuleEngine.Defaults defaultConfig() {
        PositiveRuleEngine.Defaults d = new PositiveRuleEngine.Defaults();
        d.highRatio.add(RuleTier.high(5.0, "A"));
        d.highRatio.add(RuleTier.high(2.0, "B"));
        d.highRatio.add(RuleTier.high(1.0, "C"));
        d.lowRatio.add(RuleTier.low(0.4, "A"));
        d.lowRatio.add(RuleTier.low(0.7, "B"));
        d.lowRatio.add(RuleTier.low(0.9, "C"));
        d.qual.add(RuleTier.regex("^(\\+\\+\\+\\+|\\+\\+\\+|3\\+|4\\+)$", "B"));
        d.qual.add(RuleTier.regex("^(\\+\\+|2\\+)$", "B"));
        d.qual.add(RuleTier.regex("^(\\+|1\\+|阳性|检出|可见|异常|反应性|±|\\+-)$", "C"));
        return d;
    }

    /** 空引擎（规则表为空时使用，全部走默认兜底）。 */
    private static PositiveRuleEngine emptyEngine() {
        PositiveRuleEngine.Defaults d = new PositiveRuleEngine.Defaults();
        d.highRatio.add(RuleTier.high(5.0, "A"));
        d.highRatio.add(RuleTier.high(2.0, "B"));
        d.highRatio.add(RuleTier.high(1.0, "C"));
        d.lowRatio.add(RuleTier.low(0.4, "A"));
        d.lowRatio.add(RuleTier.low(0.7, "B"));
        d.lowRatio.add(RuleTier.low(0.9, "C"));
        return new PositiveRuleEngine(new ArrayList<>(), d, new ArrayList<>());
    }
}
