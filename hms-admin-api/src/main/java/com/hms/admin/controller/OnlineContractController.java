package com.hms.admin.controller;

import com.hms.common.core.PageResult;
import com.hms.common.core.R;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.util.*;

/**
 * 线上体检系统(v7.29)契约对齐接口。
 *
 * <p>返回字段名严格对齐线上真实接口（http://my.fanjinkj.cn:9886/api），
 * 同时保留本地字段名别名，保证本地前端与线上契约双兼容。
 * 覆盖核心流程主数据：体检项目、组合项目、套餐、科室、登记记录。</p>
 *
 * <p>线上字段 ←→ 本地表映射示例：
 * examinationItemId←id, examinationItemCode←item_code, dataTypeName←data_type_name,
 * compositeItemId←id, comboId←id, checkTypeName←check_type_name, alphabet←alphabet。</p>
 *
 * @author hms
 */
@RestController
@RequestMapping("/admin/online")
@Tag(name = "线上契约对齐接口", description = "体检项目/组合项目/套餐/科室/登记，字段对齐线上v7.29")
public class OnlineContractController {

    private final JdbcTemplate jdbc;

    public OnlineContractController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // ==================== 1. 体检项目 examination_item ====================

    /** 线上 GET /medicare/common/listExaminationItem 对齐。 */
    @GetMapping("/examination-items")
    @Operation(summary = "体检项目列表(线上契约)")
    public R<List<Map<String, Object>>> examinationItems(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String deptId) {
        StringBuilder sql = new StringBuilder(
                "SELECT id, item_code, item_name, pinyin_code, dept_id, dept_name, result_type, "
                        + "unit, ref_low, ref_high, ref_range, default_result, default_positive_sign, "
                        + "data_type_name, need_result, dept_summary, wechat_show, positive_symbol, "
                        + "precision_num, reference_value, specific_category_value, abnormal_tip_value, "
                        + "mutual_confirm_code, mutual_confirm_name, need_result_flag, dept_summary_flag, "
                        + "wechat_show_flag, status_flag, price "
                        + "FROM pe_exam_item WHERE 1=1 ");
        List<Object> args = new ArrayList<>();
        if (has(keyword)) {
            sql.append(" AND (item_name LIKE ? OR item_code LIKE ? OR pinyin_code LIKE ?) ");
            String k = "%" + keyword.trim() + "%";
            args.add(k); args.add(k); args.add(k);
        }
        if (has(deptId)) { sql.append(" AND dept_id = ? "); args.add(deptId.trim()); }
        sql.append(" ORDER BY sort_no ASC, id ASC LIMIT 2000 ");
        List<Map<String, Object>> list = new ArrayList<>();
        try {
            for (Map<String, Object> r : jdbc.queryForList(sql.toString(), args.toArray())) {
                Map<String, Object> m = new LinkedHashMap<>();
                // 线上字段名
                m.put("examinationItemId", s(r.get("id"), ""));
                m.put("examinationItemCode", s(r.get("item_code"), ""));
                m.put("name", s(r.get("item_name"), ""));
                m.put("alphabet", s(r.get("pinyin_code"), ""));
                m.put("hospitalDepartmentId", s(r.get("dept_id"), ""));
                m.put("hospitalDepartmentName", s(r.get("dept_name"), ""));
                m.put("dataTypeName", s(r.get("data_type_name"), dataTypeName(r.get("result_type"))));
                m.put("unitName", nz(r.get("unit")));
                m.put("normalResult", nz(r.get("default_result")));
                m.put("defaultPositiveSign", nz(r.get("default_positive_sign")));
                m.put("activeFlag", intVal(r.get("status_flag"), 1));
                m.put("activeFlagName", intVal(r.get("status_flag"), 1) == 1 ? "启用" : "停用");
                m.put("wechatShow", nz(r.get("wechat_show_flag")));
                m.put("mutualConfirmCode", nz(r.get("mutual_confirm_code")));
                m.put("mutualConfirmName", nz(r.get("mutual_confirm_name")));
                m.put("needResultFlag", intVal(r.get("need_result_flag"), needFlag(r.get("need_result"))));
                m.put("needResultFlagName", intVal(r.get("need_result_flag"), needFlag(r.get("need_result"))) == 1 ? "是" : "否");
                m.put("departmentSummaryFlag", intVal(r.get("dept_summary_flag"), needFlag(r.get("dept_summary"))));
                m.put("departmentSummaryName", intVal(r.get("dept_summary_flag"), needFlag(r.get("dept_summary"))) == 1 ? "是" : "否");
                m.put("maxValue", r.get("ref_high"));
                m.put("minValue", r.get("ref_low"));
                m.put("referenceValue", nz(r.get("reference_value")));
                m.put("specificCategoryValue", nz(r.get("specific_category_value")));
                m.put("abnormalTipValue", nz(r.get("abnormal_tip_value")));
                m.put("precisions", nz(r.get("precision_num")));
                m.put("price", r.get("price"));
                // 本地字段别名（前端兼容）
                m.put("id", s(r.get("id"), ""));
                m.put("itemCode", s(r.get("item_code"), ""));
                m.put("itemName", s(r.get("item_name"), ""));
                m.put("deptName", s(r.get("dept_name"), ""));
                m.put("resultType", s(r.get("result_type"), ""));
                list.add(m);
            }
        } catch (Exception ignored) { }
        return R.ok(list);
    }

