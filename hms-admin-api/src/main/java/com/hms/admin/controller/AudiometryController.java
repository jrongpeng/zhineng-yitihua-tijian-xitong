package com.hms.admin.controller;

import com.hms.admin.service.AudiometryCalcService;
import com.hms.common.core.R;
import com.hms.security.annotation.RequiresPerm;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.text.SimpleDateFormat;
import java.util.*;
import java.util.stream.Collectors;

/**
 * 电测听（纯音听阈）工作站。
 *
 * <p>刷体检号 → 读人员登记信息（pe_exam_order + pe_person）→ 取该次登记的小项清单
 * （pe_order_item + pe_order_item_sub）→ 判断是否含有电测听项目 → 前端录入气导/骨导原始听阈 →
 * 后端按老系统（长沙院区 BSR_HOSPITAL_CONFIG=2）口径实时计算派生值并自动生成结论 →
 * 保存到 pe_audiometry。</p>
 */
@RestController
@RequestMapping("/admin/v2/audiometry")
@Tag(name = "电测听", description = "电测听原始数据录入、派生值计算、自动结论与保存")
public class AudiometryController {

    private static final Logger log = LoggerFactory.getLogger(AudiometryController.class);

    /** 判定为「电测听」项目的名称关键字（命中任一即视为已预约电测听）。 */
    private static final List<String> AUDIOMETRY_KEYWORDS = List.of(
            "电测听", "纯音听阈", "纯音测听", "测听");

    private final JdbcTemplate jdbc;
    private final AudiometryCalcService calc;
    private final HttpServletRequest request;

    public AudiometryController(JdbcTemplate jdbc, AudiometryCalcService calc, HttpServletRequest request) {
        this.jdbc = jdbc;
        this.calc = calc;
        this.request = request;
    }

    // ==================== 1. 刷体检号 ====================

    @GetMapping("/entry")
    @RequiresPerm("exam:register:list")
    @Operation(summary = "按体检号取人员与项目（电测听校验）")
    public R<Map<String, Object>> entry(@RequestParam String no) {
        String peNo = trim(no).toUpperCase();
        if (peNo.isEmpty()) return R.fail("10000", "请先刷入体检号");

        Map<String, Object> person = loadPerson(peNo);
        if (person == null) return R.fail("10002", "未找到体检号 " + peNo + " 的登记记录");

        Long orderId = (Long) person.remove("_orderId");
        Long personId = (Long) person.remove("_personId");
        String physicalType = str(person.get("physicalType"));

        List<Map<String, Object>> items = loadItems(orderId);
        List<Map<String, Object>> matched = new ArrayList<>();
        for (Map<String, Object> it : items) {
            if (isAudiometry(str(it.get("name")))) matched.add(it);
        }
        boolean hasAudiometry = !matched.isEmpty();

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("person", person);
        out.put("orderId", orderId);
        out.put("personId", personId);
        out.put("items", items);
        out.put("hasAudiometry", hasAudiometry);
        out.put("matched", matched);
        out.put("audItems", matched.stream().map(i -> str(i.get("name"))).distinct().collect(Collectors.toList()));
        // 职业病体检默认「在岗」，其余默认「普通」，前端可改
        out.put("defaultExamType", physicalType.contains("职业病") ? "在岗" : "普通");
        if (hasAudiometry) {
            out.put("saved", loadRecord(peNo, ((Number) matched.get(0).get("itemId")).longValue()));
        }
        return R.ok(out);
    }

    // ==================== 2. 待检列表 ====================

