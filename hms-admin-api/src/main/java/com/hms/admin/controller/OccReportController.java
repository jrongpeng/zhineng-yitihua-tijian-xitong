package com.hms.admin.controller;

import com.hms.admin.service.occ.OccReportService;
import com.hms.common.core.R;
import com.hms.security.annotation.RequiresPerm;
import com.hms.security.context.LoginUser;
import com.hms.security.context.LoginUserContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.PostConstruct;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * 职业健康直报（P2-4）：疑似职业病 / 职业禁忌证台账 + 卫健委上报包导出。
 *
 * <p>接口前缀 {@code /admin/v2/occ/report}：</p>
 * <ul>
 *   <li>看板 {@code /overview}、台账 {@code /page}、详情 {@code /{id}}；</li>
 *   <li>扫描生成 {@code /scan}（按 {@code pe_occ_factor_disease} 映射 + 总检诊断核心词匹配，
 *       命中疑似职业病目录或职业禁忌证目录即入台账）；</li>
 *   <li>人工登记 {@code /save}、状态流转 {@code /{id}/state}、删除 {@code DELETE /{id}}；</li>
 *   <li>上报包 {@code POST /export}（ZIP：CSV + manifest.json）与 {@code /batch/{batchNo}/download}，
 *       批次台账 {@code /batch/page}；</li>
 *   <li>字典 {@code /catalog}、{@code /factors} 与选人 {@code /persons}、{@code /person}。</li>
 * </ul>
 *
 * <p>启动时 {@link #bootstrap()} 幂等建 {@code occ_report} / {@code occ_report_batch}，
 * 同结构脚本见 {@code sql/occ-report.sql}。</p>
 *
 * @author hms
 */
@RestController
@RequestMapping("/admin/v2/occ/report")
@Tag(name = "职业健康直报", description = "疑似职业病 / 职业禁忌证台账与上报包")
public class OccReportController {

    private static final Logger log = LoggerFactory.getLogger(OccReportController.class);

    private final JdbcTemplate jdbc;
    private final OccReportService service;

    public OccReportController(JdbcTemplate jdbc, OccReportService service) {
        this.jdbc = jdbc;
        this.service = service;
    }

    /** 启动自愈：幂等建两张表。 */
    @PostConstruct
    public void bootstrap() {
        try {
            if (!tableExists("occ_report")) {
                jdbc.update("CREATE TABLE occ_report ("
                        + " report_id BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',"
                        + " report_no VARCHAR(32) NOT NULL COMMENT '上报卡编号',"
                        + " pe_no VARCHAR(20) NOT NULL COMMENT '体检号',"
                        + " name VARCHAR(50) NOT NULL COMMENT '姓名',"
                        + " sex_flag VARCHAR(2) NULL, sex_name VARCHAR(8) NULL,"
                        + " age INT NULL, id_card_no VARCHAR(30) NULL, phone VARCHAR(20) NULL,"
                        + " unit_id VARCHAR(64) NULL, unit_name VARCHAR(200) NULL,"
                        + " dept_name VARCHAR(100) NULL, job_name VARCHAR(100) NULL,"
                        + " exposure_years DECIMAL(5,1) NULL,"
                        + " factor_names VARCHAR(500) NULL, exam_stage VARCHAR(16) NULL, exam_date DATE NULL,"
                        + " conclusion_type TINYINT NOT NULL DEFAULT 1,"
                        + " disease_name VARCHAR(200) NULL, disease_code VARCHAR(30) NULL,"
                        + " hit_diag VARCHAR(300) NULL, hit_factor VARCHAR(200) NULL,"
                        + " evidence TEXT NULL, conclusion_text VARCHAR(1000) NULL, suggestion VARCHAR(1000) NULL,"
                        + " source_type TINYINT NOT NULL DEFAULT 1,"
                        + " report_state TINYINT NOT NULL DEFAULT 0, batch_no VARCHAR(32) NULL,"
                        + " report_by VARCHAR(64) NULL, report_time DATETIME NULL,"
                        + " export_count INT NOT NULL DEFAULT 0, last_export_at DATETIME NULL,"
                        + " operator VARCHAR(64) NULL, remark VARCHAR(500) NULL,"
                        + " created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,"
                        + " updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,"
                        + " PRIMARY KEY (report_id),"
                        + " UNIQUE KEY uk_occ_report (pe_no, conclusion_type, disease_name),"
                        + " KEY idx_occ_report_state (report_state, conclusion_type),"
                        + " KEY idx_occ_report_unit (unit_id),"
                        + " KEY idx_occ_report_batch (batch_no)"
                        + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='职业健康直报台账'");
            }
            if (!tableExists("occ_report_batch")) {
                jdbc.update("CREATE TABLE occ_report_batch ("
                        + " batch_id BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',"
                        + " batch_no VARCHAR(32) NOT NULL COMMENT '批次号',"
                        + " batch_date DATE NOT NULL COMMENT '上报日期',"
                        + " scope_type VARCHAR(16) NOT NULL DEFAULT 'ALL',"
                        + " scope_desc VARCHAR(200) NULL, unit_id VARCHAR(64) NULL, unit_name VARCHAR(200) NULL,"
                        + " person_count INT NOT NULL DEFAULT 0, report_count INT NOT NULL DEFAULT 0,"
                        + " suspected_count INT NOT NULL DEFAULT 0, contra_count INT NOT NULL DEFAULT 0,"
                        + " file_name VARCHAR(200) NULL, file_size INT NOT NULL DEFAULT 0, file_path VARCHAR(300) NULL,"
                        + " status TINYINT NOT NULL DEFAULT 1, operator VARCHAR(64) NULL, remark VARCHAR(500) NULL,"
                        + " created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,"
                        + " PRIMARY KEY (batch_id), UNIQUE KEY uk_occ_batch (batch_no),"
                        + " KEY idx_occ_batch_date (batch_date)"
                        + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='职业健康直报上报批次'");
            }
            log.info("[OCC-REPORT] 台账表就绪 occ_report={} occ_report_batch={}",
                    tableExists("occ_report"), tableExists("occ_report_batch"));
        } catch (Exception e) {
            log.warn("[OCC-REPORT] 建表失败: {}", e.getMessage());
        }
    }

    @Operation(summary = "看板")
    @GetMapping("/overview")
    @RequiresPerm("exam:register:list")
    public R<Map<String, Object>> overview() {
        return R.ok(service.overview());
    }

    @Operation(summary = "台账分页")
    @GetMapping("/page")
    @RequiresPerm("exam:register:list")
    public R<Map<String, Object>> page(@RequestParam(required = false) String keyword,
                                       @RequestParam(required = false) String conclusionType,
                                       @RequestParam(required = false) String reportState,
                                       @RequestParam(required = false) String unitId,
                                       @RequestParam(required = false) String examStage,
                                       @RequestParam(required = false) String dateFrom,
                                       @RequestParam(required = false) String dateTo,
                                       @RequestParam(defaultValue = "1") int page,
                                       @RequestParam(defaultValue = "20") int size) {
        Map<String, String> q = new LinkedHashMap<>();
        q.put("keyword", keyword);
        q.put("conclusionType", conclusionType);
        q.put("reportState", reportState);
        q.put("unitId", unitId);
        q.put("examStage", examStage);
        q.put("dateFrom", dateFrom);
        q.put("dateTo", dateTo);
        q.put("page", String.valueOf(page));
        q.put("size", String.valueOf(size));
        return R.ok(service.page(q));
    }

    @Operation(summary = "台账详情")
    @GetMapping("/{id}")
    @RequiresPerm("exam:register:list")
    public R<Map<String, Object>> detail(@PathVariable long id) {
        Map<String, Object> d = service.detail(id);
        return d == null ? R.fail("OCC_REPORT_NOT_FOUND", "台账不存在") : R.ok(d);
    }

    @Operation(summary = "扫描生成台账（因素映射 × 总检诊断）")
    @PostMapping("/scan")
    @RequiresPerm("exam:register:list")
    public R<Map<String, Object>> scan() {
        try {
            return R.ok(service.scan(operator()));
        } catch (Exception e) {
            log.warn("[OCC-REPORT] 扫描失败: {}", e.getMessage());
            return R.fail("OCC_REPORT_SCAN", "扫描失败：" + e.getMessage());
        }
    }

    @Operation(summary = "手工登记 / 修改台账")
    @PostMapping("/save")
    @RequiresPerm("exam:register:list")
    public R<Map<String, Object>> save(@RequestBody Map<String, Object> body) {
        try {
            return R.ok(service.save(body, operator()));
        } catch (IllegalArgumentException e) {
            return R.fail("OCC_REPORT_SAVE", e.getMessage());
        } catch (Exception e) {
            log.warn("[OCC-REPORT] 保存失败: {}", e.getMessage());
            return R.fail("OCC_REPORT_SAVE", "保存失败：" + e.getMessage());
        }
    }

    @Operation(summary = "状态流转：1 已上报 / 2 退回 / 9 作废 / 0 恢复待上报")
    @PostMapping("/{id}/state")
    @RequiresPerm("exam:register:list")
    public R<Map<String, Object>> state(@PathVariable long id,
                                        @RequestBody(required = false) Map<String, Object> body) {
        int state = body == null || body.get("state") == null ? 1 : Integer.parseInt(String.valueOf(body.get("state")));
        String remark = body == null ? null : (body.get("remark") == null ? null : String.valueOf(body.get("remark")));
        try {
            return R.ok(service.changeState(id, state, remark, operator()));
        } catch (IllegalArgumentException e) {
            return R.fail("OCC_REPORT_STATE", e.getMessage());
        }
    }

    @Operation(summary = "删除台账")
    @DeleteMapping("/{id}")
    @RequiresPerm("exam:register:list")
    public R<Map<String, Object>> delete(@PathVariable long id) {
        service.delete(id);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("deleted", 1);
        return R.ok(out);
    }

    @Operation(summary = "生成上报包（ZIP）")
    @PostMapping("/export")
    @RequiresPerm("exam:register:list")
    public R<Map<String, Object>> export(@RequestBody(required = false) Map<String, Object> body) {
        String scopeType = body == null ? "ALL" : str(body.get("scopeType"), "ALL");
        String unitId = body == null ? null : str(body.get("unitId"), null);
        String remark = body == null ? null : str(body.get("remark"), null);
        List<Long> ids = new ArrayList<>();
        Object raw = body == null ? null : body.get("ids");
        if (raw instanceof Collection<?> c) {
            for (Object o : c) {
                try {
                    ids.add(Long.parseLong(String.valueOf(o)));
                } catch (Exception ignore) {
                    // 非法 id 直接忽略，由范围校验兜底
                }
            }
        }
        try {
            return R.ok(service.export(ids, scopeType, unitId, remark, operator()));
        } catch (IllegalArgumentException e) {
            return R.fail("OCC_REPORT_EXPORT", e.getMessage());
        } catch (Exception e) {
            log.warn("[OCC-REPORT] 导出失败: {}", e.getMessage());
            return R.fail("OCC_REPORT_EXPORT", "导出失败：" + e.getMessage());
        }
    }

    @Operation(summary = "下载上报包")
    @GetMapping("/batch/{batchNo}/download")
    @RequiresPerm("exam:register:list")
    public ResponseEntity<byte[]> download(@PathVariable String batchNo, HttpServletRequest request) {
        try {
            byte[] zip = service.download(batchNo);
            String fileName = "职业健康直报-" + batchNo + ".zip";
            String enc = URLEncoder.encode(fileName, StandardCharsets.UTF_8).replace("+", "%20");
            return ResponseEntity.ok()
                    .contentType(MediaType.APPLICATION_OCTET_STREAM)
                    .header(HttpHeaders.CONTENT_DISPOSITION,
                            "attachment; filename=\"occ-report-" + batchNo + ".zip\"; filename*=UTF-8''" + enc)
                    .header("Cache-Control", "no-store")
                    .body(zip);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().build();
        }
    }

    @Operation(summary = "上报批次列表")
    @GetMapping("/batch/page")
    @RequiresPerm("exam:register:list")
    public R<Map<String, Object>> batchPage(@RequestParam(defaultValue = "1") int page,
                                            @RequestParam(defaultValue = "10") int size) {
        Map<String, String> q = new LinkedHashMap<>();
        q.put("page", String.valueOf(page));
        q.put("size", String.valueOf(size));
        return R.ok(service.batchPage(q));
    }

    @Operation(summary = "职业病目录（type=1 禁忌证 / 2 疑似职业病）")
    @GetMapping("/catalog")
    @RequiresPerm("exam:register:list")
    public R<List<Map<String, Object>>> catalog(@RequestParam(defaultValue = "2") String type,
                                                @RequestParam(required = false) String keyword) {
        return R.ok(service.catalog(type, keyword));
    }

    @Operation(summary = "按体检号带出人员与危害因素")
    @GetMapping("/person")
    @RequiresPerm("exam:register:list")
    public R<Map<String, Object>> person(@RequestParam String peNo) {
        Map<String, Object> p = service.personOf(peNo);
        return p == null ? R.fail("OCC_REPORT_PERSON", "未找到体检号 " + peNo) : R.ok(p);
    }

    @Operation(summary = "可选职业体检人员")
    @GetMapping("/persons")
    @RequiresPerm("exam:register:list")
    public R<List<Map<String, Object>>> persons(@RequestParam(required = false) String keyword) {
        return R.ok(service.occPersons(keyword));
    }

    @Operation(summary = "危害因素字典")
    @GetMapping("/factors")
    @RequiresPerm("exam:register:list")
    public R<List<Map<String, Object>>> factors(@RequestParam(required = false) String keyword) {
        return R.ok(service.factorDict(keyword));
    }

    private String operator() {
        LoginUser u = LoginUserContext.get();
        return u == null || u.getUsername() == null ? "system" : u.getUsername();
    }

    private boolean tableExists(String table) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.tables"
                + " WHERE table_schema=DATABASE() AND table_name=?", Integer.class, table);
        return n != null && n > 0;
    }

    private static String str(Object o, String def) {
        String s = o == null ? "" : String.valueOf(o).trim();
        return s.isEmpty() ? def : s;
    }
}
