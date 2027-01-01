package com.hms.admin.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 职业病名单「体检阶段 + 危害因素 → 组合项目」自动匹配。
 *
 * <p>数据来源是主数据的「职业病危害因素配置」：{@code pe_occ_factor}（GBZ188 危害因素）与
 * {@code pe_occ_factor_combo}（危害因素 × 体检阶段 → 组合项目编码）。名单导入时按人身上的
 * 「体检阶段 + 职业病危害因素」把对应的组合项目并起来，落到一个自动生成/复用的「单位套餐」
 * （{@code pe_org_combo} + {@code pe_org_combo_item}）上，这样名单后续分配套餐、现场登记出
 * 体检单、结算都能沿用既有链路，不用另写一套。</p>
 *
 * <p>口径：</p>
 * <ul>
 *   <li>危害因素支持顿号 / 逗号 / 分号 / 斜杠分隔的多个值，取并集；</li>
 *   <li>只用 {@code match_type <> 'missing'} 的真实组合项目（missing 是 GBZ188 有、库里没同名组合的占位）；</li>
 *   <li>只用 {@code must_flag = 1} 的必检项，非必检不自动带上；</li>
 *   <li>「应急」阶段 GBZ188 没有单独配置时，回退到「上岗前」的配置。</li>
 * </ul>
 *
 * @author hms
 */
@Service
public class OccRosterComboService {

    private static final Logger log = LoggerFactory.getLogger(OccRosterComboService.class);

    /** 应急体检没有单独配置时，按上岗前项目做 */
    private static final String STAGE_FALLBACK = "上岗前";

    /**
     * 危害因素的化学式别名：名单里写 Pb / H2S / C6H6 这种化学式也要能认出来。
     *
     * <p>键是归一化后的化学式（小写、去空格），值是 pe_occ_factor.factor_name 里能定位到该因素的片段。</p>
     */
    private static final Map<String, String> FORMULA_ALIASES = new HashMap<>();

    static {
        put("pb", "铅及其无机化合物");
        put("四乙基铅", "四乙基铅");
        put("pb(c2h5)4", "四乙基铅");
        put("hg", "汞及其无机化合物");
        put("mn", "锰及其无机化合物");
        put("be", "铍及其无机化合物");
        put("cd", "镉及其无机化合物");
        put("cr", "铬及其无机化合物");
        put("cr6+", "铬及其无机化合物");
        put("zno", "氧化锌");
        put("zn", "氧化锌");
        put("as", "砷及其化合物");
        put("ash3", "砷化氢");
        put("p", "磷及其无机化合物");
        put("ph3", "磷化氢");
        put("ba", "可溶性钡化合物");
        put("v", "钒及其无机化合物");
        put("v2o5", "钒及其无机化合物");
        put("tl", "铊及其无机化合物");
        put("ni(co)4", "羰基镍");
        put("f", "氟及其无机化合物");
        put("hf", "氟及其无机化合物");
        put("c6h6", "苯");
        put("cs2", "二硫化碳");
        put("ccl4", "四氯化碳");
        put("ch3oh", "甲醇");
        put("ch4o", "甲醇");
        put("c6h14", "正己烷");
        put("c2h4cl2", "1,2-二氯乙烷");
        put("c6h5no2", "苯的氨基与硝基化合物");
        put("c6h5nh2", "苯的氨基与硝基化合物");
        put("tnt", "三硝基甲苯");
        put("c6h2ch3(no2)3", "三硝基甲苯");
        put("cl2", "氯气");
        put("so2", "二氧化硫");
        put("nox", "氮氧化物");
        put("nh3", "氨");
        put("cocl2", "光气");
        put("hcho", "甲醛");
        put("ch2o", "甲醛");
        put("co", "一氧化碳");
        put("h2s", "硫化氢");
        put("c2h3cl", "氯乙烯");
        put("c2hcl3", "三氯乙烯");
        put("c3h5cl", "氯丙烯");
        put("c4h5cl", "氯丁二烯");
        put("hcn", "氰及腈类化合物");
        put("c6h6o", "酚");
        put("c6h5oh", "酚");
        put("c6h5ch3", "甲苯");
        put("c7h8", "甲苯");
        put("c2h4o", "环氧乙烷");
        put("c3h7no", "二甲基甲酰胺");
        put("c2h6o4s", "硫酸二甲酯");
        put("(ch3o)2so2", "硫酸二甲酯");
        put("ch2clcooh", "氯乙酸");
        put("c2h3clo2", "氯乙酸");
        put("ch3i", "碘甲烷");
        put("ch3br", "溴甲烷");
    }

