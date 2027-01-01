package com.hms.admin.controller;

import com.hms.common.core.R;
import com.hms.security.context.LoginUser;
import com.hms.security.context.LoginUserContext;
import com.hms.service.sample.SampleFlowService;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 条码与样本流转（P1-7）：扫码台、状态机流转、每日概览、条码补打登记。
 *
 * <p>接口前缀 /admin/v2/sample，与 /api/medicare 的采集/确认接口并存：
 * 采集（生成条码）走 MedicareController，确认及后续流转统一走本控制器的状态机。</p>
 *
 * @author hms
 */
@RestController
@RequestMapping("/admin/v2/sample")
@Tag(name = "条码与样本流转", description = "扫码查询 / 采集-确认-送检-上机-回传流转 / 概览")
public class SampleFlowController {

    private static final Logger log = LoggerFactory.getLogger(SampleFlowController.class);

    private final JdbcTemplate jdbc;
    private final SampleFlowService flowService;

    public SampleFlowController(JdbcTemplate jdbc, SampleFlowService flowService) {
        this.jdbc = jdbc;
        this.flowService = flowService;
    }

    /**
     * 启动补列：pe_sample 增加送检人/上机人/上机时间/仪器号/回传时间/作废留痕/打印次数。
     * MySQL8 不支持 ADD COLUMN IF NOT EXISTS，用 information_schema 判列。
     */
    @PostConstruct
    public void bootstrap() {
        String[] ddl = {
                "ALTER TABLE pe_sample ADD COLUMN send_by VARCHAR(50) NULL COMMENT '送检人'",
                "ALTER TABLE pe_sample ADD COLUMN upload_by VARCHAR(50) NULL COMMENT '上机人'",
                "ALTER TABLE pe_sample ADD COLUMN upload_time DATETIME NULL COMMENT '上机时间'",
                "ALTER TABLE pe_sample ADD COLUMN machine_no VARCHAR(50) NULL COMMENT '仪器编号'",
                "ALTER TABLE pe_sample ADD COLUMN report_by VARCHAR(50) NULL COMMENT '回传人'",
                "ALTER TABLE pe_sample ADD COLUMN report_time DATETIME NULL COMMENT '结果回传时间'",
                "ALTER TABLE pe_sample ADD COLUMN void_by VARCHAR(50) NULL COMMENT '作废人'",
                "ALTER TABLE pe_sample ADD COLUMN void_time DATETIME NULL COMMENT '作废时间'",
                "ALTER TABLE pe_sample ADD COLUMN print_count INT NOT NULL DEFAULT 0 COMMENT '条码打印次数'",
                "ALTER TABLE pe_sample ADD COLUMN print_time DATETIME NULL COMMENT '最后打印时间'"
        };
        String[] cols = {"send_by", "upload_by", "upload_time", "machine_no", "report_by", "report_time",
                "void_by", "void_time", "print_count", "print_time"};
        int done = 0;
        for (int i = 0; i < ddl.length; i++) {
            String col = cols[i];
            try {
                Long exists = jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.COLUMNS "
                        + "WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='pe_sample' AND COLUMN_NAME=?", Long.class, col);
                if (exists != null && exists > 0) continue;  // 列已存在则跳过，不重复改结构
                jdbc.execute(ddl[i]);
                done++;
            } catch (Exception e) {
                log.warn("[SAMPLE-DDL] 补列 {} 失败: {}", col, e.getMessage());
            }
        }
        // 条码检索索引：扫码台按 barcode 精确查，避免全表扫描
        try {
            Long idx = jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.STATISTICS "
                    + "WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='pe_sample' AND INDEX_NAME='idx_sample_barcode'",
                    Long.class);
            if (idx == null || idx == 0) {
                jdbc.execute("ALTER TABLE pe_sample ADD INDEX idx_sample_barcode (barcode)");
            }
        } catch (Exception e) {
            log.warn("[SAMPLE-DDL] 条码索引失败: {}", e.getMessage());
        }
        if (done > 0) log.info("[SAMPLE-DDL] 样本流转结构就绪，新增 {} 列", done);

        // 体检项目补「采样容器」列：采集按类型合管时要用容器名，主数据未维护时按样本类型给默认容器
        try {
            Long c = jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.COLUMNS "
                    + "WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='pe_exam_item' AND COLUMN_NAME='container_name'", Long.class);
            if (c == null || c == 0) {
                jdbc.execute("ALTER TABLE pe_exam_item ADD COLUMN container_name VARCHAR(20) NULL COMMENT '采样容器'");
                log.info("[SAMPLE-DDL] pe_exam_item 增加 container_name 列");
            }
        } catch (Exception e) {
            log.warn("[SAMPLE-DDL] pe_exam_item.container_name 失败: {}", e.getMessage());
        }
        backfillSpecimenType();
    }

    /**
     * 标本类型回填（只在未维护的行上做，不覆盖手工维护值）。
     *
     * <p>规则：检验科按名称分「便/粪 → 尿 → 血」，其他科室一律「其他」。
     * 顺序很重要——粪便隐血含「血」但属便标本，必须先判便。</p>
     */
    private void backfillSpecimenType() {
        String[] sqls = {
                "UPDATE pe_exam_item SET specimen_type='2', container_name=IFNULL(container_name,'尿杯') "
                        + "WHERE status_flag=1 AND (specimen_type IS NULL OR specimen_type='') "
                        + "AND exec_dept_name LIKE '%检验%' AND item_name LIKE '%尿%'",
                "UPDATE pe_exam_item SET specimen_type='3', container_name=IFNULL(container_name,'便盒') "
                        + "WHERE status_flag=1 AND (specimen_type IS NULL OR specimen_type='') "
                        + "AND exec_dept_name LIKE '%检验%' AND (item_name LIKE '%便%' OR item_name LIKE '%粪%')",
                "UPDATE pe_exam_item SET specimen_type='1', container_name=IFNULL(container_name,'紫管') "
                        + "WHERE status_flag=1 AND (specimen_type IS NULL OR specimen_type='') "
                        + "AND exec_dept_name LIKE '%检验%'",
                "UPDATE pe_exam_item SET specimen_type='4' "
                        + "WHERE status_flag=1 AND (specimen_type IS NULL OR specimen_type='')"
        };
        int total = 0;
        for (String sql : sqls) {
            try {
                total += jdbc.update(sql);
            } catch (Exception e) {
                log.warn("[SAMPLE-DDL] 标本类型回填失败: {}", e.getMessage());
            }
        }
        if (total > 0) log.info("[SAMPLE-DDL] 标本类型回填 {} 个项目", total);
    }

    @GetMapping("/overview")
    @Operation(summary = "样本流转概览")
    public R<Map<String, Object>> overview() {
        return R.ok(flowService.overview());
    }

    @GetMapping("/scan")
    @Operation(summary = "扫码查询样本（条码/样本号/体检号）")
    public R<Map<String, Object>> scan(@RequestParam(required = false) String code) {
        return R.ok(flowService.scan(code));
    }

    @PostMapping("/flow")
    @Operation(summary = "样本状态流转：确认/送检/上机/回传/作废/撤销上机")
    public R<Map<String, Object>> flow(@RequestBody Map<String, Object> body) {
        String action = str(body.get("action"), "");
        List<String> ids = new ArrayList<>();
        Object raw = body.get("sampleIds");
        if (raw instanceof List<?> list) {
            for (Object o : list) if (o != null) ids.add(String.valueOf(o));
        }
        String code = str(body.get("code"), "");
        if (ids.isEmpty() && !code.isEmpty()) {
            // 允许直接扫条码执行动作：先定位样本
            Map<String, Object> hit = flowService.scan(code);
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> samples = (List<Map<String, Object>>) hit.get("samples");
            String mode = str(hit.get("mode"), "");
            if (samples != null && "barcode".equals(mode)) {
                ids.add(String.valueOf(samples.get(0).get("sampleId")));
            }
        }
        if (ids.isEmpty()) return R.fail("400", "请扫码或选择样本");
        if ("cancel".equals(action) && str(body.get("remark"), "").trim().isEmpty()) {
            return R.fail("400", "作废原因必填");
        }
        Map<String, Object> res = flowService.flow(ids, action, str(body.get("machineNo"), ""),
                str(body.get("remark"), ""), operator());
        return R.ok(res);
    }

    @GetMapping("/page")
    @Operation(summary = "样本分页（含流转状态）")
    public R<Map<String, Object>> page(
            @RequestParam(defaultValue = "1") int current,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) Integer collectStatus,
            @RequestParam(required = false) Integer sampleType) {
        return R.ok(flowService.page(current, size, keyword, collectStatus, sampleType));
    }

    @GetMapping("/{id}")
    @Operation(summary = "样本详情：样本 + 明细 + 时间轴 + 可执行动作")
    public R<Map<String, Object>> detail(@PathVariable String id) {
        Map<String, Object> d = flowService.detail(id);
        if (d == null) return R.fail("404", "样本不存在");
        return R.ok(d);
    }

    @GetMapping("/{id}/items")
    @Operation(summary = "样本关联项目")
    public R<List<Map<String, Object>>> items(@PathVariable String id) {
        return R.ok(flowService.items(id));
    }

    @PostMapping("/print")
    @Operation(summary = "条码打印登记（补打留痕）")
    public R<Map<String, Object>> print(@RequestBody Map<String, Object> body) {
        List<String> ids = new ArrayList<>();
        Object raw = body.get("sampleIds");
        if (raw instanceof List<?> list) {
            for (Object o : list) if (o != null) ids.add(String.valueOf(o));
        }
        if (ids.isEmpty()) return R.fail("400", "请选择样本");
        int ok = flowService.markPrinted(ids);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("success", ok);
        return R.ok(out);
    }

    private String operator() {
        LoginUser u = LoginUserContext.get();
        return u == null || u.getUsername() == null ? "系统" : u.getUsername();
    }

    private static String str(Object o, String d) {
        return o == null ? d : String.valueOf(o);
    }
}
