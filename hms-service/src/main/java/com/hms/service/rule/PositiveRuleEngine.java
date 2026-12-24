package com.hms.service.rule;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 阳性判定引擎（纯 Java，无 Spring 依赖，可直接单测）。
 *
 * <p>检验：倍数法 / 绝对切点法 / 定性映射法 + 默认兜底；
 * 影像：结节尺寸 + TIRADS/BI-RADS 分级 + 器官升级规则。</p>
 *
 * <p>三条硬约束：① 档位数组必须从重到轻、命中即返回；② 高侧用 min、低侧用 max，不可混用；
 * ③ 倍数项目的阈值是倍数不是绝对值。</p>
 *
 * @author hms
 */
public class PositiveRuleEngine {

    /** 未配置项目走这套默认规则 */
    public static class Defaults {
        /** 超上限倍数 */
        public List<RuleTier> highRatio = new ArrayList<>();
        /** 低于下限倍数 */
        public List<RuleTier> lowRatio = new ArrayList<>();
        /** 定性 */
        public List<RuleTier> qual = new ArrayList<>();
    }

    private final List<LabRule> labRules;
    private final Defaults defaults;
    private final List<OrganRule> organRules;

    private final Map<String, LabRule> byCode = new HashMap<>();
    private final Map<String, LabRule> byName = new HashMap<>();
    private final List<Map.Entry<String, LabRule>> byAlias = new ArrayList<>();
    private final Map<String, Pattern> qualPatternCache = new HashMap<>();
    private final Map<String, String> organKeyword = new LinkedHashMap<>();
    private final Pattern numberPrefix = Pattern.compile("^[<>≤≥]=?\\s*(-?[0-9.]+)$");
    private final Pattern numberPlain = Pattern.compile("^(-?[0-9.]+)$");
    private final Pattern range = Pattern.compile("^([0-9.]+)\\s*-\\s*([0-9.]+)$");
    private final Pattern oneSided = Pattern.compile("^[<>≤≥]=?\\s*([0-9.]+)$");

    /**
     * 构造引擎。
     *
     * @param labRules   检验规则
     * @param defaults   默认兜底
     * @param organRules 影像器官规则
     */
    public PositiveRuleEngine(List<LabRule> labRules, Defaults defaults, List<OrganRule> organRules) {
        this.labRules = labRules == null ? new ArrayList<>() : labRules;
        this.defaults = defaults == null ? new Defaults() : defaults;
        this.organRules = organRules == null ? new ArrayList<>() : organRules;

        for (LabRule r : this.labRules) {
            if (r.code != null && !r.code.isEmpty()) {
                byCode.put(r.code.toUpperCase(), r);
            }
            byName.put(norm(r.name), r);
            for (String a : r.aliases) {
                if (a != null && !a.trim().isEmpty()) {
                    byAlias.add(Map.entry(norm(a), r));
                }
            }
        }
        byAlias.sort((x, y) -> y.getKey().length() - x.getKey().length());

        organKeyword.put("甲状腺", "甲状腺");
        organKeyword.put("乳腺", "乳腺");
        organKeyword.put("乳", "乳腺");
        organKeyword.put("肺", "肺");
        organKeyword.put("胆囊", "胆囊");
        organKeyword.put("胆", "胆囊");
        organKeyword.put("肝", "肝");
        organKeyword.put("肾", "肾");
        organKeyword.put("子宫", "子宫附件");
        organKeyword.put("卵巢", "子宫附件");
        organKeyword.put("附件", "子宫附件");
        organKeyword.put("前列腺", "前列腺");
    }

    // ==================== 检验 ====================

