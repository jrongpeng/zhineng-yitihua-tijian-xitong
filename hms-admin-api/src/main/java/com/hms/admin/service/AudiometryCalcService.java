package com.hms.admin.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 电测听（纯音听阈）计算与自动结论。
 *
 * <p>口径对齐老体检系统（physicalsystem / Medicare）长沙院区配置
 * {@code BSR_HOSPITAL_CONFIG = 2}，即 calculationBSRDataByAir2 / calculationBSRDataByBone2
 * + getResultNormal（普通体检）/ getResult（职业病：岗前、在岗、离岗）两条结论链。</p>
 *
 * <pre>
 * 1. 修正值 = 原始听阈 − 年龄修正值（GB/T 7582，按性别与年龄段，500/1k/2k/3k/4k/6k 六频）
 * 2. 单耳语频平均修正 = round((c500 + c1k + c2k) / 3)          —— 只对已录频率取均
 * 3. 单耳语频最高修正 = max(c500, c1k, c2k)
 * 4. 单耳高频最高修正 = max(c3k, c4k, c6k)
 * 5. 单耳加权修正     = round(语频平均修正 × 0.9 + c4k × 0.1)
 * 6. 单耳平均值       = round(mean(原始 250 / 500 / 1k / 2k))
 * 7. 单耳加权（不修正）= round(单耳平均值 × 0.9 + 原始 4k × 0.1)
 * 8. 双耳语频平均修正 = round(Σ 两耳已录语频修正 / 个数)
 * 9. 双耳高频平均修正 = round(Σ 两耳已录高频修正 / 个数)
 * 10. 双耳高频平均（不修正）= round(mean(两耳 3k / 4k / 6k / 8k 已录原始值))
 * 11. 结论：语频听阈 &gt; 25dB、双耳语频平均修正 ≥ 40dB 等阈值触发（见 getResultNormal / getOccResult）
 * 12. 分级：按双耳语频平均修正 ≤25 正常 / 26-40 轻度 / 41-55 中度 / 56-70 中重度 / 71-90 重度 / &gt;90 极重度
 * </pre>
 */
@Service
public class AudiometryCalcService {

    /** 频率列（按显示顺序）。 */
    public static final List<Integer> FREQS = List.of(125, 250, 500, 1000, 2000, 3000, 4000, 6000, 8000);
    /** 语频（计算平均/最高用）。 */
    private static final int[] SPEECH = {500, 1000, 2000};
    /** 高频（计算最高/平均用）。 */
    private static final int[] HIGH = {3000, 4000, 6000};

    private static final BigDecimal TWENTY_FIVE = new BigDecimal(25);

    private final JdbcTemplate jdbc;

    public AudiometryCalcService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // ==================== 年龄修正值 ====================

