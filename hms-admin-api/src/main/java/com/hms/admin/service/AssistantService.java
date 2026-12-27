package com.hms.admin.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 客服机器人业务能力：问卷推荐套餐、操作指南、主检判读、报告排障、意图路由。
 *
 * <p>形态按方案 B：Rasa 只负责意图与槽位（{@code hms.assistant.rasa.url} 配了才用），
 * 业务判断一律在本地完成，Rasa 不可用或超时不影响任何功能。</p>
 *
 * <p>套餐数据来自真实主数据表 {@code pe_package} + {@code pe_package_combo}，
 * 只取 {@code status_flag=1}（启用）的套餐，不再使用前端硬编码。</p>
 *
 * @author hms
 */
@Service
public class AssistantService {

    private static final Logger log = LoggerFactory.getLogger(AssistantService.class);

    /** 风险因素 → 需要覆盖的项目关键词（命中即加分）。 */
    private static final Map<String, List<String>> RISK_NEED = new LinkedHashMap<>();
    /** 症状 → 需要覆盖的项目关键词。 */
    private static final Map<String, List<String>> SYMPTOM_NEED = new LinkedHashMap<>();

    static {
        RISK_NEED.put("hypertension", List.of("心电图", "心脏", "同型半胱氨酸", "颈动脉", "眼底", "尿常规", "肾"));
        RISK_NEED.put("heart", List.of("心电图", "心脏", "心肌酶", "同型半胱氨酸", "颈动脉"));
        RISK_NEED.put("smoke", List.of("胸部CT", "低剂量", "肺功能", "肺"));
        RISK_NEED.put("fatty", List.of("腹部彩超", "肝功能", "血脂", "血糖"));
        RISK_NEED.put("sugar", List.of("血糖", "糖化", "眼底", "肾", "尿微量"));
        RISK_NEED.put("thyroid", List.of("甲状腺", "甲功", "TSH"));
        RISK_NEED.put("drink", List.of("肝功能", "腹部彩超", "血脂"));

        SYMPTOM_NEED.put("头晕", List.of("颈动脉", "头颅", "颈椎", "经颅"));
        SYMPTOM_NEED.put("胸闷", List.of("心电图", "心脏", "心肌酶"));
        SYMPTOM_NEED.put("心悸", List.of("心电图", "心脏", "甲状腺"));
        SYMPTOM_NEED.put("胃痛", List.of("胃镜", "幽门", "胃"));
        SYMPTOM_NEED.put("腹胀", List.of("腹部彩超", "胃镜", "幽门"));
        SYMPTOM_NEED.put("乏力", List.of("血常规", "甲功", "肝功能"));
        SYMPTOM_NEED.put("腰痛", List.of("泌尿", "肾", "腰椎"));
        SYMPTOM_NEED.put("肥胖", List.of("血脂", "血糖", "腹部彩超", "BMI"));
        SYMPTOM_NEED.put("咳嗽", List.of("胸部CT", "肺"));
        SYMPTOM_NEED.put("关节", List.of("尿酸", "风湿", "骨密度"));
    }

    private final JdbcTemplate jdbc;
    private final AssistantKnowledge knowledge;
    private final ObjectMapper mapper = new ObjectMapper();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();

    /** Rasa REST 地址（如 http://127.0.0.1:5005/webhooks/rest/webhook）；为空则纯本地规则。 */
    @Value("${hms.assistant.rasa.url:}")
    private String rasaUrl;

    /** Rasa 调用超时（毫秒），超时即降级到本地规则。 */
    @Value("${hms.assistant.rasa.timeout-ms:900}")
    private long rasaTimeoutMs;

    /**
     * Rasa 意图的采纳门槛：低于该置信度就丢弃 Rasa 结果、改用本地规则。
     * 实测 Rasa 3.6 中文小模型在训练集句式上普遍 0.95+，0.60 足够挡住误判。
     */
    @Value("${hms.assistant.rasa.min-confidence:0.60}")
    private double rasaMinConfidence = 0.60;

    /** 套餐缓存（5 分钟），避免每次对话都查库。 */
    private volatile PkgCache pkgCache;

    public AssistantService(JdbcTemplate jdbc, AssistantKnowledge knowledge) {
        this.jdbc = jdbc;
        this.knowledge = knowledge;
    }

    /** 一个套餐主数据 + 其组合项目名称。 */
    public record Pkg(String code, String name, String sex, String type, String marriage,
                      double price, List<String> items, Set<String> tags) {
    }

    private record PkgCache(List<Pkg> list, long loadedAt) {
    }

    /* ===================== 套餐推荐 ===================== */

    /** 清缓存，套餐或组合项目变更后调用。 */
    public void clearPackageCache() {
        pkgCache = null;
    }

    private List<Pkg> loadPackages() {
        PkgCache c = pkgCache;
        if (c != null && System.currentTimeMillis() - c.loadedAt() < 5 * 60 * 1000L) {
            return c.list();
        }
        synchronized (this) {
            if (pkgCache != null && System.currentTimeMillis() - pkgCache.loadedAt() < 5 * 60 * 1000L) {
                return pkgCache.list();
            }
            Map<String, List<String>> itemMap = new LinkedHashMap<>();
            try {
                jdbc.query("select pc.package_code, c.combo_name from pe_package_combo pc "
                                + "join pe_combo c on c.combo_code = pc.combo_code",
                        rs -> {
                            itemMap.computeIfAbsent(rs.getString(1), k -> new ArrayList<>()).add(rs.getString(2));
                        });
            } catch (Exception e) {
                log.warn("读取套餐组合明细失败：{}", e.getMessage());
            }
            List<Pkg> list = new ArrayList<>();
            try {
                jdbc.query("select package_code, package_name, sex_flag, package_type, marriage_flag, package_price "
                                + "from pe_package where status_flag = 1",
                        rs -> {
                            String code = rs.getString(1);
                            String name = rs.getString(2);
                            List<String> items = itemMap.getOrDefault(code, List.of());
                            list.add(new Pkg(code, name, rs.getString(3), rs.getString(4), rs.getString(5),
                                    rs.getBigDecimal(6) == null ? 0d : rs.getBigDecimal(6).doubleValue(),
                                    items, tagsOf(items)));
                        });
            } catch (Exception e) {
                log.warn("读取套餐主数据失败：{}", e.getMessage());
            }
            pkgCache = new PkgCache(list, System.currentTimeMillis());
            log.info("客服机器人套餐缓存已加载：{} 个启用套餐", list.size());
            return list;
        }
    }

