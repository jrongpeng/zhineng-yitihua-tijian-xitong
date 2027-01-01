package com.hms.admin.controller;

import com.hms.common.core.R;
import com.hms.security.context.LoginUser;
import com.hms.security.context.LoginUserContext;
import com.hms.service.asset.DeviceReagentService;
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
 * 设备与试剂台账（P1-8）：设备档案 / 校准维保、试剂档案 / 批号效期 / 出入库、临期提醒。
 *
 * <p>接口前缀 /admin/v2/asset。启动时 {@link #bootstrap()} 幂等建六张表并补齐站内提醒模板与站内通道，
 * 不依赖手工跑 SQL 即可使用；同结构的脚本见 {@code sql/device-reagent.sql}。</p>
 *
 * @author hms
 */
@RestController
@RequestMapping("/admin/v2/asset")
@Tag(name = "设备与试剂台账", description = "设备档案与校准维保 / 试剂批号效期与出入库 / 临期提醒")
public class AssetController {

    private static final Logger log = LoggerFactory.getLogger(AssetController.class);

    private final JdbcTemplate jdbc;
    private final DeviceReagentService service;

    public AssetController(JdbcTemplate jdbc, DeviceReagentService service) {
        this.jdbc = jdbc;
        this.service = service;
    }

    /** 启动自愈：建表 + 站内模板 + 站内通道就绪，全部幂等。 */
    @PostConstruct
    public void bootstrap() {
        String[] ddl = {
                "CREATE TABLE IF NOT EXISTS pe_device (device_id BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',"
                        + " device_code VARCHAR(32) NOT NULL COMMENT '设备编号',"
                        + " device_name VARCHAR(120) NOT NULL COMMENT '设备名称',"
                        + " device_type VARCHAR(20) DEFAULT '其他' COMMENT '设备类型',"
                        + " brand VARCHAR(60) NULL, model VARCHAR(60) NULL, serial_no VARCHAR(60) NULL,"
                        + " supplier VARCHAR(120) NULL, purchase_date DATE NULL, price DECIMAL(12,2) NULL,"
                        + " dept_name VARCHAR(60) NULL COMMENT '使用科室', location VARCHAR(80) NULL,"
                        + " manager VARCHAR(40) NULL COMMENT '责任人',"
                        + " status TINYINT NOT NULL DEFAULT 1 COMMENT '1在用 2停用 3维修中 4报废',"
                        + " calibrate_cycle_days INT DEFAULT 365, last_calibrate_date DATE NULL, next_calibrate_date DATE NULL,"
                        + " maintain_cycle_days INT DEFAULT 180, last_maintain_date DATE NULL, next_maintain_date DATE NULL,"
                        + " remark VARCHAR(255) NULL, is_deleted TINYINT NOT NULL DEFAULT 0,"
                        + " create_time DATETIME DEFAULT CURRENT_TIMESTAMP,"
                        + " update_time DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,"
                        + " PRIMARY KEY (device_id), UNIQUE KEY uk_device_code (device_code),"
                        + " KEY idx_device_next_cal (next_calibrate_date), KEY idx_device_next_main (next_maintain_date)"
                        + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='设备档案（P1-8）'",
                "CREATE TABLE IF NOT EXISTS pe_device_record (record_id BIGINT NOT NULL AUTO_INCREMENT,"
                        + " device_id BIGINT NOT NULL, record_type VARCHAR(16) NOT NULL COMMENT 'CALIBRATE/MAINTAIN/REPAIR',"
                        + " record_date DATE NOT NULL, next_date DATE NULL, operator VARCHAR(40) NULL,"
                        + " certificate_no VARCHAR(60) NULL, result VARCHAR(20) NULL, cost DECIMAL(10,2) NULL,"
                        + " remark VARCHAR(255) NULL, create_time DATETIME DEFAULT CURRENT_TIMESTAMP,"
                        + " PRIMARY KEY (record_id), KEY idx_record_device (device_id, record_type, record_date)"
                        + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='设备校准/维保/维修记录（P1-8）'",
                "CREATE TABLE IF NOT EXISTS pe_reagent (reagent_id BIGINT NOT NULL AUTO_INCREMENT,"
                        + " reagent_code VARCHAR(32) NOT NULL, reagent_name VARCHAR(120) NOT NULL,"
                        + " spec VARCHAR(60) NULL, measure_unit VARCHAR(20) NULL, manufacturer VARCHAR(120) NULL,"
                        + " supplier VARCHAR(120) NULL, storage_condition VARCHAR(40) NULL,"
                        + " warn_days INT DEFAULT 30, min_qty DECIMAL(12,2) DEFAULT 0,"
                        + " status TINYINT NOT NULL DEFAULT 1 COMMENT '1启用 0停用', remark VARCHAR(255) NULL,"
                        + " is_deleted TINYINT NOT NULL DEFAULT 0,"
                        + " create_time DATETIME DEFAULT CURRENT_TIMESTAMP,"
                        + " update_time DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,"
                        + " PRIMARY KEY (reagent_id), UNIQUE KEY uk_reagent_code (reagent_code),"
                        + " KEY idx_reagent_name (reagent_name)"
                        + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='试剂档案（P1-8）'",
                "CREATE TABLE IF NOT EXISTS pe_reagent_batch (batch_id BIGINT NOT NULL AUTO_INCREMENT,"
                        + " reagent_id BIGINT NOT NULL, batch_no VARCHAR(60) NOT NULL, production_date DATE NULL,"
                        + " expire_date DATE NOT NULL, qty DECIMAL(12,2) NOT NULL DEFAULT 0,"
                        + " in_qty DECIMAL(12,2) NOT NULL DEFAULT 0, out_qty DECIMAL(12,2) NOT NULL DEFAULT 0,"
                        + " status TINYINT NOT NULL DEFAULT 1 COMMENT '1正常 2临期 3过期 4用尽 9停用',"
                        + " remark VARCHAR(255) NULL, create_time DATETIME DEFAULT CURRENT_TIMESTAMP,"
                        + " update_time DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,"
                        + " PRIMARY KEY (batch_id), UNIQUE KEY uk_batch (reagent_id, batch_no),"
                        + " KEY idx_batch_expire (expire_date)"
                        + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='试剂批号效期库存（P1-8）'",
                "CREATE TABLE IF NOT EXISTS pe_reagent_flow (flow_id BIGINT NOT NULL AUTO_INCREMENT,"
                        + " batch_id BIGINT NOT NULL, reagent_id BIGINT NOT NULL,"
                        + " flow_type VARCHAR(16) NOT NULL COMMENT 'IN/OUT/RETURN/SCRAP',"
                        + " qty DECIMAL(12,2) NOT NULL, flow_date DATE NOT NULL, target VARCHAR(80) NULL,"
                        + " operator VARCHAR(40) NULL, remark VARCHAR(255) NULL,"
                        + " create_time DATETIME DEFAULT CURRENT_TIMESTAMP,"
                        + " PRIMARY KEY (flow_id), KEY idx_flow_batch (batch_id, flow_date)"
                        + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='试剂出入库流水（P1-8）'",
                "CREATE TABLE IF NOT EXISTS pe_asset_alert (alert_id BIGINT NOT NULL AUTO_INCREMENT,"
                        + " alert_type VARCHAR(24) NOT NULL COMMENT 'DEVICE_CALIBRATE/DEVICE_MAINTAIN/REAGENT_EXPIRE/REAGENT_STOCK',"
                        + " ref_type VARCHAR(16) NOT NULL, ref_id BIGINT NOT NULL, ref_name VARCHAR(160) NULL,"
                        + " ref_code VARCHAR(60) NULL, due_date DATE NULL, days_left INT NULL,"
                        + " level TINYINT NOT NULL DEFAULT 1 COMMENT '1临期 2今日到期 3已逾期',"
                        + " status TINYINT NOT NULL DEFAULT 0 COMMENT '0待处理 1已处理 2已忽略',"
                        + " msg_id BIGINT NULL, handled_by VARCHAR(40) NULL, handled_time DATETIME NULL,"
                        + " remark VARCHAR(255) NULL, create_time DATETIME DEFAULT CURRENT_TIMESTAMP,"
                        + " update_time DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,"
                        + " PRIMARY KEY (alert_id), UNIQUE KEY uk_alert (alert_type, ref_type, ref_id),"
                        + " KEY idx_alert_status (status, level, due_date)"
                        + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='设备/试剂临期提醒台账（P1-8）'"
        };
        int ok = 0;
        for (String sql : ddl) {
            try {
                jdbc.execute(sql);
                ok++;
            } catch (Exception e) {
                log.warn("ASSET-DDL 失败: {}", e.getMessage());
            }
        }
        try {
            jdbc.update("INSERT INTO sys_message_template(template_code, channel, title, content, status, variables,"
                    + " sign_name, remark) SELECT 'ASSET_EXPIRE', 4, '设备/试剂临期提醒',"
                    + " '【智能体检】{alertType}：{refName}（{refCode}），{dueInfo}，请及时处理。',"
                    + " 1, '{alertType},{refName},{refCode},{dueInfo}', '', 'P1-8 设备与试剂台账自动生成' FROM DUAL"
                    + " WHERE NOT EXISTS (SELECT 1 FROM sys_message_template WHERE template_code = 'ASSET_EXPIRE' AND channel = 4)");
            // 文案随版本对齐（老库已插入旧版正文时覆盖）
            jdbc.update("UPDATE sys_message_template SET content = '【智能体检】{alertType}：{refName}（{refCode}），"
                    + "{dueInfo}，请及时处理。', variables = '{alertType},{refName},{refCode},{dueInfo}'"
                    + " WHERE template_code = 'ASSET_EXPIRE' AND channel = 4");
            jdbc.update("UPDATE sys_message_channel SET provider = 'LOCAL', ready = 1"
                    + " WHERE channel_code = 'SITE' AND (provider IS NULL OR provider = 'NONE' OR provider = '')");
        } catch (Exception e) {
            log.warn("ASSET-SEED 失败（消息通道/模板）: {}", e.getMessage());
        }
        log.info("ASSET-DDL 设备与试剂台账初始化完成：建表 {}/{}，站内提醒模板已就绪", ok, ddl.length);
    }

    /* ===================== 概览 ===================== */

    @GetMapping("/overview")
    @Operation(summary = "台账概览：设备/试剂/批号/提醒计数")
    public R<Map<String, Object>> overview(@RequestParam(required = false) Integer warnDays) {
        return R.ok(service.overview(warnDays == null ? 30 : warnDays));
    }

    /* ===================== 设备 ===================== */

    @GetMapping("/device/page")
    @Operation(summary = "设备分页：关键词 / 类型 / 状态 / 科室 / 到期筛选")
    public R<Map<String, Object>> devicePage(@RequestParam(required = false) String keyword,
                                             @RequestParam(required = false) String deviceType,
                                             @RequestParam(required = false) Integer status,
                                             @RequestParam(required = false) String deptName,
                                             @RequestParam(required = false) String due,
                                             @RequestParam(required = false) Integer pageNum,
                                             @RequestParam(required = false) Integer pageSize) {
        return R.ok(service.devicePage(keyword, deviceType, status, deptName, due,
                pageNum == null ? 1 : pageNum, pageSize == null ? 20 : pageSize));
    }

    @GetMapping("/device/{id}")
    @Operation(summary = "设备详情（含校准维保记录）")
    public R<Map<String, Object>> deviceDetail(@PathVariable Long id) {
        try {
            return R.ok(service.deviceDetail(id));
        } catch (IllegalArgumentException e) {
            return R.fail("40400", e.getMessage());
        }
    }

    @GetMapping("/device/next-code")
    @Operation(summary = "预览下一个设备编号")
    public R<Map<String, Object>> nextDeviceCode() {
        return R.ok(Map.of("deviceCode", service.nextDeviceCode()));
    }

    @PostMapping("/device/save")
    @Operation(summary = "新增 / 修改设备档案")
    public R<Map<String, Object>> deviceSave(@RequestBody Map<String, Object> body) {
        try {
            return R.ok(service.deviceSave(body, operator()));
        } catch (Exception e) {
            return R.fail("40000", message(e));
        }
    }

    @PostMapping("/device/status")
    @Operation(summary = "设备状态：1在用 2停用 3维修中 4报废")
    public R<Integer> deviceStatus(@RequestBody Map<String, Object> body) {
        try {
            return R.ok(service.deviceStatus(ids(body.get("deviceIds")), intOf(body.get("status"), 1)));
        } catch (IllegalArgumentException e) {
            return R.fail("40000", e.getMessage());
        }
    }

    @PostMapping("/device/delete")
    @Operation(summary = "删除设备（连同记录与提醒）")
    public R<Integer> deviceDelete(@RequestBody Map<String, Object> body) {
        try {
            return R.ok(service.deviceDelete(ids(body.get("deviceIds"))));
        } catch (IllegalArgumentException e) {
            return R.fail("40000", e.getMessage());
        }
    }

    @GetMapping("/device/options")
    @Operation(summary = "设备下拉（关键词远程检索）")
    public R<List<Map<String, Object>>> deviceOptions(@RequestParam(required = false) String keyword) {
        return R.ok(service.deviceOptions(keyword));
    }

    @GetMapping("/device/{id}/records")
    @Operation(summary = "设备校准/维保/维修记录")
    public R<List<Map<String, Object>>> deviceRecords(@PathVariable Long id) {
        return R.ok(service.deviceRecords(id));
    }

    @PostMapping("/device/record/save")
    @Operation(summary = "登记校准 / 维保 / 维修，自动回填设备下次日期")
    public R<Map<String, Object>> deviceRecordSave(@RequestBody Map<String, Object> body) {
        try {
            return R.ok(service.deviceRecordSave(body, operator()));
        } catch (IllegalArgumentException e) {
            return R.fail("40000", e.getMessage());
        }
    }

    @PostMapping("/device/record/delete")
    @Operation(summary = "删除设备记录")
    public R<Boolean> deviceRecordDelete(@RequestBody Map<String, Object> body) {
        service.deviceRecordDelete(lngOf(body.get("recordId")));
        return R.ok(true);
    }

    /* ===================== 试剂 ===================== */

    @GetMapping("/reagent/page")
    @Operation(summary = "试剂分页：关键词 / 状态 / 效期窗口")
    public R<Map<String, Object>> reagentPage(@RequestParam(required = false) String keyword,
                                              @RequestParam(required = false) Integer status,
                                              @RequestParam(required = false) String expire,
                                              @RequestParam(required = false) Integer pageNum,
                                              @RequestParam(required = false) Integer pageSize) {
        return R.ok(service.reagentPage(keyword, status, expire,
                pageNum == null ? 1 : pageNum, pageSize == null ? 20 : pageSize));
    }

    @GetMapping("/reagent/{id}")
    @Operation(summary = "试剂详情（含批号列表）")
    public R<Map<String, Object>> reagentDetail(@PathVariable Long id) {
        try {
            return R.ok(service.reagentDetail(id));
        } catch (IllegalArgumentException e) {
            return R.fail("40400", e.getMessage());
        }
    }

    @GetMapping("/reagent/next-code")
    @Operation(summary = "预览下一个试剂编码")
    public R<Map<String, Object>> nextReagentCode() {
        return R.ok(Map.of("reagentCode", service.nextReagentCode()));
    }

    @PostMapping("/reagent/save")
    @Operation(summary = "新增 / 修改试剂档案")
    public R<Map<String, Object>> reagentSave(@RequestBody Map<String, Object> body) {
        try {
            return R.ok(service.reagentSave(body));
        } catch (Exception e) {
            return R.fail("40000", message(e));
        }
    }

    @PostMapping("/reagent/status")
    @Operation(summary = "试剂启用 / 停用")
    public R<Integer> reagentStatus(@RequestBody Map<String, Object> body) {
        try {
            return R.ok(service.reagentStatus(ids(body.get("reagentIds")), intOf(body.get("status"), 1)));
        } catch (IllegalArgumentException e) {
            return R.fail("40000", e.getMessage());
        }
    }

    @PostMapping("/reagent/delete")
    @Operation(summary = "删除试剂（连同批号、流水与提醒）")
    public R<Integer> reagentDelete(@RequestBody Map<String, Object> body) {
        try {
            return R.ok(service.reagentDelete(ids(body.get("reagentIds"))));
        } catch (IllegalArgumentException e) {
            return R.fail("40000", e.getMessage());
        }
    }

    @GetMapping("/reagent/options")
    @Operation(summary = "试剂下拉（关键词远程检索）")
    public R<List<Map<String, Object>>> reagentOptions(@RequestParam(required = false) String keyword) {
        return R.ok(service.reagentOptions(keyword));
    }

    /* ===================== 批号与流水 ===================== */

    @GetMapping("/reagent/batches")
    @Operation(summary = "某试剂的批号列表")
    public R<List<Map<String, Object>>> reagentBatches(@RequestParam Long reagentId) {
        return R.ok(service.batchList(reagentId));
    }

    @GetMapping("/batch/page")
    @Operation(summary = "批号全局视图：效期窗口 / 状态")
    public R<Map<String, Object>> batchPage(@RequestParam(required = false) String keyword,
                                            @RequestParam(required = false) Long reagentId,
                                            @RequestParam(required = false) String expire,
                                            @RequestParam(required = false) Integer status,
                                            @RequestParam(required = false) Integer pageNum,
                                            @RequestParam(required = false) Integer pageSize) {
        return R.ok(service.batchPage(keyword, reagentId, expire, status,
                pageNum == null ? 1 : pageNum, pageSize == null ? 20 : pageSize));
    }

    @PostMapping("/batch/save")
    @Operation(summary = "新增 / 修改批号（批号 + 效期 + 库存）")
    public R<Map<String, Object>> batchSave(@RequestBody Map<String, Object> body) {
        try {
            return R.ok(service.batchSave(body, operator()));
        } catch (Exception e) {
            return R.fail("40000", message(e));
        }
    }

    @PostMapping("/batch/status")
    @Operation(summary = "批号状态：1正常 2临期 3过期 4用尽 9停用")
    public R<Integer> batchStatus(@RequestBody Map<String, Object> body) {
        try {
            return R.ok(service.batchStatus(ids(body.get("batchIds")), intOf(body.get("status"), 1)));
        } catch (IllegalArgumentException e) {
            return R.fail("40000", e.getMessage());
        }
    }

    @PostMapping("/flow/save")
    @Operation(summary = "试剂出入库：IN 入库 / OUT 出库 / RETURN 退库 / SCRAP 报废")
    public R<Map<String, Object>> flowSave(@RequestBody Map<String, Object> body) {
        try {
            return R.ok(service.flowSave(body, operator()));
        } catch (IllegalArgumentException e) {
            return R.fail("40000", e.getMessage());
        }
    }

    @GetMapping("/flow/page")
    @Operation(summary = "出入库流水分页")
    public R<Map<String, Object>> flowPage(@RequestParam(required = false) String keyword,
                                           @RequestParam(required = false) Long batchId,
                                           @RequestParam(required = false) Long reagentId,
                                           @RequestParam(required = false) String flowType,
                                           @RequestParam(required = false) Integer pageNum,
                                           @RequestParam(required = false) Integer pageSize) {
        return R.ok(service.flowPage(keyword, batchId, reagentId, flowType,
                pageNum == null ? 1 : pageNum, pageSize == null ? 20 : pageSize));
    }

    /* ===================== 临期提醒 ===================== */

    @GetMapping("/alert/list")
    @Operation(summary = "提醒台账：按状态 / 类型")
    public R<List<Map<String, Object>>> alertList(@RequestParam(required = false) Integer status,
                                                  @RequestParam(required = false) String alertType,
                                                  @RequestParam(required = false) Integer limit) {
        return R.ok(service.alertList(status == null ? 0 : status, alertType, limit == null ? 500 : limit));
    }

    @PostMapping("/alert/scan")
    @Operation(summary = "扫描生成临期提醒（设备校准/维保、试剂效期/库存）并按站内通道推送")
    public R<Map<String, Object>> alertScan(@RequestBody(required = false) Map<String, Object> body) {
        Map<String, Object> safe = body == null ? Map.of() : body;
        try {
            return R.ok(service.alertScan(intOf(safe.get("warnDays"), 30), operator()));
        } catch (Exception e) {
            return R.fail("40000", message(e));
        }
    }

    @PostMapping("/alert/handle")
    @Operation(summary = "处理提醒：1 已处理 / 2 已忽略 / 0 重新打开")
    public R<Integer> alertHandle(@RequestBody Map<String, Object> body) {
        try {
            return R.ok(service.alertHandle(ids(body.get("alertIds")), intOf(body.get("status"), 1),
                    str(body.get("remark")), operator()));
        } catch (IllegalArgumentException e) {
            return R.fail("40000", e.getMessage());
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
        if (m.contains("Duplicate entry")) return "编号或批号已存在，请检查后重试";
        return m.length() > 200 ? m.substring(0, 200) : m;
    }

    private static List<Long> ids(Object raw) {
        List<Long> out = new ArrayList<>();
        if (raw instanceof List<?> list) {
            for (Object o : list) {
                long v = lngOf(o);
                if (v > 0) out.add(v);
            }
        } else if (raw instanceof String s && !s.isBlank()) {
            for (String p : s.split(",")) {
                long v = lngOf(p);
                if (v > 0) out.add(v);
            }
        } else if (raw != null) {
            long v = lngOf(raw);
            if (v > 0) out.add(v);
        }
        return out;
    }

    private static long lngOf(Object o) {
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

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }
}
