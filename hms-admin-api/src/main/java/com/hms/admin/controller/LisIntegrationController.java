package com.hms.admin.controller;

import com.hms.common.core.R;
import com.hms.common.util.SnowflakeIdWorker;
import com.hms.security.context.LoginUser;
import com.hms.security.context.LoginUserContext;
import com.hms.service.openapi.LisIntegrationService;
import com.hms.service.openapi.OpenApiReceiveService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.*;

/**
 * LIS / PACS 接口对接（P1-6）：外部项目编码映射、报文日志、失败补偿队列、接入密钥。
 *
 * <p>对外回传入口在 {@code OpenApiController}（/open/**，AppKey 签名鉴权），
 * 本控制器负责管理台配置与链路自检。</p>
 *
 * @author hms
 */
@Slf4j
@Tag(name = "LIS/PACS 接口对接", description = "编码映射、报文日志、失败补偿、接入密钥")
@RestController
@RequestMapping("/admin/v2/lis")
public class LisIntegrationController {

    private static final long DEFAULT_INSTITUTION = 1000000000000000001L;

    /** 需要给存量表补的列：表 → [列, DDL 片段] */
    private static final Map<String, String[][]> ADD_COLUMNS = new LinkedHashMap<>();

    static {
        ADD_COLUMNS.put("sys_app_key", new String[][]{
                {"institution_id", "ALTER TABLE sys_app_key ADD COLUMN institution_id BIGINT NULL COMMENT '对接机构'"},
                {"system_code", "ALTER TABLE sys_app_key ADD COLUMN system_code VARCHAR(16) NULL COMMENT 'LIS/PACS/HIS/DEVICE'"},
                {"app_name", "ALTER TABLE sys_app_key ADD COLUMN app_name VARCHAR(64) NULL COMMENT '接入名称'"},
                {"last_used_at", "ALTER TABLE sys_app_key ADD COLUMN last_used_at DATETIME NULL COMMENT '最近调用时间'"},
                {"call_count", "ALTER TABLE sys_app_key ADD COLUMN call_count BIGINT NOT NULL DEFAULT 0 COMMENT '累计调用次数'"}
        });
        ADD_COLUMNS.put("api_receive_log", new String[][]{
                {"app_key", "ALTER TABLE api_receive_log ADD COLUMN app_key VARCHAR(64) NULL COMMENT '调用方AppKey'"},
                {"system_code", "ALTER TABLE api_receive_log ADD COLUMN system_code VARCHAR(16) NULL COMMENT '外部系统'"},
                {"idempotent_key", "ALTER TABLE api_receive_log ADD COLUMN idempotent_key VARCHAR(160) NULL COMMENT '幂等键'"}
        });
    }

    private final JdbcTemplate jdbc;
    private final LisIntegrationService lisService;
    private final OpenApiReceiveService receiveLogService;
    private final SnowflakeIdWorker idWorker = new SnowflakeIdWorker();

    public LisIntegrationController(JdbcTemplate jdbc, LisIntegrationService lisService,
                                   OpenApiReceiveService receiveLogService) {
        this.jdbc = jdbc;
        this.lisService = lisService;
        this.receiveLogService = receiveLogService;
    }

