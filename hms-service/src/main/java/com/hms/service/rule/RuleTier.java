package com.hms.service.rule;

/**
 * 规则档位：高侧用 min（值 &gt;= min 命中），低侧用 max（值 &lt;= max 命中），
 * 定性项目用 pattern 匹配结果原文。数组顺序由配置保证"从重到轻"。
 *
 * @author hms
 */
public class RuleTier {

    /** 高侧下界 */
    private Double min;

    /** 低侧上界 */
    private Double max;

    /** 级别 A/B/C/D */
    private String level;

    /** 定性正则 */
    private String pattern;

    public RuleTier() {
    }

    public RuleTier(Double min, Double max, String level, String pattern) {
        this.min = min;
        this.max = max;
        this.level = level;
        this.pattern = pattern;
    }

    /** 高侧档位快捷构造。 */
    public static RuleTier high(double min, String level) {
        return new RuleTier(min, null, level, null);
    }

    /** 低侧档位快捷构造。 */
    public static RuleTier low(double max, String level) {
        return new RuleTier(null, max, level, null);
    }

    /** 定性档位快捷构造。 */
    public static RuleTier regex(String pattern, String level) {
        return new RuleTier(null, null, level, pattern);
    }

    public Double getMin() {
        return min;
    }

    public void setMin(Double min) {
        this.min = min;
    }

    public Double getMax() {
        return max;
    }

    public void setMax(Double max) {
        this.max = max;
    }

    public String getLevel() {
        return level;
    }

    public void setLevel(String level) {
        this.level = level;
    }

    public String getPattern() {
        return pattern;
    }

    public void setPattern(String pattern) {
        this.pattern = pattern;
    }
}
