package com.hms.admin.controller;

import com.hms.admin.service.DeptOrder;
import com.hms.common.core.R;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 检查单编辑器候选数据接口：科室树 / 组合项目 / 体检项目 / 院区 / 体检类别。
 *
 * <p>候选数据取体检知识库主数据（pe_exam_dept / pe_combo / pe_exam_item），
 * 仅返回启用数据（status_flag=1），与保存时的服务端校验口径一致。</p>
 *
 * @author hms
 */
@RestController
@RequestMapping("/api/medicare")
@Tag(name = "检查单设置-候选数据", description = "科室树、组合项目、体检项目、院区与体检类别候选")
public class CheckSheetRefOptionController {

    private final JdbcTemplate jdbc;

    public CheckSheetRefOptionController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Operation(summary = "科室树（医院科室候选）")
    @GetMapping("/hospitalDepartment/options")
    public R<List<Map<String, Object>>> departmentOptions(@RequestParam(required = false) String keyword) {
        List<Map<String, Object>> out = new ArrayList<>();
        try {
            StringBuilder sql = new StringBuilder(
                    "SELECT d.dept_code AS id, d.dept_code AS code, d.dept_name AS name, d.sort_no AS sortNo, "
                            + "(SELECT COUNT(*) FROM pe_combo c WHERE c.exec_dept_id = d.dept_code AND c.status_flag = 1) AS comboCount, "
                            + "(SELECT COUNT(*) FROM pe_exam_item i WHERE i.dept_id = d.dept_code AND i.status_flag = 1) AS itemCount "
                            + "FROM pe_exam_dept d WHERE d.status_flag = 1 ");
            List<Object> args = new ArrayList<>();
            if (keyword != null && !keyword.trim().isEmpty()) {
                sql.append("AND (d.dept_name LIKE ? OR d.dept_code LIKE ?) ");
                String like = "%" + keyword.trim() + "%";
                args.add(like);
                args.add(like);
            }
            sql.append("ORDER BY d.sort_no, d.id LIMIT 500");
            for (Map<String, Object> r : jdbc.queryForList(sql.toString(), args.toArray())) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", str(r.get("id")));
                m.put("code", str(r.get("code")));
                m.put("name", str(r.get("name")));
                m.put("sortNo", intVal(r.get("sortNo"), 0));
                m.put("comboCount", intVal(r.get("comboCount"), 0));
                m.put("itemCount", intVal(r.get("itemCount"), 0));
                out.add(m);
            }
        } catch (Exception ignored) {
            // 主数据表未就绪时返回空列表，避免阻断编辑器
        }
        return R.ok(out);
    }

    @Operation(summary = "组合项目候选")
    @GetMapping("/compositeItem/options")
    public R<List<Map<String, Object>>> compositeItemOptions(@RequestParam(required = false) String keyword,
                                                             @RequestParam(required = false) String deptId) {
        List<Map<String, Object>> out = new ArrayList<>();
        try {
            StringBuilder sql = new StringBuilder(
                    "SELECT c.id, c.combo_code, c.combo_name, c.exec_dept_id, c.exec_dept_name, c.sex_flag, c.status_flag, IFNULL(c.sort_no,9999) AS sort_no "
                            + "FROM pe_combo c WHERE c.status_flag = 1 ");
            List<Object> args = new ArrayList<>();
            if (keyword != null && !keyword.trim().isEmpty()) {
                sql.append("AND (c.combo_name LIKE ? OR c.combo_code LIKE ? OR c.short_code LIKE ? OR c.pinyin_code LIKE ?) ");
                String like = "%" + keyword.trim() + "%";
                args.add(like);
                args.add(like);
                args.add(like);
                args.add(like);
            }
            if (deptId != null && !deptId.trim().isEmpty()) {
                sql.append("AND c.exec_dept_id = ? ");
                args.add(deptId.trim());
            }
            // 科室排序号 → 科室名称 → 组合项目排序号 → 组合项目名称 升序
            sql.append("ORDER BY " + DeptOrder.deptSort("c.exec_dept_name") + ", " + DeptOrder.deptName("c.exec_dept_name")
                    + ", " + DeptOrder.comboSort("c.sort_no") + ", " + DeptOrder.comboName("c.combo_name") + ", c.id LIMIT 500");
            for (Map<String, Object> r : jdbc.queryForList(sql.toString(), args.toArray())) {
                out.add(optionRow(r, "combo_code", "combo_name", "exec_dept_id", "exec_dept_name", "sex_flag"));
            }
        } catch (Exception ignored) {
        }
        return R.ok(out);
    }

    @Operation(summary = "体检项目候选")
    @GetMapping("/examinationItem/options")
    public R<List<Map<String, Object>>> examinationItemOptions(@RequestParam(required = false) String keyword,
                                                               @RequestParam(required = false) String deptId) {
        List<Map<String, Object>> out = new ArrayList<>();
        try {
            StringBuilder sql = new StringBuilder(
                    "SELECT i.id, i.item_code, i.item_name, i.dept_id, i.dept_name, i.sex_flag, i.status_flag, "
                            + "IFNULL(i.sort_no,9999) AS sort_no "
                            + "FROM pe_exam_item i WHERE i.status_flag = 1 ");
            List<Object> args = new ArrayList<>();
            if (keyword != null && !keyword.trim().isEmpty()) {
                sql.append("AND (i.item_name LIKE ? OR i.item_code LIKE ? OR i.short_code LIKE ? OR i.pinyin_code LIKE ?) ");
                String like = "%" + keyword.trim() + "%";
                args.add(like);
                args.add(like);
                args.add(like);
                args.add(like);
            }
            if (deptId != null && !deptId.trim().isEmpty()) {
                sql.append("AND i.dept_id = ? ");
                args.add(deptId.trim());
            }
            sql.append("ORDER BY " + DeptOrder.deptSort("i.dept_name") + ", " + DeptOrder.deptName("i.dept_name")
                    + ", " + DeptOrder.comboSort("i.sort_no") + ", " + DeptOrder.comboName("i.item_name")
                    + ", i.id LIMIT 500");
            for (Map<String, Object> r : jdbc.queryForList(sql.toString(), args.toArray())) {
                out.add(optionRow(r, "item_code", "item_name", "dept_id", "dept_name", "sex_flag"));
            }
        } catch (Exception ignored) {
        }
        return R.ok(out);
    }

    @Operation(summary = "院区候选")
    @GetMapping("/hospital/options")
    public R<List<Map<String, Object>>> hospitalOptions() {
        List<Map<String, Object>> out = new ArrayList<>();
        try {
            for (Map<String, Object> r : jdbc.queryForList(
                    "SELECT id, campus_code, campus_name FROM org_campus WHERE status = 1 AND IFNULL(is_deleted,0) = 0 ORDER BY campus_code, id")) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", str(r.get("id")));
                m.put("code", str(r.get("campus_code")));
                m.put("name", str(r.get("campus_name")));
                out.add(m);
            }
        } catch (Exception ignored) {
        }
        return R.ok(out);
    }

    @Operation(summary = "体检类别候选")
    @GetMapping("/examinationCategory/options")
    public R<List<Map<String, Object>>> examinationCategoryOptions() {
        List<Map<String, Object>> out = new ArrayList<>();
        out.add(category(1, "健康体检"));
        out.add(category(2, "职业病体检"));
        out.add(category(3, "健康证体检"));
        return R.ok(out);
    }

    private Map<String, Object> optionRow(Map<String, Object> r, String codeCol, String nameCol,
                                          String deptIdCol, String deptNameCol, String sexCol) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", str(r.get("id")));
        m.put("code", str(r.get(codeCol)));
        m.put("name", str(r.get(nameCol)));
        m.put("deptId", str(r.get(deptIdCol)));
        m.put("deptName", str(r.get(deptNameCol)));
        // 主数据性别标记：0/空 不限、1 男、2 女 -> 检查单口径 3不限/1男/2女
        String sex = str(r.get(sexCol));
        int sexLimit = "1".equals(sex) ? 1 : ("2".equals(sex) ? 2 : 3);
        m.put("sexLimit", sexLimit);
        m.put("sexLimitName", sexLimit == 1 ? "男" : (sexLimit == 2 ? "女" : "不限"));
        m.put("sortNo", intVal(r.get("sort_no"), 9999));
        m.put("statusFlag", intVal(r.get("status_flag"), 1));
        m.put("activeFlag", 1);
        return m;
    }

    private Map<String, Object> category(int code, String name) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("code", code);
        m.put("name", name);
        return m;
    }

    private static String str(Object v) {
        return v == null ? "" : String.valueOf(v);
    }

    private static int intVal(Object v, int defaultValue) {
        if (v == null) {
            return defaultValue;
        }
        if (v instanceof Number n) {
            return n.intValue();
        }
        try {
            return Integer.parseInt(String.valueOf(v).trim());
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }
}