    /**
     * 启动自举：建映射表/补偿表，补齐存量表列（幂等）。
     */
    @PostConstruct
    public void bootstrap() {
        int ok = 0;
        int total = 0;
        try {
            for (Map.Entry<String, String[][]> en : ADD_COLUMNS.entrySet()) {
                for (String[] col : en.getValue()) {
                    total++;
                    Integer exists = jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.COLUMNS"
                            + " WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME=? AND COLUMN_NAME=?",
                            Integer.class, en.getKey(), col[0]);
                    if (exists != null && exists > 0) {
                        ok++;
                        continue;
                    }
                    try {
                        jdbc.execute(col[1]);
                        ok++;
                    } catch (Exception e) {
                        log.warn("[LIS-DDL] 补列失败 {}: {}", col[0], e.getMessage());
                    }
                }
            }
            org.springframework.core.io.Resource res = new ClassPathResource("lis-upgrade.sql");
            if (res.exists()) {
                StringBuilder sb = new StringBuilder();
                try (BufferedReader br = new BufferedReader(
                        new InputStreamReader(res.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    boolean first = true;
                    while ((line = br.readLine()) != null) {
                        if (first && line.startsWith("\uFEFF")) {
                            line = line.substring(1);
                        }
                        first = false;
                        sb.append(line).append('\n');
                    }
                }
                for (String stmt : sb.toString().split(";")) {
                    StringBuilder buf = new StringBuilder();
                    for (String sline : stmt.split("\n")) {
                        if (sline.trim().startsWith("--")) {
                            continue;
                        }
                        buf.append(sline).append('\n');
                    }
                    String sql = buf.toString().trim();
                    if (sql.isEmpty()) {
                        continue;
                    }
                    total++;
                    try {
                        jdbc.execute(sql);
                        ok++;
                    } catch (Exception e) {
                        log.warn("[LIS-DDL] 语句失败: {} | {}", e.getMessage(), sql);
                    }
                }
            }
            log.info("[LIS-DDL] 接口对接结构就绪，执行 {}/{} 条语句", ok, total);
        } catch (Exception e) {
            log.warn("[LIS-DDL] 自举异常: {}", e.getMessage());
        }
    }

    // ==================== 看板 ====================

    /**
     * 对接看板：映射数、未映射项目数、今日报文/失败、待重试、密钥数。
     */
    @GetMapping("/overview")
    @Operation(summary = "接口对接看板")
    public R<Map<String, Object>> overview() {
        return R.ok(lisService.overview());
    }

    // ==================== 编码映射 ====================

    /**
     * 映射分页。
     */
    @GetMapping("/map/page")
    @Operation(summary = "项目编码映射分页")
    public R<Map<String, Object>> mapPage(@RequestParam(required = false) String keyword,
                                          @RequestParam(required = false) String systemCode,
                                          @RequestParam(defaultValue = "1") int page,
                                          @RequestParam(defaultValue = "20") int size) {
        long[] total = new long[1];
        List<Map<String, Object>> list = lisService.pageMaps(keyword, systemCode, page, size, total);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("list", list);
        m.put("total", total[0]);
        return R.ok(m);
    }

    /**
     * 新增/更新映射。
     */
    @PostMapping("/map/save")
    @Operation(summary = "保存编码映射")
    public R<Long> mapSave(@RequestBody Map<String, Object> body) {
        Long id = lisService.saveMap(body);
        writeLog("保存编码映射", String.valueOf(body.get("outCode")));
        return R.ok(id);
    }

    /**
     * 删除映射。
     */
    @DeleteMapping("/map/{id}")
    @Operation(summary = "删除编码映射")
    public R<Boolean> mapDelete(@PathVariable Long id) {
        lisService.deleteMap(id);
        writeLog("删除编码映射", String.valueOf(id));
        return R.ok(true);
    }

    /**
     * 自动匹配：外部编码与体检项目编码相同的一键建映射。
     */
    @PostMapping("/map/auto-match")
    @Operation(summary = "自动匹配编码")
    public R<Integer> autoMatch(@RequestParam(required = false) String systemCode) {
        int n = lisService.autoMatch(systemCode);
        writeLog("自动匹配编码", n + " 条");
        return R.ok(n);
    }

    /**
     * 体检项目候选（供映射下拉检索）。
     */
    @GetMapping("/map/item-candidates")
    @Operation(summary = "体检项目候选")
    public R<List<Map<String, Object>>> itemCandidates(@RequestParam(required = false) String keyword,
                                                       @RequestParam(defaultValue = "20") int size) {
        StringBuilder sql = new StringBuilder("SELECT id, item_code, item_name, unit, result_type FROM pe_exam_item"
                + " WHERE IFNULL(status_flag,1)=1 ");
        List<Object> args = new ArrayList<>();
        if (keyword != null && !keyword.isBlank()) {
            sql.append(" AND (item_code LIKE ? OR item_name LIKE ?) ");
            args.add("%" + keyword.trim() + "%");
            args.add("%" + keyword.trim() + "%");
        }
        sql.append(" ORDER BY item_code LIMIT ?");
        args.add(Math.min(Math.max(size, 1), 100));
        return R.ok(jdbc.queryForList(sql.toString(), args.toArray()));
    }

    // ==================== 报文日志 ====================

    /**
     * 报文日志分页。
     */
    @GetMapping("/log/page")
    @Operation(summary = "报文日志分页")
    public R<Map<String, Object>> logPage(@RequestParam(required = false) String apiCode,
                                          @RequestParam(required = false) String keyword,
                                          @RequestParam(defaultValue = "1") int page,
                                          @RequestParam(defaultValue = "20") int size) {
        long[] total = new long[1];
        List<Map<String, Object>> list = lisService.pageLogs(apiCode, keyword, page, size, total);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("list", list);
        m.put("total", total[0]);
        return R.ok(m);
    }

    /**
     * 报文详情。
     */
    @GetMapping("/log/{id}")
    @Operation(summary = "报文详情")
    public R<Map<String, Object>> logDetail(@PathVariable Long id) {
        return R.ok(lisService.logDetail(id));
    }

    // ==================== 失败补偿 ====================

    /**
     * 补偿任务分页。
     */
    @GetMapping("/retry/page")
    @Operation(summary = "补偿任务分页")
    public R<Map<String, Object>> retryPage(@RequestParam(required = false) String status,
                                            @RequestParam(required = false) String keyword,
                                            @RequestParam(defaultValue = "1") int page,
                                            @RequestParam(defaultValue = "20") int size) {
        long[] total = new long[1];
        List<Map<String, Object>> list = lisService.pageRetry(status, keyword, page, size, total);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("list", list);
        m.put("total", total[0]);
        return R.ok(m);
    }

    /**
     * 重试一条补偿任务。
     */
    @PostMapping("/retry/{id}")
    @Operation(summary = "重试补偿任务")
    public R<Map<String, Object>> retry(@PathVariable Long id) {
        Map<String, Object> r = lisService.retryOne(id);
        writeLog("重试补偿任务", String.valueOf(id) + " → " + r.get("message"));
        return R.ok(r);
    }

    /**
     * 放弃（忽略）一条补偿任务。
     */
    @PostMapping("/retry/{id}/ignore")
    @Operation(summary = "忽略补偿任务")
    public R<Boolean> ignore(@PathVariable Long id) {
        lisService.ignore(id);
        writeLog("忽略补偿任务", String.valueOf(id));
        return R.ok(true);
    }

    // ==================== 接入密钥 ====================

    /**
     * 密钥列表（不返回明文 secret，只给前缀掩码）。
     */
    @GetMapping("/appkey/list")
    @Operation(summary = "接入密钥列表")
    public R<List<Map<String, Object>>> appKeys() {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT k.id, k.app_key, k.app_name, k.system_code, k.institution_id, k.ip_whitelist, k.status,"
                        + " k.rotate_at, k.last_used_at, k.call_count, k.app_secret_old IS NOT NULL AS rotating"
                        + " FROM sys_app_key k ORDER BY k.id");
        rows.forEach(r -> r.remove("app_secret"));
        return R.ok(rows);
    }

