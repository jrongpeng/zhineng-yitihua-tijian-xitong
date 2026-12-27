package com.hms.admin.service.report;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 个人报告版式数据装配器：把体检业务数据整理成「榆中版」报告模板需要的结构。
 *
 * <p>输出结构（与 {@link YuzhongReportPdfRenderer} 一一对应）：</p>
 * <ul>
 *   <li>person：name / sexText / age / phone / idCardNo / companyName / address / photo / examDate / visitNo</li>
 *   <li>summary：按科室的异常小结，正常科室写「××未见异常」</li>
 *   <li>advice：取自总检诊断建议，缺失时按异常项兜底生成</li>
 *   <li>sections：按科室分组的结果表，检验类判定 lab=true</li>
 *   <li>conclusion / doctor / reportDate：总检结论与签署信息</li>
 * </ul>
 */
@Service
public class PersonalReportDataService {

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final DateTimeFormatter DATETIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    /** 报告内科室展示顺序（客户样张顺序），未列出的按出现顺序追加。 */
    private static final List<String> DEPT_ORDER = List.of(
            "一般检查", "内科", "外科", "眼科", "耳鼻喉科", "口腔科", "妇科",
            "检验科", "心电图", "B超", "彩超", "放射科", "骨密度", "其他");

    /** 一般检查在客户样张里的排列顺序（身高 → 体重 → 体重指数 → 血压 → 脉搏 → 既往史）。 */
    private static final List<String> GENERAL_ITEM_ORDER = List.of(
            "身高", "体重", "体重指数", "腰围", "血压(收缩压)", "血压(舒张压)", "脉搏", "既往史");

    private final JdbcTemplate jdbc;

    public PersonalReportDataService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Map<String, Object> build(String peNo) {
        Map<String, Object> body = new LinkedHashMap<>();
        Map<String, Object> person = person(peNo);
        body.putAll(person);
        body.put("visitNo", peNo);
        body.put("peNo", peNo);

        List<Map<String, Object>> rows = results(peNo);
        List<Map<String, Object>> sections = sections(rows);
        body.put("sections", sections);
        body.put("summary", summaries(rows));
        body.put("advice", advice(peNo, rows));
        body.put("results", rows);

        Map<String, Object> general = general(peNo);
        String conclusion = str(general.get("conclusion"));
        body.put("conclusion", conclusion.isBlank() ? defaultConclusion(rows) : conclusion);
        String doctor = str(general.get("doctorName"));
        if (doctor.isBlank()) {
            doctor = str(general.get("doctor"));
            if ("admin".equals(doctor)) doctor = "";
        }
        body.put("doctor", doctor.isBlank() ? "总检医师" : doctor);
        String submitted = str(general.get("submittedAt"));
        body.put("reportDate", submitted.length() >= 10 ? submitted.substring(0, 10)
                : LocalDate.now().format(DATE));
        return body;
    }

    // ==================== 人员 ====================

