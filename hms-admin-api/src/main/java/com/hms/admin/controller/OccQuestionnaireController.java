package com.hms.admin.controller;

import com.hms.common.core.R;
import com.hms.security.annotation.RequiresPerm;
import com.hms.security.context.LoginUser;
import com.hms.security.context.LoginUserContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 职业病问卷（GBZ188 职业健康监护问卷）。
 *
 * <p>刷体检号 → 读人员登记信息（pe_person + pe_exam_order）→ 取该次登记的职业危害因素
 * （pe_person.hazard_factor；未填则按岗位/套餐关键字给推荐）→ 按「体检阶段」去
 * pe_occ_factor.symptoms 取该阶段的关联症状文本 → 抽取命中问卷症状清单的条目作为
 * 「重点问询」项（前端加 ★ 并加粗）。作答写 pe_occ_questionnaire（一人一单，可回显）。</p>
 */
@RestController
@RequestMapping("/admin/v2/occ/questionnaire")
@Tag(name = "职业病问卷", description = "刷体检号取危害因素与关联症状，问卷作答与落库")
public class OccQuestionnaireController {

    private static final Logger log = LoggerFactory.getLogger(OccQuestionnaireController.class);

    /** 四个职业健康检查阶段（与 pe_occ_factor 的判读依据分桶一致）。 */
    private static final List<String> STAGES = List.of("上岗前", "在岗期间", "离岗时", "应急");

    /** 问卷症状清单（与前端 8 组条目一致），用于把关联症状文本映射成「重点问询」项。 */
    private static final List<String> SYMPTOMS = List.of(
            "头晕", "头痛", "眩晕", "失眠", "嗜睡", "多梦", "易激动", "疲乏无力", "四肢麻木",
            "动作不灵活", "肌肉抽搐", "情绪反常", "幻听", "幻视",
            "胸痛", "胸闷", "咳嗽", "咳痰", "咯血", "气促", "气短", "呼吸困难", "喘息", "哮喘", "震颤",
            "心悸", "心前区不适", "心前区疼痛",
            "食欲不振", "恶心", "呕吐", "腹胀", "腹痛", "肝区疼痛", "便秘", "便血", "腹泻",
            "皮下出血", "月经异常", "低热", "盗汗", "多汗", "口渴", "消瘦", "脱发", "皮疹", "皮肤瘙痒",
            "尿少", "尿频", "尿急", "尿痛", "血尿", "浮肿", "性欲减退", "肌肉及四肢关节", "全身酸痛",
            "肌肉疼痛", "肌无力及关节疼痛", "肢体无力",
            "视物模糊", "视力下降", "眼痛", "羞明", "流泪", "嗅觉减退", "鼻干燥", "鼻塞", "流鼻血",
            "流涕", "耳鸣", "耳聋", "流涎", "牙痛", "牙齿松动", "刷牙出血", "口腔异味", "口腔溃疡",
            "咽部疼痛", "声嘶",
            "色素脱失或沉着", "出血点（斑）", "赘生物", "水痘或大疱", "黄疸");

    /** 文本里出现的这些说法，等价于清单里的某个症状（GBZ188 原文用词与问卷用词不完全一致）。 */
    private static final Map<String, String> ALIAS = new LinkedHashMap<>();

    static {
        ALIAS.put("乏力", "疲乏无力");
        ALIAS.put("四肢无力", "肢体无力");
        ALIAS.put("食欲减退", "食欲不振");
        ALIAS.put("食欲下降", "食欲不振");
        ALIAS.put("心慌", "心悸");
        ALIAS.put("头昏", "头晕");
        ALIAS.put("视力模糊", "视物模糊");
        ALIAS.put("视物不清", "视物模糊");
        ALIAS.put("听力下降", "耳聋");
        ALIAS.put("听力减退", "耳聋");
        ALIAS.put("憋气", "气短");
        ALIAS.put("气憋", "气短");
        ALIAS.put("烦躁", "易激动");
        ALIAS.put("易怒", "易激动");
        ALIAS.put("口干", "口渴");
        ALIAS.put("手脚麻木", "四肢麻木");
        ALIAS.put("手足麻木", "四肢麻木");
    }