    /**
     * 新增密钥（返回一次明文 secret）或轮换既有密钥（旧 secret 保留 24 小时）。
     */
    @PostMapping("/appkey/save")
    @Operation(summary = "新增或轮换接入密钥")
    public R<Map<String, Object>> appKeySave(@RequestBody Map<String, Object> body) {
        Object idObj = body.get("id");
        String secret = randomSecret();
        Map<String, Object> out = new LinkedHashMap<>();
        if (idObj == null || String.valueOf(idObj).isBlank()) {
            String appKey = body.get("appKey") == null || String.valueOf(body.get("appKey")).isBlank()
                    ? "hms" + (100000 + new SecureRandom().nextInt(899999)) : String.valueOf(body.get("appKey")).trim();
            Integer dup = jdbc.queryForObject("SELECT COUNT(*) FROM sys_app_key WHERE app_key=?", Integer.class, appKey);
            if (dup != null && dup > 0) {
                throw new IllegalArgumentException("AppKey 已存在：" + appKey);
            }
            Long id = idWorker.nextId();
            String systemCode = body.get("systemCode") == null ? "LIS" : String.valueOf(body.get("systemCode"));
            Long institutionId = body.get("institutionId") == null
                    ? DEFAULT_INSTITUTION : Long.parseLong(String.valueOf(body.get("institutionId")));
            jdbc.update("INSERT INTO sys_app_key (id, app_key, app_secret, app_secret_old, rotate_at, ip_whitelist,"
                            + " status, institution_id, system_code, app_name, call_count) VALUES (?,?,?,NULL,NULL,?,1,?,?,?,0)",
                    id, appKey, secret, body.get("ipWhitelist") == null ? null : String.valueOf(body.get("ipWhitelist")),
                    institutionId, systemCode, body.get("appName") == null ? null : String.valueOf(body.get("appName")));
            out.put("id", id);
            out.put("appKey", appKey);
            out.put("appSecret", secret);
            out.put("mode", "create");
        } else {
            Long id = Long.parseLong(String.valueOf(idObj));
            jdbc.update("UPDATE sys_app_key SET app_secret_old=app_secret, app_secret=?, rotate_at=NOW() WHERE id=?",
                    secret, id);
            out.put("id", id);
            out.put("appSecret", secret);
            out.put("mode", "rotate");
        }
        writeLog("接入密钥变更", out.get("mode") + " " + out.get("appKey"));
        return R.ok(out);
    }

