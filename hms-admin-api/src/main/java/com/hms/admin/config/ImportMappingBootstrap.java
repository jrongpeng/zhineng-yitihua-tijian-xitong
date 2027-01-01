package com.hms.admin.config;

import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * 导入字段映射建模：建 sys_import_mapping 表并补齐默认映射。
 *
 * <p>用于「单位登记1 → 导入人员名单 → 字段映射」：映射关系存库，前端可增删改，
 * 解析文件时按映射里的名单列别名取值。当前业务编码 biz_code=unit_roster（单位名单）。</p>
 *
 * <p>全部幂等：建表用 CREATE TABLE IF NOT EXISTS，种子只在某业务一行都没有时写入。</p>
 *
 * @author hms
 */
@Component
public class ImportMappingBootstrap {

    private static final Logger log = LoggerFactory.getLogger(ImportMappingBootstrap.class);

    /** 单位名单导入的默认映射：系统字段 / 中文名 / 名单文件列别名 / 是否必填 / 是否自动算 / 规则说明 / 排序 */
    private static final String[][] UNIT_ROSTER_DEFAULTS = {
            {"personName", "姓名", "姓名,人员姓名,名字", "1", "0", "必填，2-20 字", "1"},
            {"idCard", "身份证号", "身份证号,身份证,证件号码,证件号", "0", "0", "18 位 + 校验位 + 出生日期，错误不导入", "2"},
            {"department", "部门", "部门,所属部门,科室", "0", "0", "可空，空值归入未分组", "3"},
            {"phone", "手机号", "手机号,联系电话,电话,手机", "0", "0", "可空，填了须 11 位", "4"},
            {"comboName", "体检套餐", "体检套餐,套餐", "0", "0", "缺省按单位默认套餐", "5"},
            {"sexAge", "性别 / 年龄", "", "0", "1", "由身份证号自动推（第 17 位奇偶 / 出生日期）", "6"},
            // 职业病体检合同的名单必填：职业病体检时缺任一项都不导入
            {"workType", "工种", "工种,岗位,作业岗位", "0", "0", "职业病体检必填，如 打磨工", "70"},
            {"hazardFactors", "职业病危害因素", "职业病危害因素,危害因素,接触危害因素", "0", "0", "职业病体检必填，多个用逗号/顿号分隔", "80"},
            {"exposureYears", "接害工龄(年)", "接害工龄(年),接害工龄（年）,接害工龄,接触工龄,工龄", "0", "0", "职业病体检必填，数字，可带 1 位小数", "90"},
            {"examStage", "体检阶段", "体检阶段,体检类型", "0", "0", "职业病体检必填：上岗前/在岗期间/离岗时/应急", "100"}
    };

    /** 名单表要补的职业病字段：列名 / DDL */
    private static final String[][] ROSTER_OCC_COLUMNS = {
            {"work_type", "VARCHAR(64) DEFAULT NULL COMMENT '工种'"},
            {"hazard_factors", "VARCHAR(255) DEFAULT NULL COMMENT '职业病危害因素，多个逗号分隔'"},
            {"exposure_years", "DECIMAL(5,1) DEFAULT NULL COMMENT '接害工龄（年）'"},
            {"exam_stage", "VARCHAR(16) DEFAULT NULL COMMENT '体检阶段：上岗前/在岗期间/离岗时/应急'"},
            // 名单导入时按「体检阶段 + 危害因素」自动匹配出来的组合项目快照
            {"occ_combo_codes", "VARCHAR(1000) DEFAULT NULL COMMENT '自动匹配的组合项目编码，逗号分隔'"},
            {"occ_combo_names", "VARCHAR(1500) DEFAULT NULL COMMENT '自动匹配的组合项目名称，顿号分隔'"}
    };

    private final JdbcTemplate jdbc;

    public ImportMappingBootstrap(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @PostConstruct
    public void init() {
        try {
            jdbc.execute("CREATE TABLE IF NOT EXISTS sys_import_mapping ("
                    + " id bigint NOT NULL AUTO_INCREMENT COMMENT '主键',"
                    + " biz_code varchar(32) NOT NULL COMMENT '业务编码：unit_roster=单位名单导入',"
                    + " target_field varchar(64) NOT NULL COMMENT '系统字段键',"
                    + " target_label varchar(64) NOT NULL COMMENT '系统字段中文名',"
                    + " source_header varchar(255) DEFAULT NULL COMMENT '名单文件列名，多个别名用逗号分隔',"
                    + " required_flag tinyint NOT NULL DEFAULT 0 COMMENT '1=必填',"
                    + " auto_flag tinyint NOT NULL DEFAULT 0 COMMENT '1=由身份证等自动推导，不取文件列',"
                    + " rule_text varchar(255) DEFAULT NULL COMMENT '校验/取值说明',"
                    + " sort_no int NOT NULL DEFAULT 0 COMMENT '排序',"
                    + " create_time datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,"
                    + " update_time datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,"
                    + " PRIMARY KEY (id),"
                    + " UNIQUE KEY uk_biz_field (biz_code, target_field)"
                    + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='导入字段映射配置'");

            // 名单表补职业病相关列（工种 / 危害因素 / 接害工龄 / 体检阶段）
            int colAdded = 0;
            for (String[] c : ROSTER_OCC_COLUMNS) {
                if (addColumnIfMissing("pe_org_roster", c[0], c[1])) colAdded++;
            }
            if (colAdded > 0) log.info("[IMPORT-MAP] pe_org_roster 补职业病字段列 {} 个", colAdded);

            // 默认映射按字段逐条补齐（已存在的字段不覆盖，用户改过的列名保留）
            int seed = 0;
            for (String[] d : UNIT_ROSTER_DEFAULTS) {
                seed += jdbc.update("INSERT IGNORE INTO sys_import_mapping"
                                + "(biz_code,target_field,target_label,source_header,required_flag,auto_flag,rule_text,sort_no)"
                                + " VALUES('unit_roster',?,?,?,?,?,?,?)",
                        d[0], d[1], d[2], Integer.parseInt(d[3]), Integer.parseInt(d[4]), d[5], Integer.parseInt(d[6]));
            }
            if (seed > 0) log.info("[IMPORT-MAP] 单位名单导入默认字段映射补入 {} 行", seed);
            List<Map<String, Object>> cnt = jdbc.queryForList("SELECT biz_code, COUNT(*) c FROM sys_import_mapping GROUP BY biz_code");
            log.info("[IMPORT-MAP] sys_import_mapping 就绪 {}", cnt);
        } catch (Exception e) {
            log.warn("[IMPORT-MAP] 自举失败（可手工执行 sql/import-mapping.sql）: {}", e.getMessage());
        }
    }

    /** 补列：按 information_schema 判断，列已存在直接跳过。 */
    private boolean addColumnIfMissing(String table, String column, String definition) {
        try {
            Integer tbl = jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.TABLES "
                    + "WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ?", Integer.class, table);
            if (tbl == null || tbl == 0) return false;
            Integer cnt = jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.COLUMNS "
                    + "WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ? AND COLUMN_NAME = ?",
                    Integer.class, table, column);
            if (cnt != null && cnt > 0) return false;
            jdbc.execute("ALTER TABLE `" + table + "` ADD COLUMN `" + column + "` " + definition);
            return true;
        } catch (Exception e) {
            log.warn("[IMPORT-MAP] {}.{} 补列失败: {}", table, column, e.getMessage());
            return false;
        }
    }
}
