package com.hms.service.rule;

import java.util.ArrayList;
import java.util.List;

/**
 * 检验项目规则。mode 取值：
 * ratio_high 超上限倍数（值/上限）、ratio_low 低于下限倍数（值/下限）、
 * abs_high 绝对值高侧、abs_low 绝对值低侧、abs_both 双端、
 * qual_plus 定性 ±/＋/＋＋、qual_positive 定性阳性（含数值型但语义定性，如 HBsAg）。
 *
 * <p>纯数据载体，字段直读（字段名与 positive-rules-seed.json 一致）。</p>
 *
 * @author hms
 */
public class LabRule {

    /** 项目名 */
    public String name = "";

    /** 别名 */
    public List<String> aliases = new ArrayList<>();

    /** 算法 */
    public String mode = "";

    /** 单位 */
    public String unit = "";

    /** 缺参考范围时的默认级别 */
    public String norefLevel = "";

    /** 定性阳性固定级别 */
    public String level = "";

    /** 阈值（ratio / abs_high / abs_low / qual_plus） */
    public List<RuleTier> tiers = new ArrayList<>();

    /** abs_both 低值档 */
    public List<RuleTier> low = new ArrayList<>();

    /** abs_both 高值档 */
    public List<RuleTier> high = new ArrayList<>();

    /** 阈值依据 */
    public String evidence = "";

    /** 项目编码（可空，优先匹配） */
    public String code = "";

    /** 优先级，数字小者优先 */
    public int priority = 100;
}
