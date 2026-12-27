package com.hms.admin.service;

/**
 * 科室 / 组合项目排序口径（全局统一）。
 *
 * 排序优先级：
 * 1) 科室排序号 pe_exam_dept.sort_no 升序（未匹配到科室的排最后，按 9999 处理）
 * 2) 科室名称（GBK 序 ≈ 拼音）升序，用于排序号相同的科室
 * 3) 组合项目排序号 pe_combo.sort_no 升序
 * 4) 组合项目名称（GBK 序）升序
 *
 * 用法示例（组合项目查询）：
 *   " ORDER BY " + DeptOrder.deptSort("c.exec_dept_name") + ", " + DeptOrder.deptName("c.exec_dept_name")
 *     + ", " + DeptOrder.comboSort("c.sort_no") + ", " + DeptOrder.comboName("c.combo_name") + ", c.id"
 */
public final class DeptOrder {

    private DeptOrder() {
    }

    /** 科室排序号表达式：子查询取 pe_exam_dept.sort_no，取不到按 9999 排最后 */
    public static String deptSort(String deptExpr) {
        return "(SELECT IFNULL(dd.sort_no,9999) FROM pe_exam_dept dd WHERE dd.dept_name = IFNULL(" + deptExpr + ",''))";
    }

    /** 科室名称排序表达式（GBK 序） */
    public static String deptName(String deptExpr) {
        return "CONVERT(IFNULL(" + deptExpr + ",'') USING gbk)";
    }

    /** 组合项目排序号表达式 */
    public static String comboSort(String sortExpr) {
        return "IFNULL(" + sortExpr + ",9999)";
    }

    /** 组合项目名称排序表达式（GBK 序） */
    public static String comboName(String nameExpr) {
        return "CONVERT(IFNULL(" + nameExpr + ",'') USING gbk)";
    }

    /** 组合项目名称拼音简写排序表达式（GBK 序）；拼音简写为空时退回名称参与排序，避免空值全跑到最前 */
    public static String comboPinyin(String pinyinExpr, String nameExpr) {
        return "CONVERT(IFNULL(NULLIF(TRIM(" + pinyinExpr + "),'')," + nameExpr + ") USING gbk)";
    }

    /** 组合项目排序号（作为返回字段用，别名 deptSortNo / sortNo） */
    public static String deptSortSelect(String deptExpr) {
        return deptSort(deptExpr) + " AS deptSortNo";
    }
}