    private static void put(String formula, String factorKeyword) {
        FORMULA_ALIASES.put(formula, factorKeyword);
    }

    private final JdbcTemplate jdbc;
    private final AtomicLong idSeq = new AtomicLong(System.currentTimeMillis() + 3_000_000L);

    /** 配置缓存：因素 / 阶段→组合 是主数据，改完 5 分钟内自动刷新 */
    private volatile long cacheAt = 0L;
    private volatile List<Map<String, Object>> factors = Collections.emptyList();
    private volatile Map<Long, Map<String, List<String>>> combosByFactorStage = Collections.emptyMap();
    private volatile Map<String, Map<String, Object>> comboInfo = Collections.emptyMap();

    public OccRosterComboService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 匹配结果：自动套餐 + 命中的组合项目 + 没认出来的危害因素 */
    public static final class Match {
        public final String comboId;
        public final String comboName;
        public final String codes;
        public final String names;
        public final List<String> unmatchedFactors;

        Match(String comboId, String comboName, String codes, String names, List<String> unmatched) {
            this.comboId = comboId;
            this.comboName = comboName;
            this.codes = codes;
            this.names = names;
            this.unmatchedFactors = unmatched;
        }

        public boolean hit() { return codes != null && !codes.isEmpty(); }
    }

    /** 只算匹配、不落库：用于导入前预览「这个人会带哪些组合项目」。 */
    public Match preview(String examStage, String hazardFactors) {
        ensureCache();
        List<String> unmatched = new ArrayList<>();
        LinkedHashSet<String> codes = new LinkedHashSet<>();
        List<String> hitFactors = new ArrayList<>();
        for (String token : splitFactors(hazardFactors)) {
            Map<String, Object> f = resolveFactor(token);
            if (f == null) { unmatched.add(token); continue; }
            String name = str(f.get("factor_name"));
            if (!hitFactors.contains(name)) hitFactors.add(name);
            Long fid = ((Number) f.get("id")).longValue();
            List<String> list = combosOf(fid, examStage);
            if (list != null) codes.addAll(list);
        }
        if (codes.isEmpty()) return new Match(null, null, "", "", unmatched);
        List<String> ordered = orderByDept(new ArrayList<>(codes));
        return new Match(null, null, String.join(",", ordered), namesOf(ordered), unmatched);
    }

