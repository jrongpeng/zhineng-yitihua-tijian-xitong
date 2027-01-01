package com.hms.admin.config;

import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.text.SimpleDateFormat;
import java.util.Date;

/**
 * 单位 / 合同 / 单位套餐 建模补强：启动时幂等补齐编号流水表与合同关联字段。
 *
 * <ul>
 *   <li>sys_no_seq：编号流水（DW 单位 / HTyy 合同 / DT 单位套餐）</li>
 *   <li>pe_org_combo.contract_id / contract_no：单位套餐挂合同</li>
 *   <li>pe_org_roster.contract_no：名单挂合同编号快照</li>
 * </ul>
 *
 * 全部按 information_schema 判断后执行，可重复启动；失败仅告警不阻断启动。
 *
 * @author hms
 */
@Component
public class UnitContractBootstrap {

    private static final Logger log = LoggerFactory.getLogger(UnitContractBootstrap.class);

    private final JdbcTemplate jdbc;

    public UnitContractBootstrap(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @PostConstruct
    public void init() {
        try {
            jdbc.execute("CREATE TABLE IF NOT EXISTS sys_no_seq ("
                    + " rule_key varchar(32) NOT NULL COMMENT '规则键：DW=单位，HT+年份后两位=合同，DT=单位套餐',"
                    + " seq bigint NOT NULL DEFAULT 0 COMMENT '当前流水值',"
                    + " update_time datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,"
                    + " PRIMARY KEY (rule_key)"
                    + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='业务编号流水（单位/合同/单位套餐）'");

            ensureColumn("pe_org_combo", "contract_id", "BIGINT DEFAULT NULL COMMENT '所属合同ID(grp_contract.id)'");
            ensureColumn("pe_org_combo", "contract_no", "VARCHAR(32) DEFAULT NULL COMMENT '所属合同编号'");
            ensureColumn("pe_org_roster_batch", "contract_no", "VARCHAR(32) DEFAULT NULL COMMENT '所属合同编号'");
            ensureColumn("pe_person", "contract_id", "BIGINT DEFAULT NULL COMMENT '所属合同ID'");
            ensureColumn("pe_person", "contract_code", "VARCHAR(32) DEFAULT NULL COMMENT '所属合同编号'");
            ensureIndex("pe_org_combo", "idx_org_combo_contract", "contract_id");

            seed("DW", "SELECT IFNULL(MAX(CAST(SUBSTRING(organization_code, 3) AS UNSIGNED)), 0) "
                    + "FROM organization_archives WHERE organization_code REGEXP '^DW[0-9]{6}$'");
            seed("DT", "SELECT IFNULL(MAX(CAST(SUBSTRING(unit_package_code, 3) AS UNSIGNED)), 0) "
                    + "FROM pe_org_combo WHERE unit_package_code REGEXP '^DT[0-9]{6}$'");
            String yy = new SimpleDateFormat("yy").format(new Date());
            seed("HT" + yy, "SELECT IFNULL(MAX(CAST(SUBSTRING(contract_no, 5) AS UNSIGNED)), 0) "
                    + "FROM grp_contract WHERE contract_no REGEXP '^HT" + yy + "[0-9]{4}$'");

            log.info("[UNIT-DDL] 单位/合同/单位套餐 编号流水与合同关联就绪");
        } catch (Exception e) {
            log.warn("[UNIT-DDL] 自举失败（可手工执行 sql/unit-contract-model-upgrade.sql）: {}", e.getMessage());
        }
    }

    private void ensureColumn(String table, String column, String ddl) {
        Integer tbl = jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.TABLES "
                + "WHERE table_schema=DATABASE() AND table_name=?", Integer.class, table);
        if (tbl == null || tbl == 0) return;
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.COLUMNS "
                + "WHERE table_schema=DATABASE() AND table_name=? AND column_name=?", Integer.class, table, column);
        if (n == null || n == 0) {
            jdbc.execute("ALTER TABLE `" + table + "` ADD COLUMN `" + column + "` " + ddl);
            log.info("[UNIT-DDL] {}.{} 已新增", table, column);
        }
    }

    private void ensureIndex(String table, String index, String column) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.STATISTICS "
                + "WHERE table_schema=DATABASE() AND table_name=? AND index_name=?", Integer.class, table, index);
        if (n == null || n == 0) {
            jdbc.execute("ALTER TABLE `" + table + "` ADD INDEX `" + index + "` (`" + column + "`)");
            log.info("[UNIT-DDL] {}.{} 索引已新增", table, index);
        }
    }

    private void seed(String ruleKey, String maxSql) {
        Long max = jdbc.queryForObject(maxSql, Long.class);
        long v = max == null ? 0 : max;
        jdbc.update("INSERT INTO sys_no_seq(rule_key, seq) VALUES(?, ?) "
                + "ON DUPLICATE KEY UPDATE seq = GREATEST(sys_no_seq.seq, ?)", ruleKey, v, v);
    }
}
