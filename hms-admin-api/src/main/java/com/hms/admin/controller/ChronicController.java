package com.hms.admin.controller;

import com.hms.common.core.R;
import com.hms.security.context.LoginUser;
import com.hms.security.context.LoginUserContext;
import com.hms.service.chronic.ChronicCareService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 健康管理 / 慢病随访（P2-1）。
 *
 * <p>接口前缀 {@code /admin/v2/chronic}。启动时 {@link #bootstrap()} 按 information_schema 判列幂等补
 * {@code chronic_risk / chronic_plan} 的扩展列、建 {@code chronic_follow_log}、seed 站内模板
 * {@code CHRONIC_FOLLOW}；同结构脚本见 {@code sql/chronic-care.sql}。</p>
 *
 * @author hms
 */
@RestController
@RequestMapping("/admin/v2/chronic")
@Tag(name = "健康管理与慢病随访", description = "慢病风险分层 / 干预计划 / 随访记录 / 到期站内提醒")
public class ChronicController {

    private static final Logger log = LoggerFactory.getLogger(ChronicController.class);

    private final JdbcTemplate jdbc;
    private final ChronicCareService service;

    public ChronicController(JdbcTemplate jdbc, ChronicCareService service) {
        this.jdbc = jdbc;
        this.service = service;
    }

    /** 启动自愈：补列 + 建随访表 + 站内模板，全部幂等。 */
    @PostConstruct
    public void bootstrap() {
        String[][] cols = {
                {"chronic_risk", "disease_name", "VARCHAR(64) NULL COMMENT '慢病名称'"},
                {"chronic_risk", "assess_by", "VARCHAR(40) NULL COMMENT '评估人'"},
                {"chronic_risk", "assess_source", "TINYINT NOT NULL DEFAULT 2 COMMENT '1体检自动 2人工'"},
                {"chronic_risk", "status", "TINYINT NOT NULL DEFAULT 1 COMMENT '1有效 9作废'"},
                {"chronic_risk", "remark", "VARCHAR(255) NULL"},
                {"chronic_risk", "create_time", "DATETIME DEFAULT CURRENT_TIMESTAMP"},
                {"chronic_plan", "plan_no", "VARCHAR(32) NULL COMMENT '计划号'"},
                {"chronic_plan", "disease_name", "VARCHAR(64) NULL"},
                {"chronic_plan", "manager_name", "VARCHAR(40) NULL COMMENT '责任健康管理师'"},
                {"chronic_plan", "follow_type", "VARCHAR(16) DEFAULT '电话' COMMENT '随访方式'"},
                {"chronic_plan", "next_follow_date", "DATE NULL COMMENT '下次随访日'"},
                {"chronic_plan", "last_follow_date", "DATE NULL COMMENT '上次随访日'"},
                {"chronic_plan", "last_remind_date", "DATE NULL COMMENT '最近提醒日'"},
                {"chronic_plan", "remark", "VARCHAR(255) NULL"},
                {"chronic_plan", "create_time", "DATETIME DEFAULT CURRENT_TIMESTAMP"}
        };
        int ok = 0;
        for (String[] c : cols) {
            try {
                if (!colExists(c[0], c[1])) {
                    jdbc.update("ALTER TABLE " + c[0] + " ADD COLUMN " + c[1] + " " + c[2]);
                    ok++;
                }
            } catch (Exception e) {
                log.warn("CHRONIC-DDL 补列失败 {}.{}: {}", c[0], c[1], e.getMessage());
            }
        }
        try {
            if (!idxExists("chronic_risk", "idx_risk_archive")) {
                jdbc.update("ALTER TABLE chronic_risk ADD KEY idx_risk_archive (archive_id, status)");
            }
            if (!idxExists("chronic_plan", "idx_plan_next")) {
                jdbc.update("ALTER TABLE chronic_plan ADD KEY idx_plan_next (next_follow_date, plan_status)");
            }
        } catch (Exception e) {
            log.warn("CHRONIC-DDL 建索引失败: {}", e.getMessage());
        }
        try {
            jdbc.update("CREATE TABLE IF NOT EXISTS chronic_follow_log ("
                    + " log_id BIGINT NOT NULL AUTO_INCREMENT, plan_id BIGINT NULL, risk_id BIGINT NULL,"
                    + " archive_id BIGINT NOT NULL, follow_date DATE NOT NULL, follow_type VARCHAR(16) NULL,"
                    + " content VARCHAR(500) NULL, result VARCHAR(32) NULL, next_date DATE NULL,"
                    + " operator VARCHAR(40) NULL, msg_id BIGINT NULL, create_time DATETIME DEFAULT CURRENT_TIMESTAMP,"
                    + " PRIMARY KEY (log_id), KEY idx_log_plan (plan_id, follow_date),"
                    + " KEY idx_log_archive (archive_id, follow_date)"
                    + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='慢病随访记录（P2-1）'");
        } catch (Exception e) {
            log.warn("CHRONIC-DDL 建随访表失败: {}", e.getMessage());
        }
        try {
            jdbc.update("INSERT INTO sys_message_template(template_code, channel, title, content, status, variables,"
                    + " sign_name, remark) SELECT 'CHRONIC_FOLLOW', 4, '慢病随访到期提醒',"
                    + " '【智能体检】{name}（{diseaseName}）{dueInfo}，随访方式 {followType}，责任健康管理师 {managerName}，"
                    + "请在健康管理→慢病管理处理。', 1, '{name},{diseaseName},{dueInfo},{followType},{managerName}', '',"
                    + " 'P2-1 健康管理与慢病随访自动生成' FROM DUAL"
                    + " WHERE NOT EXISTS (SELECT 1 FROM sys_message_template WHERE template_code = 'CHRONIC_FOLLOW' AND channel = 4)");
            jdbc.update("UPDATE sys_message_template SET content = '【智能体检】{name}（{diseaseName}）{dueInfo}，"
                    + "随访方式 {followType}，责任健康管理师 {managerName}，请在健康管理→慢病管理处理。',"
                    + " variables = '{name},{diseaseName},{dueInfo},{followType},{managerName}'"
                    + " WHERE template_code = 'CHRONIC_FOLLOW' AND channel = 4");
            jdbc.update("UPDATE sys_message_channel SET provider = 'LOCAL', ready = 1"
                    + " WHERE channel_code = 'SITE' AND (provider IS NULL OR provider = 'NONE' OR provider = '')");
        } catch (Exception e) {
            log.warn("CHRONIC-SEED 失败（模板/通道）: {}", e.getMessage());
        }
        log.info("CHRONIC-DDL 健康管理初始化完成：补列 {} 条，随访表与站内模板已就绪", ok);
    }

    private boolean colExists(String table, String col) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.COLUMNS"
                + " WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ? AND COLUMN_NAME = ?", Integer.class, table, col);
        return n != null && n > 0;
    }

    private boolean idxExists(String table, String idx) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.STATISTICS"
                + " WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ? AND INDEX_NAME = ?", Integer.class, table, idx);
        return n != null && n > 0;
    }

    /* ===================== 概览 ===================== */

    @GetMapping("/overview")
    @Operation(summary = "健康管理概览：档案/风险/计划/随访/待办计数")
    public R<Map<String, Object>> overview(@RequestParam(required = false) Integer warnDays) {
        return R.ok(service.overview(warnDays == null ? 7 : warnDays));
    }

    @GetMapping("/disease/options")
    @Operation(summary = "内置慢病类别与各类风险条数")
    public R<List<Map<String, Object>>> diseaseOptions() {
        return R.ok(service.diseaseOptions());
    }

    /* ===================== 档案 ===================== */

    @GetMapping("/archive/page")
    @Operation(summary = "健康档案分页：关键词 / 最低风险等级 / 待随访")
    public R<Map<String, Object>> archivePage(@RequestParam(required = false) String keyword,
                                              @RequestParam(required = false) Integer minLevel,
                                              @RequestParam(required = false) String due,
                                              @RequestParam(required = false) Integer pageNum,
                                              @RequestParam(required = false) Integer pageSize) {
        return R.ok(service.archivePage(keyword, minLevel, due,
                pageNum == null ? 1 : pageNum, pageSize == null ? 20 : pageSize));
    }

    @GetMapping("/archive/{id}")
    @Operation(summary = "档案详情：风险 + 计划 + 用药 + 随访 + 疾病史")
    public R<Map<String, Object>> archiveDetail(@PathVariable Long id) {
        try {
            return R.ok(service.archiveDetail(id));
        } catch (IllegalArgumentException e) {
            return R.fail("40400", e.getMessage());
        }
    }

    @PostMapping("/archive/assess")
    @Operation(summary = "按总检诊断自动识别慢病风险并同步客户档案")
    public R<Map<String, Object>> assess(@RequestBody(required = false) Map<String, Object> body) {
        try {
            int months = body == null ? 24 : intOf(body.get("months"), 24);
            return R.ok(service.assess(months, operator()));
        } catch (Exception e) {
            return R.fail("40000", message(e));
        }
    }

    /* ===================== 风险 ===================== */

    @GetMapping("/risk/page")
    @Operation(summary = "风险分层分页：关键词 / 等级 / 疾病类别")
    public R<Map<String, Object>> riskPage(@RequestParam(required = false) String keyword,
                                           @RequestParam(required = false) Integer level,
                                           @RequestParam(required = false) String disease,
                                           @RequestParam(required = false) Integer pageNum,
                                           @RequestParam(required = false) Integer pageSize) {
        return R.ok(service.riskPage(keyword, level, disease,
                pageNum == null ? 1 : pageNum, pageSize == null ? 20 : pageSize));
    }

    @PostMapping("/risk/save")
    @Operation(summary = "人工登记 / 修改慢病风险")
    public R<Map<String, Object>> riskSave(@RequestBody Map<String, Object> body) {
        try {
            long id = service.riskSave(body, operator());
            return R.ok(Map.of("riskId", String.valueOf(id)));
        } catch (Exception e) {
            return R.fail("40000", message(e));
        }
    }

    @PostMapping("/risk/delete")
    @Operation(summary = "作废风险（status=9）")
    public R<Integer> riskDelete(@RequestBody Map<String, Object> body) {
        try {
            return R.ok(service.riskDelete(longOf(body.get("riskId"))));
        } catch (IllegalArgumentException e) {
            return R.fail("40000", e.getMessage());
        }
    }

    /* ===================== 计划 ===================== */

    @GetMapping("/plan/page")
    @Operation(summary = "干预计划分页：关键词 / 状态 / 到期")
    public R<Map<String, Object>> planPage(@RequestParam(required = false) String keyword,
                                           @RequestParam(required = false) Integer status,
                                           @RequestParam(required = false) String due,
                                           @RequestParam(required = false) Integer pageNum,
                                           @RequestParam(required = false) Integer pageSize) {
        return R.ok(service.planPage(keyword, status, due,
                pageNum == null ? 1 : pageNum, pageSize == null ? 20 : pageSize));
    }

    @PostMapping("/plan/save")
    @Operation(summary = "新建 / 修改干预计划")
    public R<Map<String, Object>> planSave(@RequestBody Map<String, Object> body) {
        try {
            return R.ok(service.planSave(body, operator()));
        } catch (Exception e) {
            return R.fail("40000", message(e));
        }
    }

    @PostMapping("/plan/status")
    @Operation(summary = "计划状态：1 随访中 2 已暂停 3 已结束")
    public R<Integer> planStatus(@RequestBody Map<String, Object> body) {
        try {
            return R.ok(service.planStatus(ids(body.get("planIds")), intOf(body.get("status"), 1)));
        } catch (IllegalArgumentException e) {
            return R.fail("40000", e.getMessage());
        }
    }

    @PostMapping("/plan/delete")
    @Operation(summary = "删除干预计划")
    public R<Integer> planDelete(@RequestBody Map<String, Object> body) {
        try {
            return R.ok(service.planDelete(ids(body.get("planIds"))));
        } catch (IllegalArgumentException e) {
            return R.fail("40000", e.getMessage());
        }
    }

    @PostMapping("/plan/gen-task")
    @Operation(summary = "按计划生成随访工单（fu_task）")
    public R<Map<String, Object>> genTask(@RequestBody Map<String, Object> body) {
        try {
            return R.ok(service.genTask(ids(body.get("planIds")), operator()));
        } catch (Exception e) {
            return R.fail("40000", message(e));
        }
    }

    /* ===================== 随访 ===================== */

    @GetMapping("/follow/page")
    @Operation(summary = "随访记录分页")
    public R<Map<String, Object>> followPage(@RequestParam(required = false) String keyword,
                                             @RequestParam(required = false) Long planId,
                                             @RequestParam(required = false) Long archiveId,
                                             @RequestParam(required = false) String dateFrom,
                                             @RequestParam(required = false) String dateTo,
                                             @RequestParam(required = false) Integer pageNum,
                                             @RequestParam(required = false) Integer pageSize) {
        return R.ok(service.followPage(keyword, planId, archiveId, dateFrom, dateTo,
                pageNum == null ? 1 : pageNum, pageSize == null ? 20 : pageSize));
    }

    @PostMapping("/follow/save")
    @Operation(summary = "登记随访（自动回填计划上次/下次随访日）")
    public R<Map<String, Object>> followSave(@RequestBody Map<String, Object> body) {
        try {
            long id = service.followSave(body, operator());
            return R.ok(Map.of("logId", String.valueOf(id)));
        } catch (Exception e) {
            return R.fail("40000", message(e));
        }
    }

    @PostMapping("/remind/scan")
    @Operation(summary = "扫描到期随访并推站内消息")
    public R<Map<String, Object>> remindScan(@RequestBody(required = false) Map<String, Object> body) {
        try {
            int warnDays = body == null ? 7 : intOf(body.get("warnDays"), 7);
            return R.ok(service.remindScan(warnDays, operator()));
        } catch (Exception e) {
            return R.fail("40000", message(e));
        }
    }

    /* ===================== 工具 ===================== */

    private String operator() {
        LoginUser u = LoginUserContext.get();
        return u == null || u.getUsername() == null ? "系统" : u.getUsername();
    }

    private static String message(Exception e) {
        String m = e.getMessage();
        if (m == null || m.isEmpty()) m = e.getClass().getSimpleName();
        if (m.contains("Duplicate entry")) return "档案号或计划号已存在，请检查后重试";
        if (m.contains("Data too long")) return "输入内容超长，请精简后重试";
        return m.length() > 200 ? m.substring(0, 200) : m;
    }

    private static List<Long> ids(Object raw) {
        List<Long> out = new ArrayList<>();
        if (raw instanceof List<?> list) {
            for (Object o : list) {
                long v = longOf(o);
                if (v > 0) out.add(v);
            }
        } else if (raw instanceof String s && !s.isBlank()) {
            for (String p : s.split(",")) {
                long v = longOf(p);
                if (v > 0) out.add(v);
            }
        } else if (raw != null) {
            long v = longOf(raw);
            if (v > 0) out.add(v);
        }
        return out;
    }

    private static long longOf(Object o) {
        if (o == null) return 0;
        if (o instanceof Number n) return n.longValue();
        try {
            return Long.parseLong(String.valueOf(o).trim());
        } catch (Exception e) {
            return 0;
        }
    }

    private static int intOf(Object o, int def) {
        if (o == null || "".equals(o)) return def;
        if (o instanceof Number n) return n.intValue();
        try {
            return Integer.parseInt(String.valueOf(o).trim());
        } catch (Exception e) {
            return def;
        }
    }
}
