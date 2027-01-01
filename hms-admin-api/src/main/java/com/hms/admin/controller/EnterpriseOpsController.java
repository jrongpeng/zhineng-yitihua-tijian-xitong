package com.hms.admin.controller;

import com.hms.common.core.R;
import com.hms.security.context.LoginUser;
import com.hms.security.context.LoginUserContext;
import com.hms.service.enterprise.EnterpriseOpsService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 企业健康运营端（P2-2）。
 *
 * <p>接口前缀 {@code /admin/v2/enterprise-ops}，四块能力：</p>
 * <ul>
 *   <li>团体健康年报：{@code /annual} 实时算、{@code /annual/save} 落快照、{@code /annual/page} 台账；</li>
 *   <li>异常率趋势：{@code /trend} 按月；</li>
 *   <li>职业健康合规（GBZ 口径）：{@code /occ/compliance} 单位维度、{@code /occ/missing} 缺检/待复查名单；</li>
 *   <li>续约预警：{@code /renewal/*} 扫描分级、站内提醒、跟进状态。</li>
 * </ul>
 *
 * <p>启动时 {@link #bootstrap()} 幂等建 {@code ent_annual_report} / {@code ent_renewal_alert}，
 * seed 站内模板 {@code RENEWAL_ALERT} 并把 SITE 通道点亮；同结构脚本见 {@code sql/enterprise-ops.sql}。</p>
 *
 * @author hms
 */
@RestController
@RequestMapping("/admin/v2/enterprise-ops")
@Tag(name = "企业健康运营端", description = "团体健康年报 / 异常率趋势 / 职业健康合规（GBZ）/ 续约预警")
public class EnterpriseOpsController {

    private static final Logger log = LoggerFactory.getLogger(EnterpriseOpsController.class);

    private final JdbcTemplate jdbc;
    private final EnterpriseOpsService service;

    public EnterpriseOpsController(JdbcTemplate jdbc, EnterpriseOpsService service) {
        this.jdbc = jdbc;
        this.service = service;
    }

    /** 启动自愈：建表 + seed 模板 + 通道兜底，全部幂等。 */
    @PostConstruct
    public void bootstrap() {
        try {
            if (!tableExists("ent_annual_report")) {
                jdbc.update("CREATE TABLE ent_annual_report ("
                        + " id BIGINT NOT NULL COMMENT '主键（应用侧生成）',"
                        + " institution_id BIGINT NOT NULL DEFAULT 1,"
                        + " unit_id VARCHAR(64) NOT NULL COMMENT '单位标识（pe_person.unit_id）',"
                        + " unit_code VARCHAR(64) NULL, unit_name VARCHAR(200) NULL,"
                        + " report_year INT NOT NULL COMMENT '报告年度',"
                        + " contract_id VARCHAR(64) NULL, contract_no VARCHAR(64) NULL,"
                        + " person_total INT NOT NULL DEFAULT 0, examined_total INT NOT NULL DEFAULT 0,"
                        + " complete_rate DECIMAL(6,2) NOT NULL DEFAULT 0,"
                        + " abnormal_total INT NOT NULL DEFAULT 0, abnormal_rate DECIMAL(6,2) NOT NULL DEFAULT 0,"
                        + " high_risk_total INT NOT NULL DEFAULT 0,"
                        + " occ_total INT NOT NULL DEFAULT 0, occ_examined INT NOT NULL DEFAULT 0,"
                        + " occ_abnormal INT NOT NULL DEFAULT 0,"
                        + " data_json JSON NULL, status TINYINT NOT NULL DEFAULT 1,"
                        + " generated_at DATETIME NULL, generated_by BIGINT NOT NULL DEFAULT 0,"
                        + " created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,"
                        + " updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,"
                        + " PRIMARY KEY (id), UNIQUE KEY uk_year_unit (institution_id, unit_id, report_year),"
                        + " KEY idx_year (report_year)"
                        + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='团体健康年报快照（P2-2）'");
            }
        } catch (Exception e) {
            log.warn("ENT-DDL 建年报表失败: {}", e.getMessage());
        }
        try {
            if (!tableExists("ent_renewal_alert")) {
                jdbc.update("CREATE TABLE ent_renewal_alert ("
                        + " id BIGINT NOT NULL COMMENT '主键（应用侧生成）',"
                        + " institution_id BIGINT NOT NULL DEFAULT 1,"
                        + " contract_id VARCHAR(64) NOT NULL, contract_no VARCHAR(64) NULL, contract_name VARCHAR(200) NULL,"
                        + " company_id BIGINT NOT NULL DEFAULT 0, unit_id VARCHAR(64) NULL, unit_name VARCHAR(200) NULL,"
                        + " start_date DATE NULL, end_date DATE NULL,"
                        + " days_left INT NOT NULL DEFAULT 0 COMMENT '距到期天数（负数=已过期）',"
                        + " alert_level TINYINT NOT NULL DEFAULT 1 COMMENT '1正常 2关注 3紧急 4已到期',"
                        + " person_total INT NOT NULL DEFAULT 0, examined_total INT NOT NULL DEFAULT 0,"
                        + " complete_rate DECIMAL(6,2) NOT NULL DEFAULT 0,"
                        + " amount DECIMAL(12,2) NOT NULL DEFAULT 0, received_amount DECIMAL(12,2) NOT NULL DEFAULT 0,"
                        + " handle_status TINYINT NOT NULL DEFAULT 1 COMMENT '1待跟进 2已联系 3已续签 4已流失 5忽略',"
                        + " handle_by BIGINT NOT NULL DEFAULT 0, handle_time DATETIME NULL, remark VARCHAR(500) NULL,"
                        + " last_push_time DATETIME NULL,"
                        + " created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,"
                        + " updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,"
                        + " PRIMARY KEY (id), UNIQUE KEY uk_contract (institution_id, contract_id),"
                        + " KEY idx_level (alert_level, handle_status)"
                        + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='团体续约预警（P2-2）'");
            }
        } catch (Exception e) {
            log.warn("ENT-DDL 建续约表失败: {}", e.getMessage());
        }
        try {
            jdbc.update("INSERT INTO sys_message_template(template_code, channel, title, content, status, variables,"
                    + " sign_name, remark) SELECT 'RENEWAL_ALERT', 4, '团体合同续约提醒',"
                    + " '【智能体检】{unitName} 合同 {contractNo} 将于 {endDate} 到期（{daysLeft}），"
                    + "应检 {personTotal} 人、已检 {examinedTotal} 人，请及时跟进续约。', 1,"
                    + " '{unitName},{contractNo},{endDate},{daysLeft},{personTotal},{examinedTotal}', '',"
                    + " 'P2-2 企业健康运营端自动生成' FROM DUAL"
                    + " WHERE NOT EXISTS (SELECT 1 FROM sys_message_template WHERE template_code = 'RENEWAL_ALERT' AND channel = 4)");
            jdbc.update("UPDATE sys_message_template SET content = '【智能体检】{unitName} 合同 {contractNo} 将于 {endDate}"
                    + " 到期（{daysLeft}），应检 {personTotal} 人、已检 {examinedTotal} 人，请及时跟进续约。',"
                    + " variables = '{unitName},{contractNo},{endDate},{daysLeft},{personTotal},{examinedTotal}'"
                    + " WHERE template_code = 'RENEWAL_ALERT' AND channel = 4");
            jdbc.update("UPDATE sys_message_channel SET provider = 'LOCAL', ready = 1"
                    + " WHERE channel_code = 'SITE' AND (provider IS NULL OR provider = 'NONE' OR provider = '')");
        } catch (Exception e) {
            log.warn("ENT-SEED 失败（模板/通道）: {}", e.getMessage());
        }
        log.info("ENT-DDL 企业健康运营端初始化完成：年报快照表与续约预警表已就绪");
    }

    private boolean tableExists(String table) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.TABLES"
                + " WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ?", Integer.class, table);
        return n != null && n > 0;
    }

    /* ===================== 总览 ===================== */

    @GetMapping("/overview")
    @Operation(summary = "运营总览：团体数 / 应检实检 / 异常率 / 职业健康 / 合同到期")
    public R<Map<String, Object>> overview(@RequestParam(required = false) Integer year) {
        return R.ok(service.overview(year == null ? 0 : year));
    }

    @GetMapping("/units")
    @Operation(summary = "团体运营列表：单位 + 合同 + 参检率 + 异常率 + 到期剩余天数")
    public R<Map<String, Object>> units(@RequestParam(required = false) String keyword,
                                        @RequestParam(required = false) Integer year,
                                        @RequestParam(required = false) Integer pageNum,
                                        @RequestParam(required = false) Integer pageSize,
                                        @RequestParam(required = false) String sort) {
        return R.ok(service.units(keyword, year == null ? 0 : year,
                pageNum == null ? 1 : pageNum, pageSize == null ? 20 : pageSize,
                sort == null ? "examined" : sort));
    }

    /* ===================== 团体健康年报 ===================== */

    @GetMapping("/annual")
    @Operation(summary = "团体健康年报（实时计算，不落库）")
    public R<Map<String, Object>> annual(@RequestParam String unitId,
                                         @RequestParam(required = false) Integer year) {
        return R.ok(service.annual(unitId, year == null ? 0 : year));
    }

    @PostMapping("/annual/save")
    @Operation(summary = "生成并保存单位年度年报快照（同单位同年度覆盖）")
    public R<Map<String, Object>> annualSave(@RequestBody Map<String, Object> body) {
        try {
            String unitId = strOf(body.get("unitId"));
            if (unitId.isEmpty()) return R.fail("40000", "unitId 不能为空");
            return R.ok(service.annualSave(unitId, intOf(body.get("year"), 0), userId()));
        } catch (Exception e) {
            return R.fail("40000", message(e));
        }
    }

    @GetMapping("/annual/page")
    @Operation(summary = "年报台账：年度 / 单位关键词")
    public R<Map<String, Object>> annualPage(@RequestParam(required = false) Integer year,
                                             @RequestParam(required = false) String keyword,
                                             @RequestParam(required = false) Integer pageNum,
                                             @RequestParam(required = false) Integer pageSize) {
        return R.ok(service.annualPage(year == null ? 0 : year, keyword,
                pageNum == null ? 1 : pageNum, pageSize == null ? 20 : pageSize));
    }

    @GetMapping("/annual/{id}")
    @Operation(summary = "年报快照详情")
    public R<Map<String, Object>> annualDetail(@PathVariable Long id) {
        Map<String, Object> data = service.annualDetail(id);
        return data == null ? R.fail("40400", "年报不存在：" + id) : R.ok(data);
    }

    @DeleteMapping("/annual/{id}")
    @Operation(summary = "作废年报快照（status=9）")
    public R<Integer> annualDelete(@PathVariable Long id) {
        return R.ok(service.annualDelete(id));
    }

    /* ===================== 异常率趋势 ===================== */

    @GetMapping("/trend")
    @Operation(summary = "异常检出率月度趋势：参检 / 异常人数 / 异常率 / 高危人数")
    public R<Map<String, Object>> trend(@RequestParam(required = false) Integer year) {
        return R.ok(service.trend(year == null ? 0 : year));
    }

    /* ===================== 职业健康合规 ===================== */

    @GetMapping("/occ/compliance")
    @Operation(summary = "职业健康合规（GBZ 口径）：应检/实检/缺检/阶段覆盖/疑似职业病/复查到期")
    public R<Map<String, Object>> occCompliance(@RequestParam(required = false) Integer year,
                                                @RequestParam(required = false) String keyword,
                                                @RequestParam(required = false) Integer pageNum,
                                                @RequestParam(required = false) Integer pageSize) {
        return R.ok(service.occCompliance(year == null ? 0 : year, keyword,
                pageNum == null ? 1 : pageNum, pageSize == null ? 20 : pageSize));
    }

    @GetMapping("/occ/missing")
    @Operation(summary = "缺检 / 复查逾期 / 疑似职业病名单")
    public R<Map<String, Object>> occMissing(@RequestParam String unitId,
                                             @RequestParam(required = false) Integer year,
                                             @RequestParam(required = false) String scope,
                                             @RequestParam(required = false) Integer pageNum,
                                             @RequestParam(required = false) Integer pageSize) {
        return R.ok(service.occMissing(unitId, year == null ? 0 : year, scope,
                pageNum == null ? 1 : pageNum, pageSize == null ? 20 : pageSize));
    }

    /* ===================== 续约预警 ===================== */

    @GetMapping("/renewal/page")
    @Operation(summary = "续约预警分页：等级 / 跟进状态 / 关键词")
    public R<Map<String, Object>> renewalPage(@RequestParam(required = false) String keyword,
                                              @RequestParam(required = false) Integer level,
                                              @RequestParam(required = false) Integer handleStatus,
                                              @RequestParam(required = false) Integer pageNum,
                                              @RequestParam(required = false) Integer pageSize) {
        return R.ok(service.renewalPage(keyword, level == null ? 0 : level, handleStatus == null ? 0 : handleStatus,
                pageNum == null ? 1 : pageNum, pageSize == null ? 20 : pageSize));
    }

    @PostMapping("/renewal/scan")
    @Operation(summary = "刷新续约预警：按到期天数分级，紧急/已到期推站内提醒")
    public R<Map<String, Object>> renewalScan(@RequestBody(required = false) Map<String, Object> body) {
        try {
            int days = body == null ? 90 : intOf(body.get("days"), 90);
            return R.ok(service.renewalScan(days));
        } catch (Exception e) {
            return R.fail("40000", message(e));
        }
    }

    @PostMapping("/renewal/handle")
    @Operation(summary = "标记续约跟进状态（1待跟进 2已联系 3已续签 4已流失 5忽略）")
    public R<Map<String, Object>> renewalHandle(@RequestBody Map<String, Object> body) {
        Map<String, Object> data = service.renewalHandle(strOf(body.get("id")), intOf(body.get("handleStatus"), 1),
                strOf(body.get("remark")), userId());
        return data == null ? R.fail("40400", "预警记录不存在") : R.ok(data);
    }

    @PostMapping("/renewal/push")
    @Operation(summary = "对单条预警推站内提醒")
    public R<Map<String, Object>> renewalPush(@RequestBody Map<String, Object> body) {
        Map<String, Object> data = service.renewalPush(strOf(body.get("id")));
        return data == null ? R.fail("40400", "预警记录不存在") : R.ok(data);
    }

    /* ===================== 工具 ===================== */

    private String operator() {
        try {
            LoginUser user = LoginUserContext.get();
            return user == null ? "system" : user.getUsername();
        } catch (Exception e) {
            return "system";
        }
    }

    private long userId() {
        try {
            LoginUser user = LoginUserContext.get();
            return user == null ? 0L : user.getUserId();
        } catch (Exception e) {
            return 0L;
        }
    }

    private int intOf(Object v, int def) {
        if (v == null) return def;
        if (v instanceof Number) return ((Number) v).intValue();
        try {
            return Integer.parseInt(String.valueOf(v).trim());
        } catch (Exception e) {
            return def;
        }
    }

    private long longOf(Object v) {
        if (v == null) return 0L;
        if (v instanceof Number) return ((Number) v).longValue();
        try {
            return Long.parseLong(String.valueOf(v).trim());
        } catch (Exception e) {
            return 0L;
        }
    }

    private String strOf(Object v) {
        return v == null ? "" : String.valueOf(v).trim();
    }

    private String message(Exception e) {
        String m = e.getMessage();
        return m == null || m.isBlank() ? e.getClass().getSimpleName() : m;
    }
}
