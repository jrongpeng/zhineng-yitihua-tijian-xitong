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
            {"sexAge", "性别 / 年龄", "", "0", "1", "由身份证号自动推（第 17 位奇偶 / 出生日期）", "6"}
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

            Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM sys_import_mapping WHERE biz_code=?",
                    Integer.class, "unit_roster");
            if (n == null || n == 0) {
                for (String[] d : UNIT_ROSTER_DEFAULTS) {
                    jdbc.update("INSERT INTO sys_import_mapping"
                                    + "(biz_code,target_field,target_label,source_header,required_flag,auto_flag,rule_text,sort_no)"
                                    + " VALUES('unit_roster',?,?,?,?,?,?,?)",
                            d[0], d[1], d[2], Integer.parseInt(d[3]), Integer.parseInt(d[4]), d[5], Integer.parseInt(d[6]));
                }
                log.info("[IMPORT-MAP] 单位名单导入默认字段映射已写入 {} 行", UNIT_ROSTER_DEFAULTS.length);
            }
            List<Map<String, Object>> cnt = jdbc.queryForList("SELECT biz_code, COUNT(*) c FROM sys_import_mapping GROUP BY biz_code");
            log.info("[IMPORT-MAP] sys_import_mapping 就绪 {}", cnt);
        } catch (Exception e) {
            log.warn("[IMPORT-MAP] 自举失败（可手工执行 sql/import-mapping.sql）: {}", e.getMessage());
        }
    }
}