    /**
     * 启用/停用密钥。
     */
    @PostMapping("/appkey/{id}/toggle")
    @Operation(summary = "启停接入密钥")
    public R<Boolean> appKeyToggle(@PathVariable Long id, @RequestParam int status) {
        jdbc.update("UPDATE sys_app_key SET status=? WHERE id=?", status == 1 ? 1 : 0, id);
        writeLog("接入密钥启停", id + " → " + status);
        return R.ok(true);
    }

    // ==================== 链路自检 ====================

    /**
     * 链路自检：取一个启用密钥，按签名算法构造一条回传报文直接喂给回传服务，验证解析与落库。
     */
    @PostMapping("/selftest")
    @Operation(summary = "回传链路自检")
    public R<Map<String, Object>> selftest(@RequestBody(required = false) Map<String, Object> body) {
        List<Map<String, Object>> keys = jdbc.queryForList(
                "SELECT id, app_key, app_secret, system_code, institution_id FROM sys_app_key WHERE status=1 LIMIT 1");
        Map<String, Object> out = new LinkedHashMap<>();
        if (keys.isEmpty()) {
            out.put("ok", false);
            out.put("message", "还没有启用的接入密钥，请先在「接入密钥」页签新增");
            return R.ok(out);
        }
        Map<String, Object> key = keys.get(0);
        String visitNo = body != null && body.get("visitNo") != null
                ? String.valueOf(body.get("visitNo")) : pickVisitNo();
        if (visitNo == null) {
            out.put("ok", false);
            out.put("message", "库里没有可用体检号，请先登记一个人员再自检");
            return R.ok(out);
        }
        String itemCode = body != null && body.get("itemCode") != null
                ? String.valueOf(body.get("itemCode")) : pickItemCode();
        if (itemCode == null) {
            out.put("ok", false);
            out.put("message", "库里没有启用的体检项目");
            return R.ok(out);
        }
        String value = body != null && body.get("value") != null ? String.valueOf(body.get("value")) : "5.6";
        String payload = "{\"visitNo\":\"" + visitNo + "\",\"items\":[{\"outItemCode\":\"" + itemCode
                + "\",\"value\":\"" + value + "\",\"resultTime\":\"" + LocalDateTime.now().withNano(0) + "\"}]}";
        String timestamp = String.valueOf(System.currentTimeMillis() / 1000);
        String nonce = UUID.randomUUID().toString().replace("-", "");
        String sign = sha256(String.valueOf(key.get("app_key")) + timestamp + nonce + payload
                + String.valueOf(key.get("app_secret")));
        long start = System.currentTimeMillis();
        Map<String, Object> received = lisService.receiveResults(
                key.get("system_code") == null ? "LIS" : String.valueOf(key.get("system_code")),
                ((Number) key.get("institution_id")).longValue(), payload);
        receiveLogService.log(((Number) key.get("institution_id")).longValue(), "LIS_RESULT", payload,
                toJson(received), System.currentTimeMillis() - start,
                ((Number) received.get("success")).intValue() > 0);
        out.put("ok", ((Number) received.get("success")).intValue() > 0);
        out.put("visitNo", visitNo);
        out.put("itemCode", itemCode);
        out.put("sign", sign.substring(0, 12) + "…");
        out.put("timestamp", timestamp);
        out.put("nonce", nonce);
        out.put("result", received);
        out.put("message", ((Number) received.get("success")).intValue() > 0
                ? "自检成功：报文已按映射解析并写入结果" : "自检失败：请检查编码映射");
        return R.ok(out);
    }