    // ==================== 2. 组合项目 composite_item ====================

    /** 线上 POST /medicare/common/list/composite/item 对齐。 */
    @GetMapping("/composite-items")
    @Operation(summary = "组合项目列表(线上契约)")
    public R<List<Map<String, Object>>> compositeItems(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String deptId) {
        StringBuilder sql = new StringBuilder(
                "SELECT id, combo_code, combo_name, pinyin_code, exec_dept_id, exec_dept_name, "
                        + "sex_flag, marriage_flag, combo_price, status_flag, check_type, check_type_name, "
                        + "mutual_confirm_code, print_flag, need_picture_flag, meal_method, "
                        + "composite_item_category, category_name, sort_no "
                        + "FROM pe_combo WHERE 1=1 ");
        List<Object> args = new ArrayList<>();
        if (has(keyword)) {
            sql.append(" AND (combo_name LIKE ? OR combo_code LIKE ? OR pinyin_code LIKE ?) ");
            String k = "%" + keyword.trim() + "%";
            args.add(k); args.add(k); args.add(k);
        }
        if (has(deptId)) { sql.append(" AND exec_dept_id = ? "); args.add(deptId.trim()); }
        sql.append(" ORDER BY sort_no ASC, id ASC LIMIT 2000 ");
        List<Map<String, Object>> list = new ArrayList<>();
        try {
            for (Map<String, Object> r : jdbc.queryForList(sql.toString(), args.toArray())) {
                Map<String, Object> m = new LinkedHashMap<>();
                int sex = sexOf(r.get("sex_flag"));
                int marriage = marriageOf(r.get("marriage_flag"));
                int active = intVal(r.get("status_flag"), 1);
                int checkType = intVal(r.get("check_type"), 0);
                int meal = intVal(r.get("meal_method"), 0);
                // 线上字段名
                m.put("compositeItemId", s(r.get("id"), ""));
                m.put("compositeItemCode", s(r.get("combo_code"), ""));
                m.put("name", s(r.get("combo_name"), ""));
                m.put("alphabet", s(r.get("pinyin_code"), ""));
                m.put("hospitalDepartmentId", s(r.get("exec_dept_id"), ""));
                m.put("hospitalDepartmentName", s(r.get("exec_dept_name"), ""));
                m.put("checkType", checkType);
                m.put("checkTypeName", nzStr(r.get("check_type_name"), checkTypeName(checkType, r.get("category_name"))));
                m.put("sexLimit", sex);
                m.put("sexLimitName", sexName(sex));
                m.put("maritalStatus", marriage);
                m.put("maritalStatusName", marriageName(marriage));
                m.put("activeFlag", active);
                m.put("activeFlagName", active == 1 ? "启用" : "停用");
                m.put("mutualConfirmCode", nz(r.get("mutual_confirm_code")));
                m.put("sort", r.get("sort_no"));
                m.put("memo", nz(r.get("category_name")));
                m.put("printFlag", intVal(r.get("print_flag"), 0));
                m.put("printName", intVal(r.get("print_flag"), 0) == 1 ? "是" : "否");
                m.put("needPictureFlag", intVal(r.get("need_picture_flag"), 0));
                m.put("needPictureName", intVal(r.get("need_picture_flag"), 0) == 1 ? "是" : "否");
                m.put("mealMethod", meal);
                m.put("mealMethodName", mealName(meal));
                m.put("compositeItemCategory", nz(r.get("composite_item_category")));
                m.put("price", r.get("combo_price"));
                // 本地字段别名
                m.put("id", s(r.get("id"), ""));
                m.put("comboCode", s(r.get("combo_code"), ""));
                m.put("comboName", s(r.get("combo_name"), ""));
                m.put("deptName", s(r.get("exec_dept_name"), ""));
                list.add(m);
            }
        } catch (Exception ignored) { }
        return R.ok(list);
    }