    /**
     * 匹配并落成单位套餐（同单位同阶段同组合项目集合只建一次），返回可写进名单的套餐信息。
     *
     * @param orgId          单位ID
     * @param orgName        单位名称
     * @param contractId     合同ID，可为空
     * @param contractNo     合同编号，可为空
     * @param examStage      体检阶段：上岗前 / 在岗期间 / 离岗时 / 应急
     * @param hazardFactors  名单里的危害因素原文（可多值）
     */
    public Match assign(String orgId, String orgName, Long contractId, String contractNo,
                        String examStage, String hazardFactors) {
        Match m = preview(examStage, hazardFactors);
        if (!m.hit()) return m;

        String stage = normalizeStage(examStage);
        String digits = m.codes.replace(",", "");
        String comboId = "AT" + stageCode(stage) + shortHash(stage + "|" + digits);
        List<Map<String, Object>> exist = jdbc.queryForList(
                "SELECT org_combo_id, IFNULL(combo_name,'') combo_name FROM pe_org_combo WHERE org_id=? AND combo_id=?",
                orgId, comboId);
        if (!exist.isEmpty()) {
            String id = str(exist.get(0).get("org_combo_id"));
            String nm = str(exist.get(0).get("combo_name"));
            return new Match(id, nm, m.codes, m.names, m.unmatchedFactors);
        }

        List<String> codes = List.of(m.codes.split(","));
        BigDecimal total = BigDecimal.ZERO;
        List<Map<String, Object>> items = new ArrayList<>();
        for (String code : codes) {
            Map<String, Object> info = comboInfo.get(code);
            if (info == null) continue;
            BigDecimal price = decimal(info.get("combo_price"));
            total = total.add(price);
            items.add(info);
        }
        if (items.isEmpty()) return new Match(null, null, "", "", m.unmatchedFactors);

        String factorPart = factorNamesOf(hazardFactors);
        String comboName = "职业病自动·" + stage + (factorPart.isEmpty() ? "·通用" : "·" + factorPart);
        if (comboName.length() > 100) comboName = comboName.substring(0, 100);

        long ocId = idSeq.incrementAndGet();
        jdbc.update("INSERT INTO pe_org_combo (org_combo_id,org_id,org_name,combo_id,combo_code,combo_name,"
                        + "original_price,agreement_price,discount,used_count,active_flag,active_flag_name,memo,create_time,"
                        + "unit_package_code,package_type,contract_id,contract_no)"
                        + " VALUES (?,?,?,?,?,?,?,?,1.00,0,1,'启用',?,NOW(),?,?,?,?)",
                ocId, orgId, orgName, comboId, comboId, comboName, total, total,
                "名单导入按体检阶段+危害因素自动匹配，勿手工改", comboId.substring(0, Math.min(20, comboId.length())),
                "auto", contractId, contractNo == null ? "" : contractNo);
        int sort = 10;
        for (Map<String, Object> info : items) {
            String code = str(info.get("combo_code"));
            jdbc.update("INSERT INTO pe_org_combo_item (org_combo_item_id,org_combo_id,item_type,ref_id,ref_code,ref_name,"
                            + "price,discount,required_flag,sort,create_time) VALUES (?,?,1,?,?,?,?,1.00,1,?,NOW())",
                    idSeq.incrementAndGet(), ocId, code, code, str(info.get("combo_name")),
                    decimal(info.get("combo_price")), sort);
            sort += 10;
        }
        log.info("[OCC-AUTO] 单位{} 合同{} 阶段{} 危害因素[{}] 自动套餐 {} {}（{} 个组合项目）",
                orgId, contractNo, stage, hazardFactors, ocId, comboName, items.size());
        return new Match(String.valueOf(ocId), comboName, m.codes, m.names, m.unmatchedFactors);
    }

    /**
     * 诊断「这个人为什么没自动分配到套餐」：给「未自动分配套餐」清单写原因用。
     *
     * <p>判断口径跟 {@link #preview} 完全一致，避免展示原因和真实匹配两套逻辑打架：</p>
     * <ul>
     *   <li>没填危害因素 / 没填体检阶段 → 直接说明缺哪一项；</li>
     *   <li>其实匹配得到组合项目 → 说明是导入时没落成套餐（可重新分配）；</li>
     *   <li>否则按「该阶段没配必检组合」与「因素名对不上主数据」两类分别列出来。</li>
     * </ul>
     */
    public String diagnose(String examStage, String hazardFactors) {
        ensureCache();
        String stageRaw = str(examStage).trim();
        List<String> tokens = splitFactors(hazardFactors);
        if (tokens.isEmpty()) return "名单没填职业病危害因素，无法按因素匹配";
        if (stageRaw.isEmpty()) return "名单没填体检阶段，无法按阶段匹配";
        String stage = normalizeStage(stageRaw);
        Match m = preview(stageRaw, hazardFactors);
        if (m.hit()) {
            int n = m.codes.split(",").length;
            return "能匹配到 " + n + " 个组合项目，但导入时没生成套餐，请重新分配";
        }
        List<String> unknown = new ArrayList<>();
        List<String> noCfg = new ArrayList<>();
        for (String token : tokens) {
            Map<String, Object> f = resolveFactor(token);
            if (f == null) {
                if (!unknown.contains(token)) unknown.add(token);
                continue;
            }
            List<String> list = combosOf(((Number) f.get("id")).longValue(), stage);
            if (list == null || list.isEmpty()) {
                String name = str(f.get("factor_name"));
                if (!noCfg.contains(name)) noCfg.add(name);
            }
        }
        if (unknown.isEmpty() && noCfg.isEmpty()) return "「" + stage + "」没有可用的必检组合，请检查危害因素配置";
        StringBuilder sb = new StringBuilder();
        if (!noCfg.isEmpty()) {
            sb.append("「").append(stage).append("」没配必检组合：").append(String.join("、", noCfg));
        }
        if (!unknown.isEmpty()) {
            if (sb.length() > 0) sb.append("；");
            sb.append("「").append(String.join("、", unknown)).append("」对不上主数据");
        }
        return sb.toString();
    }