    private Set<String> tagsOf(List<String> items) {
        Set<String> tags = new LinkedHashSet<>();
        for (Map<String, Object> rule : knowledge.pkgTagRules()) {
            String tag = String.valueOf(rule.get("tag"));
            List<String> kws = asStrings(rule.get("kw"));
            for (String item : items) {
                for (String kw : kws) {
                    if (item.contains(kw)) {
                        tags.add(tag);
                        break;
                    }
                }
                if (tags.contains(tag)) {
                    break;
                }
            }
        }
        return tags;
    }

    /**
     * 问卷推荐套餐：硬过滤（性别、妇科意愿）后按用途/预算/年龄/婚姻/风险/症状打分取前三。
     *
     * @param quiz 问卷 {@code {sex,age,budget,purpose,risks[],symptoms[],gynOk,marital}}
     * @return best/alts/text/gaps
     */
    public Map<String, Object> recommend(Map<String, Object> quiz) {
        List<Pkg> all = loadPackages();
        String sex = str(quiz.get("sex"));
        Integer age = intOrNull(quiz.get("age"));
        double budget = dbl(quiz.get("budget"));
        String purpose = str(quiz.get("purpose"));
        boolean gynOk = !"no".equalsIgnoreCase(str(quiz.get("gynOk")));
        String marital = str(quiz.get("marital"));
        List<String> risks = asStrings(quiz.get("risks"));
        List<String> symptoms = asStrings(quiz.get("symptoms"));

        List<Pkg> pool = new ArrayList<>();
        for (Pkg p : all) {
            if (sex != null && !sex.isBlank() && !"0".equals(p.sex()) && !sex.equals(p.sex())) {
                continue;
            }
            if (!gynOk && p.tags().contains("妇科")) {
                continue;
            }
            pool.add(p);
        }

        List<Map<String, Object>> scored = new ArrayList<>();
        for (Pkg p : pool) {
            double s = score(p, sex, age, budget, purpose, marital, risks, symptoms);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("_s", s);
            row.put("p", p);
            scored.add(row);
        }
        scored.sort(Comparator.comparingDouble((Map<String, Object> m) -> (double) m.get("_s")).reversed());

        // 同名套餐在库里有多版本（2023版/2026版/无版本号），先按归一化名称去重再取前三
        List<Map<String, Object>> cards = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (Map<String, Object> row : scored) {
            Pkg p = (Pkg) row.get("p");
            if (!seen.add(dedupKey(p.name()))) {
                continue;
            }
            cards.add(card(p, purpose, budget, risks, symptoms));
            if (cards.size() >= 3) {
                break;
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("source", "db");
        out.put("poolSize", pool.size());
        out.put("total", all.size());
        out.put("best", cards.isEmpty() ? null : cards.get(0));
        out.put("alts", cards.size() > 1 ? cards.subList(1, cards.size()) : List.of());
        out.put("text", cardText(cards));
        return out;
    }

    /**
     * 套餐名归一化：去掉「2026版」这类年份前缀，把「妇检」统一成「妇科」，
     * 全半角括号与空白统一，用于同名多版本套餐去重。
     *
     * @param name 套餐名称
     * @return 归一化 key
     */
    private static String dedupKey(String name) {
        return name.replaceFirst("^20\\d{2}\\s*版?", "")
                .replace("妇检", "妇科")
                .replace('（', '(')
                .replace('）', ')')
                .replaceAll("\\s+", "");
    }

    private Map<String, Object> card(Pkg p, String purpose, double budget, List<String> risks, List<String> symptoms) {
        List<String> need = needsOf(risks, symptoms);
        List<String> hit = new ArrayList<>();
        for (String kw : need) {
            if (p.items().stream().anyMatch(i -> i.contains(kw)) && !hit.contains(kw)) {
                hit.add(kw);
            }
        }
        List<String> reasons = new ArrayList<>();
        String cat = switch (p.type() == null ? "" : p.type()) {
            case "1" -> "常规套餐";
            case "2" -> "专项/定制";
            case "3" -> "贵宾套餐";
            case "4" -> "资格类套餐";
            default -> "套餐";
        };
        if ("deep".equals(purpose) && p.items().size() >= 25) {
            reasons.add("项目覆盖深（" + p.items().size() + " 个组合）");
        }
        if ("top".equals(purpose) && p.tags().contains("胃肠镜")) {
            reasons.add("含胃肠镜等高端项目");
        }
        if (budget > 0 && p.price() <= budget) {
            reasons.add("在预算内");
        } else if (budget > 0) {
            reasons.add("略超预算，可增减项微调");
        }
        if (!hit.isEmpty()) {
            reasons.add("覆盖你的关注点：" + String.join("、", hit.subList(0, Math.min(4, hit.size()))));
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("c", p.code());
        m.put("n", p.name());
        m.put("price", p.price());
        m.put("cat", cat);
        m.put("level", p.type());
        m.put("items", p.items().size());
        m.put("itemNames", p.items().subList(0, Math.min(8, p.items().size())));
        m.put("tags", new ArrayList<>(p.tags()));
        m.put("hit", hit.subList(0, Math.min(6, hit.size())));
        m.put("reasons", reasons);
        m.put("sex", p.sex());
        return m;
    }

    @SuppressWarnings("unchecked")
    private String cardText(List<Map<String, Object>> cards) {
        if (cards.isEmpty()) {
            return "没有找到符合条件的套餐，建议放宽预算或调整性别/妇科选项后再问。";
        }
        StringBuilder sb = new StringBuilder("按你的情况，我选了这几个（价格以院内套餐库为准）：\n");
        String[] label = {"【最匹配】", "【备选2】", "【备选3】"};
        for (int i = 0; i < cards.size(); i++) {
            Map<String, Object> c = cards.get(i);
            sb.append(label[Math.min(i, 2)]).append(c.get("n")).append("  ¥")
                    .append(String.format("%,.0f", dbl(c.get("price"))))
                    .append("  编码 ").append(c.get("c")).append('\n');
            List<String> names = (List<String>) c.get("itemNames");
            if (names != null && !names.isEmpty()) {
                sb.append("    主要项目：").append(String.join("、", names)).append('\n');
            }
        }
        return sb.toString();
    }

    private double score(Pkg p, String sex, Integer age, double budget, String purpose,
                         String marital, List<String> risks, List<String> symptoms) {
        double s = 0;
        String name = p.name();
        String type = p.type() == null ? "" : p.type();
        int itemCount = p.items().size();

        // 「不做」类模板不给推荐
        if (name.contains("不做")) {
            s -= 40;
        }

        // 用途匹配
        if (purpose != null) {
            switch (purpose) {
                case "entry" -> {
                    if ("4".equals(type)) {
                        s += 34;
                    }
                    if (name.matches(".*(入职|招工|入户).*")) {
                        s += 42;
                    } else if (name.contains("公务员")) {
                        s += 16;
                    }
                    if (itemCount > 30) {
                        s -= 12;
                    }
                }
                case "gov" -> {
                    if ("4".equals(type)) {
                        s += 34;
                    }
                    if (name.contains("公务员")) {
                        s += 45;
                    }
                    if (itemCount > 30) {
                        s -= 12;
                    }
                }
                case "normal" -> {
                    if ("1".equals(type)) {
                        s += 24;
                    } else if ("2".equals(type)) {
                        s += 12;
                    }
                    if (name.contains("筛查")) {
                        s -= 8;
                    }
                }
                case "deep" -> {
                    if (itemCount >= 25) {
                        s += 18;
                    } else if (itemCount >= 15) {
                        s += 10;
                    }
                    if (p.tags().contains("影像深度")) {
                        s += 14;
                    }
                    if (name.matches(".*(深度|精英|高知|豪华|贵宾|全面).*")) {
                        s += 10;
                    }
                }
                case "top" -> {
                    if ("3".equals(type)) {
                        s += 32;
                    }
                    if (p.tags().contains("胃肠镜")) {
                        s += 26;
                    }
                }
                case "marry" -> {
                    // 只认婚育类套餐名；「已婚/未婚」只是婚姻状态词，不能当婚育套餐
                    if (name.matches(".*(婚检|婚育|孕前|优生|备孕|育前).*")) {
                        s += 36;
                    } else if (name.contains("婚")) {
                        s += 6;
                    }
                    if ("2".equals(sex) && p.tags().contains("妇科")) {
                        s += 8;
                    }
                }
                default -> s += 0;
            }
        }

        // 预算
        if (budget > 0) {
            if (p.price() <= budget) {
                s += 22;
            } else if (p.price() <= budget * 1.2) {
                s += 6;
            } else {
                s -= 28;
            }
        }

        // 年龄：名称里带「45岁及以上 / 45岁以下」等
        Matcher am = Pattern.compile("(\\d{2})\\s*岁\\s*(及以上|以上|以下)").matcher(name);
        if (am.find() && age != null) {
            int cut = Integer.parseInt(am.group(1));
            boolean over = am.group(2).contains("以上");
            boolean match = over ? age >= cut : age < cut;
            s += match ? 14 : -34;
        }

        // 婚姻：名称带「已婚 / 未婚」
        if (marital != null && !marital.isBlank()) {
            boolean married = "1".equals(marital);
            if (name.contains("已婚")) {
                s += married ? 12 : -30;
            } else if (name.contains("未婚")) {
                s += married ? -30 : 12;
            }
        }

        // 风险与症状覆盖
        List<String> need = needsOf(risks, symptoms);
        int hitCount = 0;
        for (String kw : need) {
            if (p.items().stream().anyMatch(i -> i.contains(kw))) {
                hitCount++;
            }
        }
        s += Math.min(hitCount * 7, 30);

        // 丰富度（组合越多基础覆盖越好，但别压过用途权重）
        s += Math.min(itemCount * 0.25, 10);
        return s;
    }

    /**
     * 风险因素归一化：前端问卷传的是中文选项名（如「高血压/心血管」「吸烟」），
     * 也允许直接传内部 key（hypertension/smoke），两者都落到同一需求集。
     *
     * @param r 原始风险项
     * @return 内部 key
     */
    private static String normRisk(String r) {
        if (r == null || r.isBlank()) {
            return "";
        }
        String s = r.trim();
        if (RISK_NEED.containsKey(s)) {
            return s;
        }
        if (s.contains("吸烟") || s.contains("抽烟") || s.contains("粉尘") || s.contains("咳嗽")) {
            return "smoke";
        }
        if (s.contains("饮酒")) {
            return "drink";
        }
        if (s.contains("血压") || s.contains("心血管") || s.contains("心脏") || s.contains("颈肩腰腿")) {
            return "hypertension";
        }
        if (s.contains("血糖") || s.contains("糖尿病") || s.contains("消瘦")) {
            return "sugar";
        }
        if (s.contains("脂肪肝") || s.contains("超重") || s.contains("肝") || s.contains("代谢")) {
            return "fatty";
        }
        if (s.contains("甲状腺")) {
            return "thyroid";
        }
        return s;
    }

    private List<String> needsOf(List<String> risks, List<String> symptoms) {
        List<String> need = new ArrayList<>();
        for (String r : risks) {
            need.addAll(RISK_NEED.getOrDefault(normRisk(r), List.of()));
        }
        for (String sy : symptoms) {
            for (Map.Entry<String, List<String>> e : SYMPTOM_NEED.entrySet()) {
                if (sy.contains(e.getKey())) {
                    need.addAll(e.getValue());
                }
            }
        }
        return new ArrayList<>(new LinkedHashSet<>(need));
    }

    /* ===================== 操作指南 / 排障 ===================== */

    /** 指南检索，返回命中条目与"是不是只有一条"的判断。 */
    public Map<String, Object> guide(String text) {
        List<Map<String, Object>> hits = knowledge.searchGuide(text);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", hits.size());
        out.put("hit", hits.isEmpty() ? null : hits.get(0));
        out.put("candidates", hits.size() > 1 ? hits.subList(1, Math.min(5, hits.size())) : List.of());
        out.put("all", hits.isEmpty() ? List.of() : hits.subList(0, Math.min(4, hits.size())));
        // 用户直接报了一个人（证号+姓名/手机/套餐）时，前端可以一键跳界面并代填
        out.put("fill", extractFill(text));
        return out;
    }

    /** 「X套餐」里的 X：先去口语前缀，如「选个商务A套餐」→ 商务A。 */
    private static final Pattern PKG_KW = Pattern.compile("([\\u4e00-\\u9fa5A-Za-z0-9]{1,10})套餐");
    /** 挖掉常见词后剩下的短词不算姓名。 */
    private static final Pattern NAME_STOP = Pattern.compile("(套餐|手机|号码|电话|证件|身份|体检|登记|挂号|男士|女士|先生|小姐|你好|请问|帮我|麻烦)");

    /**
     * 从一句话里抽出一个要登记的人：18 位身份证号必须有，姓名 / 手机 / 套餐名能抽到就带上。
     *
     * @param q 用户原话
     * @return fill 数据（抽不到证号或姓名时返回空 Map，前端就不显示「照着做」）
     */
    public Map<String, Object> extractFill(String q) {
        if (q == null || q.isBlank()) {
            return Map.of();
        }
        Matcher id = IDCARD.matcher(q);
        if (!id.find()) {
            return Map.of();
        }
        String idNo = id.group().toUpperCase();
        String phone = "";
        Matcher ph = Pattern.compile("(?<!\\d)1[3-9]\\d{9}(?!\\d)").matcher(q.replace(idNo, " "));
        if (ph.find()) {
            phone = ph.group();
        }
        String pkgKw = "";
        Matcher pk = PKG_KW.matcher(q);
        if (pk.find()) {
            pkgKw = pk.group(1).replaceAll("^(选个|选一个|来一个|来个|一个|一份|订个|要个|要|选|做|加)", "").trim();
        }
        String rest = q.replace(idNo, " ")
                .replaceAll("1[3-9]\\d{9}", " ")
                .replaceAll("[\\u4e00-\\u9fa5A-Za-z0-9]{1,10}套餐", " ")
                .replaceAll("(手机号码|手机号|手机|电话|姓名|名字|证件号码|证件号|身份证号码|身份证号|身份证|登记|体检|挂号|一下|帮我|请|麻烦)", " ");
        String name = "";
        Matcher nm = Pattern.compile("[\\u4e00-\\u9fa5]{2,4}").matcher(rest);
        while (nm.find()) {
            String s = nm.group();
            if (!NAME_STOP.matcher(s).matches()) {
                name = s;
                break;
            }
        }
        if (name.isBlank()) {
            return Map.of();
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", name);
        m.put("idCardNo", idNo);
        if (!phone.isBlank()) {
            m.put("phone", phone);
        }
        if (!pkgKw.isBlank()) {
            m.put("pkgKeyword", pkgKw);
        }
        return m;
    }

    /** 报告排障检索。 */
    public Map<String, Object> trouble(String text) {
        List<Map<String, Object>> hits = knowledge.searchTrouble(text);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", hits.size());
        out.put("all", hits.isEmpty() ? List.of() : hits.subList(0, Math.min(4, hits.size())));
        return out;
    }

    /* ===================== 主检判读 ===================== */

    /** 血压双值：152/96、152／96、152 96、152，96、152、96 都能吃。 */
    private static final Pattern BP = Pattern.compile(
            "(\\d{2,3})\\s*(?:/|／|、|,|，|\\s)\\s*(\\d{2,3})(?!\\s*(?:岁|年|位|元|块|mg|mm|cm|kg))");
    private static final Pattern NODULE = Pattern.compile(
            "(TI-?RADS|BI-?RADS)\\s*([0-9]{1,2})\\s*类?[^0-9]{0,8}(\\d+(?:\\.\\d+)?)\\s*mm", Pattern.CASE_INSENSITIVE);
    private static final Pattern NUM = Pattern.compile("(-?\\d+(?:\\.\\d+)?)");

    /** 指标别名 → doctor 规则 key。 */
    private static final Map<String, String> DOC_ALIAS = new LinkedHashMap<>();

    static {
        DOC_ALIAS.put("血压", "bp");
        DOC_ALIAS.put("收缩压", "bp");
        DOC_ALIAS.put("舒张压", "bp");
        DOC_ALIAS.put("血糖", "glu");
        DOC_ALIAS.put("空腹血糖", "glu");
        DOC_ALIAS.put("餐后血糖", "glu");
        DOC_ALIAS.put("葡萄糖", "glu");
        DOC_ALIAS.put("尿酸", "ua");
        DOC_ALIAS.put("血尿酸", "ua");
        DOC_ALIAS.put("甘油三酯", "tg");
        DOC_ALIAS.put("甘油三脂", "tg");
        DOC_ALIAS.put("胆固醇", "ldl");
        DOC_ALIAS.put("总胆固醇", "ldl");
        DOC_ALIAS.put("低密度", "ldl");
        DOC_ALIAS.put("转氨酶", "alt");
        DOC_ALIAS.put("谷丙", "alt");
        DOC_ALIAS.put("ALT", "alt");
        DOC_ALIAS.put("血红蛋白", "hb");
        DOC_ALIAS.put("贫血", "hb");
        DOC_ALIAS.put("TSH", "tsh");
        DOC_ALIAS.put("促甲状腺", "tsh");
        DOC_ALIAS.put("BMI", "bmi");
        DOC_ALIAS.put("体重指数", "bmi");
    }

    /**
     * 体检值判读：识别指标与数值，给出 A/B/C 分级、判读与建议。
     *
     * @param text 医生/客服粘贴的原始描述，如「血压 152/96」「甲状腺结节 TI-RADS 3 类 6mm」
     * @return 判读结果，识别不出指标时 matched=false
     */
    public Map<String, Object> interpret(String text) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (text == null || text.isBlank()) {
            out.put("matched", false);
            out.put("say", "请把体检值发我，比如「血压 152/96」「空腹血糖 7.2」「尿酸 486」。");
            return out;
        }
        String t = text.trim();

        // 影像结节优先
        Matcher nm = NODULE.matcher(t);
        if (nm.find()) {
            String kind = nm.group(1).toUpperCase().replace("-", "-");
            int cls = Integer.parseInt(nm.group(2));
            double size = Double.parseDouble(nm.group(3));
            String grade;
            String say;
            if (cls >= 4) {
                grade = "C";
                say = kind + " " + cls + " 类属可疑，建议专科评估，必要时穿刺活检，不要只等复查。";
            } else if (cls == 3) {
                grade = "B";
                say = kind + " 3 类风险偏低，建议 6–12 个月复查同类影像，观察大小与形态变化。";
            } else {
                grade = "A";
                say = kind + " " + cls + " 类为良性表现，年度复查即可。";
            }
            out.put("matched", true);
            out.put("item", kind + " 结节");
            out.put("value", fmt(size) + "mm / " + cls + " 类");
            out.put("grade", grade);
            out.put("say", say);
            out.put("advice", List.of("记录结节位置与大小基线", "下次复查用同一设备同类切面便于对比"));
            return out;
        }

        // 血压：152/96、152 96、152，96 都认；只说一个收缩压也判
        if (t.contains("血压") || t.contains("收缩压") || t.contains("舒张压") || t.contains("mmHg")) {
            Matcher bm = BP.matcher(t);
            if (bm.find()) {
                int sbp = Integer.parseInt(bm.group(1));
                int dbp = Integer.parseInt(bm.group(2));
                Map<String, Object> bpOut = band("bp", "血压", sbp, "mmHg", t);
                // 分级按收缩压，展示保留原始双值，医生看 152/96 比只写 152 准
                bpOut.put("value", sbp + "/" + dbp);
                bpOut.put("sbp", sbp);
                bpOut.put("dbp", dbp);
                return bpOut;
            }
            double one = firstNumberAfter(t, "血压");
            if (Double.isNaN(one)) {
                one = firstNumberAfter(t, "收缩压");
            }
            if (!Double.isNaN(one)) {
                return band("bp", "血压", one, "mmHg", t);
            }
        }

        // 其他单值指标：取「指标名之后」的最近数值，避免被「40 岁」「2026 年」抢走
        for (Map.Entry<String, String> e : DOC_ALIAS.entrySet()) {
            if (e.getKey().equals("血压")) {
                continue;
            }
            if (t.contains(e.getKey())) {
                double v = firstNumberAfter(t, e.getKey());
                if (!Double.isNaN(v)) {
                    return band(e.getValue(), e.getKey(), v, null, t);
                }
            }
        }

        out.put("matched", false);
        out.put("say", "没识别出具体指标。可以这样发我：「血压 152/96」「空腹血糖 7.2」「甘油三酯 3.1」「甲状腺结节 TI-RADS 3 类 6mm」。");
        return out;
    }

    /**
     * 取 {@code anchor} 之后最近的、有体检意义的数值。
     *
     * <p>跳过「40 岁」「2026 年」「18 位」「3000 元」这类噪声，也跳过超过 1000 的数值，
     * 免得「我今年 40 岁，血糖 7.8」被判成 40。</p>
     *
     * @return 找不到时返回 {@link Double#NaN}
     */
    private static double firstNumberAfter(String text, String anchor) {
        int at = text.indexOf(anchor);
        if (at < 0) {
            return Double.NaN;
        }
        Matcher m = NUM.matcher(text);
        while (m.find()) {
            if (m.start() < at) {
                continue;
            }
            double v = Double.parseDouble(m.group(1));
            if (v <= 0 || v > 1000) {
                continue;
            }
            String tail = text.substring(m.end()).stripLeading();
            if (tail.startsWith("岁") || tail.startsWith("年") || tail.startsWith("位")
                    || tail.startsWith("元") || tail.startsWith("块") || tail.startsWith("人")
                    || tail.startsWith("个") || tail.startsWith("次") || tail.startsWith("楼")) {
                continue;
            }
            return v;
        }
        return Double.NaN;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> band(String key, String label, double v, String unit, String raw) {
        for (Map<String, Object> rule : knowledge.doctor()) {
            if (!key.equals(String.valueOf(rule.get("k")))) {
                continue;
            }
            List<Map<String, Object>> bands = (List<Map<String, Object>>) rule.get("bands");
            if (bands == null) {
                break;
            }
            for (Map<String, Object> b : bands) {
                double max = dbl(b.get("max"));
                if (v <= max) {
                    Map<String, Object> out = new LinkedHashMap<>();
                    out.put("matched", true);
                    out.put("item", label);
                    out.put("value", fmt(v));
                    out.put("unit", rule.get("unit"));
                    out.put("grade", b.get("g"));
                    out.put("say", b.get("say"));
                    out.put("raw", raw);
                    return out;
                }
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("matched", false);
        out.put("say", "这条指标暂时没有内置判读规则，建议按科室参考区间人工判断。");
        return out;
    }

    /* ===================== 对话路由 ===================== */

    /**
     * 对话入口：先试 Rasa 拿意图（可选），再走本地业务能力。
     *
     * @param text      用户这句话
     * @param sessionId 会话标识，透传给 Rasa
     * @return intent / confidence / reply 与结构化数据
     */
    public Map<String, Object> chat(String text, String sessionId) {
        String q = text == null ? "" : text.trim();
        String intent = null;
        double confidence = 0;
        String source = "local";

        Map<String, Object> rasa = callRasa(q, sessionId);
        if (rasa != null) {
            String rasaIntent = (String) rasa.get("intent");
            double rasaConf = dbl(rasa.get("confidence"));
            // 置信度不够、或 Rasa 判成「不在范围」时不采纳，交给本地规则再判一次
            if (rasaIntent != null && !rasaIntent.isBlank()
                    && rasaConf >= rasaMinConfidence
                    && !"out_of_scope".equals(rasaIntent)
                    && !"nlu_fallback".equals(rasaIntent)) {
                intent = rasaIntent;
                confidence = rasaConf;
                source = "rasa";
            }
        }
        // 排障句（打不出来 / 扫不出 / 查不到）优先走报告排障，别被「操作指南」抢走
        if (preferTrouble(q)) {
            intent = "ask_report";
            confidence = Math.max(confidence, 0.7);
            source = rasa == null ? "local" : "rule-over-rasa";
        } else if (IDCARD.matcher(q).find()) {
            // 直接报一个 18 位身份证号（多半是要登记一个人）：给现场登记示范，别被 Rasa 判成 inform_age
            intent = "ask_guide";
            confidence = Math.max(confidence, 0.75);
            source = rasa == null ? "local" : "rule-over-rasa";
        } else if (preferGuide(q)) {
            // 操作型问句（怎么加 / 在哪配 / 新增）压过推荐：问「套餐怎么建」要的是步骤，不是推荐
            intent = "ask_guide";
            confidence = Math.max(confidence, 0.7);
            source = rasa == null ? "local" : "rule-over-rasa";
        }
        if (intent == null || intent.isBlank()) {
            intent = detectIntent(q);
            confidence = 0.6;
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("intent", intent);
        out.put("confidence", confidence);
        out.put("intentSource", source);

        switch (intent) {
            case "ask_package", "recommend_package", "ask_package_recommend" -> {
                Map<String, Object> quiz = extractQuiz(q);
                if (quiz.size() >= 2) {
                    Map<String, Object> rec = recommend(quiz);
                    out.put("data", rec);
                    out.put("reply", rec.get("text"));
                    out.put("needQuiz", false);
                } else {
                    out.put("needQuiz", true);
                    out.put("reply", "我可以按你的情况推荐套餐。告诉我：性别、年龄、预算、主要目的（入职/常规/婚育/深度/高端），我直接给结果；也点下面问卷一步步选。");
                }
            }
            case "ask_guide" -> {
                // 报了一个人的证号来问的，按「现场登记」讲步骤，并把这个人作为可一键代填的数据一起返回
                boolean hasPerson = IDCARD.matcher(q).find();
                Map<String, Object> g = guide(hasPerson ? "现场登记" : q);
                if (hasPerson) {
                    Map<String, Object> fill = extractFill(q);
                    if (!fill.isEmpty()) {
                        g.put("fill", fill);
                    }
                }
                out.put("data", g);
                Map<String, Object> hit = (Map<String, Object>) g.get("hit");
                if (hit == null) {
                    out.put("reply", "没匹配到具体模块。可以问我：组合项目怎么加、单位套餐怎么建、现场登记怎么录、结算单金额怎么对、导检单怎么打、报告怎么发。");
                } else {
                    // route 有些条目是第一步的复述，重复时就别念两遍
                    String route = String.valueOf(hit.get("route") == null ? "" : hit.get("route")).trim();
                    List<?> steps = (List<?>) hit.get("steps");
                    String first = steps == null || steps.isEmpty() ? "" : String.valueOf(steps.get(0)).trim();
                    boolean dup = route.isBlank()
                            || first.replaceAll("^入口[：:]\\s*", "").startsWith(route.replaceAll("^入口[：:]\\s*", "").replaceAll("[。；;]$", ""));
                    out.put("reply", hit.get("title") + "：" + (dup ? "" : route.replaceAll("[。．.；;]$", "") + "，") + "共 "
                            + (steps == null ? 0 : steps.size()) + " 步，点开看详细步骤。");
                }
            }
            case "ask_doctor", "ask_doctor_interpret" -> {
                Map<String, Object> d = interpret(q);
                out.put("data", d);
                out.put("reply", d.get("matched") == Boolean.TRUE
                        ? d.get("item") + " " + d.get("value") + " → " + d.get("grade") + " 级。" + d.get("say")
                        : d.get("say"));
            }
            case "ask_report", "ask_report_trouble" -> {
                Map<String, Object> r = trouble(q);
                out.put("data", r);
                List<Map<String, Object>> all = (List<Map<String, Object>>) r.get("all");
                out.put("reply", all.isEmpty()
                        ? "报告这块常见问题有：列表查不到人、打印空白、条码扫不出、一直生成中、单位名单为空。说说你遇到哪个。"
                        : "找到 " + all.size() + " 条相关的，第一条是「" + all.get(0).get("q") + "」，点开看原因与处理。");
            }
            default -> {
                out.put("reply", "我是体检系统客服助手，能做四件事：①按问卷推荐套餐 ②系统操作指南 ③主检结果判读 ④报告问题排查。直接问我，或者点下面按钮。");
            }
        }
        return out;
    }

    /** 本地意图识别（Rasa 未配置或不可用时的兜底）。 */
    public String detectIntent(String q) {
        if (q == null || q.isBlank()) {
            return "unknown";
        }
        boolean numeric = NUM.matcher(q).find();
        if (numeric && q.matches(".*(血压|血糖|尿酸|甘油三酯|胆固醇|转氨酶|谷丙|血红蛋白|TSH|BMI|结节|TI-?RADS|BI-?RADS|偏高|偏低|异常|解读|怎么看|严不严重).*")) {
            return "ask_doctor";
        }
        if (preferTrouble(q)) {
            return "ask_report";
        }
        if (preferGuide(q)) {
            return "ask_guide";
        }
        if (q.matches(".*(套餐|推荐|选什么|多少钱|价格|预算).*")) {
            return "ask_package";
        }
        if (q.matches(".*(报告).*(查不到|打不出|空白|卡住|生成|队列|发放|扫不出|对不上|没有|缺).*")
                || q.matches(".*(查不到|打不出|空白|卡住|生成中|条码|扫码).*(报告|导检单|结算单).*")) {
            return "ask_report";
        }
        if (q.matches(".*(怎么|如何|在哪|哪里|步骤|操作|添加|新增|新建|配置|导入|保存|设置|删除|修改).*")) {
            if (q.matches(".*(组合|项目|套餐|单位|合同|登记|收费|结算|打印|导检|报告|模板|参数|字典|档案|名单|科室|总检).*")) {
                return "ask_guide";
            }
        }
        if (q.matches(".*(组合项目|单位套餐|现场登记|结算单|导检单|系统参数|主数据).*")) {
            return "ask_guide";
        }
        return "unknown";
    }

    /** 操作型动作词：出现这些词多半是在问「怎么点」。 */
    private static final Pattern GUIDE_ACTION = Pattern.compile(
            "(怎么|如何|怎样|咋|在哪|哪里|哪儿|入口|步骤|操作|添加|新增|新建|增加|配置|维护|导入|保存|删除|修改|编辑|设置|编码|录入|登记|建立|建个|建一)");
    /** 主数据 / 业务模块名词：跟动作词一起出现才认成操作指南。 */
    private static final Pattern GUIDE_DOMAIN = Pattern.compile(
            "(主数据|科室|项目|组合|套餐|检查单|操作人员|操作员|诊断|条件|单位|合同|登记|收费|结算|打印|模板|参数|字典|档案|名单|总检|报告|导检单|条码)");
    /** 这些是真在问「推荐/价格」，不能被上面那条抢走。 */
    private static final Pattern GUIDE_RECO = Pattern.compile(
            "(推荐|选什么|选哪个|选哪款|哪款好|怎么选|怎么挑|多少钱|预算|\\d{3,5}\\s*(元|块|以内|左右))");

    /** 18 位身份证号：报号码来问的，基本都是在登记。 */
    private static final Pattern IDCARD = Pattern.compile("(?<!\\d)\\d{17}[\\dXx](?!\\d)");

    /** 是不是「教我点哪里」的问句：动作词 + 模块名词，且不是推荐/报价。 */
    private boolean preferGuide(String q) {
        if (q == null || q.isBlank()) {
            return false;
        }
        return GUIDE_ACTION.matcher(q).find()
                && GUIDE_DOMAIN.matcher(q).find()
                && !GUIDE_RECO.matcher(q).find();
    }

    /** 排障信号：单据/报告出不来、扫不出、对不上。 */
    private static final Pattern TROUBLE_SIGN = Pattern.compile(
            "(打不出|打印不出|打不开|打不|空白|卡住|卡在|卡着|生成中|扫不出|扫不了|扫不上|对不上|查不到|没有反应|不显示|没反应)");
    private static final Pattern TROUBLE_OBJ = Pattern.compile("(报告|导检单|结算单|条码|打印|名单|结果)");

    /** 是不是「出问题了」的问句，排障优先于指南。 */
    private boolean preferTrouble(String q) {
        if (q == null || q.isBlank()) {
            return false;
        }
        return TROUBLE_SIGN.matcher(q).find() && TROUBLE_OBJ.matcher(q).find();
    }

    /** 从一句话里抽问卷槽位（够直接推荐才返回）。 */
    private Map<String, Object> extractQuiz(String q) {
        Map<String, Object> quiz = new LinkedHashMap<>();
        if (q.matches(".*(男|男性|先生).*")) {
            quiz.put("sex", "1");
        } else if (q.matches(".*(女|女性|女士|太太).*")) {
            quiz.put("sex", "2");
        }
        Matcher am = Pattern.compile("(\\d{1,2})\\s*(岁|周岁)").matcher(q);
        if (am.find()) {
            quiz.put("age", Integer.parseInt(am.group(1)));
        }
        Matcher bm = Pattern.compile("(?:预算|大概|左右|不超过|最多)\\s*(\\d{3,5})|(\\d{3,5})\\s*(?:元|块|以内|左右)").matcher(q);
        if (bm.find()) {
            quiz.put("budget", Double.parseDouble(bm.group(1) != null ? bm.group(1) : bm.group(2)));
        }
        if (q.matches(".*(入职|招工).*")) {
            quiz.put("purpose", "entry");
        } else if (q.matches(".*(公务员).*")) {
            quiz.put("purpose", "gov");
        } else if (q.matches(".*(婚|孕|备孕|优生).*")) {
            quiz.put("purpose", "marry");
        } else if (q.matches(".*(深度|全面|40\\+|上了年纪).*")) {
            quiz.put("purpose", "deep");
        } else if (q.matches(".*(高端|胃肠镜|贵宾|豪华).*")) {
            quiz.put("purpose", "top");
        } else if (q.matches(".*(常规|年度|每年|体检一下).*")) {
            quiz.put("purpose", "normal");
        }
        List<String> risks = new ArrayList<>();
        if (q.matches(".*(高血压|血压高).*")) {
            risks.add("hypertension");
        }
        if (q.matches(".*(抽烟|吸烟|烟龄).*")) {
            risks.add("smoke");
        }
        if (q.matches(".*(脂肪肝).*")) {
            risks.add("fatty");
        }
        if (q.matches(".*(糖尿病|血糖高).*")) {
            risks.add("sugar");
        }
        if (q.matches(".*(甲状腺).*")) {
            risks.add("thyroid");
        }
        if (q.matches(".*(喝酒|饮酒).*")) {
            risks.add("drink");
        }
        if (!risks.isEmpty()) {
            quiz.put("risks", risks);
        }
        if (q.matches(".*(不做妇科|不做妇科检查|妇科不做).*")) {
            quiz.put("gynOk", "no");
        }
        return quiz;
    }

    /* ===================== Rasa 可选调用 ===================== */

    /**
     * 调 Rasa 拿意图与置信度。
     *
     * <p>方案 B 只用它的 NLU，不用它的对话策略，所以走解析端点 {@code /model/parse}：
     * 请求体 {@code {"text": "..."}}，返回
     * {@code {"text":..,"intent":{"name":..,"confidence":..},"intent_ranking":[..],"entities":[..]}}。
     * 配置 {@code hms.assistant.rasa.url} 可以写 base（{@code http://127.0.0.1:5005}）、
     * 也可以写历史注释里的 {@code /webhooks/rest/webhook}，内部统一归一化到 parse 端点。</p>
     *
     * <p>未配置、超时、非 200、无 intent 一律返回 null，业务照常走本地规则。</p>
     */
    private Map<String, Object> callRasa(String text, String sessionId) {
        String url = normalizeRasaParseUrl(rasaUrl);
        if (url == null) {
            return null;
        }
        try {
            String body = mapper.writeValueAsString(Map.of("text", text));
            HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofMillis(rasaTimeoutMs))
                    .header("Content-Type", "application/json; charset=utf-8")
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() != 200) {
                log.debug("Rasa /model/parse 返回 {}，降级本地规则", resp.statusCode());
                return null;
            }
            JsonNode root = mapper.readTree(resp.body());
            JsonNode intentNode = root.path("intent");
            if (!intentNode.hasNonNull("name")) {
                log.debug("Rasa 返回里没有 intent 字段，降级本地规则");
                return null;
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("intent", intentNode.get("name").asText());
            out.put("confidence", intentNode.path("confidence").asDouble(0));
            out.put("entities", root.path("entities"));
            out.put("text", root.path("text").asText(text));
            return out;
        } catch (Exception e) {
            log.debug("Rasa 调用未成功，降级本地规则：{}", e.getMessage());
        }
        return null;
    }

    /** 把 hms.assistant.rasa.url 归一成 {@code .../model/parse}；空值返回 null。 */
    private String normalizeRasaParseUrl(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String u = raw.trim();
        while (u.endsWith("/")) {
            u = u.substring(0, u.length() - 1);
        }
        if (u.endsWith("/model/parse")) {
            return u;
        }
        int hook = u.indexOf("/webhooks/");
        if (hook > 0) {
            u = u.substring(0, hook);
        }
        return u + "/model/parse";
    }

    /* ===================== 工具方法 ===================== */

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    private static double dbl(Object o) {
        if (o instanceof Number n) {
            return n.doubleValue();
        }
        if (o == null) {
            return 0;
        }
        try {
            return Double.parseDouble(String.valueOf(o).trim());
        } catch (Exception e) {
            return 0;
        }
    }

    private static Integer intOrNull(Object o) {
        double d = dbl(o);
        return d <= 0 ? null : (int) d;
    }

    private static List<String> asStrings(Object o) {
        List<String> out = new ArrayList<>();
        if (o instanceof List<?> l) {
            for (Object x : l) {
                if (x != null) {
                    out.add(String.valueOf(x));
                }
            }
        } else if (o != null && !String.valueOf(o).isBlank()) {
            out.add(String.valueOf(o));
        }
        return out;
    }

    private static String fmt(double v) {
        return v == Math.floor(v) ? String.valueOf((long) v) : String.valueOf(v);
    }
}