    @GetMapping("/list")
    @RequiresPerm("exam:register:list")
    @Operation(summary = "电测听待检/已录列表")
    public R<Map<String, Object>> list(@RequestParam(required = false) String keyword,
                                       @RequestParam(defaultValue = "100") Integer size) {
        int limit = size == null ? 100 : Math.min(Math.max(size, 1), 300);
        String kw = trim(keyword);
        StringBuilder sql = new StringBuilder(
                "SELECT p.pe_no AS peNo, p.name AS name, p.sex_name AS sexName, p.age AS age,"
                        + " oi.item_id AS itemId, oi.name_snapshot AS itemName, p.exam_date AS examDate,"
                        + " a.audiometry_id AS savedId, a.conclusion_level AS level, a.abnormal AS abnormal,"
                        + " a.modified_time AS modifiedTime"
                        + " FROM pe_order_item oi"
                        + " JOIN pe_exam_order o ON o.order_id = oi.order_id"
                        + " JOIN pe_person p ON p.person_id = o.person_id"
                        + " LEFT JOIN pe_audiometry a ON a.pe_no = p.pe_no AND a.item_id = oi.item_id"
                        + " WHERE oi.name_snapshot LIKE '%电测听%' AND IFNULL(oi.discard_flag,0) = 0");
        List<Object> args = new ArrayList<>();
        if (!kw.isEmpty()) {
            sql.append(" AND (p.pe_no LIKE ? OR p.name LIKE ?)");
            args.add("%" + kw + "%");
            args.add("%" + kw + "%");
        }
        sql.append(" ORDER BY p.exam_date DESC, p.pe_no DESC LIMIT ").append(limit);
        List<Map<String, Object>> rows = jdbc.queryForList(sql.toString(), args.toArray());
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("peNo", str(r.get("peNo")));
            m.put("name", str(r.get("name")));
            m.put("sexName", str(r.get("sexName")));
            m.put("age", r.get("age"));
            m.put("itemId", r.get("itemId"));
            m.put("itemName", str(r.get("itemName")));
            m.put("examDate", dateText(r.get("examDate")));
            m.put("saved", r.get("savedId") != null);
            m.put("level", str(r.get("level")));
            m.put("abnormal", str(r.get("abnormal")));
            m.put("modifiedTime", timeText(r.get("modifiedTime")));
            out.add(m);
        }
        return R.ok(m("records", out, "total", out.size()));
    }

    // ==================== 3. 计算（不落库） ====================

    @PostMapping("/calc")
    @RequiresPerm("exam:register:list")
    @Operation(summary = "按原始听阈实时计算派生值与结论")
    public R<Map<String, Object>> calc(@RequestBody Map<String, Object> body) {
        try {
            if (str(body.get("age")).isEmpty()) body.put("age", ageFromBody(body));
            Map<String, Object> out = calc.calculate(body);
            out.put("corr", calc.ageCorrection(toInt(body.get("age")), str(body.get("sexFlag"))));
            return R.ok(out);
        } catch (Exception e) {
            log.warn("电测听计算失败", e);
            return R.fail("20001", "电测听计算失败：" + e.getMessage());
        }
    }

    // ==================== 4. 保存 ====================

    @PostMapping("/save")
    @RequiresPerm("exam:register:list")
    @Operation(summary = "保存电测听原始数据与计算结果")
    public R<Map<String, Object>> save(@RequestBody Map<String, Object> body) {
        String peNo = trim(str(body.get("peNo"))).toUpperCase();
        if (peNo.isEmpty()) return R.fail("10000", "缺少体检号");
        long itemId = toLong(body.get("itemId"), 0L);
        try {
            if (str(body.get("age")).isEmpty()) body.put("age", ageFromBody(body));
            Map<String, Object> result = calc.calculate(body);
            Map<String, Object> corr = calc.ageCorrection(toInt(body.get("age")), str(body.get("sexFlag")));

            Map<String, Integer> airL = earValues(body.get("airL"));
            Map<String, Integer> airR = earValues(body.get("airR"));
            Map<String, Integer> boneL = earValues(body.get("boneL"));
            Map<String, Integer> boneR = earValues(body.get("boneR"));

            List<Object> args = new ArrayList<>();
            args.add(peNo);
            args.add(toLong(body.get("personId"), null));
            args.add(toLong(body.get("orderId"), null));
            args.add(itemId);
            args.add(str(body.get("itemName")));
            args.add(str(body.get("examDate")).isEmpty() ? null : str(body.get("examDate")));
            args.add(toInt(body.get("age")));
            args.add(str(body.get("sexFlag")));
            args.add(str(body.get("sexName")));
            args.add(body.get("noiseYears") == null || str(body.get("noiseYears")).isEmpty() ? null : body.get("noiseYears"));
            args.add("是".equals(str(body.get("conductive"))) ? "是" : "否");
            args.add(normalizeExamType(str(body.get("examType"))));
            // 原始数据 气导左/右、骨导左/右
            for (Map<String, Integer> m : List.of(airL, airR, boneL, boneR)) {
                for (int f : AudiometryCalcService.FREQS) args.add(m.get(String.valueOf(f)));
            }
            // 年龄修正快照
            for (String k : List.of("500", "1000", "2000", "3000", "4000", "6000")) args.add(toInt(corr.get(k)));
            args.add(jsonOf(result.get("values")));
            // 分析结果允许前端手改后回写（老系统 textarea 可编辑）
            args.add(str(body.get("airResult")).isEmpty() ? str(result.get("airResult")) : str(body.get("airResult")));
            args.add(str(body.get("boneResult")).isEmpty() ? str(result.get("boneResult")) : str(body.get("boneResult")));
            args.add(str(result.get("level")));
            args.add(str(result.get("abnormal")));
            args.add(str(body.get("opinion")).isEmpty() ? str(result.get("opinion")) : str(body.get("opinion")));
            args.add(operatorName());

            String cols = "pe_no,person_id,order_id,item_id,item_name,exam_date,age,sex_flag,sex_name,noise_years,"
                    + "conductive,exam_type,"
                    + "air_l_125,air_l_250,air_l_500,air_l_1000,air_l_2000,air_l_3000,air_l_4000,air_l_6000,air_l_8000,"
                    + "air_r_125,air_r_250,air_r_500,air_r_1000,air_r_2000,air_r_3000,air_r_4000,air_r_6000,air_r_8000,"
                    + "bone_l_125,bone_l_250,bone_l_500,bone_l_1000,bone_l_2000,bone_l_3000,bone_l_4000,bone_l_6000,bone_l_8000,"
                    + "bone_r_125,bone_r_250,bone_r_500,bone_r_1000,bone_r_2000,bone_r_3000,bone_r_4000,bone_r_6000,bone_r_8000,"
                    + "corr_500,corr_1000,corr_2000,corr_3000,corr_4000,corr_6000,"
                    + "calc_json,air_result,bone_result,conclusion_level,abnormal,opinion,operator";
            String marks = String.join(",", Collections.nCopies(args.size(), "?"));
            String updates = "person_id=VALUES(person_id),order_id=VALUES(order_id),item_name=VALUES(item_name),"
                    + "exam_date=VALUES(exam_date),age=VALUES(age),sex_flag=VALUES(sex_flag),sex_name=VALUES(sex_name),"
                    + "noise_years=VALUES(noise_years),conductive=VALUES(conductive),exam_type=VALUES(exam_type),"
                    + freqUpdates("air_l_") + "," + freqUpdates("air_r_") + ","
                    + freqUpdates("bone_l_") + "," + freqUpdates("bone_r_") + ","
                    + "corr_500=VALUES(corr_500),corr_1000=VALUES(corr_1000),corr_2000=VALUES(corr_2000),"
                    + "corr_3000=VALUES(corr_3000),corr_4000=VALUES(corr_4000),corr_6000=VALUES(corr_6000),"
                    + "calc_json=VALUES(calc_json),air_result=VALUES(air_result),bone_result=VALUES(bone_result),"
                    + "conclusion_level=VALUES(conclusion_level),abnormal=VALUES(abnormal),opinion=VALUES(opinion),"
                    + "operator=VALUES(operator),modified_time=NOW()";
            jdbc.update("INSERT INTO pe_audiometry (" + cols + ") VALUES (" + marks + ")"
                    + " ON DUPLICATE KEY UPDATE " + updates, args.toArray());
            // 新增行也补修改时间（ON DUPLICATE 分支已由 modified_time=NOW() 覆盖）
            jdbc.update("UPDATE pe_audiometry SET modified_time=NOW() WHERE pe_no=? AND item_id=?", peNo, itemId);

            // 与老系统一致的收口：把气导/骨导结论回写科室结果（dept_result_record），总检与报告直接引用
            try {
                writeDeptResult(peNo, itemId, str(body.get("itemName")),
                        str(body.get("airResult")).isEmpty() ? str(result.get("airResult")) : str(body.get("airResult")),
                        str(body.get("boneResult")).isEmpty() ? str(result.get("boneResult")) : str(body.get("boneResult")),
                        str(result.get("level")), str(result.get("abnormal")),
                        str(body.get("opinion")).isEmpty() ? str(result.get("opinion")) : str(body.get("opinion")));
            } catch (Exception e) {
                log.warn("电测听结论回写科室结果失败 peNo={}", peNo, e);
            }

            Map<String, Object> saved = loadRecord(peNo, itemId);
            return R.ok(saved == null ? result : saved);
        } catch (Exception e) {
            log.warn("电测听保存失败 peNo={}", peNo, e);
            return R.fail("20002", "保存失败：" + e.getMessage());
        }
    }

    private String freqUpdates(String prefix) {
        return Arrays.stream(new int[]{125, 250, 500, 1000, 2000, 3000, 4000, 6000, 8000})
                .mapToObj(f -> prefix + f + "=VALUES(" + prefix + f + ")")
                .collect(Collectors.joining(","));
    }

    /**
     * 把电测听结论回写科室结果 dept_result_record（老系统保存后结论进入科室结果、总检与报告直接引用）。
     * 同一体检号 + 同一项目只保留一行：先删旧行再插入，避免与导入流水重复。
     */
    private void writeDeptResult(String peNo, long itemId, String itemName,
                                 String airResult, String boneResult, String level,
                                 String abnormalFlag, String opinion) {
        String deptName = "耳鼻喉科";
        String name = itemName == null ? "" : itemName.trim();
        if (itemId > 0) {
            List<Map<String, Object>> items = jdbc.queryForList(
                    "SELECT name_snapshot, dept_name_snapshot FROM pe_order_item WHERE item_id=? LIMIT 1", itemId);
            if (!items.isEmpty()) {
                Object nm = items.get(0).get("name_snapshot");
                Object dm = items.get(0).get("dept_name_snapshot");
                if (nm != null && !String.valueOf(nm).isBlank()) name = String.valueOf(nm).trim();
                if (dm != null && !String.valueOf(dm).isBlank()) deptName = String.valueOf(dm).trim();
            }
        }
        if (name.isEmpty()) name = "电测听检测";

        String raw = (airResult == null ? "" : airResult.trim());
        String bone = (boneResult == null ? "" : boneResult.trim());
        StringBuilder txt = new StringBuilder();
        if (!raw.isEmpty()) txt.append("气导: ").append(raw.replace("\n", " "));
        if (!bone.isEmpty()) txt.append(txt.length() > 0 ? " " : "").append("骨导: ").append(bone.replace("\n", " "));
        if (txt.length() == 0) txt.append(opinion == null ? "" : opinion.replace("\n", " "));
        String rawText = txt.toString();
        if (rawText.length() > 250) rawText = rawText.substring(0, 250);

        String abn = "是".equals(abnormalFlag) ? "异常" : "正常";

        String itemCode = "";
        List<Map<String, Object>> codes = jdbc.queryForList(
                "SELECT item_code FROM dept_result_record WHERE item_name=? AND IFNULL(item_code,'')<>'' LIMIT 1", name);
        if (!codes.isEmpty() && codes.get(0).get("item_code") != null) {
            itemCode = String.valueOf(codes.get(0).get("item_code"));
        }
        Integer round = 1;
        List<Map<String, Object>> r = jdbc.queryForList(
                "SELECT IFNULL(MAX(round_no),1) rn FROM dept_result_record WHERE visit_no=?", peNo);
        if (!r.isEmpty() && r.get(0).get("rn") != null) round = toInt(r.get(0).get("rn"));

        jdbc.update("DELETE FROM dept_result_record WHERE visit_no=? AND item_name=?", peNo, name);
        Long nextId = jdbc.queryForObject("SELECT IFNULL(MAX(id),0)+1 FROM dept_result_record", Long.class);
        jdbc.update("INSERT INTO dept_result_record "
                        + "(id,visit_no,dept_name,item_code,item_name,combo_name,raw_text,unit,ref_range,abnormal,"
                        + "positive_flag,dept_summary,template_code,operator,created_at,round_no) "
                        + "VALUES (?,?,?,?,?,'',?,'','',?,?,'是','',?,NOW(),?)",
                nextId == null ? System.currentTimeMillis() : nextId, peNo, deptName, itemCode, name,
                rawText, abn, abn, operatorName(), round);
    }

    // ==================== 5. 读取已录数据 ====================

    @GetMapping("/detail")
    @RequiresPerm("exam:register:list")
    @Operation(summary = "按体检号 + 项目取已录入的电测听数据与计算结果")
    public R<Map<String, Object>> detail(@RequestParam String peNo,
                                         @RequestParam(required = false) Long itemId) {
        Map<String, Object> rec = loadRecord(trim(peNo).toUpperCase(), itemId == null ? 0L : itemId);
        if (rec == null) return R.ok(null);
        return R.ok(rec);
    }

    @GetMapping("/age-config")
    @RequiresPerm("exam:register:list")
    @Operation(summary = "取年龄修正值")
    public R<Map<String, Object>> ageConfig(@RequestParam Integer age,
                                            @RequestParam(required = false) String sexFlag) {
        return R.ok(calc.ageCorrection(age, sexFlag));
    }

    // ==================== 数据装配 ====================

    /** 读取已保存记录，返回原始数据 + 计算结果 + 结论。 */
    private Map<String, Object> loadRecord(String peNo, long itemId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT * FROM pe_audiometry WHERE pe_no = ? AND item_id = ? LIMIT 1", peNo, itemId);
        if (rows.isEmpty()) return null;
        Map<String, Object> r = rows.get(0);
        Map<String, Object> airL = new LinkedHashMap<>();
        Map<String, Object> airR = new LinkedHashMap<>();
        Map<String, Object> boneL = new LinkedHashMap<>();
        Map<String, Object> boneR = new LinkedHashMap<>();
        for (int f : AudiometryCalcService.FREQS) {
            airL.put(String.valueOf(f), r.get("air_l_" + f));
            airR.put(String.valueOf(f), r.get("air_r_" + f));
            boneL.put(String.valueOf(f), r.get("bone_l_" + f));
            boneR.put(String.valueOf(f), r.get("bone_r_" + f));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("audiometryId", r.get("audiometry_id"));
        out.put("peNo", str(r.get("pe_no")));
        out.put("personId", r.get("person_id"));
        out.put("orderId", r.get("order_id"));
        out.put("itemId", r.get("item_id"));
        out.put("itemName", str(r.get("item_name")));
        out.put("examDate", dateText(r.get("exam_date")));
        out.put("age", r.get("age"));
        out.put("sexFlag", str(r.get("sex_flag")));
        out.put("sexName", str(r.get("sex_name")));
        out.put("noiseYears", r.get("noise_years"));
        out.put("conductive", str(r.get("conductive")));
        out.put("examType", str(r.get("exam_type")));
        out.put("airL", airL);
        out.put("airR", airR);
        out.put("boneL", boneL);
        out.put("boneR", boneR);
        out.put("airResult", str(r.get("air_result")));
        out.put("boneResult", str(r.get("bone_result")));
        out.put("level", str(r.get("conclusion_level")));
        out.put("abnormal", str(r.get("abnormal")));
        out.put("opinion", str(r.get("opinion")));
        out.put("operator", str(r.get("operator")));
        out.put("modifiedTime", timeText(r.get("modified_time")));
        String calcJson = str(r.get("calc_json"));
        Map<String, Object> values = null;
        if (!calcJson.isEmpty()) {
            try {
                values = new com.fasterxml.jackson.databind.ObjectMapper()
                        .readValue(calcJson, new com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>>() {
                        });
            } catch (Exception ignored) {
            }
        }
        // 历史数据缺计算快照时按当前口径重算一份（只读展示，不写库）
        if (values == null) {
            Map<String, Object> in = new LinkedHashMap<>();
            in.put("age", r.get("age"));
            in.put("sexFlag", str(r.get("sex_flag")));
            in.put("examType", str(r.get("exam_type")));
            in.put("conductive", str(r.get("conductive")));
            in.put("noiseYears", r.get("noise_years"));
            in.put("airL", airL);
            in.put("airR", airR);
            in.put("boneL", boneL);
            in.put("boneR", boneR);
            values = (Map<String, Object>) calc.calculate(in).get("values");
        }
        out.put("values", values);
        return out;
    }

    /** 按体检号取人员（取最近一次登记单）。 */
    private Map<String, Object> loadPerson(String peNo) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT p.person_id, p.pe_no, p.name, p.sex_name, p.sex_flag, p.age, p.birthday, p.id_card_no,"
                        + " p.work_unit, p.dept_name, p.work_type, p.hazard_factor, p.phone, p.exam_date,"
                        + " o.order_id, o.package_name, o.physical_type_flag, o.register_time"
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
        out.put("sexFlag", str(r.get("sex_flag")));
        out.put("age", age == null ? "" : age);
        out.put("idCard", str(r.get("id_card_no")));
        out.put("unit", str(r.get("work_unit")));
        out.put("deptName", str(r.get("dept_name")));
        out.put("job", str(r.get("work_type")));
        out.put("hazardFactor", str(r.get("hazard_factor")));
        out.put("phone", str(r.get("phone")));
        out.put("examDate", str(r.get("exam_date")));
        out.put("packageName", str(r.get("package_name")));
        out.put("physicalType", physicalTypeName(str(r.get("physical_type_flag"))));
        out.put("registerTime", timeText(r.get("register_time")));
        out.put("_orderId", r.get("order_id"));
        out.put("_personId", r.get("person_id"));
        return out;
    }

    /** 取该订单已开项目清单（剔除弃检）。
     *  两种落库形态都兼容：① 组合展开写入了 pe_order_item_sub，用小项名；
     *  ② 只在组合层 pe_order_item 存了名称快照（sub 为空），回退用组合快照名。 */
    private List<Map<String, Object>> loadItems(Long orderId) {
        if (orderId == null) return List.of();
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT oi.item_id AS itemId,"
                        + " COALESCE(NULLIF(s.sub_name,''), NULLIF(oi.name_snapshot,'')) AS name,"
                        + " COALESCE(NULLIF(s.dept_name,''), NULLIF(oi.dept_name_snapshot,'')) AS dept,"
                        + " COALESCE(s.exec_status, oi.exec_status) AS execStatus"
                        + " FROM pe_order_item oi LEFT JOIN pe_order_item_sub s ON s.item_id = oi.item_id"
                        + " WHERE oi.order_id = ? AND IFNULL(oi.discard_flag,0) = 0"
                        + " ORDER BY oi.sort_no ASC, s.sort_no ASC", orderId);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            out.add(m("itemId", r.get("itemId"), "name", str(r.get("name")),
                    "dept", str(r.get("dept")), "execStatus", str(r.get("execStatus"))));
        }
        return out;
    }

    /** 项目名命中电测听关键字。 */
    private boolean isAudiometry(String name) {
        if (name == null || name.isEmpty()) return false;
        for (String kw : AUDIOMETRY_KEYWORDS) {
            if (name.contains(kw)) return true;
        }
        return false;
    }

    private Map<String, Integer> earValues(Object o) {
        Map<String, Integer> out = new LinkedHashMap<>();
        if (!(o instanceof Map<?, ?> m)) return out;
        for (int f : AudiometryCalcService.FREQS) {
            Integer v = toInt(m.get(String.valueOf(f)));
            out.put(String.valueOf(f), v);
        }
        return out;
    }

    private Integer ageFromBody(Map<String, Object> body) {
        Map<String, Object> person = body.get("person") instanceof Map<?, ?> pm ? castMap(pm) : null;
        return person == null ? null : toInt(person.get("age"));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> castMap(Map<?, ?> m) {
        return (Map<String, Object>) m;
    }

    private String normalizeExamType(String t) {
        if (t == null || t.isEmpty()) return "普通";
        if (t.contains("岗前")) return "岗前";
        if (t.contains("在岗")) return "在岗";
        if (t.contains("离岗")) return "离岗";
        return "普通";
    }

    private String jsonOf(Object o) {
        try {
            return new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(o);
        } catch (Exception e) {
            return null;
        }
    }

    private String operatorName() {
        Object attr = request.getAttribute("loginUser");
        if (attr != null) {
            try {
                Object n = attr.getClass().getMethod("getRealName").invoke(attr);
                if (n != null && !String.valueOf(n).isBlank()) return String.valueOf(n);
            } catch (Exception ignored) {
            }
        }
        String header = request.getHeader("X-Operator");
        return header == null || header.isBlank() ? "电测听医师" : header;
    }

    private static String physicalTypeName(String flag) {
        return switch (flag == null ? "" : flag) {
            case "1" -> "健康体检";
            case "2" -> "职业病体检";
            case "3" -> "健康证体检";
            case "4" -> "学生体检";
            default -> flag == null || flag.isEmpty() ? "" : flag;
        };
    }

    private String dateText(Object o) {
        if (o == null) return "";
        if (o instanceof java.sql.Date d) return new SimpleDateFormat("yyyy-MM-dd").format(d);
        if (o instanceof java.sql.Timestamp ts) return new SimpleDateFormat("yyyy-MM-dd").format(ts);
        String s = String.valueOf(o).trim();
        return s.length() > 10 ? s.substring(0, 10) : s;
    }

    private String timeText(Object o) {
        if (o == null) return "";
        if (o instanceof java.sql.Timestamp ts) {
            return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(ts);
        }
        String s = String.valueOf(o).trim();
        return s.length() > 19 ? s.substring(0, 19).replace('T', ' ') : s.replace('T', ' ');
    }

    private static Integer toInt(Object o) {
        if (o == null) return null;
        if (o instanceof Number n) return n.intValue();
        String s = String.valueOf(o).trim();
        if (s.isEmpty()) return null;
        try {
            return new java.math.BigDecimal(s).setScale(0, java.math.RoundingMode.HALF_UP).intValue();
        } catch (Exception e) {
            return null;
        }
    }

    private static Long toLong(Object o, Long def) {
        if (o == null) return def;
        if (o instanceof Number n) return n.longValue();
        String s = String.valueOf(o).trim();
        if (s.isEmpty()) return def;
        try {
            return Long.parseLong(s);
        } catch (Exception e) {
            return def;
        }
    }

    private static String str(Object o) { return o == null ? "" : String.valueOf(o).trim(); }

    private String trim(String s) { return s == null ? "" : s.trim(); }

    private static Map<String, Object> m(Object... kv) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) map.put(String.valueOf(kv[i]), kv[i + 1]);
        return map;
    }
}