    // ==================== 内部：配置读取 ====================

    private void ensureCache() {
        if (System.currentTimeMillis() - cacheAt < 5 * 60 * 1000L && !factors.isEmpty()) return;
        synchronized (this) {
            if (System.currentTimeMillis() - cacheAt < 5 * 60 * 1000L && !factors.isEmpty()) return;
            try {
                List<Map<String, Object>> fs = jdbc.queryForList(
                        "SELECT id, factor_name FROM pe_occ_factor WHERE status_flag=1 ORDER BY sort_no, id");
                Map<Long, Map<String, List<String>>> cb = new HashMap<>();
                for (Map<String, Object> r : jdbc.queryForList(
                        "SELECT factor_id, check_category, combo_code FROM pe_occ_factor_combo"
                                + " WHERE match_type<>'missing' AND must_flag=1"
                                + " ORDER BY factor_id, check_category, sort_no, id")) {
                    Long fid = ((Number) r.get("factor_id")).longValue();
                    String cat = str(r.get("check_category"));
                    cb.computeIfAbsent(fid, k -> new LinkedHashMap<>())
                            .computeIfAbsent(cat, k -> new ArrayList<>())
                            .add(str(r.get("combo_code")));
                }
                Map<String, Map<String, Object>> ci = new HashMap<>();
                for (Map<String, Object> r : jdbc.queryForList(
                        "SELECT combo_code, combo_name, IFNULL(combo_price,0) combo_price,"
                                + " IFNULL(exec_dept_name,'') dept_name, IFNULL(sort_no,9999) sort_no"
                                + " FROM pe_combo WHERE status_flag=1")) {
                    ci.put(str(r.get("combo_code")), r);
                }
                factors = fs;
                combosByFactorStage = cb;
                comboInfo = ci;
                cacheAt = System.currentTimeMillis();
                log.info("[OCC-AUTO] 危害因素配置缓存就绪：因素 {} 项，关联 {} 项，组合项目 {} 个",
                        fs.size(), cb.size(), ci.size());
            } catch (Exception e) {
                log.warn("[OCC-AUTO] 读危害因素配置失败: {}", e.toString());
                cacheAt = System.currentTimeMillis();
            }
        }
    }

    /** 危害因素原文拆多值 */
    private static List<String> splitFactors(String raw) {
        List<String> out = new ArrayList<>();
        if (raw == null) return out;
        for (String t : raw.split("[、,，;；/|]+")) {
            String v = t.trim().replace("　", " ").trim();
            if (!v.isEmpty() && !out.contains(v)) out.add(v);
        }
        return out;
    }

    /** 名单里的因素名 → pe_occ_factor（先精确、再忽略括号注释、最后按包含关系取最长命中） */
    private Map<String, Object> resolveFactor(String token) {
        String t = norm(token);
        if (t.isEmpty()) return null;
        Map<String, Object> best = null;
        for (Map<String, Object> f : factors) {
            if (norm(str(f.get("factor_name"))).equals(t)) return f;
        }
        for (Map<String, Object> f : factors) {
            String n = norm(str(f.get("factor_name")));
            String base = norm(baseName(str(f.get("factor_name"))));
            if (n.equals(t) || base.equals(t)) return f;
        }
        // 化学式别名：Pb / H2S / C6H6 这类写法先按公式表定位到具体危害因素
        String kw = FORMULA_ALIASES.get(formulaKey(token));
        if (kw != null) {
            String k = norm(kw);
            for (Map<String, Object> f : factors) {
                String n = norm(str(f.get("factor_name")));
                if (n.equals(k) || norm(baseName(str(f.get("factor_name")))).contains(k)) return f;
            }
        }
        String bestName = "";
        // 太短的词（如「粉尘」两个字）不做模糊包含匹配，避免把通用词套到某个具体因素上
        if (t.length() < 3) return null;
        for (Map<String, Object> f : factors) {
            String base = norm(baseName(str(f.get("factor_name"))));
            if (base.length() < 2) continue;
            if ((t.contains(base) || base.contains(t)) && base.length() > bestName.length()) {
                best = f;
                bestName = base;
            }
        }
        return best;
    }

