package com.hms.service.rule;

/**
 * 单个结节命中结果。
 *
 * @author hms
 */
public class NoduleFinding {

    /** 器官 */
    public String organ = "";

    /** 具体部位 */
    public String site = "";

    /** 回声/密度 */
    public String echo = "";

    /** 尺寸原文 */
    public String sizeText = "";

    /** 最大径(mm) */
    public double maxMm;

    /** 测量维度个数 */
    public int sizeCount;

    /** 分级体系 */
    public String gradeSystem = "";

    /** 分级值 */
    public String gradeValue = "";

    /** 判定级别，空=不报 */
    public String level = "";

    /** 命中的尺寸模式 */
    public String patternId = "";

    /** 是否否定句 */
    public boolean negated;

    /** 命中的原句 */
    public String sentence = "";
}