    // ==================== 内部 ====================

    private String pickVisitNo() {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT pe_no FROM pe_person WHERE IFNULL(is_deleted,0)=0 AND pe_no IS NOT NULL"
                        + " ORDER BY person_id DESC LIMIT 1");
        return rows.isEmpty() ? null : String.valueOf(rows.get(0).get("pe_no"));
    }

    private String pickItemCode() {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT item_code FROM pe_exam_item WHERE IFNULL(status_flag,1)=1 ORDER BY item_code LIMIT 1");
        return rows.isEmpty() ? null : String.valueOf(rows.get(0).get("item_code"));
    }

    private static final com.fasterxml.jackson.databind.ObjectMapper JSON =
            new com.fasterxml.jackson.databind.ObjectMapper();

    /**
     * 对象转 JSON 文本（日志里存可读报文，不用 Map.toString）。
     */
    private static String toJson(Object obj) {
        try {
            return JSON.writeValueAsString(obj);
        } catch (Exception e) {
            return String.valueOf(obj);
        }
    }

    private static String randomSecret() {        byte[] buf = new byte[16];
        new SecureRandom().nextBytes(buf);
        StringBuilder sb = new StringBuilder();
        for (byte b : buf) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }

    private static String sha256(String input) {
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : bytes) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    private void writeLog(String action, String detail) {
        try {
            LoginUser u = LoginUserContext.get();
            jdbc.update("INSERT INTO sys_oper_log (id, institution_id, user_id, user_name, module, action,"
                            + " request_uri, ip, result_code, created_at) VALUES (?,?,?,?,?,?,?,?,?,NOW())",
                    idWorker.nextId(), DEFAULT_INSTITUTION, u == null || u.getUserId() == null ? 0L : u.getUserId(),
                    u == null ? "system" : u.getUsername(), "LIS_INTEGRATION", action,
                    "/admin/v2/lis", null, 0);
        } catch (Exception e) {
            log.debug("操作日志写入失败: {}", e.getMessage());
        }
    }
}