    /**
     * 检验结果判定。
     *
     * @param itemCode  项目编码，可空
     * @param itemName  项目名称
     * @param resultText 结果原文
     * @param numeric   已解析数值，可空
     * @param refLow    参考下限，可空
     * @param refHigh   参考上限，可空
     * @param refText   参考范围原文，可空
     * @return 判定结果
     */
    public RuleVerdict gradeLab(String itemCode, String itemName, String resultText,
                                Double numeric, Double refLow, Double refHigh, String refText) {
        RuleVerdict v = new RuleVerdict();
        v.itemName = itemName;
        LabRule rule = find(itemCode, itemName);

        Double lo = refLow;
        Double hi = refHigh;
        if (lo == null && hi == null) {
            Double[] parsed = parseRef(refText);
            lo = parsed[0];
            hi = parsed[1];
        }

        String text = resultText == null ? "" : resultText.trim();
        Double value = numeric != null ? numeric : toNumber(text);

        // 定性阳性（含数值型但语义定性）
        if (rule != null && "qual_positive".equals(rule.mode)) {
            if (value != null && value == 0d) {
                v.reason = rule.name + " 结果为 0，按阴性处理";
                return v;
            }
            return fill(v, rule.level, "item:qual_positive", rule.name + " 定性阳性");
        }

        // 定性 ±/＋
        if (rule != null && "qual_plus".equals(rule.mode)) {
            String lv = qualLevel(rule.tiers, text);
            if (!lv.isEmpty()) {
                return fill(v, lv, "item:qual", rule.name + " 定性「" + text + "」");
            }
            v.fallback = true;
            return fill(v, "C", "item:qual_default", rule.name + " 定性值未在映射表内，按 C 兜底");
        }

        if (value != null) {
            // 绝对切点
            if (rule != null && ("abs_high".equals(rule.mode) || "abs_low".equals(rule.mode)
                    || "abs_both".equals(rule.mode))) {
                List<RuleTier> high = "abs_both".equals(rule.mode) ? rule.high : rule.tiers;
                List<RuleTier> low = "abs_both".equals(rule.mode) ? rule.low : rule.tiers;
                if (hi != null && value > hi) {
                    String lv = hitHigh(high, value);
                    if (lv.isEmpty()) {
                        v.fallback = true;
                        return fill(v, "C", "item:abs_high_default", rule.name + " 超上限但未配该档，按 C 兜底");
                    }
                    return fill(v, lv, "item:abs_high", String.format("%s=%.4g > 上限%.4g", rule.name, value, hi));
                }
                if (lo != null && value < lo) {
                    String lv = hitLow(low, value);
                    if (lv.isEmpty()) {
                        v.fallback = true;
                        return fill(v, "C", "item:abs_low_default", rule.name + " 低于下限但未配该档，按 C 兜底");
                    }
                    return fill(v, lv, "item:abs_low", String.format("%s=%.4g < 下限%.4g", rule.name, value, lo));
                }
                if (lo == null && hi == null) {
                    String lv = hitHigh(high, value);
                    v.fallback = lv.isEmpty();
                    return fill(v, lv.isEmpty() ? "C" : lv, "item:abs_noref", rule.name + " 无参考值，按切点判定");
                }
                v.reason = "在参考范围内";
                return v;
            }

            // 倍数-高
            if (rule != null && "ratio_high".equals(rule.mode)) {
                if (hi == null || hi == 0d) {
                    if (!rule.norefLevel.isEmpty()) {
                        v.fallback = true;
                        return fill(v, rule.norefLevel, "item:noref", rule.name + " 缺参考上限，按项目默认");
                    }
                    v.fallback = true;
                    return fill(v, "C", "no_ref", rule.name + " 缺参考上限，按 C 兜底");
                }
                double ratio = value / hi;
                v.ratio = round2(ratio);
                String lv = hitHigh(rule.tiers, ratio);
                if (lv.isEmpty()) {
                    v.reason = "未达最低异常倍数";
                    return v;
                }
                return fill(v, lv, "item:ratio_high",
                        String.format("%s=%.4g 为上限%.4g 的 %.2f 倍", rule.name, value, hi, ratio));
            }

            // 倍数-低
            if (rule != null && "ratio_low".equals(rule.mode)) {
                if (lo == null || lo == 0d) {
                    if (!rule.norefLevel.isEmpty()) {
                        v.fallback = true;
                        return fill(v, rule.norefLevel, "item:noref", rule.name + " 缺参考下限，按项目默认");
                    }
                    v.fallback = true;
                    return fill(v, "C", "no_ref", rule.name + " 缺参考下限，按 C 兜底");
                }
                double ratio = value / lo;
                v.ratio = round2(ratio);
                String lv = hitLow(rule.tiers, ratio);
                if (lv.isEmpty()) {
                    v.reason = "未达最低异常倍数";
                    return v;
                }
                return fill(v, lv, "item:ratio_low",
                        String.format("%s=%.4g 为下限%.4g 的 %.2f 倍", rule.name, value, lo, ratio));
            }

            // 默认倍数兜底
            if (hi != null && value > hi) {
                double ratio = value / hi;
                v.ratio = round2(ratio);
                String lv = hitHigh(defaults.highRatio, ratio);
                v.fallback = true;
                if (lv.isEmpty()) {
                    v.reason = "未达默认异常倍数";
                    return v;
                }
                return fill(v, lv, "default:high", String.format("未配置项目，默认 %.2f×", ratio));
            }
            if (lo != null && value < lo) {
                double ratio = lo == 0d ? 0 : value / lo;
                v.ratio = round2(ratio);
                String lv = hitLow(defaults.lowRatio, ratio);
                v.fallback = true;
                if (lv.isEmpty()) {
                    v.reason = "未达默认异常倍数";
                    return v;
                }
                return fill(v, lv, "default:low", String.format("未配置项目，默认低值 %.2f×", ratio));
            }
            v.reason = "在参考范围内";
            return v;
        }

        // 文本型且项目未配置定性
        for (RuleTier t : defaults.qual) {
            if (t.getPattern() != null && Pattern.compile(t.getPattern()).matcher(text).find()) {
                v.fallback = true;
                return fill(v, t.getLevel(), "default:qual", "未配置项目，默认定性「" + text + "」");
            }
        }
        v.fallback = true;
        return fill(v, "C", "default:qual", "文本结果无法解析，按 C 兜底");
    }

