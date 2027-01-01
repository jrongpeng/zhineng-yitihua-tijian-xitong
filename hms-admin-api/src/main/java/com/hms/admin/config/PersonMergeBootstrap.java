package com.hms.admin.config;

import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 单位名册人员并入 pe_person 后的建模补强。
 *
 * <p>合并口径：单位名单（原 pe_org_roster）与现场登记人员统一落在 pe_person 一张人员档案表。
 * pe_person 已有的身份 / 单位 / 合同 / 套餐 / 工种等字段直接复用；原名册特有但 pe_person 缺失的
 * 生命周期与职业病属性，在本表幂等补齐。data_source_flag 标记来源：org=单位名册，onsite=现场登记。</p>
 *
 * <p>全部按 information_schema 判断后执行，可重复启动；失败仅告警不阻断启动。</p>
 *
 * @author hms
 */
@Component
public class PersonMergeBootstrap {

    private static final Logger log = LoggerFactory.getLogger(PersonMergeBootstrap.class);

    private final JdbcTemplate jdbc;

    public PersonMergeBootstrap(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** pe_person 需补的名册 / 职业病字段：列名 / DDL */
    private static final String[][] PERSON_MERGE_COLUMNS = {
            {"batch_id", "BIGINT DEFAULT NULL COMMENT '导入批次ID(原 pe_org_roster_batch.batch_id)'"},
            {"roster_source_id", "BIGINT DEFAULT NULL COMMENT '原名单ID(原 pe_org_roster.roster_id)，迁移溯源'"},
            {"roster_status", "TINYINT DEFAULT NULL COMMENT '名册状态：0待登记/1已登记/2已体检/3已退检/9已作废'"},
            {"roster_status_name", "VARCHAR(16) DEFAULT NULL COMMENT '名册状态名称'"},
            {"contract_name", "VARCHAR(128) DEFAULT '' COMMENT '所属合同名称快照'"},
            {"exposure_years", "DECIMAL(5,1) DEFAULT NULL COMMENT '接害工龄（年）'"},
            {"exam_stage", "VARCHAR(16) DEFAULT NULL COMMENT '体检阶段：上岗前/在岗期间/离岗时/应急'"},
            {"hazard_factors", "VARCHAR(255) DEFAULT NULL COMMENT '职业病危害因素，多个逗号分隔'"},
            {"occ_combo_codes", "VARCHAR(1000) DEFAULT NULL COMMENT '自动匹配的组合项目编码，逗号分隔'"},
            {"occ_combo_names", "VARCHAR(1500) DEFAULT NULL COMMENT '自动匹配的组合项目名称，顿号分隔'"},
            {"unit_package_id", "VARCHAR(32) DEFAULT NULL COMMENT '分配的单位套餐ID(pe_org_combo.org_combo_id)'"},
            {"import_fail_reason", "VARCHAR(200) DEFAULT NULL COMMENT '导入失败原因'"}
    };

    @PostConstruct
    public void init() {
        try {
            int added = 0;
            for (String[] c : PERSON_MERGE_COLUMNS) {
                if (ensureColumn("pe_person", c[0], c[1])) added++;
            }
            if (added > 0) log.info("[PERSON-MERGE] pe_person 补名册/职业病字段列 {} 个", added);
        } catch (Exception e) {
            log.warn("[PERSON-MERGE] 自举失败: {}", e.getMessage());
        }
    }

    /** 补列：已存在跳过，返回是否新增。 */
    private boolean ensureColumn(String table, String column, String ddl) {
        try {
            Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.COLUMNS "
                    + "WHERE table_schema=DATABASE() AND table_name=? AND column_name=?", Integer.class, table, column);
            if (n == null || n > 0) return false;
            jdbc.execute("ALTER TABLE `" + table + "` ADD COLUMN `" + column + "` " + ddl);
            log.info("[PERSON-MERGE] {}.{} 已新增", table, column);
            return true;
        } catch (Exception e) {
            log.warn("[PERSON-MERGE] {}.{} 补列失败: {}", table, column, e.getMessage());
            return false;
        }
    }
}