    // ==================== 3. 套餐 combo ====================

    /** 线上 POST /medicare/common/list/combo 对齐。 */
    @GetMapping("/combos")
    @Operation(summary = "套餐列表(线上契约)")
    public R<List<Map<String, Object>>> combos(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String examType) {
        StringBuilder sql = new StringBuilder(
                "SELECT id, package_code, package_name, alphabet, original_price, package_price, "
                        + "discount, physical_type_flag, exam_type_name, exam_category_name, examination_type, "
                        + "examination_type_name, examination_category, sex_flag, marriage_flag, age_limit_flag, "
                        + "min_age, max_age, min_age_month, max_age_month, combo_exclusive_id, combo_exclusive_name, "
                        + "unmarried_reminder_flag, price_change_flag, status_flag, sort_no, memo "
                        + "FROM pe_package WHERE 1=1 ");
        List<Object> args = new ArrayList<>();
        if (has(keyword)) {
            sql.append(" AND (package_name LIKE ? OR package_code LIKE ?) ");
            String k = "%" + keyword.trim() + "%"; args.add(k); args.add(k);
        }
        if (has(examType)) { sql.append(" AND physical_type_flag = ? "); args.add(examType.trim()); }
        sql.append(" ORDER BY sort_no ASC, id ASC LIMIT 2000 ");
        List<Map<String, Object>> list = new ArrayList<>();
        try {
            for (Map<String, Object> r : jdbc.queryForList(sql.toString(), args.toArray())) {
                Map<String, Object> m = new LinkedHashMap<>();
                int sex = sexOf(r.get("sex_flag"));
                int marriage = marriageOf(r.get("marriage_flag"));
                int ageLimit = intVal(r.get("age_limit_flag"), 0);
                int examT = intVal(r.get("examination_type"), 1);
                // 线上字段名
                m.put("comboId", s(r.get("id"), ""));
                m.put("name", s(r.get("package_name"), ""));
                m.put("price", r.get("package_price"));
                m.put("alphabet", nzStr(r.get("alphabet"), ""));
                m.put("originalPrice", r.get("original_price"));
                m.put("discount", r.get("discount"));
                m.put("examinationType", examT);
                m.put("examinationTypeName", nzStr(r.get("examination_type_name"), s(r.get("exam_type_name"), "常规体检")));
                m.put("examinationCategory", nz(r.get("examination_category")));
                m.put("examinationCategoryName", s(r.get("exam_category_name"), ""));
                m.put("comboCode", s(r.get("package_code"), ""));
                m.put("sexLimit", sex);
                m.put("sexLimitName", sexName(sex));
                m.put("maritalStatus", marriage);
                m.put("maritalStatusName", marriageName(marriage));
                m.put("memo", nz(r.get("memo")));
                m.put("sort", r.get("sort_no"));
                m.put("comboExclusiveId", nz(r.get("combo_exclusive_id")));
                m.put("comboExclusiveName", nz(r.get("combo_exclusive_name")));
                m.put("ageLimitFlag", ageLimit);
                m.put("ageLimitFlagName", ageLimit == 1 ? "是" : "否");
                m.put("minAge", r.get("min_age"));
                m.put("maxAge", r.get("max_age"));
                m.put("minAgeMonth", r.get("min_age_month"));
                m.put("maxAgeMonth", r.get("max_age_month"));
                m.put("unmarriedReminderFlag", intVal(r.get("unmarried_reminder_flag"), 0));
                m.put("priceChangeFlag", intVal(r.get("price_change_flag"), 0));
                // 本地字段别名
                m.put("id", s(r.get("id"), ""));
                m.put("packageCode", s(r.get("package_code"), ""));
                m.put("packageName", s(r.get("package_name"), ""));
                m.put("packagePrice", r.get("package_price"));
                list.add(m);
            }
        } catch (Exception ignored) { }
        return R.ok(list);
    }

