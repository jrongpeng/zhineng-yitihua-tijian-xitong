package com.hms.admin.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 诊断判断条件自动生成：把「诊断库」里形如「项目名 + 增高/降低」的诊断，反推成可执行判断条件。
 *
 * <p>推导来源（优先级从高到低）：
 * <ol>
 *   <li>数值型：诊断名去掉方向词后能在体检项目字典里定位到项目 —— 项目有参考区间就生成 {@code >上限} / {@code <下限}，
 *       没有参考区间就生成 {@code 异常}（结果被标记异常/超出参考区间即命中），并把区间写进 ref_min/ref_max。</li>
 *   <li>文本/影像型：原系统「阳性配置」里的主关键字出现在诊断名中 —— 生成 {@code 包含 关键字} 条件，
 *       字段取该规则的项目名（如 心电图、胸部正位片、腹部彩超）。</li>
 * </ol>
 * 生成的条件 source='AUTO'，可在诊断管理里人工改成 MANUAL，重建时不会覆盖人工条件。
 */
@Service
public class DiagnosisConditionAutoService {

    private static final Logger log = LoggerFactory.getLogger(DiagnosisConditionAutoService.class);

    private final JdbcTemplate jdbc;

    public DiagnosisConditionAutoService(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    /** 方向词 → HIGH / LOW，长词优先 */
    private static final String[][] DIRS = {
            {"增高", "HIGH"}, {"升高", "HIGH"}, {"偏高", "HIGH"}, {"增加", "HIGH"}, {"上升", "HIGH"},
            {"降低", "LOW"}, {"减低", "LOW"}, {"偏低", "LOW"}, {"减少", "LOW"}, {"下降", "LOW"},
            {"高", "HIGH"}, {"低", "LOW"}
    };

    /** 诊断名前缀噪声 */
    private static final Pattern LEAD_NOISE = Pattern.compile("^[▲★☆△◇◆■□●○※*\\s　]+");
    private static final Pattern TAIL_PAREN = Pattern.compile("[（(][^（()）]*[）)]\\s*$");
    private static final Pattern RANGE = Pattern.compile("^\\s*(-?\\d+(?:\\.\\d+)?)\\s*[-~～—]{1,2}\\s*(-?\\d+(?:\\.\\d+)?)\\s*$");
    private static final Pattern LE = Pattern.compile("^\\s*[≤<]\\s*(-?\\d+(?:\\.\\d+)?)");
    private static final Pattern GE = Pattern.compile("^\\s*[≥>]\\s*(-?\\d+(?:\\.\\d+)?)");

    /** 无方向词时用于影像/文本诊断的核心词（避免过短词误伤） */
    private static final Set<String> GENERIC_STOP = Set.of("异常", "阳性", "改变", "增高", "降低", "其他");

    /**
     * 把原系统「阳性配置」的判定口径回填到体检项目：阳性标记（A/B/C）、异常提示（含关键字/阈值即阳性）。
     * 只补空字段，不覆盖医院已维护的内容。
     */
    public Map<String, Object> backfillItemPositive(boolean dryRun, boolean overwrite) {
        List<Map<String, Object>> pcs;
        try {
            pcs = jdbc.queryForList("SELECT config_code,dept_name,item_name,data_type,grade,keyword,sub_keyword,"
                    + "min_value,max_value,abnormal_suggest FROM positive_config");
        } catch (Exception e) {
            return Map.of("skipped", "no positive_config table");
        }
        Map<String, List<Map<String, Object>>> byName = new HashMap<>();
        for (Map<String, Object> it : jdbc.queryForList(
                "SELECT id,item_name,dept_name,positive_symbol,abnormal_tip FROM kb_exam_item WHERE is_deleted=0")) {
            String n = s(it.get("item_name"));
            if (n.isEmpty()) continue;
            byName.computeIfAbsent(n, k -> new ArrayList<>()).add(it);
            String nn = normName(n);
            if (!nn.equals(n)) byName.computeIfAbsent(nn, k -> new ArrayList<>()).add(it);
        }
        // 同一项目常有多条阳性规则（如心电图：心肌缺血 / 心肌梗死 / 房颤…），按项目聚合后一次写入
        Map<Object, Map<String, Object>> target = new LinkedHashMap<>();
        Map<Object, LinkedHashSet<String>> tips = new LinkedHashMap<>();
        Map<Object, Set<String>> grades = new LinkedHashMap<>();
        int noItem = 0;
        for (Map<String, Object> pc : pcs) {
            String name = s(pc.get("item_name"));
            if (name.isEmpty()) continue;
            List<Map<String, Object>> hit = byName.get(name);
            if (hit == null) hit = byName.get(normName(name));
            if (hit == null || hit.isEmpty()) { noItem++; continue; }
            Map<String, Object> it = pickDept(hit, s(pc.get("dept_name")));
            Object id = it.get("id");
            target.putIfAbsent(id, it);
            String tip = tipOf(pc);
            if (!tip.isBlank()) tips.computeIfAbsent(id, k -> new LinkedHashSet<>()).add(tip);
            String g = s(pc.get("grade"));
            if (!g.isBlank()) grades.computeIfAbsent(id, k -> new LinkedHashSet<>()).add(g);
        }

        int updated = 0, kept = 0;
        List<String> samples = new ArrayList<>();
        for (Map.Entry<Object, Map<String, Object>> e : target.entrySet()) {
            Map<String, Object> it = e.getValue();
            boolean hasSymbol = !s(it.get("positive_symbol")).isBlank();
            boolean hasTip = !s(it.get("abnormal_tip")).isBlank();
            if (hasSymbol && hasTip && !overwrite) { kept++; continue; }

            String joined = String.join("；", tips.getOrDefault(e.getKey(), new LinkedHashSet<>()));
            if (joined.length() > 240) joined = joined.substring(0, 237) + "…";
            // 同一项目下多条规则的阳性级别不一致时，不写入默认阳性符号（避免把小阳性统一标成大阳性）
            Set<String> gs = grades.get(e.getKey());
            String grade = (gs != null && gs.size() == 1) ? gs.iterator().next() : "";
            String symbol;
            if (grade.isBlank() && overwrite && gs != null && gs.size() > 1) {
                symbol = "";                                  // 多级别：不设默认符号，避免把轻阳性标成重阳性
            } else {
                symbol = (overwrite || !hasSymbol) && !grade.isBlank() ? grade : s(it.get("positive_symbol"));
            }
            String newTip = (overwrite || !hasTip) && !joined.isBlank() ? joined : s(it.get("abnormal_tip"));
            if (newTip.isBlank() && symbol.isBlank()) { continue; }
            if (!dryRun) {
                jdbc.update("UPDATE kb_exam_item SET positive_symbol=?, abnormal_tip=? WHERE id=?",
                        symbol.isBlank() ? null : symbol, newTip.isBlank() ? null : newTip, it.get("id"));
            }
            updated++;
            if (samples.size() < 10) samples.add(s(it.get("item_name")) + " → " + symbol + " / " + newTip);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ruleTotal", pcs.size());
        out.put("itemPositiveFilled", updated);
        out.put("itemNotFound", noItem);
        out.put("kept", kept);
        out.put("dryRun", dryRun);
        out.put("sample", samples);
        log.info("[DIAG-COND-AUTO] 体检项目阳性标记回填：更新 {} 条，项目未匹配 {} 条，保留 {} 条", updated, noItem, kept);
        return out;
    }

    /** 一条阳性配置对应的「判断条件」描述文本 */
    private static String tipOf(Map<String, Object> pc) {
        if (!s(pc.get("keyword")).isBlank()) {
            String tip = "含「" + s(pc.get("keyword")) + "」即阳性";
            if (!s(pc.get("sub_keyword")).isBlank()) tip += "（副：" + s(pc.get("sub_keyword")) + "）";
            return tip;
        }
        String mn = s(pc.get("min_value")), mx = s(pc.get("max_value"));
        // 数字型阳性配置里 min~max 表示「判为阳性」的取值区间
        if (isNum(mn) && isNum(mx)) return mn + "~" + mx + " 判阳性";
        if (isNum(mn)) return "≥" + mn + " 判阳性";
        if (isNum(mx)) return "≤" + mx + " 判阳性";
        if (!s(pc.get("abnormal_suggest")).isBlank()) return "异常推荐：" + s(pc.get("abnormal_suggest"));
        return "";
    }

    /**
     * 把判断条件（参考区间）回填到体检项目本身：min_value / max_value / ref_value_text / normal_result。
     *
     * <p>取值优先级与诊断条件一致：项目自身的 min/max → 常规参考值文本解析 → 内置常用参考区间字典。
     * 默认只补空字段（{@code overwrite=false}），不会覆盖医院已维护的项目参考值。
     */
    public Map<String, Object> backfillItemRanges(boolean dryRun, boolean overwrite) {
        List<Map<String, Object>> items = jdbc.queryForList(
                "SELECT id,item_code,item_name,dept_name,min_value,max_value,ref_value_text,normal_result "
                        + "FROM kb_exam_item WHERE is_deleted=0");
        int updated = 0, kept = 0, noRange = 0;
        List<String> samples = new ArrayList<>();
        for (Map<String, Object> it : items) {
            String min = s(it.get("min_value"));
            String max = s(it.get("max_value"));
            boolean ownRange = isNum(min) || isNum(max);
            if (ownRange && !overwrite) { kept++; continue; }

            if (!ownRange) {
                String[] r = parseRange(s(it.get("ref_value_text")));
                if (isNum(r[0])) min = r[0];
                if (isNum(r[1])) max = r[1];
            }
            if (!isNum(min) && !isNum(max)) {
                String dict = lookupDict(s(it.get("item_name")));
                if (dict != null) {
                    String[] p = dict.split(",");
                    if (isNum(p[0])) min = p[0].trim();
                    if (p.length > 1 && isNum(p[1])) max = p[1].trim();
                }
            }
            if (!isNum(min) && !isNum(max)) { noRange++; continue; }

            String rangeText = isNum(min) && isNum(max) ? min + "-" + max
                    : (isNum(max) ? "≤" + max : "≥" + min);
            String refText = s(it.get("ref_value_text")).isBlank() ? rangeText : s(it.get("ref_value_text"));
            String normal = s(it.get("normal_result")).isBlank() ? rangeText : s(it.get("normal_result"));
            if (!dryRun) {
                jdbc.update("UPDATE kb_exam_item SET min_value=?, max_value=?, ref_value_text=?, normal_result=? WHERE id=?",
                        isNum(min) ? min : null, isNum(max) ? max : null, refText, normal, it.get("id"));
            }
            updated++;
            if (samples.size() < 10) samples.add(s(it.get("item_name")) + " → " + rangeText);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("itemTotal", items.size());
        out.put("rangeFilled", updated);
        out.put("hadOwnRange", kept);
        out.put("noRange", noRange);
        out.put("dryRun", dryRun);
        out.put("sample", samples);
        log.info("[DIAG-COND-AUTO] 体检项目参考区间回填：具备区间 {} 条，跳过已有 {} 条，无法推断 {} 条",
                updated, kept, noRange);
        return out;
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> autoBuild(boolean dryRun, boolean overwrite) {
        long t0 = System.currentTimeMillis();
        // 先把参考区间回填到体检项目，让项目自带判断条件；随后生成诊断条件时优先用项目自身区间
        Map<String, Object> backfill = backfillItemRanges(dryRun, false);
        Map<String, Object> positiveBackfill = backfillItemPositive(dryRun, false);
        List<Map<String, Object>> items = jdbc.queryForList(
                "SELECT item_code,item_name,dept_name,min_value,max_value,ref_value_text,unit,result_type_name "
                        + "FROM kb_exam_item WHERE is_deleted=0");
        List<Map<String, Object>> diags = jdbc.queryForList(
                "SELECT diag_code,diag_result,dept_name FROM kb_diagnosis WHERE is_deleted=0 ORDER BY diag_code");
        List<Map<String, Object>> pcs;
        try {
            pcs = jdbc.queryForList("SELECT config_code,dept_name,item_name,keyword,sub_keyword,min_value,max_value,abnormal_suggest "
                    + "FROM positive_config");
        } catch (Exception e) {
            pcs = new ArrayList<>();
        }

        // 项目名索引（同名多条时优先与诊断同科室）；同时建立「去括号/去空白/去测定」归一化索引
        Map<String, List<Map<String, Object>>> byName = new HashMap<>();
        for (Map<String, Object> it : items) {
            String n = s(it.get("item_name"));
            if (n.isEmpty()) continue;
            byName.computeIfAbsent(n, k -> new ArrayList<>()).add(it);
            String nn = normName(n);
            if (!nn.equals(n)) byName.computeIfAbsent(nn, k -> new ArrayList<>()).add(it);
        }

        // 关键字规则按关键字长度倒序，长关键字优先
        List<Map<String, Object>> kwRules = new ArrayList<>();
        for (Map<String, Object> pc : pcs) {
            String kw = s(pc.get("keyword"));
            if (kw.length() >= 2 && !s(pc.get("item_name")).isEmpty() && !GENERIC_STOP.contains(kw)) kwRules.add(pc);
        }
        kwRules.sort((a, b) -> s(b.get("keyword")).length() - s(a.get("keyword")).length());

        Map<String, List<Map<String, Object>>> planned = new LinkedHashMap<>();
        List<String> unmatched = new ArrayList<>();
        Map<String, Integer> byMode = new TreeMap<>();

        for (Map<String, Object> d : diags) {
            String code = s(d.get("diag_code"));
            String rawName = s(d.get("diag_result")).trim();
            String dept = s(d.get("dept_name"));
            if (code.isEmpty() || rawName.isEmpty()) continue;

            String name = LEAD_NOISE.matcher(rawName).replaceAll("").trim();
            Direction dir = detectDirection(name);
            String base = dir != null ? name.substring(0, name.length() - dir.suffix.length()).trim() : name;
            base = TAIL_PAREN.matcher(base).replaceAll("").trim();

            List<Map<String, Object>> built = new ArrayList<>();
            if (dir != null && base.length() >= 2) {
                Map<String, Object> item = resolveItem(base, dept, byName);
                if (item != null) {
                    built.add(numericCondition(item, dir));
                    // 同一诊断名常对应两个录入口径（血红蛋白 / 血红蛋白浓度），补一条 OR 条件，避免录结果字段名不同就匹配不到
                    for (Map<String, Object> alias : resolveAliases(base, dept, byName, item)) {
                        Map<String, Object> c2 = numericCondition(alias, dir);
                        c2.put("logic", "OR");
                        c2.put("remark", s(c2.get("remark")) + "（同义项目 OR 兜底）");
                        built.add(c2);
                    }
                }
            }
            if (built.isEmpty()) {
                Map<String, Object> kw = keywordCondition(name, dept, kwRules);
                if (kw != null) built.add(kw);
            }

            if (built.isEmpty()) { unmatched.add(rawName); continue; }
            for (Map<String, Object> c : built) {
                c.put("diag_code", code);
                c.put("source", "AUTO");
                planned.computeIfAbsent(code, k -> new ArrayList<>()).add(c);
                byMode.merge(s(c.get("mode")), 1, Integer::sum);
            }
        }

        int conds = planned.values().stream().mapToInt(List::size).sum();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("diagTotal", diags.size());
        out.put("plannedDiags", planned.size());
        out.put("plannedConditions", conds);
        out.put("byMode", byMode);
        out.put("unmatchedCount", unmatched.size());
        out.put("unmatchedSample", unmatched.subList(0, Math.min(20, unmatched.size())));
        out.put("dryRun", dryRun);
        out.put("itemRangeFilled", backfill.get("rangeFilled"));
        out.put("itemRangePending", backfill.get("noRange"));
        out.put("itemPositiveFilled", positiveBackfill.get("itemPositiveFilled"));
        out.put("costMs", System.currentTimeMillis() - t0);

        if (dryRun) {
            List<Map<String, Object>> sample = new ArrayList<>();
            int i = 0;
            for (Map.Entry<String, List<Map<String, Object>>> e : planned.entrySet()) {
                Map<String, Object> row = new LinkedHashMap<>(e.getValue().get(0));
                row.put("diag_code", e.getKey());
                sample.add(row);
                if (++i >= 15) break;
            }
            out.put("sample", sample);
            return out;
        }

        if (overwrite) jdbc.update("DELETE FROM diagnosis_condition WHERE source='AUTO'");
        int inserted = 0, skipped = 0;
        for (Map.Entry<String, List<Map<String, Object>>> e : planned.entrySet()) {
            Integer exist = jdbc.queryForObject("SELECT COUNT(*) FROM diagnosis_condition WHERE diag_code=?", Integer.class, e.getKey());
            if (exist != null && exist > 0) { skipped += e.getValue().size(); continue; }
            int sort = 1;
            Set<String> rowKeys = new HashSet<>();
            for (Map<String, Object> c : e.getValue()) {
                // 同一诊断下字段+运算符+阈值重复的只保留一条，避免同义项目/多候选重复落库
                String rowKey = s(c.get("field_name")) + "|" + s(c.get("operator")) + "|" + s(c.get("threshold"));
                if (!rowKeys.add(rowKey)) { skipped++; continue; }
                jdbc.update("INSERT INTO diagnosis_condition "
                                + "(diag_code,field_name,field_label,operator,threshold,logic,enabled,sort_no,remark,"
                                + "item_code,direction,ref_min,ref_max,source,match_note) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                        e.getKey(), s(c.get("field_name")), s(c.get("field_label")), s(c.get("operator")),
                        s(c.get("threshold")), "OR".equalsIgnoreCase(s(c.get("logic"))) ? "OR" : "AND",
                        1, sort++, s(c.get("remark")),
                        s(c.get("item_code")), s(c.get("direction")), s(c.get("ref_min")), s(c.get("ref_max")),
                        "AUTO", s(c.get("match_note")));
                inserted++;
            }
        }
        out.put("inserted", inserted);
        out.put("skippedExisting", skipped);
        out.put("itemRangeFilled", backfill.get("rangeFilled"));
        out.put("itemRangePending", backfill.get("noRange"));
        out.put("itemPositiveFilled", positiveBackfill.get("itemPositiveFilled"));
        Integer total = jdbc.queryForObject("SELECT COUNT(*) FROM diagnosis_condition", Integer.class);
        out.put("conditionTotal", total);
        log.info("[DIAG-COND-AUTO] 诊断 {} 条，生成条件 {} 条（写入 {}，跳过已有 {}），未解析 {} 条",
                diags.size(), conds, inserted, skipped, unmatched.size());
        return out;
    }

    // ---------------- 内部实现 ----------------

    private static final class Direction {
        final String suffix, code;
        Direction(String suffix, String code) { this.suffix = suffix; this.code = code; }
    }

    private static Direction detectDirection(String name) {
        for (String[] d : DIRS) {
            if (name.endsWith(d[0]) && name.length() > d[0].length() + 1) return new Direction(d[0], d[1]);
        }
        return null;
    }

    /** 同义项目（录入口径不一致时的 OR 兜底）：如「血红蛋白」与「血红蛋白浓度」 */
    private static List<Map<String, Object>> resolveAliases(String base, String dept,
                                                            Map<String, List<Map<String, Object>>> byName,
                                                            Map<String, Object> primary) {
        List<Map<String, Object>> out = new ArrayList<>();
        String primaryName = s(primary.get("item_name"));
        Set<String> seen = new HashSet<>();
        seen.add(primaryName);
        Set<String> usedItems = new HashSet<>();
        usedItems.add(primaryName);
        List<String> aliases = new ArrayList<>();
        aliases.add(base);
        for (String p : new String[]{"浓度", "水平", "含量", "总数", "测定"}) {
            if (base.endsWith(p) && base.length() > p.length() + 1) aliases.add(base.substring(0, base.length() - p.length()));
            else aliases.add(base + p);
        }
        for (String a : aliases) {
            if (a.equals(primaryName) || !seen.add(a)) continue;
            List<Map<String, Object>> hit = byName.get(a);
            if (hit == null || hit.isEmpty()) continue;
            Map<String, Object> it = pickDept(hit, dept);
            if (!hasRange(it)) continue;
            // 别名最终解析到的项目若与主项目同名，说明是同一字段，不再重复追加
            if (!usedItems.add(s(it.get("item_name")))) continue;
            out.add(it);
        }
        return out;
    }

    /** 项目名归一化匹配：精确 → 去括号/去血样前缀 → 前缀包含，逐级降级 */
    private static Map<String, Object> resolveItem(String base, String dept, Map<String, List<Map<String, Object>>> byName) {
        List<String> candidates = new ArrayList<>();
        candidates.add(base);
        candidates.add(TAIL_PAREN.matcher(base).replaceAll("").trim());
        for (String p : new String[]{"血清", "全血", "血浆", "血", "尿", "末梢血"}) {
            if (base.startsWith(p) && base.length() > p.length() + 1) candidates.add(base.substring(p.length()));
        }
        // 诊断名常用「…浓度/…水平/…数值」，而项目字典里可能是「…」本身
        for (String p : new String[]{"浓度", "水平", "含量", "数值", "总数", "测定"}) {
            if (base.endsWith(p) && base.length() > p.length() + 1) candidates.add(base.substring(0, base.length() - p.length()));
        }
        Map<String, Object> firstHit = null;
        for (String c : candidates) {
            List<Map<String, Object>> hit = byName.get(c);
            if (hit == null || hit.isEmpty()) continue;
            Map<String, Object> it = pickDept(hit, dept);
            // 同名多条时优先选「有参考区间」的那条，例如「血红蛋白浓度」无区间而「血红蛋白」有
            if (hasRange(it)) return it;
            if (firstHit == null) firstHit = it;
        }
        if (firstHit != null) return firstHit;
        // 归一化匹配：去括号内容、去空白、去「测定/定量/定性」
        for (String c : new ArrayList<>(candidates)) {
            String nc = normName(c);
            List<Map<String, Object>> hit = byName.get(nc);
            if (hit != null && !hit.isEmpty()) return pickDept(hit, dept);
        }
        // 前缀宽松匹配：唯一命中才采用
        for (String c : candidates) {
            Map<String, Object> only = null;
            int n = 0;
            for (Map.Entry<String, List<Map<String, Object>>> e : byName.entrySet()) {
                String nm = e.getKey();
                if (nm.length() >= 3 && (nm.startsWith(c) || c.startsWith(nm)) && Math.abs(nm.length() - c.length()) <= 3) {
                    n += e.getValue().size();
                    only = pickDept(e.getValue(), dept);
                }
            }
            if (n == 1 && only != null) return only;
        }
        return null;
    }

    private static Map<String, Object> pickDept(List<Map<String, Object>> list, String dept) {
        for (Map<String, Object> it : list) if (!dept.isEmpty() && dept.equals(s(it.get("dept_name")))) return it;
        return list.get(0);
    }

    /** 该项目是否已有可用于判定的参考区间（字典、上下限或参考值文本、内置字典） */
    private static boolean hasRange(Map<String, Object> it) {
        if (isNum(s(it.get("min_value"))) || isNum(s(it.get("max_value")))) return true;
        String[] r = parseRange(s(it.get("ref_value_text")));
        if (r[0] != null || r[1] != null) return true;
        return lookupDict(s(it.get("item_name"))) != null;
    }

    /** 内置参考区间查找：原名 → 去血样前缀 → 去「浓度/水平/含量」尾词 → 归一化 */
    private static String lookupDict(String name) {
        if (name == null || name.isBlank()) return null;
        String[] tries = {name, name.replace("血清", "").replace("全血", ""), normName(name)};
        for (String t : tries) {
            String v = REF_DICT.get(t);
            if (v != null) return v;
        }
        for (String p : new String[]{"浓度", "水平", "含量", "总数", "测定"}) {
            if (name.endsWith(p) && name.length() > p.length() + 1) {
                String v = REF_DICT.get(name.substring(0, name.length() - p.length()));
                if (v != null) return v;
            }
        }
        return null;
    }

    private static final Map<String, String> REF_DICT = new HashMap<>();
    static {
        // 常用检验项目参考区间（成人，通用口径；医院如需本地化可在诊断管理里直接改阈值）
        String[][] d = {
                {"白细胞计数", "3.5,9.5"}, {"红细胞计数", "4.0,5.5"}, {"血红蛋白", "130,175"},
                {"血小板计数", "125,350"}, {"中性粒细胞百分率", "40,75"}, {"淋巴细胞百分率", "20,50"},
                {"单核细胞百分率", "3,10"}, {"嗜酸性粒细胞百分率", "0.4,8"}, {"红细胞压积", "40,50"},
                {"平均红细胞体积", "82,100"}, {"平均血红蛋白量", "27,34"}, {"平均血红蛋白浓度", "316,354"},
                {"丙氨酸氨基转移酶", "9,50"}, {"天门冬氨酸氨基转移酶", "15,40"}, {"γ-谷氨酰转移酶", "10,60"},
                {"碱性磷酸酶", "45,125"}, {"总胆红素", "3.4,20.5"}, {"直接胆红素", "0,6.8"},
                {"总蛋白", "65,85"}, {"白蛋白", "40,55"}, {"球蛋白", "20,40"},
                {"总胆固醇", "2.8,5.2"}, {"甘油三酯", "0.4,1.7"}, {"甘油三脂", "0.4,1.7"},
                {"高密度脂蛋白胆固醇", "1.0,1.9"}, {"低密度脂蛋白胆固醇", "0,3.4"},
                {"空腹血糖", "3.9,6.1"}, {"尿酸", "208,428"}, {"肌酐", "57,97"}, {"尿素", "3.1,8.0"},
                {"胱抑素C", "0.6,1.1"}, {"总胆汁酸", "0,10"}, {"载脂蛋白A", "1.0,1.6"}, {"载脂蛋白B", "0.6,1.1"},
                {"脂蛋白a", "0,300"}, {"同型半胱氨酸", "0,15"}, {"乳酸脱氢酶", "120,250"},
                {"肌酸激酶", "50,310"}, {"肌酸激酶同工酶", "0,25"}, {"α-羟丁酸脱氢酶", "72,182"},
                {"淀粉酶", "35,135"}, {"脂肪酶", "13,60"}, {"促甲状腺激素", "0.27,4.2"},
                {"游离甲状腺素", "12,22"}, {"游离三碘甲状腺原氨酸", "3.1,6.8"},
                {"甲状腺球蛋白抗体", "0,115"}, {"甲状腺过氧化物酶抗体", "0,34"},
                {"癌胚抗原", "0,5"}, {"甲胎蛋白", "0,7"}, {"糖类抗原125", "0,35"}, {"糖类抗原19-9", "0,37"},
                {"糖类抗原153", "0,25"}, {"总前列腺特异性抗原", "0,4"}, {"神经元特异性烯醇化酶", "0,16.3"},
                {"细胞角蛋白19片段", "0,3.3"}, {"鳞状上皮细胞癌抗原", "0,1.5"}, {"铁蛋白", "15,200"},
                {"维生素B12", "133,675"}, {"叶酸", "4.6,18.7"}, {"25-羟维生素D", "20,50"},
                {"胰岛素", "2.6,24.9"}, {"C肽", "0.8,4.2"}, {"D二聚体", "0,0.5"}, {"D-二聚体", "0,0.5"},
                {"纤维蛋白原", "2,4"}, {"凝血酶原时间", "9.8,13.1"}, {"活化部分凝血活酶时间", "25,37"},
                {"睾酮", "1.9,7.8"}, {"免疫球蛋白M", "0.4,2.3"}, {"免疫球蛋白G", "7,16"}, {"免疫球蛋白A", "0.7,4.0"}
        };
        for (String[] r : d) REF_DICT.put(r[0], r[1]);
    }

    private static Map<String, Object> numericCondition(Map<String, Object> item, Direction dir) {
        String itemName = s(item.get("item_name"));
        String unit = s(item.get("unit"));
        String min = s(item.get("min_value")), max = s(item.get("max_value"));
        String[] range = parseRange(s(item.get("ref_value_text")));
        if (min.isEmpty() && range[0] != null) min = range[0];
        if (max.isEmpty() && range[1] != null) max = range[1];
        boolean fromDict = false;
        if (min.isEmpty() && max.isEmpty()) {
            String dict = lookupDict(itemName);
            if (dict != null) {
                String[] p = dict.split(",");
                min = p[0].trim();
                max = p[1].trim();
                fromDict = true;
            }
        }

        Map<String, Object> c = new LinkedHashMap<>();
        c.put("field_name", itemName);
        c.put("field_label", unit.isEmpty() ? itemName : itemName + "(" + unit + ")");
        c.put("item_code", s(item.get("item_code")));
        c.put("direction", dir.code);
        c.put("ref_min", min);
        c.put("ref_max", max);
        c.put("logic", "AND");
        boolean high = "HIGH".equals(dir.code);
        String src = fromDict ? "（内置参考区间，可按医院口径调整）" : "";
        if (high && isNum(max)) {
            c.put("operator", ">");
            c.put("threshold", max);
            c.put("mode", fromDict ? "数值:超上限(内置参考)" : "数值:超上限");
            c.put("remark", "自动生成：结果 > 参考上限 " + max + src);
            c.put("match_note", itemName + " > " + max);
        } else if (!high && isNum(min)) {
            c.put("operator", "<");
            c.put("threshold", min);
            c.put("mode", fromDict ? "数值:低于下限(内置参考)" : "数值:低于下限");
            c.put("remark", "自动生成：结果 < 参考下限 " + min + src);
            c.put("match_note", itemName + " < " + min);
        } else {
            c.put("operator", "ABNORMAL");
            c.put("threshold", isNum(min) && isNum(max) ? min + "~" + max : "");
            c.put("mode", "异常:按参考区间/阳性标记");
            c.put("remark", "自动生成：该项目结果被标记异常（超出参考区间或阳性）即命中");
            c.put("match_note", itemName + " 结果异常" + (isNum(min) && isNum(max) ? "（参考 " + min + "~" + max + "）" : ""));
        }
        return c;
    }

    /** 器官/部位词表：用于判断「诊断名 ↔ 检查项目」是否同一部位，避免结节类诊断乱挂项目 */
    private static final String[] ORGANS = {
            "甲状腺", "乳腺", "肝脏", "肝", "胆囊", "胆", "胰腺", "胰", "脾", "双肾", "肾", "子宫", "附件", "卵巢",
            "前列腺", "膀胱", "心脏", "心", "肺", "胸膜", "纵隔", "胃", "肠", "食管", "颈椎", "腰椎", "颈动脉",
            "椎动脉", "颈", "眼", "耳", "鼻", "咽", "喉", "口腔", "牙", "腮腺", "睾丸", "精囊", "软组织", "关节"
    };

    private static List<String> organsOf(String text) {
        List<String> out = new ArrayList<>();
        for (String o : ORGANS) if (text.contains(o)) out.add(o);
        return out;
    }

    private static boolean isGenericReportItem(String item) {
        return item.contains("彩超") || item.contains("超声") || item.contains("B超") || item.contains("正位")
                || item.contains("正侧位") || item.contains("CT") || item.contains("摄片") || item.contains("心电图")
                || item.endsWith("片") || item.contains("报告");
    }

    private static Map<String, Object> keywordCondition(String name, String dept, List<Map<String, Object>> kwRules) {
        List<String> diagOrgans = organsOf(name);
        Map<String, Object> best = null;
        int bestScore = -1;
        for (Map<String, Object> pc : kwRules) {
            String kw = s(pc.get("keyword"));
            if (!name.contains(kw)) continue;
            String pcDept = s(pc.get("dept_name"));
            if (!dept.isEmpty() && !pcDept.isEmpty() && !dept.equals(pcDept) && !dept.contains(pcDept) && !pcDept.contains(dept)) continue;
            String pcItem = s(pc.get("item_name"));

            // 部位一致性：项目名里的器官必须出现在诊断名里，否则视为跨部位误配
            List<String> itemOrgans = organsOf(pcItem);
            boolean organHit = false, organConflict = false;
            for (String io : itemOrgans) {
                if (diagOrgans.contains(io)) organHit = true;
                else if (!organsOf(name).isEmpty() && !"心".equals(io) && !"肝".equals(io) && !"胆".equals(io)
                        && !"胰".equals(io) && !"肾".equals(io) && !"颈".equals(io)) organConflict = true;
            }
            if (organConflict && !organHit) continue;

            int overlap = commonLen(name, pcItem);
            boolean generic = isGenericReportItem(pcItem);
            if (!organHit && overlap < 2 && !generic) continue;

            int score = overlap * 10 + (organHit ? 40 : 0) + kw.length() + (generic ? 5 : 0);
            if (score <= bestScore) continue;
            bestScore = score;

            Map<String, Object> c = new LinkedHashMap<>();
            c.put("field_name", pcItem);
            c.put("field_label", pcItem);
            c.put("item_code", "");
            c.put("direction", "ABNORMAL");
            c.put("ref_min", "");
            c.put("ref_max", "");
            c.put("operator", "contains");
            c.put("threshold", kw);
            c.put("logic", "AND");
            c.put("mode", "文本:关键字包含");
            c.put("remark", "自动生成：取自原系统阳性配置 " + s(pc.get("config_code")) + "（" + pcDept + "/" + pcItem + "）");
            c.put("match_note", pcItem + " 含「" + kw + "」");
            best = c;
        }
        return best;
    }

    /** 两个字符串的最长公共子串长度（短串，O(n*m) 可接受） */
    private static int commonLen(String a, String b) {
        if (a.isEmpty() || b.isEmpty()) return 0;
        int[] prev = new int[b.length() + 1];
        int best = 0;
        for (int i = 1; i <= a.length(); i++) {
            int[] cur = new int[b.length() + 1];
            for (int j = 1; j <= b.length(); j++) {
                if (a.charAt(i - 1) == b.charAt(j - 1)) {
                    cur[j] = prev[j - 1] + 1;
                    if (cur[j] > best) best = cur[j];
                }
            }
            prev = cur;
        }
        return best;
    }

    private static boolean isNum(String v) {
        if (v == null || v.isBlank()) return false;
        try { new BigDecimal(v.trim()); return true; } catch (Exception e) { return false; }
    }

    /** 参考值文本解析为 [下限, 上限]，解析不到返回 null 占位 */
    private static String[] parseRange(String text) {
        String[] out = new String[]{null, null};
        if (text == null || text.isBlank()) return out;
        String t = text.trim();
        Matcher m = RANGE.matcher(t);
        if (m.find()) { out[0] = m.group(1); out[1] = m.group(2); return out; }
        m = LE.matcher(t);
        if (m.find()) { out[1] = m.group(1); return out; }
        m = GE.matcher(t);
        if (m.find()) { out[0] = m.group(1); return out; }
        return out;
    }

    private static String s(Object o) { return o == null ? "" : String.valueOf(o).trim(); }

    private static final Pattern ALL_PAREN = Pattern.compile("[（(][^（()）]*[）)]");

    /** 项目名归一化：去括号内容、去空白与星号、去尾部「测定/定量/定性」 */
    private static String normName(String name) {
        if (name == null) return "";
        String t = ALL_PAREN.matcher(name).replaceAll("")
                .replaceAll("[\\s　*＊]", "")
                .replaceAll("(测定|定量|定性)$", "");
        return t.isEmpty() ? name : t;
    }
}
