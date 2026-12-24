package com.hms.service.rule;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 影像文本尺寸抽取器：从超声 / 放射的"影像所见"里抽出结节、尺寸、分级、回声、部位。
 *
 * <p>规则来源：B超 13,142 条 + 放射 8,902 条阳性记录实测。五类坑必须处理：
 * ① 尺寸几乎只在"所见"里，结论没有；② 否定句占 26.4%，但"无回声结节"是伪否定；
 * ③ 层厚/建议复查里的数字不是结节；④ 多径写法 12×9mm、2-4mm 混用；
 * ⑤ 分级写法 C-TIRADS 4A类、BI-RADS：4a 不统一。</p>
 *
 * @author hms
 */
public final class NoduleSizeExtractor {

    /** 病灶词 */
    private static final List<String> LESION_WORDS = Arrays.asList(
            "结节", "肿块", "占位", "团块", "结石", "息肉", "囊肿", "肌瘤", "增生", "隆起", "磨玻璃影");

    /** 排除词：命中则不当作结节 */
    private static final List<String> EXCLUDE_WORDS = Arrays.asList(
            "层厚", "间距", "距体表", "进针", "深度", "建议", "随访", "复查", "术后", "切除后",
            "对比剂", "探头", "扫描范围", "未扫及");

    /** 否定词 */
    private static final List<String> NEG_WORDS = Arrays.asList(
            "未见", "未探及", "未发现", "未显示", "消失", "不考虑", "排除", "否认", "无");

    /** 伪否定白名单：含"无"但其实是阳性描述 */
    private static final List<String> PSEUDO_NEG = Arrays.asList(
            "无回声", "无血流", "无明显", "无异常", "无肿大", "无增大", "无受限", "无粘连", "无钙化");

    /** 回声/密度词 */
    private static final List<String> ECHO_WORDS = Arrays.asList(
            "低回声", "高回声", "等回声", "无回声", "混合回声", "强回声", "磨玻璃", "实性", "囊性", "囊实性");

    private static final String U = "(mm|MM|Mm|毫米|cm|CM|Cm|厘米)";

    /** P1 三径 */
    private static final Pattern P1 = Pattern.compile(
            "(\\d+(?:\\.\\d+)?)\\s*[×xX*]\\s*(\\d+(?:\\.\\d+)?)\\s*[×xX*]\\s*(\\d+(?:\\.\\d+)?)\\s*" + U);

    /** P2 双径 */
    private static final Pattern P2 = Pattern.compile(
            "(\\d+(?:\\.\\d+)?)\\s*[×xX*]\\s*(\\d+(?:\\.\\d+)?)\\s*" + U);

    /** P3 带关键字的单值 */
    private static final Pattern P3 = Pattern.compile(
            "(?:大小|直径|长径|厚度|宽|深|范围)\\s*(?:约|为|:)?\\s*(\\d+(?:\\.\\d+)?)\\s*" + U);

    /** P4 区间 */
    private static final Pattern P4 = Pattern.compile(
            "(\\d+(?:\\.\\d+)?)\\s*[-~至]\\s*(\\d+(?:\\.\\d+)?)\\s*" + U);

    /** P5 裸数字+单位（低置信，最后兜底） */
    private static final Pattern P5 = Pattern.compile("(\\d+(?:\\.\\d+)?)\\s*" + U);

    /** 分级：C-TIRADS 4A类 / BI-RADS：4a / Lung-RADS 3 */
    private static final Pattern GRADE = Pattern.compile(
            "(?i)(C-?TIRADS|TI-?RADS|BI-?RADS|Lung-?RADS)\\s*[:：]?\\s*([0-6])\\s*([ABCX])?");

    private NoduleSizeExtractor() {
    }

    /**
     * 抽取一条影像文本里的全部结节候选（不含器官规则判定）。
     *
     * @param text 影像所见/报告文本
     * @return 结节候选列表
     */
    public static List<NoduleFinding> extract(String text) {
        List<NoduleFinding> out = new ArrayList<>();
        if (text == null || text.isEmpty()) {
            return out;
        }
        String norm = normalize(text);
        for (String sentence : norm.split("[。;；\\n\\r]")) {
            String s = sentence.trim();
            if (s.isEmpty() || containsAny(s, EXCLUDE_WORDS)) {
                continue;
            }
            int lesionIdx = indexOfAny(s, LESION_WORDS);
            if (lesionIdx < 0) {
                continue;
            }
            SizeHit size = matchSize(s);
            String[] grade = matchGrade(s);
            if (size == null && grade == null) {
                continue;
            }
            NoduleFinding f = new NoduleFinding();
            f.sentence = s;
            f.negated = isNegated(s, lesionIdx);
            f.echo = firstOf(s, ECHO_WORDS);
            f.site = siteOf(s, lesionIdx);
            if (size != null) {
                f.sizeText = size.text;
                f.maxMm = size.maxMm;
                f.sizeCount = size.count;
                f.patternId = size.patternId;
            }
            if (grade != null) {
                f.gradeSystem = grade[0];
                f.gradeValue = grade[1];
            }
            out.add(f);
        }
        return out;
    }

