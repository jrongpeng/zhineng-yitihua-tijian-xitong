package com.hms.admin.controller;

import com.hms.admin.service.biz.CostModelService;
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
 * 经营分析成本模型（N9）。
 *
 * <p>接口前缀 {@code /admin/v2/biz/cost}：</p>
 * <ul>
 *   <li>{@code GET /summary} 覆盖率与成本项汇总；</li>
 *   <li>{@code GET /categories} / {@code POST /category} 成本项字典；</li>
 *   <li>{@code GET /items?keyword=&filter=done|todo} 项目单位成本清单；</li>
 *   <li>{@code POST /item} / {@code POST /item/delete} 项目成本维护（整组覆盖）；</li>
 *   <li>{@code GET /packages} 套餐成本（实算优先 + 估算回退，逐行标 costSource）；</li>
 *   <li>{@code GET /intents} / {@code POST /intent} 合同续签意向。</li>
 * </ul>
 *
 * <p>启动时幂等建表并写入成本项字典，同结构脚本见 {@code sql/v2-s5-cost.sql}。</p>
 *
 * @author hms
 */
@RestController
@RequestMapping("/admin/v2/biz/cost")
@Tag(name = "经营分析成本模型", description = "项目单位成本 / 套餐实算毛利 / 续签意向")
public class CostModelController {

    private static final Logger log = LoggerFactory.getLogger(CostModelController.class);

    private final JdbcTemplate jdbc;
    private final CostModelService service;

    public CostModelController(JdbcTemplate jdbc, CostModelService service) {
        this.jdbc = jdbc;
        this.service = service;
    }

