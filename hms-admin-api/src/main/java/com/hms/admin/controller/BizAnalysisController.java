package com.hms.admin.controller;

import com.hms.admin.service.biz.BizAnalysisService;
import com.hms.common.core.R;
import com.hms.security.annotation.RequiresPerm;
import com.hms.security.context.LoginUser;
import com.hms.security.context.LoginUserContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 经营分析（P2-6）：套餐毛利 / 客户续约率 / 渠道 ROI / 检查项目盈亏。
 *
 * <p>接口前缀 {@code /admin/v2/biz/analysis}：</p>
 * <ul>
 *   <li>{@code GET /overview?year=} 看板（收入·估算毛利·毛利率·套餐·合同·续约率·渠道）；</li>
 *   <li>{@code GET /packages?year=&keyword=&limit=} 套餐毛利；</li>
 *   <li>{@code GET /renewals?year=} 合同续约率与单位延续率；</li>
 *   <li>{@code GET /channels?year=} 渠道 ROI；</li>
 *   <li>{@code GET /items?year=&keyword=&sort=&limit=} 检查项目盈亏；</li>
 *   <li>{@code GET /cost-rate} / {@code POST /cost-rate} / {@code POST /cost-rate/reset} 成本率维护。</li>
 * </ul>
 *
 * <p>启动时 {@link #bootstrap()} 幂等建 {@code biz_cost_rate} 并写入默认成本率，
 * 同结构脚本见 {@code sql/biz-analysis.sql}。</p>
 *
 * @author hms
 */
@RestController
@RequestMapping("/admin/v2/biz/analysis")
@Tag(name = "经营分析", description = "套餐毛利 / 续约率 / 渠道 ROI / 项目盈亏")
public class BizAnalysisController {

    private static final Logger log = LoggerFactory.getLogger(BizAnalysisController.class);

    private final JdbcTemplate jdbc;
    private final BizAnalysisService service;

    public BizAnalysisController(JdbcTemplate jdbc, BizAnalysisService service) {
        this.jdbc = jdbc;
        this.service = service;
    }

    @PostConstruct
    public void bootstrap() {
        try {
            if (!tableExists("biz_cost_rate")) {
                jdbc.update("CREATE TABLE biz_cost_rate ("
                        + " rate_id BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',"
                        + " rate_type VARCHAR(16) NOT NULL COMMENT 'DEPT 科室 / CHANNEL 渠道 / DEFAULT 兜底',"
                        + " rate_key VARCHAR(64) NOT NULL COMMENT '科室名 / 渠道编码 / *',"
                        + " rate_value DECIMAL(6,4) NOT NULL DEFAULT 0 COMMENT '成本率 0~1',"
                        + " source_flag TINYINT NOT NULL DEFAULT 9 COMMENT '1 手工维护 9 默认值',"
                        + " remark VARCHAR(200) NULL,"
                        + " updated_by VARCHAR(64) NULL,"
                        + " updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,"
                        + " PRIMARY KEY (rate_id),"
                        + " UNIQUE KEY uk_cost_rate (rate_type, rate_key)"
                        + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='经营分析成本率'");
            }
            service.seedDefaultRates();
            log.info("[BIZ-ANALYSIS] 就绪 biz_cost_rate={}", tableExists("biz_cost_rate"));
        } catch (Exception e) {
            log.warn("[BIZ-ANALYSIS] 建表/写默认值失败: {}", e.getMessage());
        }
    }

    private boolean tableExists(String name) {
        Integer n = jdbc.queryForObject(
                "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE() AND table_name = ?",
                Integer.class, name);
        return n != null && n > 0;
    }

    @Operation(summary = "看板")
    @GetMapping("/overview")
    @RequiresPerm("exam:register:list")
    public R<Map<String, Object>> overview(@RequestParam(required = false) String year) {
        return R.ok(service.overview(year));
    }

    @Operation(summary = "套餐毛利")
    @GetMapping("/packages")
    @RequiresPerm("exam:register:list")
    public R<Map<String, Object>> packages(@RequestParam(required = false) String year,
                                           @RequestParam(required = false) String keyword,
                                           @RequestParam(required = false) Integer limit) {
        return R.ok(service.packages(year, keyword, limit));
    }

    @Operation(summary = "客户续约率")
    @GetMapping("/renewals")
    @RequiresPerm("exam:register:list")
    public R<Map<String, Object>> renewals(@RequestParam(required = false) String year) {
        return R.ok(service.renewals(year));
    }

    @Operation(summary = "渠道 ROI")
    @GetMapping("/channels")
    @RequiresPerm("exam:register:list")
    public R<Map<String, Object>> channels(@RequestParam(required = false) String year) {
        return R.ok(service.channels(year));
    }

    @Operation(summary = "检查项目盈亏")
    @GetMapping("/items")
    @RequiresPerm("exam:register:list")
    public R<Map<String, Object>> items(@RequestParam(required = false) String year,
                                        @RequestParam(required = false) String keyword,
                                        @RequestParam(required = false) String sort,
                                        @RequestParam(required = false) Integer limit) {
        return R.ok(service.items(year, keyword, sort, limit));
    }

    @Operation(summary = "成本率列表")
    @GetMapping("/cost-rate")
    @RequiresPerm("exam:register:list")
    public R<Map<String, Object>> costRates() {
        return R.ok(service.costRates());
    }

    @Operation(summary = "保存成本率")
    @PostMapping("/cost-rate")
    @RequiresPerm("exam:register:list")
    public R<Map<String, Object>> saveCostRate(@RequestBody Map<String, Object> body) {
        LoginUser user = LoginUserContext.get();
        Map<String, Object> req = new LinkedHashMap<>(body);
        if (user != null) {
            req.put("operator", user.getUsername());
        }
        try {
            return R.ok(service.saveCostRate(req));
        } catch (IllegalArgumentException e) {
            return R.fail("BIZ_RATE_PARAM", e.getMessage());
        }
    }

    @Operation(summary = "成本率恢复默认")
    @PostMapping("/cost-rate/reset")
    @RequiresPerm("exam:register:list")
    public R<Map<String, Object>> resetCostRate(@RequestBody Map<String, Object> body) {
        try {
            return R.ok(service.resetCostRate(body));
        } catch (IllegalArgumentException e) {
            return R.fail("BIZ_RATE_PARAM", e.getMessage());
        }
    }
}