    /**
     * 取年龄修正值。
     *
     * @param age     年龄
     * @param sexFlag 1男 2女
     * @return 含 500/1000/2000/3000/4000/6000 六个键；无匹配年龄段时取该性别最大年龄段兜底
     */
    public Map<String, Object> ageCorrection(Integer age, String sexFlag) {
        int sex = "2".equals(String.valueOf(sexFlag)) || "女".equals(String.valueOf(sexFlag)) ? 2 : 1;
        int a = age == null ? 0 : age;
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT min_age AS minAge, max_age AS maxAge, corr_500 AS c500, corr_1000 AS c1000,"
                        + " corr_2000 AS c2000, corr_3000 AS c3000, corr_4000 AS c4000, corr_6000 AS c6000"
                        + " FROM bsr_age_correction WHERE sex_limit = ? ORDER BY min_age ASC", sex);
        if (rows.isEmpty()) return zeroCorrection();
        Map<String, Object> hit = null;
        for (Map<String, Object> r : rows) {
            int min = num(r.get("minAge"), 0);
            int max = num(r.get("maxAge"), 200);
            if (a >= min && a <= max) {
                hit = r;
                break;
            }
        }
        // 老系统女 70 岁以上无配置行，这里取该性别最大年龄段兜底，避免计算报错
        if (hit == null) hit = rows.get(rows.size() - 1);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("500", num(hit.get("c500"), 0));
        out.put("1000", num(hit.get("c1000"), 0));
        out.put("2000", num(hit.get("c2000"), 0));
        out.put("3000", num(hit.get("c3000"), 0));
        out.put("4000", num(hit.get("c4000"), 0));
        out.put("6000", num(hit.get("c6000"), 0));
        out.put("minAge", num(hit.get("minAge"), 0));
        out.put("maxAge", num(hit.get("maxAge"), 200));
        return out;
    }

    private Map<String, Object> zeroCorrection() {
        Map<String, Object> out = new LinkedHashMap<>();
        for (String k : List.of("500", "1000", "2000", "3000", "4000", "6000")) out.put(k, 0);
        return out;
    }

    // ==================== 主计算 ====================

    /**
     * 按原始听阈计算全部派生值与自动结论。
     *
     * <p>入参：age（Integer）、sexFlag（"1"/"2"）、examType（普通/岗前/在岗/离岗）、
     * conductive（是/否）、noiseYears（Number，接噪工龄）、
     * airL/airR/boneL/boneR（Map，键为频率字符串 "125".."8000"，值为听阈整数，未录不传或传 null）。</p>
     */
    public Map<String, Object> calculate(Map<String, Object> in) {
        Integer age = toInt(in.get("age"));
        String sexFlag = str(in.get("sexFlag"));
        String examType = str(in.get("examType"));
        boolean conductive = "是".equals(str(in.get("conductive")));
        Integer noiseYears = toInt(in.get("noiseYears"));

        Map<String, Object> corr = ageCorrection(age, sexFlag);
        Map<Integer, Integer> airL = readEar(in.get("airL"));
        Map<Integer, Integer> airR = readEar(in.get("airR"));
        Map<Integer, Integer> boneL = readEar(in.get("boneL"));
        Map<Integer, Integer> boneR = readEar(in.get("boneR"));

        Map<String, Object> air = sideCalc(airL, airR, corr);
        Map<String, Object> bone = sideCalc(boneL, boneR, corr);

        Map<String, Object> values = new LinkedHashMap<>();
        values.put("corr", corr);
        values.put("air", air);
        values.put("bone", bone);

        boolean occ = isOcc(examType);
        String airResult = occ
                ? occResult(air, "气导", examType, conductive, noiseYears, airL, airR, true)
                : normalResult(air, airL, airR);
        String boneResult = normalResult(bone, boneL, boneR);
        String level = level(air);
        boolean blank = "未录入".equals(level);
        boolean abnormal = !blank && (!"正常".equals(level) || !isNormalText(airResult));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("values", values);
        out.put("airResult", airResult);
        out.put("boneResult", boneResult);
        out.put("level", level);
        out.put("abnormal", abnormal ? "是" : "否");
        out.put("examType", occ ? examType : "普通");
        out.put("opinion", blank ? "" : buildOpinion(air, bone, level, abnormal, airResult, boneResult));
        return out;
    }

    /** 单侧（气导或骨导）全部派生值。 */
    private Map<String, Object> sideCalc(Map<Integer, Integer> l, Map<Integer, Integer> r, Map<String, Object> corr) {
        Map<Integer, Integer> cl = corrected(l, corr);
        Map<Integer, Integer> cr = corrected(r, corr);

        Map<String, Object> left = earCalc(l, cl);
        Map<String, Object> right = earCalc(r, cr);

        Map<String, Object> both = new LinkedHashMap<>();
        List<Integer> speechAll = new ArrayList<>();
        List<Integer> hfAll = new ArrayList<>();
        List<Integer> hfRawAll = new ArrayList<>();
        for (Map<Integer, Integer> c : List.of(cl, cr)) {
            for (int f : SPEECH) if (c.get(f) != null) speechAll.add(c.get(f));
            for (int f : HIGH) if (c.get(f) != null) hfAll.add(c.get(f));
        }
        for (Map<Integer, Integer> raw : List.of(l, r)) {
            for (int f : HIGH) if (raw.get(f) != null) hfRawAll.add(raw.get(f));
            if (raw.get(8000) != null) hfRawAll.add(raw.get(8000));
        }
        both.put("speechAvg", mean(speechAll));
        both.put("hfAvg", mean(hfAll));
        both.put("hfAvgRaw", mean(hfRawAll));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("l", left);
        out.put("r", right);
        out.put("both", both);
        return out;
    }

    /** 单耳派生值。 */
    private Map<String, Object> earCalc(Map<Integer, Integer> raw, Map<Integer, Integer> corr) {
        List<Integer> speechCorr = new ArrayList<>();
        List<Integer> hfCorr = new ArrayList<>();
        for (int f : SPEECH) if (corr.get(f) != null) speechCorr.add(corr.get(f));
        for (int f : HIGH) if (corr.get(f) != null) hfCorr.add(corr.get(f));

        List<Integer> avgRawList = new ArrayList<>();
        for (int f : new int[]{250, 500, 1000, 2000}) if (raw.get(f) != null) avgRawList.add(raw.get(f));

        Integer speechAvg = mean(speechCorr);
        Integer speechMax = max(speechCorr);
        Integer hfMax = max(hfCorr);
        Integer avg = mean(avgRawList);

        Integer weight = null;
        if (speechAvg != null && corr.get(4000) != null) {
            weight = BigDecimal.valueOf(speechAvg).multiply(new BigDecimal("0.9"))
                    .add(BigDecimal.valueOf(corr.get(4000)).multiply(new BigDecimal("0.1")))
                    .setScale(0, RoundingMode.HALF_UP).intValue();
        }
        Integer weightRaw = null;
        if (avg != null && raw.get(4000) != null) {
            weightRaw = BigDecimal.valueOf(avg).multiply(new BigDecimal("0.9"))
                    .add(BigDecimal.valueOf(raw.get(4000)).multiply(new BigDecimal("0.1")))
                    .setScale(0, RoundingMode.HALF_UP).intValue();
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("avg", avg);
        out.put("speechAvg", speechAvg);
        out.put("speechMax", speechMax);
        out.put("hfMax", hfMax);
        out.put("weight", weight);
        out.put("weightRaw", weightRaw);
        out.put("corr", freqMap(corr));
        return out;
    }

    private Map<String, Object> freqMap(Map<Integer, Integer> m) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (int f : FREQS) out.put(String.valueOf(f), m.get(f));
        return out;
    }

    private Map<Integer, Integer> corrected(Map<Integer, Integer> raw, Map<String, Object> corr) {
        Map<Integer, Integer> out = new LinkedHashMap<>();
        for (int f : FREQS) {
            Integer v = raw.get(f);
            Integer c = corr.containsKey(String.valueOf(f)) ? num(corr.get(String.valueOf(f)), 0) : 0;
            out.put(f, v == null ? null : v - c);
        }
        return out;
    }

    // ==================== 结论 ====================

    /** 普通体检（非职业病）结论：只描述听阈范围与高频平均，与老系统 getResultNormal 一致。 */
    private String normalResult(Map<String, Object> side, Map<Integer, Integer> lRaw, Map<Integer, Integer> rRaw) {
        StringBuilder sb = new StringBuilder();
        List<Integer> lSpeech = filterOver(lRaw);
        List<Integer> rSpeech = filterOver(rRaw);
        if (!lSpeech.isEmpty() && !rSpeech.isEmpty()) {
            List<Integer> all = new ArrayList<>(lSpeech);
            all.addAll(rSpeech);
            Integer min = min(all);
            Integer max = max(all);
            sb.append(min.equals(max) ? "双耳语频听阈" + min + "dB;" : "双耳语频听阈" + min + "dB~" + max + "dB;");
        } else if (!lSpeech.isEmpty()) {
            sb.append(rangeText("左耳", lSpeech));
        } else if (!rSpeech.isEmpty()) {
            sb.append(rangeText("右耳", rSpeech));
        }

        List<Integer> lHf = filterOver(lRaw, HIGH);
        List<Integer> rHf = filterOver(rRaw, HIGH);
        if (!lHf.isEmpty() && !rHf.isEmpty()) {
            List<Integer> all = new ArrayList<>();
            for (int f : HIGH) {
                if (lRaw.get(f) != null) all.add(lRaw.get(f));
                if (rRaw.get(f) != null) all.add(rRaw.get(f));
            }
            sb.append(all.isEmpty() ? "" : "双耳高频平均听阈" + mean(all) + "dB;");
        } else if (!lHf.isEmpty()) {
            sb.append(lHf.size() == 1 ? "左耳高频听阈" + lHf.get(0) + "dB;" : "左耳高频平均听阈" + mean(lHf) + "dB;");
        } else if (!rHf.isEmpty()) {
            sb.append(rHf.size() == 1 ? "右耳高频听阈" + rHf.get(0) + "dB;" : "右耳高频平均听阈" + mean(rHf) + "dB;");
        }
        if (sb.length() == 0) return "双耳听力曲线正常。";
        return sb.toString();
    }

    private String rangeText(String ear, List<Integer> vals) {
        Integer min = min(vals);
        Integer max = max(vals);
        return min.equals(max) ? ear + "语频听阈" + min + "dB;" : ear + "语频听阈" + min + "dB~" + max + "dB;";
    }

    /**
     * 职业病结论（岗前 / 在岗 / 离岗），与老系统 getResult 一致：
     * 岗前 → 职业禁忌证；在岗 → 复查；离岗 → 听阈提高与平均值提示。
     */
    private String occResult(Map<String, Object> side, String label, String examType, boolean conductive,
                             Integer noiseYears, Map<Integer, Integer> lRaw, Map<Integer, Integer> rRaw, boolean isAir) {
        @SuppressWarnings("unchecked")
        Map<String, Object> l = (Map<String, Object>) side.get("l");
        @SuppressWarnings("unchecked")
        Map<String, Object> r = (Map<String, Object>) side.get("r");
        @SuppressWarnings("unchecked")
        Map<String, Object> both = (Map<String, Object>) side.get("both");
        Integer lMax = toInt(l.get("speechMax"));
        Integer rMax = toInt(r.get("speechMax"));
        Integer lAvg = toInt(l.get("speechAvg"));
        Integer rAvg = toInt(r.get("speechAvg"));
        Integer bothAvg = toInt(both.get("speechAvg"));
        Integer lHfMax = toInt(l.get("hfMax"));
        Integer rHfMax = toInt(r.get("hfMax"));
        int years = noiseYears == null ? 0 : noiseYears;

        StringBuilder sb = new StringBuilder();
        String ear = isAir ? "" : "骨导";
        if (examType.contains("岗前")) {
            if (over(lMax, 25)) sb.append("左耳" + ear + "语频最高听阈 ").append(lMax).append("dB;\n");
            if (over(rMax, 25)) sb.append("右耳" + ear + "语频最高听阈 ").append(rMax).append("dB;\n");
            if (bothAvg != null && bothAvg >= 40) {
                sb.append(conductive ? "传导性耳聋，双耳" + ear + "语频平均听阈 " : "双耳" + ear + "语频平均听阈 ")
                        .append(bothAvg).append("dB;\n");
            }
            if (sb.length() == 0) return "双耳听力曲线正常。";
            return "职业禁忌证:" + sb;
        }
        if (examType.contains("在岗")) {
            if (years > 3 && over(lMax, 25) && over(rMax, 25) && bothAvg != null && bothAvg >= 40) {
                sb.append("双耳听阈提高;");
            }
            if (bothAvg != null && bothAvg >= 40) {
                sb.append(conductive ? "传导性耳聋，双耳" + ear + "语频平均听阈 " : "双耳" + ear + "语频平均听阈 ")
                        .append(bothAvg).append("dB;\n");
            }
            if (over(lMax, 25) && over(rMax, 25)) {
                sb.append("双耳" + ear + "语频最高听阈 ").append(Math.max(lMax.intValue(), rMax.intValue())).append("dB;\n");
            }
            if (over(lMax, 25)) sb.append("左耳" + ear + "语频最高听阈 ").append(lMax).append("dB;\n");
            if (over(rMax, 25)) sb.append("右耳" + ear + "语频最高听阈 ").append(rMax).append("dB;\n");
            if (years < 1 && over(lHfMax, 64)) sb.append("工龄小于1年，左耳" + ear + "高频最高听阈 ").append(lHfMax).append("dB;\n");
            if (years < 1 && over(rHfMax, 64)) sb.append("工龄小于1年，右耳" + ear + "高频最高听阈 ").append(rHfMax).append("dB;\n");
            if (sb.length() == 0) return "双耳听力曲线正常。";
            return "复查:" + sb;
        }
        if (examType.contains("离岗")) {
            if (years >= 3 && over(lMax, 25) && over(rMax, 25) && bothAvg != null && bothAvg >= 40) {
                sb.append("双耳听阈提高;\n");
            }
            if (over(lMax, 25)) sb.append("左耳" + ear + "语频最高听阈 ").append(lMax).append("dB;\n");
            if (over(rMax, 25)) sb.append("右耳" + ear + "语频最高听阈 ").append(rMax).append("dB;\n");
            if (over(lAvg, 25)) sb.append("左耳" + ear + "语频平均听阈大于25dB;\n");
            if (over(rAvg, 25)) sb.append("右耳" + ear + "语频平均听阈大于25dB;\n");
            if (sb.length() == 0) return "双耳听力曲线正常。";
            return sb.toString();
        }
        // 未分类（普通）走描述式结论
        return normalResult(side, lRaw, rRaw);
    }

    /** 听力分级：双耳语频平均修正为准，缺失时取较差单耳。 */
    private String level(Map<String, Object> air) {
        @SuppressWarnings("unchecked")
        Map<String, Object> l = (Map<String, Object>) air.get("l");
        @SuppressWarnings("unchecked")
        Map<String, Object> r = (Map<String, Object>) air.get("r");
        @SuppressWarnings("unchecked")
        Map<String, Object> both = (Map<String, Object>) air.get("both");
        Integer avg = toInt(both.get("speechAvg"));
        if (avg == null) {
            Integer la = toInt(l.get("speechAvg"));
            Integer ra = toInt(r.get("speechAvg"));
            if (la == null) {
                avg = ra;
            } else if (ra == null) {
                avg = la;
            } else {
                avg = Math.max(la.intValue(), ra.intValue());
            }
        }
        if (avg == null) return "未录入";
        if (avg <= 25) return "正常";
        if (avg <= 40) return "轻度";
        if (avg <= 55) return "中度";
        if (avg <= 70) return "中重度";
        if (avg <= 90) return "重度";
        return "极重度";
    }

    /** 自动生成的医师结论草稿：分级 + 听阈结论 + 复查提示。 */
    private String buildOpinion(Map<String, Object> air, Map<String, Object> bone, String level,
                                boolean abnormal, String airResult, String boneResult) {
        if (!abnormal) {
            return "双耳听力曲线正常，语频平均听阈及高频听阈均在正常范围，建议定期复查听力。";
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> both = (Map<String, Object>) air.get("both");
        Integer bothAvg = toInt(both.get("speechAvg"));
        StringBuilder sb = new StringBuilder();
        sb.append("电测听：");
        sb.append(airResult == null ? "" : airResult.replace("\n", " ").trim());
        if (boneResult != null && !boneResult.contains("正常")) {
            sb.append(" 骨导：").append(boneResult.replace("\n", " ").trim());
        }
        sb.append(" 听力损失分级：").append(level);
        if (bothAvg != null) sb.append("（双耳语频平均听阈 ").append(bothAvg).append("dB）");
        sb.append("。建议");
        sb.append("轻度及以下：噪声作业岗位加强防护并 1 年内复查；中重度及以上：脱离噪声作业并做职业病诊断评估。");
        return sb.toString();
    }

    private boolean isNormalText(String text) {
        return text == null || text.isEmpty() || text.contains("正常");
    }

    private boolean isOcc(String examType) {
        return examType != null && (examType.contains("岗前") || examType.contains("在岗") || examType.contains("离岗"));
    }

    // ==================== 小工具 ====================

    private Map<Integer, Integer> readEar(Object o) {
        Map<Integer, Integer> out = new LinkedHashMap<>();
        if (!(o instanceof Map<?, ?> m)) return out;
        for (int f : FREQS) {
            Integer v = toInt(m.get(String.valueOf(f)));
            if (v == null) v = toInt(m.get(f));
            out.put(f, v);
        }
        return out;
    }

    private List<Integer> filterOver(Map<Integer, Integer> raw) {
        List<Integer> out = new ArrayList<>();
        for (int f : SPEECH) {
            Integer v = raw.get(f);
            if (v != null && BigDecimal.valueOf(v).compareTo(TWENTY_FIVE) > 0) out.add(v);
        }
        return out;
    }

    private List<Integer> filterOver(Map<Integer, Integer> raw, int[] freqs) {
        List<Integer> out = new ArrayList<>();
        for (int f : freqs) {
            Integer v = raw.get(f);
            if (v != null && BigDecimal.valueOf(v).compareTo(TWENTY_FIVE) > 0) out.add(v);
        }
        return out;
    }

    private boolean over(Integer v, int limit) {
        return v != null && v > limit;
    }

    private Integer mean(List<Integer> vals) {
        if (vals == null || vals.isEmpty()) return null;
        BigDecimal sum = BigDecimal.ZERO;
        for (Integer v : vals) sum = sum.add(BigDecimal.valueOf(v));
        return sum.divide(BigDecimal.valueOf(vals.size()), 0, RoundingMode.HALF_UP).intValue();
    }

    private Integer max(List<Integer> vals) {
        Integer max = null;
        for (Integer v : vals) if (v != null && (max == null || v > max)) max = v;
        return max;
    }

    private Integer min(List<Integer> vals) {
        Integer min = null;
        for (Integer v : vals) if (v != null && (min == null || v < min)) min = v;
        return min;
    }

    private static Integer toInt(Object o) {
        if (o == null) return null;
        if (o instanceof Number n) return n.intValue();
        String s = String.valueOf(o).trim();
        if (s.isEmpty()) return null;
        try {
            return new BigDecimal(s).setScale(0, RoundingMode.HALF_UP).intValue();
        } catch (Exception e) {
            return null;
        }
    }

    private static int num(Object o, int def) {
        Integer v = toInt(o);
        return v == null ? def : v;
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }
}