    private List<String> combosOf(Long factorId, String stage) {
        Map<String, List<String>> byCat = combosByFactorStage.get(factorId);
        if (byCat == null) return null;
        List<String> list = byCat.get(stage);
        if (list == null && "应急".equals(stage)) list = byCat.get(STAGE_FALLBACK);
        return list;
    }

    /** 组合项目按 科室 → 排序号 → 名称 排，打卡单/体检单时顺序一致 */
    private List<String> orderByDept(List<String> codes) {
        codes.sort((a, b) -> {
            Map<String, Object> x = comboInfo.get(a), y = comboInfo.get(b);
            if (x == null || y == null) return a.compareTo(b);
            int c = str(x.get("dept_name")).compareTo(str(y.get("dept_name")));
            if (c != 0) return c;
            c = Integer.compare(num(x.get("sort_no")), num(y.get("sort_no")));
            if (c != 0) return c;
            return str(x.get("combo_name")).compareTo(str(y.get("combo_name")));
        });
        return codes;
    }

    private String namesOf(List<String> codes) {
        List<String> out = new ArrayList<>();
        for (String c : codes) {
            Map<String, Object> info = comboInfo.get(c);
            out.add(info == null ? c : str(info.get("combo_name")));
        }
        return String.join("、", out);
    }

    /** 套餐名里用的因素名：用能识别出来的规范名 */
    private String factorNamesOf(String hazardFactors) {
        List<String> names = new ArrayList<>();
        for (String token : splitFactors(hazardFactors)) {
            Map<String, Object> f = resolveFactor(token);
            if (f == null) continue;
            String n = str(f.get("factor_name"));
            if (!names.contains(n)) names.add(n);
        }
        return String.join("、", names);
    }

    private static String normalizeStage(String stage) {
        String v = stage == null ? "" : stage.trim();
        if (v.contains("上岗")) return "上岗前";
        if (v.contains("在岗")) return "在岗期间";
        if (v.contains("离岗")) return "离岗时";
        if (v.contains("应急")) return "应急";
        return v;
    }

    private static String stageCode(String stage) {
        switch (stage) {
            case "上岗前": return "SG";
            case "在岗期间": return "ZG";
            case "离岗时": return "LG";
            case "应急": return "YJ";
            default: return "XX";
        }
    }

    private static String shortHash(String v) {
        long h = 1125899906842597L;
        for (int i = 0; i < v.length(); i++) h = h * 31 + v.charAt(i);
        String hex = Long.toHexString(Math.abs(h)).toUpperCase();
        while (hex.length() < 10) hex = "0" + hex;
        return hex.substring(hex.length() - 10);
    }

    /** 化学式做键：去空格、全角转半角、统一小写 */
    private static String formulaKey(String token) {
        String t = norm(token).replace('（', '(').replace('）', ')');
        return t.replace(" ", "");
    }

    private static String baseName(String name) {
        int i = name.indexOf('（');
        int j = name.indexOf('(');
        int cut = i < 0 ? j : (j < 0 ? i : Math.min(i, j));
        return cut > 0 ? name.substring(0, cut) : name;
    }

    private static String norm(String v) {
        return v == null ? "" : v.replaceAll("[\\s　]", "")
                .replace('（', '(').replace('）', ')').toLowerCase();
    }

    private static int num(Object o) {
        try { return o == null ? 9999 : Integer.parseInt(String.valueOf(o)); }
        catch (Exception e) { return 9999; }
    }

    private static BigDecimal decimal(Object o) {
        try { return o == null ? BigDecimal.ZERO : new BigDecimal(String.valueOf(o)); }
        catch (Exception e) { return BigDecimal.ZERO; }
    }

    private static String str(Object o) { return o == null ? "" : String.valueOf(o); }
}