    // ==================== 影像 ====================

    /**
     * 影像结节扫描。
     *
     * @param itemCode 项目编码，可空
     * @param itemName 项目名称
     * @param text     影像所见/报告文本
     * @return 判定结果（含结节明细）
     */
    public RuleVerdict scanImaging(String itemCode, String itemName, String text) {
        RuleVerdict v = new RuleVerdict();
        v.itemName = itemName;
        if (text == null || text.isEmpty()) {
            return v;
        }
        List<NoduleFinding> findings = NoduleSizeExtractor.extract(text);
        String worst = "";
        StringBuilder sb = new StringBuilder();
        for (NoduleFinding f : findings) {
            OrganRule organ = resolveOrgan(itemName, f.sentence);
            if (organ != null) {
                f.organ = organ.organ;
                f.gradeSystem = f.gradeSystem.isEmpty() ? organ.gradeSystem : f.gradeSystem;
                f.level = levelOf(organ, f);
            }
            if (f.level.isEmpty()) {
                continue;
            }
            worst = RuleVerdict.worst(worst, f.level);
            if (sb.length() > 0) {
                sb.append("；");
            }
            sb.append(f.organ).append(f.level).append('(')
                    .append(f.gradeValue.isEmpty() ? "尺寸" : f.gradeValue).append(' ')
                    .append(f.maxMm > 0 ? trimNum(f.maxMm) + "mm" : "无尺寸").append(')');
        }
        v.findings = findings;
        v.level = worst;
        if (!worst.isEmpty()) {
            v.hitRule = "nodule:" + (findings.isEmpty() ? "" : findings.get(0).organ);
            v.reason = "影像结节：" + sb;
        }
        return v;
    }

    /** 单条结节定级：分级与尺寸取更严重者，再应用升级规则与兜底。 */
    private String levelOf(OrganRule organ, NoduleFinding f) {
        String level = "";
        if (!f.gradeValue.isEmpty() && organ.gradeMap != null) {
            String g = organ.gradeMap.get(f.gradeValue);
            if (g == null) {
                g = organ.gradeMap.get(f.gradeValue.toUpperCase());
            }
            if (g != null) {
                level = g;
            }
        }
        if (f.maxMm > 0) {
            level = RuleVerdict.worst(level, hitHigh(organ.sizeTiers, f.maxMm));
        }
        for (OrganRule.UpgradeRule up : organ.upgrade) {
            boolean gradeOk = up.grades.isEmpty() || up.grades.contains(f.gradeValue);
            boolean echoOk = up.echoes.isEmpty() || echoesHit(up.echoes, f.echo);
            boolean sizeOk = f.maxMm > 0 && f.maxMm >= up.minSize;
            if (gradeOk && echoOk && sizeOk) {
                level = RuleVerdict.worst(level, up.level);
            }
        }
        if (level.isEmpty() && (!f.gradeValue.isEmpty() || f.maxMm >= 5)) {
            level = organ.defaultLevel;
        }
        return level;
    }

    private boolean echoesHit(List<String> echoes, String echo) {
        for (String e : echoes) {
            if (e != null && echo != null && echo.contains(e)) {
                return true;
            }
        }
        return false;
    }

