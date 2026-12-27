package com.hms.admin.config;

import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 人员信息表（pe_person）业务字段补齐。
 *
 * <p>按「合同配置」查询条件清单，补齐体检业务真正需要、但表里缺的字段：
 * 预约时间、报告状态、外部工号、学校/年级/班级/专业/生源/学籍证号、工种、
 * 单位套餐、其他单位套餐、导入顺序号、危害因素、导入人员、企退状态、是否合单、
 * 备注2/3、定额金额。</p>
 *
 * <p>全部按 information_schema 判断后补充，可重复启动；失败仅告警不阻断启动。</p>
 *
 * @author hms
 */
@Component
public class PersonProfileBootstrap {

    private static final Logger log = LoggerFactory.getLogger(PersonProfileBootstrap.class);

    private static final String TABLE = "pe_person";

    /** 列名 -> 列定义（含注释）。 */
    private static final String[][] COLUMNS = {
            {"appoint_time", "datetime DEFAULT NULL COMMENT '预约时间'"},
            {"report_status", "varchar(8) DEFAULT NULL COMMENT '报告状态码'"},
            {"report_status_name", "varchar(32) DEFAULT NULL COMMENT '报告状态名称'"},
            {"out_emp_no", "varchar(32) DEFAULT NULL COMMENT '外部工号'"},
            {"school_name", "varchar(100) DEFAULT NULL COMMENT '学校名称'"},
            {"grade_name", "varchar(32) DEFAULT NULL COMMENT '年级'"},
            {"class_name", "varchar(64) DEFAULT NULL COMMENT '班级名称'"},
            {"major", "varchar(64) DEFAULT NULL COMMENT '专业'"},
            {"student_source", "varchar(64) DEFAULT NULL COMMENT '生源'"},
            {"student_no", "varchar(32) DEFAULT NULL COMMENT '学籍证号'"},
            {"work_type", "varchar(64) DEFAULT NULL COMMENT '工种'"},
            {"unit_package_code", "varchar(32) DEFAULT NULL COMMENT '单位套餐编号'"},
            {"unit_package_name", "varchar(100) DEFAULT NULL COMMENT '单位套餐名称'"},
            {"other_package_name", "varchar(100) DEFAULT NULL COMMENT '其他单位套餐'"},
            {"import_seq", "int DEFAULT NULL COMMENT '导入顺序号'"},
            {"hazard_factor", "varchar(64) DEFAULT NULL COMMENT '危害因素'"},
            {"import_operator", "varchar(64) DEFAULT NULL COMMENT '导入人员'"},
            {"retire_status", "varchar(8) DEFAULT NULL COMMENT '企退状态码'"},
            {"retire_status_name", "varchar(32) DEFAULT NULL COMMENT '企退状态名称'"},
            {"merge_bill_flag", "varchar(1) DEFAULT NULL COMMENT '是否合单：1是 0否'"},
            {"remark2", "varchar(500) DEFAULT NULL COMMENT '备注2'"},
            {"remark3", "varchar(500) DEFAULT NULL COMMENT '备注3'"},
            {"quota_amount", "decimal(12,2) DEFAULT NULL COMMENT '定额金额'"}
    };

    private final JdbcTemplate jdbc;

    public PersonProfileBootstrap(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @PostConstruct
    public void init() {
        int added = 0;
        for (String[] c : COLUMNS) {
            try {
                if (ensureColumn(TABLE, c[0], c[1])) added++;
            } catch (Exception e) {
                log.warn("[PERSON-DDL] {}.{} 补充失败: {}", TABLE, c[0], e.getMessage());
            }
        }
        log.info("[PERSON-DDL] 人员信息表业务字段就绪，本次新增 {} 列", added);
    }

    private boolean ensureColumn(String table, String column, String ddl) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.COLUMNS "
                + "WHERE table_schema=DATABASE() AND table_name=? AND column_name=?", Integer.class, table, column);
        if (n != null && n > 0) return false;
        jdbc.execute("ALTER TABLE `" + table + "` ADD COLUMN `" + column + "` " + ddl);
        log.info("[PERSON-DDL] {}.{} 已新增", table, column);
        return true;
    }
}