    private Map<String, Object> person(String peNo) {
        Map<String, Object> out = new LinkedHashMap<>();
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT pe_no, name, id_card_no, sex_flag, sex_name, age, phone, work_unit,"
                        + " residence_address, home_address, household_address,"
                        + " DATE_FORMAT(exam_date,'%Y-%m-%d') AS exam_date,"
                        + " DATE_FORMAT(register_date,'%Y-%m-%d') AS register_date,"
                        + " DATE_FORMAT(create_time,'%Y-%m-%d') AS create_date,"
                        + " photo, idcard_photo, site_photo"
                        + " FROM pe_person WHERE pe_no=? AND IFNULL(is_deleted,0)=0 ORDER BY person_id DESC LIMIT 1", peNo);
        if (rows.isEmpty()) return out;
        Map<String, Object> p = rows.get(0);
        out.put("name", str(p.get("name")));
        out.put("personName", str(p.get("name")));
        String sex = str(p.get("sex_name"));
        if (sex.isBlank()) sex = "2".equals(str(p.get("sex_flag"))) ? "女" : "男";
        out.put("sexText", sex);
        out.put("gender", sex);
        out.put("age", str(p.get("age")));
        out.put("phone", str(p.get("phone")));
        out.put("idCardNo", str(p.get("id_card_no")));
        out.put("companyName", str(p.get("work_unit")));
        out.put("orgName", str(p.get("work_unit")));
        out.put("address", firstNonBlank(p.get("home_address"), p.get("residence_address"), p.get("household_address")));
        // 口径：体检日期严格取 pe_person.exam_date（来检确认/首个项目录结果/自助机刷证当天），登记日期取 register_date
        out.put("examDate", str(p.get("exam_date")));
        out.put("registerDate", firstNonBlank(p.get("register_date"), p.get("create_date")));
        out.put("photo", firstNonBlank(p.get("photo"), p.get("site_photo"), p.get("idcard_photo")));
        return out;
    }

    // ==================== 结果 ====================

    private List<Map<String, Object>> results(String visitNo) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT dept_name, combo_name, item_code, item_name, raw_text, unit, ref_range,"
                        + " abnormal, positive_flag, dept_summary, operator, template_code,"
                        + " DATE_FORMAT(created_at,'%Y-%m-%d') AS result_date"
                        + " FROM dept_result_record WHERE visit_no=?"
                        + " ORDER BY FIELD(dept_name,'一般检查','内科','外科','眼科','耳鼻喉科','口腔科','妇科',"
                        + "'检验科','心电图','B超','放射科'), dept_name, template_code, item_code", visitNo);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            Map<String, Object> m = new LinkedHashMap<>();
            String dept = str(r.get("dept_name"));
            String combo = str(r.get("combo_name"));
            m.put("deptName", dept);
            m.put("comboName", combo);
            m.put("sectionTitle", combo.isBlank() ? dept : combo);
            m.put("itemName", str(r.get("item_name")));
            m.put("rawText", str(r.get("raw_text")));
            m.put("unit", str(r.get("unit")));
            m.put("refRange", str(r.get("ref_range")));
            m.put("abnormal", abnormal(r) ? "异常" : "正常");
            m.put("positiveFlag", str(r.get("positive_flag")));
            m.put("resultDate", str(r.get("result_date")));
            m.put("operator", str(r.get("operator")));
            m.put("deptSummary", str(r.get("dept_summary")));
            out.add(m);
        }
        return out;
    }

    private boolean abnormal(Map<String, Object> r) {
        String a = str(r.get("abnormal"));
        if (!a.isBlank()) return !"正常".equals(a) && !"0".equals(a) && !"false".equalsIgnoreCase(a);
        String pf = str(r.get("positive_flag"));
        return !pf.isBlank() && !"正常".equals(pf);
    }

    /** 按科室分组，输出检查结果章节；检验类科室按项目/结果/参考值/单位四列展示。 */
    private List<Map<String, Object>> sections(List<Map<String, Object>> rows) {
        Map<String, List<Map<String, Object>>> grouped = new LinkedHashMap<>();
        for (Map<String, Object> r : rows) {
            grouped.computeIfAbsent(str(r.get("deptName")), k -> new ArrayList<>()).add(r);
        }
        List<String> depts = new ArrayList<>(grouped.keySet());
        depts.sort((a, b) -> Integer.compare(rank(a), rank(b)));

        List<Map<String, Object>> sections = new ArrayList<>();
        for (String dept : depts) {
            List<Map<String, Object>> list = new ArrayList<>(grouped.get(dept));
            list.sort(Comparator.comparingInt(r -> itemRank(str(r.get("itemName")))));
            Map<String, Object> sec = new LinkedHashMap<>();
            sec.put("title", dept.isBlank() ? "其他检查" : dept);
            sec.put("deptName", dept);
            sec.put("lab", isLab(dept, list));
            sec.put("rows", list);
            sec.put("summary", sectionSummary(dept, list));
            sec.put("date", list.stream().map(r -> str(r.get("resultDate"))).filter(s -> !s.isBlank())
                    .findFirst().orElse(""));
            String op = list.stream().map(r -> str(r.get("operator"))).filter(s -> !s.isBlank())
                    .findFirst().orElse("");
            sec.put("doctor", "admin".equals(op) ? "" : op);
            sections.add(sec);
        }
        return sections;
    }

    private int rank(String dept) {        int i = DEPT_ORDER.indexOf(dept);
        if (i >= 0) return i;
        for (int k = 0; k < DEPT_ORDER.size(); k++) {
            if (dept.contains(DEPT_ORDER.get(k))) return k;
        }
        return DEPT_ORDER.size();
    }

    /** 一般检查项按客户样张顺序排；其他项目保持库内顺序（返回同一分值，稳定排序）。 */
    private int itemRank(String itemName) {
        int i = GENERAL_ITEM_ORDER.indexOf(itemName);
        return i < 0 ? GENERAL_ITEM_ORDER.size() : i;
    }

    private boolean isLab(String dept, List<Map<String, Object>> rows) {        if (dept.contains("检验") || dept.contains("实验室") || dept.contains("病理")) return true;
        long withRef = rows.stream().filter(r -> !str(r.get("refRange")).isBlank()).count();
        return withRef > 0 && withRef * 2 >= rows.size();
    }

    private String sectionSummary(String dept, List<Map<String, Object>> rows) {
        List<String> abn = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            if (!"异常".equals(str(r.get("abnormal")))) continue;
            abn.add(describe(r));
        }
        if (abn.isEmpty()) return "未见异常";
        return "发现异常 " + abn.size() + " 项：" + String.join("；", abn);
    }

    private String describe(Map<String, Object> r) {
        String item = str(r.get("itemName"));
        String value = str(r.get("rawText"));
        String unit = str(r.get("unit"));
        if (value.isBlank()) return item + "异常";
        StringBuilder sb = new StringBuilder(item);
        if (!value.contains(item)) sb.append(" ").append(value);
        if (!unit.isBlank() && !value.contains(unit)) sb.append(" ").append(unit);
        // 数值型结果才标升高/降低箭头，影像与描述类长文本原样呈现
        boolean narrative = value.length() > 12 || value.contains("。") || value.contains("，") || value.contains("见");
        return narrative ? sb.toString() : sb.append("↑").toString();
    }

    // ==================== 二、本次体检汇总 ====================

    private List<Map<String, Object>> summaries(List<Map<String, Object>> rows) {
        Map<String, List<Map<String, Object>>> grouped = new LinkedHashMap<>();
        for (Map<String, Object> r : rows) {
            grouped.computeIfAbsent(str(r.get("deptName")), k -> new ArrayList<>()).add(r);
        }
        List<Map<String, Object>> out = new ArrayList<>();
        List<String> depts = new ArrayList<>(grouped.keySet());
        depts.sort((a, b) -> Integer.compare(rank(a), rank(b)));
        for (String dept : depts) {
            List<Map<String, Object>> list = grouped.get(dept);
            List<String> abn = new ArrayList<>();
            for (Map<String, Object> r : list) {
                if ("异常".equals(str(r.get("abnormal")))) abn.add(describe(r));
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("title", "● " + (dept.isBlank() ? "其他检查" : dept));
            m.put("text", abn.isEmpty()
                    ? (dept.isBlank() ? "检查" : dept) + "未见异常。"
                    : String.join("；", abn) + "。详见「四、检查结果」。");
            out.add(m);
        }
        return out;
    }

    // ==================== 三、健康建议 ====================

    private List<Map<String, Object>> advice(String visitNo, List<Map<String, Object>> rows) {
        List<Map<String, Object>> out = new ArrayList<>();
        List<Map<String, Object>> diags = new ArrayList<>();
        try {
            diags = jdbc.queryForList("SELECT diag_name, suggestion, dept_name FROM general_check_diagnosis"
                    + " WHERE visit_no=? ORDER BY sort_no, id", visitNo);
        } catch (Exception ignore) {
            // 表结构差异时退回按异常项生成
        }
        for (Map<String, Object> d : diags) {
            String name = str(d.get("diag_name"));
            String sug = str(d.get("suggestion"));
            if (name.isBlank() && sug.isBlank()) continue;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("title", name);
            m.put("text", sug.isBlank() ? defaultSuggestion(name) : sug);
            out.add(m);
        }
        if (!out.isEmpty()) {
            // 总检诊断过少时补一条生活方式建议，避免「健康建议」只有一条、整页空白
            if (out.size() < 3) {
                Map<String, Object> lifestyle = new LinkedHashMap<>();
                lifestyle.put("title", "健康生活方式");
                lifestyle.put("text", "保持规律作息，每日食盐不超过 5g、烹调油 25~30g，主食粗细搭配，每周至少 5 天、"
                        + "每次 30 分钟中等强度运动（快走、慢跑、游泳等）；戒烟限酒，保持情绪平稳与充足睡眠，"
                        + "并按本次建议的时间复查相关项目。");
                out.add(lifestyle);
            }
            return out;
        }

        // 无总检诊断时，按异常项目生成建议，保证客户拿到的是可读结论而不是空白
        Map<String, Map<String, Object>> byItem = new LinkedHashMap<>();
        for (Map<String, Object> r : rows) {
            if (!"异常".equals(str(r.get("abnormal")))) continue;
            String item = str(r.get("itemName"));
            if (item.isBlank()) continue;
            byItem.computeIfAbsent(item, k -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("title", item + "异常");
                m.put("text", defaultSuggestion(item + " " + str(r.get("rawText"))));
                return m;
            });
        }
        out.addAll(byItem.values());
        return out;
    }

    private String defaultSuggestion(String text) {
        String t = text == null ? "" : text;
        if (t.contains("血压") || t.contains("收缩压") || t.contains("舒张压")) {
            return "血压高于参考范围。建议低盐低脂饮食（每日食盐不超过 5g），控制体重，每周 3~5 次中等强度有氧运动，"
                    + "戒烟限酒并保持情绪平稳；请在不同日期安静状态下复测血压，若多次测量仍偏高，请到心内科就诊评估。";
        }
        if (t.contains("血红蛋白") || t.contains("红细胞") || t.contains("白细胞") || t.contains("血小板")) {
            return "血常规指标异常。建议近期复查血常规，结合近期有无感染、劳累、饮食及月经情况综合判断；"
                    + "如复查仍异常，请到血液科进一步检查明确原因。";
        }
        if (t.contains("血糖") || t.contains("葡萄糖") || t.contains("糖化")) {
            return "血糖相关指标异常。建议控制主食总量与精制糖摄入，增加膳食纤维与运动；复查空腹血糖与糖化血红蛋白，"
                    + "必要时到内分泌科行糖耐量检查。";
        }
        if (t.contains("胆固醇") || t.contains("甘油三酯") || t.contains("低密度") || t.contains("血脂")) {
            return "血脂异常。建议减少动物脂肪与油炸食品，增加蔬菜、粗粮与深海鱼类摄入，坚持规律运动并控制体重；"
                    + "3 个月后复查血脂，若仍明显升高请到心内科评估。";
        }
        if (t.contains("尿酸")) {
            return "血尿酸升高。建议低嘌呤饮食，减少动物内脏、海鲜、浓汤与酒精摄入，每日饮水 2000ml 以上；"
                    + "1~3 个月后复查，如出现关节红肿热痛请及时就诊。";
        }
        if (t.contains("转氨酶") || t.contains("ALT") || t.contains("AST") || t.contains("胆红素") || t.contains("肝功能")) {
            return "肝功能指标异常。建议避免饮酒与熬夜，慎用可能损伤肝脏的药物，1 个月后复查肝功能；"
                    + "如持续异常请到消化内科或肝病科就诊。";
        }
        if (t.contains("尿蛋白") || t.contains("尿潜血") || t.contains("尿常")) {
            return "尿液检查异常。建议避免剧烈运动后即刻留尿，复查尿常规；如仍异常，请到肾内科进一步检查。";
        }
        if (t.contains("结节") || t.contains("息肉") || t.contains("囊肿") || t.contains("结石")
                || t.contains("血管瘤") || t.contains("钙化") || t.contains("增生")) {
            return "影像检查发现上述改变，多数为良性或需随访观察。建议携带本次报告到相应专科门诊咨询，"
                    + "并按医生意见在 3~6 个月内复查，观察大小与形态变化；期间如出现明显不适请及时就诊。";
        }
        if (t.contains("视力") || t.contains("屈光") || t.contains("眼底") || t.contains("色觉")) {
            return "眼部检查异常。建议注意用眼卫生，控制连续近距离用眼时间，必要时到眼科行验光与眼底检查。";
        }
        if (t.contains("体重") || t.contains("BMI") || t.contains("体重指数")) {
            return "体重指数偏离正常范围。建议通过饮食与运动把体重控制在理想区间，每月体重下降不超过 2kg 为宜。";
        }
        if (t.contains("心电")) {
            return "心电图提示异常。建议结合有无胸闷、心悸等症状，到心内科复查心电图，必要时行动态心电图或心脏超声检查。";
        }
        return "该项检查结果超出参考范围。建议结合自身症状在 1~3 个月内复查，如复查仍异常或出现相关不适，请到相应专科就诊。";
    }

    private String defaultConclusion(List<Map<String, Object>> rows) {
        long abn = rows.stream().filter(r -> "异常".equals(str(r.get("abnormal")))).count();
        if (abn == 0) return "本次体检各项检查未见明显异常，建议保持规律作息、均衡饮食与适量运动，1 年后复查。";
        return "本次体检共发现异常 " + abn + " 项，具体见「二、本次体检汇总」与「四、检查结果」，"
                + "建议按「三、健康建议」复查或专科随诊。";
    }

    // ==================== 总检 ====================

    private Map<String, Object> general(String visitNo) {
        List<Map<String, Object>> rows = new ArrayList<>();
        try {
            rows = jdbc.queryForList("SELECT conclusion, doctor, doctor_name,"
                    + " DATE_FORMAT(submitted_at,'%Y-%m-%d %H:%i') AS submitted_at"
                    + " FROM general_check_record WHERE visit_no=? ORDER BY id DESC LIMIT 1", visitNo);
        } catch (Exception ignore) {
            // 未总检时按空处理
        }
        Map<String, Object> out = new LinkedHashMap<>();
        if (rows.isEmpty()) return out;
        Map<String, Object> r = rows.get(0);
        out.put("conclusion", str(r.get("conclusion")));
        out.put("doctor", str(r.get("doctor")));
        out.put("doctorName", str(r.get("doctor_name")));
        out.put("submittedAt", str(r.get("submitted_at")));
        return out;
    }

    // ==================== 工具 ====================

    private static String str(Object v) {
        return v == null ? "" : String.valueOf(v).trim();
    }

    private static String firstNonBlank(Object... values) {
        for (Object v : values) {
            String s = str(v);
            if (!s.isBlank()) return s;
        }
        return "";
    }

    /** 报告出具时间（无总检记录时使用）。 */
    public static String today() {
        return LocalDate.now().format(DATE);
    }

    /** 供其它模板复用的时间格式。 */
    public static String now() {
        return java.time.LocalDateTime.now().format(DATETIME);
    }
}