    /** 岗位/工种关键字 → 危害因素名称关键字（仅作刷号后的推荐，不落库、不覆盖登记值）。 */
    private static final Map<String, List<String>> JOB_HINTS = new LinkedHashMap<>();

    static {
        JOB_HINTS.put("焊接", List.of("锰及其无机化合物", "噪声", "粉尘"));
        JOB_HINTS.put("电焊", List.of("锰及其无机化合物", "噪声"));
        JOB_HINTS.put("打磨", List.of("粉尘", "噪声"));
        JOB_HINTS.put("抛光", List.of("粉尘", "噪声"));
        JOB_HINTS.put("喷砂", List.of("粉尘", "噪声"));
        JOB_HINTS.put("喷漆", List.of("苯", "甲苯"));
        JOB_HINTS.put("涂装", List.of("苯", "甲苯"));
        JOB_HINTS.put("采煤", List.of("煤尘", "噪声"));
        JOB_HINTS.put("掘进", List.of("粉尘", "噪声"));
        JOB_HINTS.put("采矿", List.of("粉尘", "噪声"));
        JOB_HINTS.put("冲压", List.of("噪声", "手传振动"));
        JOB_HINTS.put("锻造", List.of("噪声", "高温"));
        JOB_HINTS.put("锅炉", List.of("高温"));
        JOB_HINTS.put("炉前", List.of("高温"));
        JOB_HINTS.put("驾驶", List.of("职业机动车驾驶作业"));
        JOB_HINTS.put("电工", List.of("电工作业"));
        JOB_HINTS.put("高处", List.of("高处作业"));
        JOB_HINTS.put("压力容器", List.of("压力容器作业"));
    }

    private final JdbcTemplate jdbc;
    private final AtomicLong idSeq = new AtomicLong(System.currentTimeMillis() * 1000L);