    @PostConstruct
    public void bootstrap() {
        try {
            if (!tableExists("biz_cost_category")) {
                jdbc.update("CREATE TABLE biz_cost_category ("
                        + " id BIGINT NOT NULL AUTO_INCREMENT,"
                        + " cat_code VARCHAR(16) NOT NULL, cat_name VARCHAR(32) NOT NULL,"
                        + " sort_no INT NOT NULL DEFAULT 10, status_flag TINYINT NOT NULL DEFAULT 1,"
                        + " remark VARCHAR(200) NULL, updated_by VARCHAR(64) NULL,"
                        + " updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,"
                        + " PRIMARY KEY (id), UNIQUE KEY uk_cost_cat (cat_code)"
                        + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='成本项字典'");
            }
            if (!tableExists("biz_cost_item")) {
                jdbc.update("CREATE TABLE biz_cost_item ("
                        + " id BIGINT NOT NULL AUTO_INCREMENT,"
                        + " item_code VARCHAR(30) NOT NULL, item_name VARCHAR(100) NOT NULL,"
                        + " dept_name VARCHAR(50) NULL, cat_code VARCHAR(16) NOT NULL,"
                        + " unit_cost DECIMAL(10,2) NOT NULL DEFAULT 0, source_flag TINYINT NOT NULL DEFAULT 1,"
                        + " effective_date DATE NULL, remark VARCHAR(200) NULL,"
                        + " updated_by VARCHAR(64) NULL,"
                        + " updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,"
                        + " PRIMARY KEY (id), UNIQUE KEY uk_cost_item (item_code, cat_code),"
                        + " KEY idx_cost_item_code (item_code)"
                        + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='检查项目单位成本'");
            }
            if (!tableExists("biz_contract_intent")) {
                jdbc.update("CREATE TABLE biz_contract_intent ("
                        + " id BIGINT NOT NULL AUTO_INCREMENT,"
                        + " contract_no VARCHAR(32) NOT NULL, company_id BIGINT NULL, company_name VARCHAR(100) NULL,"
                        + " intent VARCHAR(16) NOT NULL DEFAULT 'PENDING',"
                        + " expect_amount DECIMAL(12,2) NULL, expect_people INT NULL, note VARCHAR(500) NULL,"
                        + " recorded_by VARCHAR(64) NULL,"
                        + " recorded_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,"
                        + " PRIMARY KEY (id), UNIQUE KEY uk_intent_contract (contract_no)"
                        + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='合同续签意向'");
            }
            Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM biz_cost_category", Integer.class);
            if (n == null || n == 0) {
                Object[][] defs = {
                        {"LABOR", "人力", 10}, {"MATERIAL", "耗材", 20}, {"DEPRECIATION", "设备折旧", 30},
                        {"RENT", "场地", 40}, {"OTHER", "其他", 90}
                };
                for (Object[] d : defs) {
                    jdbc.update("INSERT INTO biz_cost_category (cat_code, cat_name, sort_no, status_flag, remark)"
                            + " VALUES (?,?,?,1,?) ON DUPLICATE KEY UPDATE cat_name = VALUES(cat_name)",
                            d[0], d[1], d[2], "初始成本项");
                }
            }
            log.info("[COST-MODEL] 就绪 category={} item={} intent={}",
                    tableExists("biz_cost_category"), tableExists("biz_cost_item"), tableExists("biz_contract_intent"));
        } catch (Exception e) {
            log.warn("[COST-MODEL] 建表/初始化失败: {}", e.getMessage());
        }
    }

    private boolean tableExists(String name) {
        Integer n = jdbc.queryForObject(
                "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE() AND table_name = ?",
                Integer.class, name);
        return n != null && n > 0;
    }

    @Operation(summary = "覆盖率与成本项汇总")
    @GetMapping("/summary")
    @RequiresPerm("exam:register:list")
    public R<Map<String, Object>> summary(@RequestParam(required = false) String year) {
        return R.ok(service.summary(year));
    }

    @Operation(summary = "成本项字典")
    @GetMapping("/categories")
    @RequiresPerm("exam:register:list")
    public R<Map<String, Object>> categories() {
        return R.ok(service.categories());
    }

    @Operation(summary = "保存成本项")
    @PostMapping("/category")
    @RequiresPerm("exam:register:list")
    public R<Map<String, Object>> saveCategory(@RequestBody Map<String, Object> body) {
        Map<String, Object> req = new LinkedHashMap<>(body);
        LoginUser user = LoginUserContext.get();
        if (user != null) {
            req.put("operator", user.getUsername());
        }
        try {
            return R.ok(service.saveCategory(req));
        } catch (IllegalArgumentException e) {
            return R.fail("COST_CAT_PARAM", e.getMessage());
        }
    }

    @Operation(summary = "项目单位成本清单")
    @GetMapping("/items")
    @RequiresPerm("exam:register:list")
    public R<Map<String, Object>> items(@RequestParam(required = false) String keyword,
                                        @RequestParam(required = false) String filter,
                                        @RequestParam(required = false) Integer limit) {
        return R.ok(service.items(keyword, filter, limit));
    }

    @Operation(summary = "保存项目成本（整组覆盖）")
    @PostMapping("/item")
    @RequiresPerm("exam:register:list")
    public R<Map<String, Object>> saveItem(@RequestBody Map<String, Object> body) {
        Map<String, Object> req = new LinkedHashMap<>(body);
        LoginUser user = LoginUserContext.get();
        if (user != null) {
            req.put("operator", user.getUsername());
        }
        try {
            return R.ok(service.saveItem(req));
        } catch (IllegalArgumentException e) {
            return R.fail("COST_ITEM_PARAM", e.getMessage());
        }
    }

    @Operation(summary = "删除项目成本")
    @PostMapping("/item/delete")
    @RequiresPerm("exam:register:list")
    public R<Map<String, Object>> deleteItem(@RequestBody Map<String, Object> body) {
        try {
            return R.ok(service.deleteItem(body));
        } catch (IllegalArgumentException e) {
            return R.fail("COST_ITEM_PARAM", e.getMessage());
        }
    }

    @Operation(summary = "套餐成本（实算优先）")
    @GetMapping("/packages")
    @RequiresPerm("exam:register:list")
    public R<Map<String, Object>> packages(@RequestParam(required = false) String year,
                                           @RequestParam(required = false) String keyword,
                                           @RequestParam(required = false) Integer limit) {
        return R.ok(service.packages(year, keyword, limit));
    }

    @Operation(summary = "合同续签意向")
    @GetMapping("/intents")
    @RequiresPerm("exam:register:list")
    public R<Map<String, Object>> intents(@RequestParam(required = false) String year) {
        return R.ok(service.intents(year));
    }

    @Operation(summary = "保存续签意向")
    @PostMapping("/intent")
    @RequiresPerm("exam:register:list")
    public R<Map<String, Object>> saveIntent(@RequestBody Map<String, Object> body) {
        Map<String, Object> req = new LinkedHashMap<>(body);
        LoginUser user = LoginUserContext.get();
        if (user != null) {
            req.put("operator", user.getUsername());
        }
        try {
            return R.ok(service.saveIntent(req));
        } catch (IllegalArgumentException e) {
            return R.fail("COST_INTENT_PARAM", e.getMessage());
        }
    }
}
