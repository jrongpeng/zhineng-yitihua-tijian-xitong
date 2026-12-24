package com.hms.service.rule;

import java.util.ArrayList;
import java.util.List;

/**
 * 判定输出：级别 + 依据 + 命中说明（影像项目附带结节明细）。
 *
 * @author hms
 */
public class RuleVerdict {

    /** 项目名 */
    public String itemName = "";

    /** 级别 A/B/C/D，空=正常 */
    public String level = "";

    /** 倍数（数值项） */
    public Double ratio;

    /** 命中的规则分支，如 item:ratio_high / nodule:甲状腺 */
    public String hitRule = "";

    /** 判定说明（写入 exam_positive.judge_rule） */
    public String reason = "";

    /** 影像结节明细 */
    public List<NoduleFinding> findings = new ArrayList<>();

    /** 是否走了兜底（用于未命中清单与复核） */
    public boolean fallback;

    /**
     * 级别严重度比较：A 最严重，空最轻。
     *
     * @param a 级别
     * @param b 级别
     * @return 更严重的一个
     */
    public static String worst(String a, String b) {
        int ra = rank(a);
        int rb = rank(b);
        return ra <= rb ? a : b;
    }

    /**
     * 级别等级值，越小越严重；空返回 99。
     *
     * @param level 级别
     * @return 等级值
     */
    public static int rank(String level) {
        if (level == null || level.isEmpty()) {
            return 99;
        }
        switch (level) {
            case "A":
                return 1;
            case "B":
                return 2;
            case "C":
                return 3;
            case "D":
                return 4;
            default:
                return 99;
        }
    }

    /**
     * 级别中文名。
     *
     * @param level 级别
     * @return 中文名
     */
    public static String levelName(String level) {
        if (level == null || level.isEmpty()) {
            return "正常";
        }
        switch (level) {
            case "A":
                return "危急";
            case "B":
                return "高危";
            case "C":
                return "中危";
            case "D":
                return "低危";
            default:
                return "正常";
        }
    }
}
