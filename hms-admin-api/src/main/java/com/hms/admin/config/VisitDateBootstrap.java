package com.hms.admin.config;

import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 体检列表日期列自举：给 pe_person 补 chief_date（总检日期）/ audit_date（审核日期）。
 *
 * <p>体检列表要展示「登记 / 体检 / 总检 / 审核 / 报告打印」五个日期，
 * 其中登记日期取 pe_person.register_date（空则回退订单登记时间）、体检日期取 pe_person.exam_date、
 * 报告打印日期取 pe_print_task(print_type=5) 的打印时间（空则回退 exam_report.publish_time），
 * 总检日期与审核日期此前无字段，这里补列并在启动时按状态回填一次历史数据。</p>
 *
 * <p>补列按 information_schema 判断、回填只补空值，全部幂等；失败仅告警不阻断启动。
 * 也可手工执行 sql/visit-date-upgrade.sql。</p>
 */
@Component
public class VisitDateBootstrap {

    private static final Logger log = LoggerFactory.getLogger(VisitDateBootstrap.class);

    private final JdbcTemplate jdbc;

    public VisitDateBootstrap(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @PostConstruct
    public void init() {
        addColumnIfMissing("pe_person", "chief_date", "date DEFAULT NULL COMMENT '总检日期'");
        addColumnIfMissing("pe_person", "audit_date", "date DEFAULT NULL COMMENT '审核日期'");
        backfillHistory();
    }

    /** 补列：按 information_schema 判断，已存在则跳过。 */
    private void addColumnIfMissing(String table, String column, String definition) {
        try {
            Integer cnt = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() "
                            + "AND TABLE_NAME = ? AND COLUMN_NAME = ?", Integer.class, table, column);
            if (cnt != null && cnt > 0) {
                return;
            }
            jdbc.execute("ALTER TABLE `" + table + "` ADD COLUMN `" + column + "` " + definition);
            log.info("[VISIT-DATE-DDL] {} 增加列 {}", table, column);
        } catch (Exception e) {
            log.warn("[VISIT-DATE-DDL] {}.{} 补列失败: {}", table, column, e.getMessage());
        }
    }

    /** 历史数据回填：已总检结束/审核结束但日期为空的，按最后修改时间落一次日期。 */
    private void backfillHistory() {
        try {
            int chief = jdbc.update("UPDATE pe_person SET chief_date = DATE(modify_time) "
                    + "WHERE chief_date IS NULL AND person_status IN ('60','70','80','90','100','110')");
            int audit = jdbc.update("UPDATE pe_person SET audit_date = DATE(modify_time) "
                    + "WHERE audit_date IS NULL AND person_status IN ('80','90','100','110')");
            if (chief > 0 || audit > 0) {
                log.info("[VISIT-DATE-FILL] 回填总检日期 {} 人、审核日期 {} 人", chief, audit);
            }
        } catch (Exception e) {
            log.warn("[VISIT-DATE-FILL] 历史日期回填失败: {}", e.getMessage());
        }
    }
}