    /** 器官判定：先看句子里的器官词，再看项目名。 */
    private OrganRule resolveOrgan(String itemName, String sentence) {
        for (Map.Entry<String, String> e : organKeyword.entrySet()) {
            if (sentence.contains(e.getKey())) {
                OrganRule r = byOrganName(e.getValue());
                if (r != null) {
                    return r;
                }
            }
        }
        if (itemName != null) {
            for (OrganRule r : organRules) {
                for (String item : r.items) {
                    if (item != null && !item.isEmpty() && itemName.contains(item)) {
                        return r;
                    }
                }
            }
            for (OrganRule r : organRules) {
                if (itemName.contains(r.organ)) {
                    return r;
                }
            }
        }
        return null;
    }

    private OrganRule byOrganName(String organ) {
        for (OrganRule r : organRules) {
            if (r.organ.equals(organ)) {
                return r;
            }
        }
        return null;
    }

    // ==================== 工具 ====================

    private LabRule find(String itemCode, String itemName) {
        if (itemCode != null && !itemCode.isEmpty()) {
            LabRule r = byCode.get(itemCode.toUpperCase());
            if (r != null) {
                return r;
            }
        }
        String n = norm(itemName);
        LabRule r = byName.get(n);
        if (r != null) {
            return r;
        }
        for (Map.Entry<String, LabRule> e : byAlias) {
            if (n.contains(e.getKey())) {
                return e.getValue();
            }
        }
        return null;
    }

    private static String norm(String s) {
        if (s == null) {
            return "";
        }
        return s.replace(" ", "").replace("\t", "")
                .replace("（", "").replace("）", "")
                .replace("(", "").replace(")", "")
                .replace("-", "").replace("－", "").replace("_", "")
                .replace("　", "").toLowerCase();
    }

    private Double toNumber(String s) {
        if (s == null) {
            return null;
        }
        String t = s.trim().replace(",", "").replace("，", "");
        if (t.isEmpty()) {
            return null;
        }
        try {
            Matcher m = numberPrefix.matcher(t);
            if (m.matches()) {
                return Double.parseDouble(m.group(1));
            }
            if (numberPlain.matcher(t).matches()) {
                return Double.parseDouble(t);
            }
        } catch (Exception ignore) {
            return null;
        }
        return null;
    }

    /**
     * 解析参考范围原文。
     *
     * @param refText 参考范围，如 57-110、&lt;9.00、≤7
     * @return [下限, 上限]，缺的一侧为 null
     */
    public Double[] parseRef(String refText) {
        Double[] out = new Double[]{null, null};
        if (refText == null) {
            return out;
        }
        String s = refText.trim().replace("－", "-").replace("—", "-").replace("~", "-").replace("～", "-");
        if (s.isEmpty()) {
            return out;
        }
        try {
            Matcher m = range.matcher(s);
            if (m.matches()) {
                out[0] = Double.parseDouble(m.group(1));
                out[1] = Double.parseDouble(m.group(2));
                return out;
            }
            Matcher o = oneSided.matcher(s);
            if (o.matches()) {
                double x = Double.parseDouble(o.group(1));
                if (s.startsWith(">")) {
                    out[0] = x;
                } else {
                    out[1] = x;
                }
            }
        } catch (Exception ignore) {
            return out;
        }
        return out;
    }

    /** 高侧：tiers 从重到轻，v &gt;= min 命中。 */
    private String hitHigh(List<RuleTier> tiers, double v) {
        if (tiers == null) {
            return "";
        }
        for (RuleTier t : tiers) {
            if (t.getMin() != null && v >= t.getMin()) {
                return t.getLevel();
            }
        }
        return "";
    }

    /** 低侧：tiers 从重到轻，v &lt;= max 命中。 */
    private String hitLow(List<RuleTier> tiers, double v) {
        if (tiers == null) {
            return "";
        }
        for (RuleTier t : tiers) {
            if (t.getMax() != null && v <= t.getMax()) {
                return t.getLevel();
            }
        }
        return "";
    }

    private String qualLevel(List<RuleTier> tiers, String text) {
        for (RuleTier t : tiers) {
            if (t.getPattern() == null) {
                continue;
            }
            Pattern p = qualPatternCache.computeIfAbsent(t.getPattern(), Pattern::compile);
            if (p.matcher(text).find()) {
                return t.getLevel();
            }
        }
        return "";
    }

    private RuleVerdict fill(RuleVerdict v, String level, String hitRule, String reason) {
        v.level = level == null ? "" : level;
        v.hitRule = hitRule;
        v.reason = reason;
        return v;
    }

    private static double round2(double x) {
        return Math.round(x * 100) / 100.0;
    }

    private static String trimNum(double x) {
        return x == Math.rint(x) ? String.valueOf((long) x) : String.valueOf(x);
    }
}