    // ==================== 4. 科室 department ====================

    /** 线上 HIS科室列表对齐，读本地 exam_department / pe_exam_dept。 */
    @GetMapping("/departments")
    @Operation(summary = "科室列表(线上契约)")
    public R<List<Map<String, Object>>> departments() {
        List<Map<String, Object>> list = new ArrayList<>();
        String table = tableExists("pe_exam_dept") ? "pe_exam_dept" : "exam_department";
        try {
            String orderCol = table.equals("pe_exam_dept") ? "dept_code" : "dept_code";
            for (Map<String, Object> r : jdbc.queryForList("SELECT * FROM " + table + " ORDER BY " + orderCol + " ASC LIMIT 500")) {
                Map<String, Object> m = new LinkedHashMap<>();
                String id = firstStr(r, "dept_code", "dept_id", "exam_dept_id", "id");
                String name = firstStr(r, "dept_name", "name");
                m.put("hospitalDepartmentId", id);
                m.put("hospitalDepartmentName", name);
                m.put("id", id);
                m.put("deptName", name);
                list.add(m);
            }
        } catch (Exception ignored) { }
        return R.ok(list);
    }

    // ==================== 5. 登记记录分页 ====================

    /** 线上登记管理 pageList 对齐，读主干 pe_exam_order + pe_person。 */
    @GetMapping("/registers")
    @Operation(summary = "登记记录分页(线上契约)")
    public R<PageResult<Map<String, Object>>> registers(
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") Integer pageNum,
            @RequestParam(defaultValue = "20") Integer pageSize) {
        int[] np = PageResult.normalize(pageNum, pageSize);
        StringBuilder where = new StringBuilder(" WHERE o.order_id IS NOT NULL ");
        List<Object> args = new ArrayList<>();
        if (has(keyword)) {
            where.append(" AND (p.name LIKE ? OR p.id_card_no LIKE ? OR o.pe_no LIKE ?) ");
            String k = "%" + keyword.trim() + "%";
            args.add(k); args.add(k); args.add(k);
        }
        String base = " FROM pe_exam_order o LEFT JOIN pe_person p ON p.person_id=o.person_id ";
        Long total = 0L;
        try { total = jdbc.queryForObject("SELECT COUNT(*)" + base + where, Long.class, args.toArray()); }
        catch (Exception ignored) { }
        String sql = "SELECT o.order_id, o.pe_no, p.name, p.id_card_no, p.phone, p.sex_flag, p.birthday, "
                + "p.archive_no, p.unit_id, p.work_unit, o.package_name, o.package_id, o.register_time, "
                + "o.physical_type_flag, o.total_receivable, o.total_paid, p.person_status "
                + base + where + " ORDER BY o.register_time DESC LIMIT ? OFFSET ? ";
        List<Object> pa = new ArrayList<>(args);
        pa.add(np[1]); pa.add((np[0] - 1) * np[1]);
        List<Map<String, Object>> list = new ArrayList<>();
        try {
            for (Map<String, Object> r : jdbc.queryForList(sql, pa.toArray())) {
                Map<String, Object> m = new LinkedHashMap<>();
                // 线上登记字段（person / examination 语义）
                m.put("examinationId", s(r.get("order_id"), ""));
                m.put("examinationNo", s(r.get("pe_no"), ""));
                m.put("name", s(r.get("name"), ""));
                m.put("certificateNo", s(r.get("id_card_no"), ""));
                m.put("certificateType", "1");
                m.put("phone", s(r.get("phone"), ""));
                m.put("sex", s(r.get("sex_flag"), ""));
                m.put("birthday", fmt(r.get("birthday")));
                m.put("archiveNo", s(r.get("archive_no"), ""));
                m.put("organizationId", s(r.get("unit_id"), ""));
                m.put("organizationName", s(r.get("work_unit"), ""));
                m.put("comboName", s(r.get("package_name"), ""));
                m.put("comboId", s(r.get("package_id"), ""));
                m.put("registerTime", fmt(r.get("register_time")));
                m.put("examinationType", s(r.get("physical_type_flag"), ""));
                m.put("totalPrice", r.get("total_receivable"));
                m.put("paidPrice", r.get("total_paid"));
                m.put("personStatus", s(r.get("person_status"), ""));
                // 本地字段别名
                m.put("id", s(r.get("order_id"), ""));
                m.put("visitNo", s(r.get("pe_no"), ""));
                m.put("idCard", s(r.get("id_card_no"), ""));
                m.put("companyName", s(r.get("work_unit"), ""));
                m.put("packageName", s(r.get("package_name"), ""));
                list.add(m);
            }
        } catch (Exception ignored) { }
        return R.ok(PageResult.of(list, total == null ? 0 : total, np[0], np[1]));
    }