    public OccQuestionnaireController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @PostConstruct
    public void bootstrap() {
        try {
            jdbc.execute("CREATE TABLE IF NOT EXISTS pe_occ_questionnaire ("
                    + " id BIGINT NOT NULL COMMENT '主键',"
                    + " pe_no VARCHAR(20) NOT NULL COMMENT '体检号',"
                    + " person_id BIGINT NULL COMMENT '人员ID',"
                    + " exam_stage VARCHAR(16) NULL COMMENT '体检阶段：上岗前/在岗期间/离岗时/应急',"
                    + " hazard_factors VARCHAR(500) NULL COMMENT '本次问卷采用的危害因素（逗号分隔）',"
                    + " answer_json JSON NULL COMMENT '问卷作答',"
                    + " sign_img LONGTEXT NULL COMMENT '电子签名 dataURL',"
                    + " saved_at DATETIME NULL COMMENT '保存时间',"
                    + " operator VARCHAR(64) NULL COMMENT '操作人',"
                    + " PRIMARY KEY (id), UNIQUE KEY uk_occ_q_pe_no (pe_no)"
                    + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='职业病问卷作答'");
            log.info("[OCC-Q] pe_occ_questionnaire 就绪");
        } catch (Exception e) {
            log.warn("[OCC-Q] 建表跳过: {}", e.getMessage());
        }
    }

    // ==================== 接口 ====================

    /** 危害因素下拉选项（97 项，供手动指定）。 */
    @GetMapping("/factors")
    @RequiresPerm("exam:register:list")
    @Operation(summary = "危害因素选项")
    public R<List<Map<String, Object>>> factors(@RequestParam(required = false) String keyword) {
        String kw = trim(keyword);
        List<Object> args = new ArrayList<>();
        String where = " WHERE IFNULL(status_flag,1)=1 ";
        if (!kw.isEmpty()) {
            where += " AND (factor_name LIKE ? OR factor_code LIKE ? OR pinyin_code LIKE ?) ";
            args.add("%" + kw + "%");
            args.add("%" + kw + "%");
            args.add("%" + kw + "%");
        }
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, factor_code, factor_name, factor_scope FROM pe_occ_factor " + where
                        + " ORDER BY sort_no ASC, id ASC LIMIT 200", args.toArray());
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            out.add(m("id", r.get("id"), "code", str(r.get("factor_code")),
                    "name", str(r.get("factor_name")), "scope", str(r.get("factor_scope"))));
        }
        return R.ok(out);
    }

    /**
     * 刷体检号：人员 + 危害因素 + 各危害因素在该体检阶段的关联症状与「重点问询」清单。
     *
     * @param no      体检号（TJ 开头）
     * @param stage   体检阶段，缺省按套餐名推断，再缺省「在岗期间」
     * @param factors 手工指定的危害因素（逗号分隔），为空则用登记值/岗位推荐
     */
    @GetMapping
    @RequiresPerm("exam:register:list")
    @Operation(summary = "按体检号取问卷所需数据")
    public R<Map<String, Object>> load(@RequestParam String no,
                                      @RequestParam(required = false) String stage,
                                      @RequestParam(required = false) String factors) {
        String peNo = trim(no).toUpperCase();
        if (peNo.isEmpty()) return R.fail("10000", "请先刷入体检号");
        Map<String, Object> person = loadPerson(peNo);
        if (person == null) return R.fail("10002", "未找到体检号 " + peNo + " 的登记记录");

        Long orderId = (Long) person.remove("_orderId");
        Long personId = (Long) person.remove("_personId");
        String typeFlag = str(person.remove("_typeFlag"));
        String pkgName = str(person.get("packageName"));
        String job = str(person.get("job"));
        String dept = str(person.get("deptName"));
        String registerHazard = str(person.get("hazardFactor"));

        // 阶段：入参 > 上次保存 > 套餐名推断 > 在岗期间
        Map<String, Object> saved = loadAnswer(peNo);
        String st = trim(stage);
        String stageSource;
        if (!st.isEmpty() && STAGES.contains(st)) {
            stageSource = "手工选择";
        } else if (saved != null && STAGES.contains(str(saved.get("stage")))) {
            st = str(saved.get("stage"));
            stageSource = "上次保存";
        } else {
            st = inferStage(pkgName);
            stageSource = "按套餐/体检类型推断";
        }

        // 危害因素：入参 > 登记值 > 上次保存 > 岗位推荐
        List<String> wanted = splitNames(trim(factors));
        boolean autoPicked = false;
        if (wanted.isEmpty() && !registerHazard.isEmpty()) {
            wanted = splitNames(registerHazard);
        }
        if (wanted.isEmpty() && saved != null) {
            wanted = splitNames(str(saved.get("hazardFactors")));
        }
        List<Map<String, Object>> hints = hints(job, dept, pkgName);
        // 职业病体检单：套餐里的组合项目能反查出危害因素，作为推荐（不自动选中，避免多对多误挂）
        if ("2".equals(typeFlag)) {
            List<Map<String, Object>> byCombo = hintsFromCombo(orderId);
            if (!byCombo.isEmpty()) {
                List<Map<String, Object>> merged = new ArrayList<>(byCombo);
                for (Map<String, Object> h : hints) {
                    boolean dup = merged.stream().anyMatch(x -> str(x.get("name")).equals(str(h.get("name"))));
                    if (!dup) merged.add(h);
                }
                hints = merged.subList(0, Math.min(4, merged.size()));
            }
        }
        if (wanted.isEmpty() && !hints.isEmpty()) {
            for (Map<String, Object> h : hints) wanted.add(str(h.get("name")));
            autoPicked = true;
        }

        List<Map<String, Object>> hazards = new ArrayList<>();
        Map<String, LinkedHashSet<String>> focusFrom = new LinkedHashMap<>();
        for (String name : new LinkedHashSet<>(wanted)) {
            Map<String, Object> f = findFactor(name);
            if (f == null) {
                hazards.add(m("name", name, "code", "", "found", false,
                        "target", "", "symptomsText", "", "focus", List.of()));
                continue;
            }
            String symAll = str(f.get("symptoms"));
            String targetAll = str(f.get("judge_std"));
            String stageText = stagePart(symAll, st);
            String targetText = stagePart(targetAll, st);
            List<String> hit = focusOf(stageText);
            for (String s : hit) focusFrom.computeIfAbsent(s, k -> new LinkedHashSet<>()).add(name);
            hazards.add(m("id", f.get("id"), "code", str(f.get("factor_code")), "name", str(f.get("factor_name")),
                    "found", true, "target", targetText, "symptomsText", stageText, "focus", hit));
        }

        List<Map<String, Object>> focus = new ArrayList<>();
        focusFrom.forEach((name, from) -> focus.add(m("name", name, "from", new ArrayList<>(from))));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("person", person);
        out.put("stage", st);
        out.put("stageOptions", STAGES);
        out.put("stageSource", stageSource);
        out.put("hazardFromRegister", registerHazard);
        out.put("autoPicked", autoPicked);
        out.put("hazards", hazards);
        out.put("focus", focus);
        out.put("hints", hints);
        out.put("saved", saved);
        out.put("orderId", orderId);
        out.put("personId", personId);
        return R.ok(out);
    }

    /** 保存问卷作答（一人一单，重复保存覆盖）。 */
    @PostMapping("/save")
    @RequiresPerm("exam:register:list")
    @Operation(summary = "保存职业病问卷")
    public R<Map<String, Object>> save(@RequestBody Map<String, Object> body) {
        String peNo = trim(str(body.get("peNo"))).toUpperCase();
        if (peNo.isEmpty()) return R.fail("10000", "缺少体检号");
        Object answer = body.get("answer");
        if (answer == null) return R.fail("10000", "问卷内容为空");
        String stage = trim(str(body.get("stage")));
        @SuppressWarnings("unchecked")
        List<Object> hazardNames = body.get("hazardNames") instanceof List ? (List<Object>) body.get("hazardNames") : List.of();
        String sign = str(body.get("sign"));
        Number personId = body.get("personId") instanceof Number ? (Number) body.get("personId") : null;
        String now = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new Date());
        String hazardText = join(hazardNames);
        try {
            int updated = jdbc.update(
                    "INSERT INTO pe_occ_questionnaire (id, pe_no, person_id, exam_stage, hazard_factors, answer_json, sign_img, saved_at, operator)"
                            + " VALUES (?,?,?,?,?,CAST(? AS JSON),?,?,?)"
                            + " ON DUPLICATE KEY UPDATE person_id=VALUES(person_id), exam_stage=VALUES(exam_stage),"
                            + " hazard_factors=VALUES(hazard_factors), answer_json=VALUES(answer_json),"
                            + " sign_img=VALUES(sign_img), saved_at=VALUES(saved_at), operator=VALUES(operator)",
                    idSeq.incrementAndGet(), peNo, personId == null ? null : personId.longValue(), stage,
                    hazardText, toJson(answer), sign.isEmpty() ? null : sign, now, operator());
            log.info("[OCC-Q] 保存问卷 {}（{}），影响 {} 行", peNo, stage, updated);
        } catch (Exception e) {
            log.error("[OCC-Q] 保存问卷失败 {}: {}", peNo, e.getMessage(), e);
            return R.fail("10003", "保存失败：" + e.getMessage());
        }
        return R.ok(m("peNo", peNo, "savedAt", now, "operator", operator()));
    }

    // ==================== 数据装配 ====================

    private Map<String, Object> loadPerson(String peNo) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT p.person_id, p.pe_no, p.name, p.sex_name, p.sex_flag, p.age, p.birthday, p.id_card_no,"
                        + " p.marital_status_name, p.work_unit, p.dept_name, p.work_type, p.hazard_factor, p.phone,"
                        + " p.exam_date, o.order_id, o.package_name, o.physical_type_flag, o.register_time"
                        + " FROM pe_exam_order o LEFT JOIN pe_person p ON p.person_id = o.person_id"
                        + " WHERE o.pe_no = ? ORDER BY o.register_time DESC, o.order_id DESC LIMIT 1", peNo);
        if (rows.isEmpty()) return null;
        Map<String, Object> r = rows.get(0);
        Integer age = r.get("age") == null ? null : ((Number) r.get("age")).intValue();
        if (age == null && r.get("birthday") != null) {
            Calendar b = Calendar.getInstance();
            b.setTime((java.sql.Date) r.get("birthday"));
            Calendar n = Calendar.getInstance();
            int a = n.get(Calendar.YEAR) - b.get(Calendar.YEAR);
            if (n.get(Calendar.DAY_OF_YEAR) < b.get(Calendar.DAY_OF_YEAR)) a--;
            age = a;
        }
        String sexName = str(r.get("sex_name"));
        if (sexName.isEmpty()) sexName = "1".equals(str(r.get("sex_flag"))) ? "男" : ("2".equals(str(r.get("sex_flag"))) ? "女" : "");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("peNo", str(r.get("pe_no")));
        out.put("name", str(r.get("name")));
        out.put("sex", sexName);
        out.put("age", age == null ? "" : age);
        out.put("birthday", str(r.get("birthday")));
        out.put("idCard", str(r.get("id_card_no")));
        out.put("marital", str(r.get("marital_status_name")));
        out.put("unit", str(r.get("work_unit")));
        out.put("deptName", str(r.get("dept_name")));
        out.put("job", str(r.get("work_type")));
        out.put("hazardFactor", str(r.get("hazard_factor")));
        out.put("phone", str(r.get("phone")));
        out.put("examDate", str(r.get("exam_date")));
        out.put("registerTime", timeText(r.get("register_time")));
        out.put("packageName", str(r.get("package_name")));
        out.put("physicalType", physicalTypeName(str(r.get("physical_type_flag"))));
        out.put("_orderId", r.get("order_id"));
        out.put("_personId", r.get("person_id"));
        out.put("_typeFlag", str(r.get("physical_type_flag")));
        return out;
    }

    private Map<String, Object> loadAnswer(String peNo) {
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT exam_stage, hazard_factors, answer_json, sign_img, saved_at, operator"
                            + " FROM pe_occ_questionnaire WHERE pe_no = ? LIMIT 1", peNo);
            if (rows.isEmpty()) return null;
            Map<String, Object> r = rows.get(0);
            return m("stage", str(r.get("exam_stage")), "hazardFactors", str(r.get("hazard_factors")),
                    "answer", parseJson(str(r.get("answer_json"))), "sign", str(r.get("sign_img")),
                    "savedAt", timeText(r.get("saved_at")), "operator", str(r.get("operator")));
        } catch (Exception e) {
            return null;
        }
    }

    private Map<String, Object> findFactor(String name) {
        String n = trim(name);
        if (n.isEmpty()) return null;
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, factor_code, factor_name, symptoms, judge_std FROM pe_occ_factor WHERE factor_name = ? LIMIT 1", n);
        if (rows.isEmpty()) {
            rows = jdbc.queryForList(
                    "SELECT id, factor_code, factor_name, symptoms, judge_std FROM pe_occ_factor"
                            + " WHERE factor_name LIKE ? ORDER BY sort_no ASC LIMIT 1", "%" + n + "%");
        }
        return rows.isEmpty() ? null : rows.get(0);
    }

    /** 岗位/套餐关键字 → 推荐危害因素（名称关键字命中即便推荐，最多 4 条）。 */
    private List<Map<String, Object>> hints(String job, String dept, String pkg) {
        String hay = (job + " " + dept + " " + pkg).trim();
        List<Map<String, Object>> out = new ArrayList<>();
        if (hay.isEmpty()) return out;
        Set<String> seen = new HashSet<>();
        for (Map.Entry<String, List<String>> e : JOB_HINTS.entrySet()) {
            if (!hay.contains(e.getKey())) continue;
            for (String kw : e.getValue()) {
                List<Map<String, Object>> hit = jdbc.queryForList(
                        "SELECT factor_name FROM pe_occ_factor WHERE factor_name LIKE ? AND IFNULL(status_flag,1)=1"
                                + " ORDER BY sort_no ASC LIMIT 1", "%" + kw + "%");
                if (hit.isEmpty()) continue;
                String fname = str(hit.get(0).get("factor_name"));
                if (!seen.add(fname)) continue;
                out.add(m("name", fname, "reason", "岗位/套餐含「" + e.getKey() + "」"));
                if (out.size() >= 4) return out;
            }
        }
        return out;
    }

    /** 按订单里的组合项目反查危害因素（只看职业病体检单，仅作推荐）。 */
    private List<Map<String, Object>> hintsFromCombo(Long orderId) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (orderId == null) return out;
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT f.factor_name, COUNT(*) AS n FROM pe_order_item oi"
                            + " JOIN pe_occ_factor_combo fc ON fc.combo_code = oi.source_id AND fc.match_type <> 'missing'"
                            + " JOIN pe_occ_factor f ON f.id = fc.factor_id AND IFNULL(f.status_flag,1)=1"
                            + " WHERE oi.order_id = ? AND oi.item_type = 2 AND IFNULL(oi.discard_flag,0)=0"
                            + " GROUP BY f.id, f.factor_name ORDER BY n DESC, MIN(f.sort_no) ASC LIMIT 3", orderId);
            for (Map<String, Object> r : rows) {
                out.add(m("name", str(r.get("factor_name")), "reason", "按套餐组合项目反查（" + r.get("n") + " 个组合命中）"));
            }
        } catch (Exception e) {
            log.warn("[OCC-Q] 组合反查危害因素失败: {}", e.getMessage());
        }
        return out;
    }

    /** 阶段推断：套餐/体检类型文本里的关键字。 */    private String inferStage(String pkg) {
        String t = pkg == null ? "" : pkg;
        if (t.contains("离岗")) return "离岗时";
        if (t.contains("应急")) return "应急";
        if (t.contains("上岗前") || t.contains("岗前") || t.contains("入职") || t.contains("就业前")) return "上岗前";
        return "在岗期间";
    }

    /** 从「上岗前：… \n 在岗期间：…」的多阶段文本里取指定阶段那一行。 */
    private String stagePart(String all, String stage) {
        if (all == null || all.isEmpty()) return "";
        for (String line : all.split("\\r?\\n")) {
            String s = line.trim();
            if (s.startsWith(stage + "：") || s.startsWith(stage + ":")) {
                return s.substring(stage.length() + 1).trim();
            }
        }
        // 没有阶段前缀的旧文本：直接整段当作该阶段
        boolean hasPrefix = all.matches("(?s).*(上岗前|在岗期间|离岗时|离岗后|应急)[：:].*");
        return hasPrefix ? "" : all.trim();
    }

    /** 关联症状文本 → 命中问卷症状清单的重点问询项（按清单顺序去重）。 */
    private List<String> focusOf(String text) {
        List<String> out = new ArrayList<>();
        if (text == null || text.isEmpty()) return out;
        for (String sym : SYMPTOMS) {
            if (text.contains(sym) && !out.contains(sym)) out.add(sym);
        }
        for (Map.Entry<String, String> e : ALIAS.entrySet()) {
            if (text.contains(e.getKey()) && !out.contains(e.getValue())) out.add(e.getValue());
        }
        // 按问卷清单顺序输出，前端好定位
        List<String> ordered = new ArrayList<>();
        for (String sym : SYMPTOMS) if (out.contains(sym)) ordered.add(sym);
        return ordered;
    }

    // ==================== 小工具 ====================

    private static String physicalTypeName(String flag) {
        return switch (flag == null ? "" : flag) {
            case "1" -> "健康体检";
            case "2" -> "职业病体检";
            case "3" -> "健康证体检";
            case "4" -> "学生体检";
            default -> flag == null || flag.isEmpty() ? "" : flag;
        };
    }

    private static List<String> splitNames(String text) {
        List<String> out = new ArrayList<>();
        if (text == null) return out;
        for (String s : text.split("[,，、;；]")) {
            String t = s.trim();
            if (!t.isEmpty() && !out.contains(t)) out.add(t);
        }
        return out;
    }

    private static String join(List<Object> list) {
        List<String> parts = new ArrayList<>();
        for (Object o : list) {
            String s = trim(str(o));
            if (!s.isEmpty()) parts.add(s);
        }
        return String.join(",", parts);
    }

    private static String toJson(Object o) {
        StringBuilder sb = new StringBuilder();
        writeJson(sb, o);
        return sb.toString();
    }

    private static void writeJson(StringBuilder sb, Object o) {
        if (o == null) {
            sb.append("null");
        } else if (o instanceof Number || o instanceof Boolean) {
            sb.append(o);
        } else if (o instanceof Map<?, ?> map) {
            sb.append('{');
            boolean first = true;
            for (Map.Entry<?, ?> e : map.entrySet()) {
                if (!first) sb.append(',');
                first = false;
                writeJson(sb, String.valueOf(e.getKey()));
                sb.append(':');
                writeJson(sb, e.getValue());
            }
            sb.append('}');
        } else if (o instanceof Iterable<?> it) {
            sb.append('[');
            boolean first = true;
            for (Object v : it) {
                if (!first) sb.append(',');
                first = false;
                writeJson(sb, v);
            }
            sb.append(']');
        } else {
            String s = String.valueOf(o)
                    .replace("\\", "\\\\").replace("\"", "\\\"")
                    .replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t");
            sb.append('"').append(s).append('"');
        }
    }

    /** 极简 JSON 解析（只处理本接口自己写进去的对象/数组/字符串/数字/布尔/null）。 */
    private static Object parseJson(String s) {
        if (s == null || s.isEmpty() || "null".equals(s)) return null;
        try {
            java.lang.reflect.Method m = Class.forName("com.fasterxml.jackson.databind.ObjectMapper")
                    .getMethod("readValue", String.class, Class.class);
            Object mapper = Class.forName("com.fasterxml.jackson.databind.ObjectMapper").getDeclaredConstructor().newInstance();
            return m.invoke(mapper, s, Object.class);
        } catch (Exception e) {
            return s;
        }
    }

    private static String operator() {        LoginUser u = LoginUserContext.get();
        return u == null || u.getUsername() == null || u.getUsername().isBlank() ? "系统" : u.getUsername();
    }

    private static String str(Object o) { return o == null ? "" : String.valueOf(o).trim(); }

    /** 时间列统一成 yyyy-MM-dd HH:mm:ss（JDBC 取出来是 Timestamp，直接 toString 会带 T）。 */
    private static String timeText(Object o) {
        if (o == null) return "";
        if (o instanceof java.sql.Timestamp ts) {
            return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(ts);
        }
        String s = String.valueOf(o).trim();
        return s.length() > 19 ? s.substring(0, 19).replace('T', ' ') : s.replace('T', ' ');
    }

    private static String trim(String s) { return s == null ? "" : s.trim(); }

    private static Map<String, Object> m(Object... kv) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) map.put(String.valueOf(kv[i]), kv[i + 1]);
        return map;
    }
}