    /** 文本归一：全角括号/冒号、乘号统一。 */
    private static String normalize(String text) {
        return text.replace('（', '(').replace('）', ')')
                .replace('：', ':').replace('０', '0').replace('１', '1').replace('２', '2')
                .replace('３', '3').replace('４', '4').replace('５', '5').replace('６', '6')
                .replace('７', '7').replace('８', '8').replace('９', '9');
    }

    /** 尺寸命中结果。 */
    private static final class SizeHit {
        String text;
        double maxMm;
        int count;
        String patternId;
    }

    private static SizeHit matchSize(String s) {
        Matcher m = P1.matcher(s);
        if (m.find()) {
            return build(m, 3, "P1", 1, 2, 3);
        }
        m = P2.matcher(s);
        if (m.find()) {
            return build(m, 2, "P2", 1, 2);
        }
        m = P3.matcher(s);
        if (m.find()) {
            return build(m, 1, "P3", 1);
        }
        m = P4.matcher(s);
        if (m.find()) {
            return build(m, 2, "P4", 1, 2);
        }
        m = P5.matcher(s);
        if (m.find()) {
            return build(m, 1, "P5", 1);
        }
        return null;
    }

    /** 按分组构造尺寸（组号依次是各维度数值，最后一个组是单位）。 */
    private static SizeHit build(Matcher m, int dims, String patternId, int... groups) {
        double max = 0;
        SizeHit hit = new SizeHit();
        for (int g : groups) {
            double v = Double.parseDouble(m.group(g));
            max = Math.max(max, v);
        }
        String unit = m.group(m.groupCount());
        if (unit.startsWith("c") || unit.startsWith("C") || unit.equals("厘米")) {
            max = max * 10;
        }
        hit.text = m.group(0).trim();
        hit.maxMm = max;
        hit.count = dims;
        hit.patternId = patternId;
        return hit;
    }

    /** 分级解析：返回 [体系, 值]，值形如 4A。 */
    private static String[] matchGrade(String s) {
        Matcher m = GRADE.matcher(s);
        if (m.find()) {
            String sys = m.group(1).toUpperCase().replace("-", "-");
            String value = m.group(2) + (m.group(3) == null ? "" : m.group(3).toUpperCase());
            return new String[]{sys, value};
        }
        return null;
    }

    /** 否定判定：病灶词前 12 字内出现否定词，且不是伪否定。 */
    private static boolean isNegated(String s, int lesionIdx) {
        int from = Math.max(0, lesionIdx - 12);
        String prefix = s.substring(from, lesionIdx);
        if (containsAny(s, PSEUDO_NEG)) {
            return false;
        }
        return containsAny(prefix, NEG_WORDS);
    }

    /** 部位：病灶词之前的描述片段，剔除尺寸与回声词后取末 10 字。 */
    private static String siteOf(String s, int lesionIdx) {
        String prefix = s.substring(0, lesionIdx).replaceAll("[，,、:：\\s]", "");
        prefix = prefix.replaceAll("\\d+(\\.\\d+)?\\s*[×xX*]\\s*\\d+(\\.\\d+)?\\s*(mm|MM|cm|CM|毫米|厘米)?", "");
        prefix = prefix.replaceAll("\\d+(\\.\\d+)?\\s*(mm|MM|cm|CM|毫米|厘米)", "");
        for (String e : ECHO_WORDS) {
            prefix = prefix.replace(e, "");
        }
        prefix = prefix.replace("大小约", "").replace("大小", "").replace("约", "");
        prefix = prefix.replaceAll("^(见|探及|可探及|可见|发现|显示)", "");
        prefix = prefix.replaceAll("(见|探及|可探及|可见|发现|显示)$", "");
        if (prefix.length() > 10) {
            prefix = prefix.substring(prefix.length() - 10);
        }
        return prefix;
    }

    private static boolean containsAny(String s, List<String> words) {
        for (String w : words) {
            if (s.contains(w)) {
                return true;
            }
        }
        return false;
    }

    private static int indexOfAny(String s, List<String> words) {
        int best = -1;
        for (String w : words) {
            int i = s.indexOf(w);
            if (i >= 0 && (best < 0 || i < best)) {
                best = i;
            }
        }
        return best;
    }

    private static String firstOf(String s, List<String> words) {
        for (String w : words) {
            if (s.contains(w)) {
                return w;
            }
        }
        return "";
    }
}