    // ==================== 工具方法 ====================

    private boolean tableExists(String t) {
        try {
            Long c = jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.tables "
                    + "WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME=?", Long.class, t);
            return c != null && c > 0;
        } catch (Exception e) { return false; }
    }

    private static boolean has(String v) { return v != null && !v.trim().isEmpty(); }
    private static String s(Object v, String def) { return v == null ? def : String.valueOf(v); }
    private static Object nz(Object v) { return v == null ? "" : v; }
    private static String nzStr(Object v, String def) {
        if (v == null || String.valueOf(v).isEmpty()) return def;
        return String.valueOf(v);
    }
    private static String fmt(Object v) {
        if (v == null) return "";
        String str = String.valueOf(v);
        return str.length() >= 10 ? str.substring(0, 10) : str;
    }
    private static int intVal(Object v, int def) {
        if (v == null) return def;
        try { return Integer.parseInt(String.valueOf(v).trim()); } catch (Exception e) { return def; }
    }
    private static int needFlag(Object v) {
        String s = String.valueOf(v == null ? "" : v).trim();
        return ("1".equals(s) || "是".equals(s) || "Y".equalsIgnoreCase(s) || "true".equalsIgnoreCase(s)) ? 1 : 0;
    }
    private static int sexOf(Object v) {
        String s = String.valueOf(v == null ? "" : v).trim();
        if ("1".equals(s) || "男".equals(s) || "M".equalsIgnoreCase(s)) return 1;
        if ("2".equals(s) || "女".equals(s) || "F".equalsIgnoreCase(s)) return 2;
        return 3;
    }
    private static int marriageOf(Object v) {
        String s = String.valueOf(v == null ? "" : v).trim();
        if ("1".equals(s) || "未婚".equals(s)) return 1;
        if ("2".equals(s) || "已婚".equals(s)) return 2;
        return 3;
    }
    private static String sexName(int v) { return v == 1 ? "男" : v == 2 ? "女" : "不限"; }
    private static String marriageName(int v) { return v == 1 ? "未婚" : v == 2 ? "已婚" : "不限"; }
    private static String mealName(int v) { return v == 1 ? "餐前" : v == 2 ? "餐后" : "不限"; }
    private static String checkTypeName(int t, Object category) {
        if (t == 1) return "临床";
        if (t == 2) return "检验";
        String c = String.valueOf(category == null ? "" : category);
        return c.isEmpty() ? "临床" : c;
    }
    private static String dataTypeName(Object resultType) {
        String s = String.valueOf(resultType == null ? "" : resultType).trim();
        if ("1".equals(s) || "2".equals(s)) return "数值";
        if ("3".equals(s)) return "文本";
        return "文本";
    }
    private static String firstStr(Map<String, Object> r, String... keys) {
        for (String k : keys) if (r.get(k) != null && !String.valueOf(r.get(k)).isEmpty()) return String.valueOf(r.get(k));
        return "";
    }
}
