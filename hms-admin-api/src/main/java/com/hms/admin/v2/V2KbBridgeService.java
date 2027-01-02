package com.hms.admin.v2;

import com.hms.common.util.SnowflakeIdWorker;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 知识库维护二级三页（体检项目 / 组合项目 / 套餐维护）与正式主数据表的桥接。
 *
 * <p>背景：这三个页面的接口原先只读 {@link V2DataStore} 里的 6/3/4 条演示数据，
 * 而系统真正在用的是 pe_exam_item(1500+)、pe_combo(549)、pe_package(400)，
 * 于是出现「列表只有 4 条套餐、抽屉里却能选到 400 条」的两套数据。
 * 本类把三页改成直接读写正式表，不再双写内存。</p>
 *
 * @author hms
 */
@Component
public class V2KbBridgeService {

    private static final Logger LOG = LoggerFactory.getLogger(V2KbBridgeService.class);
    /** 单页最多返回行数（前端表格一次拉全量后前端分页）。 */
    private static final int MAX_ROWS = 3000;

    private final JdbcTemplate jdbc;
    private final SnowflakeIdWorker idWorker = new SnowflakeIdWorker();

    public V2KbBridgeService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // ==================== 体检项目 ====================

    /** 体检项目（pe_exam_item），按科室与排序号输出。 */
    public List<Map<String, Object>> listExamItems(int limit) {
        return jdbc.query("SELECT id,item_code,item_name,dept_name,price,sort_no,status_flag FROM pe_exam_item "
                        + "ORDER BY dept_name,sort_no,id LIMIT ?", new Object[]{cap(limit)},
                (rs, i) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", rs.getString("item_code"));
                    m.put("code", rs.getString("item_code"));
                    m.put("name", rs.getString("item_name"));
                    m.put("examType", "");
                    m.put("price", rs.getBigDecimal("price"));
                    m.put("shareScope", 2);
                    m.put("shareScopeName", "全院共享");
                    m.put("campusName", "");
                    m.put("children", "");
                    m.put("deptName", orEmpty(rs.getString("dept_name")));
                    m.put("guideSortNo", rs.getInt("sort_no"));
                    m.put("reportSortNo", rs.getInt("sort_no"));
                    m.put("status", rs.getInt("status_flag"));
                    return m;
                });
    }

    /** 保存体检项目：code 已存在则更新名称/科室/价格/排序，否则新增。 */
    public Map<String, Object> saveExamItem(Map<String, Object> b) {
        String code = str(b.get("code"), "");
        if (code.isBlank()) {
            code = str(b.get("id"), "");
        }
        if (code.isBlank()) {
            code = "IT" + idWorker.nextId();
        }
        String name = str(b.get("name"), "新建项目");
        String dept = str(b.get("deptName"), "");
        BigDecimal price = dec(b.get("price"));
        int sort = intv(b.get("guideSortNo"), intv(b.get("sortNo"), 0));
        try {
            jdbc.update("INSERT INTO pe_exam_item(id,item_code,item_name,dept_name,price,sort_no,status_flag,"
                            + "creator,create_time) VALUES(?,?,?,?,?,?,1,?,NOW()) "
                            + "ON DUPLICATE KEY UPDATE item_name=VALUES(item_name),dept_name=VALUES(dept_name),"
                            + "price=VALUES(price),sort_no=VALUES(sort_no),status_flag=1,modify_time=NOW()",
                    idWorker.nextId(), code, name, dept, price, sort,
                    str(b.get("userName"), "admin"));
        } catch (Exception e) {
            LOG.error("[KB-BRIDGE] 体检项目保存失败 {}：{}", code, e.getMessage(), e);
            throw new IllegalStateException("体检项目保存失败：" + e.getMessage(), e);
        }
        return row(code, name, dept, price, sort, sort);
    }

    // ==================== 组合项目 ====================

    /** 组合项目（pe_combo），包含项用 pe_combo_item 的项目名称拼接。 */
    public List<Map<String, Object>> listCombos(int limit) {
        return jdbc.query("SELECT c.combo_code,c.combo_name,c.exec_dept_name,c.combo_price,c.guide_sort_no,"
                        + "c.report_sort_no,c.status_flag,"
                        + "(SELECT GROUP_CONCAT(i.item_name ORDER BY ci.sort_no SEPARATOR '、') "
                        + "   FROM pe_combo_item ci JOIN pe_exam_item i ON i.item_code=ci.item_code "
                        + "  WHERE ci.combo_code=c.combo_code) AS children "
                        + "FROM pe_combo c ORDER BY c.exec_dept_name,c.combo_name LIMIT ?",
                new Object[]{cap(limit)},
                (rs, i) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    String code = rs.getString("combo_code");
                    m.put("id", code);
                    m.put("code", code);
                    m.put("name", rs.getString("combo_name"));
                    m.put("examType", "");
                    m.put("price", rs.getBigDecimal("combo_price"));
                    m.put("shareScope", 2);
                    m.put("shareScopeName", "全院共享");
                    m.put("campusName", "");
                    m.put("children", orEmpty(rs.getString("children")));
                    m.put("deptName", orEmpty(rs.getString("exec_dept_name")));
                    m.put("guideSortNo", rs.getInt("guide_sort_no"));
                    m.put("reportSortNo", rs.getInt("report_sort_no"));
                    m.put("status", rs.getInt("status_flag"));
                    return m;
                });
    }

    /** 保存组合项目：code 已存在则更新名称/科室/价格/双排序，否则新增。 */
    public Map<String, Object> saveCombo(Map<String, Object> b) {
        String code = str(b.get("code"), "");
        if (code.isBlank()) {
            code = str(b.get("id"), "");
        }
        if (code.isBlank()) {
            code = "CB" + idWorker.nextId();
        }
        String name = str(b.get("name"), "新建组合项目");
        String dept = str(b.get("deptName"), "");
        BigDecimal price = dec(b.get("price"));
        int guide = intv(b.get("guideSortNo"), 0);
        int report = intv(b.get("reportSortNo"), 0);
        try {
            jdbc.update("INSERT INTO pe_combo(id,combo_code,combo_name,exec_dept_name,combo_price,guide_sort_no,"
                            + "report_sort_no,status_flag,creator,create_time) VALUES(?,?,?,?,?,?,?,1,?,NOW()) "
                            + "ON DUPLICATE KEY UPDATE combo_name=VALUES(combo_name),exec_dept_name=VALUES(exec_dept_name),"
                            + "combo_price=VALUES(combo_price),guide_sort_no=VALUES(guide_sort_no),"
                            + "report_sort_no=VALUES(report_sort_no),status_flag=1,modify_time=NOW()",
                    idWorker.nextId(), code, name, dept, price, guide, report,
                    str(b.get("userName"), "admin"));
        } catch (Exception e) {
            LOG.error("[KB-BRIDGE] 组合项目保存失败 {}：{}", code, e.getMessage(), e);
            throw new IllegalStateException("组合项目保存失败：" + e.getMessage(), e);
        }
        Map<String, Object> m = row(code, name, dept, price, guide, report);
        m.put("children", "");
        return m;
    }

    // ==================== 套餐 ====================

    /** 套餐（pe_package），包含组合用 pe_package_combo 的组合名称拼接。 */
    public List<Map<String, Object>> listPackages(int limit) {
        return jdbc.query("SELECT p.package_code,p.package_name,p.examination_type,p.package_price,p.status_flag,"
                        + "(SELECT GROUP_CONCAT(c.combo_name ORDER BY pc.sort_no SEPARATOR '、') "
                        + "   FROM pe_package_combo pc JOIN pe_combo c ON c.combo_code=pc.combo_code "
                        + "  WHERE pc.package_code=p.package_code) AS children "
                        + "FROM pe_package p ORDER BY p.package_name LIMIT ?",
                new Object[]{cap(limit)},
                (rs, i) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    String code = rs.getString("package_code");
                    m.put("id", code);
                    m.put("code", code);
                    m.put("name", rs.getString("package_name"));
                    m.put("examType", examTypeCode(rs.getString("examination_type")));
                    m.put("price", rs.getBigDecimal("package_price"));
                    m.put("shareScope", 2);
                    m.put("shareScopeName", "全院共享");
                    m.put("campusName", "");
                    m.put("children", orEmpty(rs.getString("children")));
                    m.put("deptName", "");
                    m.put("guideSortNo", 0);
                    m.put("reportSortNo", 0);
                    m.put("status", rs.getInt("status_flag"));
                    return m;
                });
    }

    /** 保存套餐：code 已存在则更新名称/类型/价格，否则新增。 */
    public Map<String, Object> savePackage(Map<String, Object> b) {
        String code = str(b.get("code"), "");
        if (code.isBlank()) {
            code = str(b.get("id"), "");
        }
        if (code.isBlank()) {
            code = "PK" + idWorker.nextId();
        }
        String name = str(b.get("name"), "新建套餐");
        BigDecimal price = dec(b.get("price"));
        String examType = str(b.get("examType"), "HEALTH");
        try {
            jdbc.update("INSERT INTO pe_package(id,package_code,package_name,examination_type,examination_type_name,"
                            + "package_price,status_flag,creator,create_time) VALUES(?,?,?,?,?,?,1,?,NOW()) "
                            + "ON DUPLICATE KEY UPDATE package_name=VALUES(package_name),"
                            + "examination_type=VALUES(examination_type),examination_type_name=VALUES(examination_type_name),"
                            + "package_price=VALUES(package_price),status_flag=1,modify_time=NOW()",
                    idWorker.nextId(), code, name, examTypeSeq(examType), examType,
                    price, str(b.get("userName"), "admin"));
        } catch (Exception e) {
            LOG.error("[KB-BRIDGE] 套餐保存失败 {}：{}", code, e.getMessage(), e);
            throw new IllegalStateException("套餐保存失败：" + e.getMessage(), e);
        }
        Map<String, Object> m = row(code, name, "", price, 0, 0);
        m.put("examType", examType);
        m.put("children", "");
        return m;
    }

    // ==================== 工具 ====================

    private static Map<String, Object> row(String code, String name, String dept, BigDecimal price,
                                           int guide, int report) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", code);
        m.put("code", code);
        m.put("name", name);
        m.put("examType", "");
        m.put("price", price == null ? BigDecimal.ZERO : price);
        m.put("shareScope", 2);
        m.put("shareScopeName", "全院共享");
        m.put("campusName", "");
        m.put("deptName", dept);
        m.put("guideSortNo", guide);
        m.put("reportSortNo", report);
        m.put("status", 1);
        return m;
    }

    /** 体检类型编码（HEALTH/OCCUP/CERT/STUDENT）转字典序号（1/2/3/4）。 */
    private static String examTypeSeq(String examType) {
        if (examType == null) {
            return "1";
        }
        switch (examType) {
            case "OCCUP": return "2";
            case "CERT": return "3";
            case "STUDENT": return "4";
            default: return "1";
        }
    }

    /** 字典序号转体检类型编码，便于前端按体检类型列展示。 */
    private static String examTypeCode(String seq) {
        if (seq == null) {
            return "";
        }
        switch (seq.trim()) {
            case "2": return "OCCUP";
            case "3": return "CERT";
            case "4": return "STUDENT";
            case "1": return "HEALTH";
            default: return "";
        }
    }

    private static int cap(int limit) {
        return Math.min(Math.max(limit, 1), MAX_ROWS);
    }

    private static String orEmpty(String s) {
        return s == null ? "" : s;
    }

    private static String str(Object o, String d) {
        return o == null ? d : String.valueOf(o);
    }

    private static int intv(Object o, int d) {
        if (o == null) {
            return d;
        }
        try {
            return (int) Double.parseDouble(String.valueOf(o));
        } catch (Exception e) {
            return d;
        }
    }

    private static BigDecimal dec(Object o) {
        if (o == null) {
            return BigDecimal.ZERO;
        }
        try {
            return new BigDecimal(String.valueOf(o));
        } catch (Exception e) {
            return BigDecimal.ZERO;
        }
    }
}
