package com.hms.admin.controller;

import com.hms.common.core.BizCode;
import com.hms.common.core.R;
import com.hms.common.exception.BizException;
import com.hms.dao.entity.AppKey;
import com.hms.service.openapi.ApiAuthService;
import com.hms.service.openapi.LisIntegrationService;
import com.hms.service.openapi.OpenApiReceiveService;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 对外接口：LIS/PACS 结果回传、危急值回传、项目字典、患者查询、预约回调。
 *
 * <p>全部接口需 AppKey+签名鉴权（{@link ApiAuthService}：SHA-256 签名、时间戳 5 分钟容差、
 * nonce 防重放、IP 白名单、双密钥轮换）；报文落 {@code api_receive_log}；
 * 结果按「体检号 + 外部项目编码」经 {@code pe_api_item_map} 解析后写入 {@code exam_result}，
 * 幂等键 visit_id + item_id；解析失败逐条返回原因并进 {@code pe_api_retry_task} 补偿队列。</p>
 *
 * @author hms
 */
@Slf4j
@RestController
@RequestMapping("/open")
public class OpenApiController {

    /** 报文未携带机构时的兜底机构。 */
    private static final long DEFAULT_INSTITUTION = 1000000000000000001L;

    private final ApiAuthService authService;
    private final LisIntegrationService lisService;
    private final OpenApiReceiveService receiveLogService;
    private final JdbcTemplate jdbc;

    /**
     * 构造控制器。
     */
    public OpenApiController(ApiAuthService authService, LisIntegrationService lisService,
                             OpenApiReceiveService receiveLogService, JdbcTemplate jdbc) {
        this.authService = authService;
        this.lisService = lisService;
        this.receiveLogService = receiveLogService;
        this.jdbc = jdbc;
    }

    /**
     * LIS 结果回传（单条/批量）。
     */
    @PostMapping("/lis/result")
    @Operation(summary = "LIS结果回传", description = "AppKey签名鉴权，按体检号+外部项目编码解析后幂等落库")
    public R<Map<String, Object>> lisResult(@RequestBody String body, HttpServletRequest request) {
        long start = System.currentTimeMillis();
        AppKey key = authService.authenticate(request, body);
        Long institutionId = institutionOf(key);
        String systemCode = systemOf(key, "LIS");
        try {
            Map<String, Object> received = lisService.receiveResults(systemCode, institutionId, body);
            touchKey(key);
            receiveLogService.log(institutionId, "LIS_RESULT", body, toJson(received),
                    System.currentTimeMillis() - start, isAllOk(received));
            return R.ok(received);
        } catch (Exception e) {
            receiveLogService.log(institutionId, "LIS_RESULT", body, e.getMessage(),
                    System.currentTimeMillis() - start, false);
            throw new BizException(BizCode.EXTERNAL_ERROR, "结果回传处理失败：" + e.getMessage());
        }
    }

    /**
     * 危急值回传：按同一入口落库，异常标志由参考范围/文本判定为危急时直接置 CRITICAL。
     */
    @PostMapping("/lis/critical")
    @Operation(summary = "危急值回传")
    public R<Map<String, Object>> lisCritical(@RequestBody String body, HttpServletRequest request) {
        long start = System.currentTimeMillis();
        AppKey key = authService.authenticate(request, body);
        Long institutionId = institutionOf(key);
        String systemCode = systemOf(key, "LIS");
        try {
            Map<String, Object> received = lisService.receiveResults(systemCode, institutionId, body);
            touchKey(key);
            receiveLogService.log(institutionId, "LIS_CRITICAL", body, toJson(received),
                    System.currentTimeMillis() - start, isAllOk(received));
            return R.ok(received);
        } catch (Exception e) {
            receiveLogService.log(institutionId, "LIS_CRITICAL", body, e.getMessage(),
                    System.currentTimeMillis() - start, false);
            throw new BizException(BizCode.EXTERNAL_ERROR, "危急值回传失败：" + e.getMessage());
        }
    }

    /**
     * PACS 影像报告回传：报文带体检号 + 检查项目外部编码 + 报告文本，落 exam_result.report_text。
     */
    @PostMapping("/pacs/report")
    @Operation(summary = "PACS报告回传")
    public R<Map<String, Object>> pacsReport(@RequestBody String body, HttpServletRequest request) {
        long start = System.currentTimeMillis();
        AppKey key = authService.authenticate(request, body);
        Long institutionId = institutionOf(key);
        String systemCode = systemOf(key, "PACS");
        try {
            Map<String, Object> received = lisService.receiveResults(systemCode, institutionId, body);
            touchKey(key);
            receiveLogService.log(institutionId, "PACS_REPORT", body, toJson(received),
                    System.currentTimeMillis() - start, isAllOk(received));
            return R.ok(received);
        } catch (Exception e) {
            receiveLogService.log(institutionId, "PACS_REPORT", body, e.getMessage(),
                    System.currentTimeMillis() - start, false);
            throw new BizException(BizCode.EXTERNAL_ERROR, "影像报告回传失败：" + e.getMessage());
        }
    }

    /**
     * 项目字典同步：返回启用项目及其外部编码映射，供 LIS/PACS 侧建对照。
     */
    @GetMapping("/item/list")
    @Operation(summary = "项目字典同步")
    public R<Map<String, Object>> itemList(HttpServletRequest request,
                                           @RequestParam(required = false) String keyword,
                                           @RequestParam(defaultValue = "1") int page,
                                           @RequestParam(defaultValue = "100") int size) {
        AppKey key = authService.authenticate(request, "");
        String systemCode = systemOf(key, "LIS");
        StringBuilder where = new StringBuilder(" WHERE IFNULL(i.status_flag,1)=1 ");
        List<Object> args = new ArrayList<>();
        if (keyword != null && !keyword.isBlank()) {
            where.append(" AND (i.item_code LIKE ? OR i.item_name LIKE ?) ");
            args.add("%" + keyword.trim() + "%");
            args.add("%" + keyword.trim() + "%");
        }
        Integer total = jdbc.queryForObject("SELECT COUNT(*) FROM pe_exam_item i " + where, Integer.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(Math.min(Math.max(size, 1), 500));
        pageArgs.add((Math.max(page, 1) - 1) * Math.min(Math.max(size, 1), 500));
        List<Map<String, Object>> list = jdbc.queryForList(
                "SELECT i.item_code, i.item_name, m.out_code AS outCode, i.result_type, i.unit, i.ref_range,"
                        + " i.dept_name FROM pe_exam_item i"
                        + " LEFT JOIN pe_api_item_map m ON m.item_code=i.item_code AND m.system_code=? "
                        + where + " ORDER BY i.item_code LIMIT ? OFFSET ?",
                prepend(systemCode, pageArgs));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("systemCode", systemCode);
        out.put("total", total == null ? 0 : total);
        out.put("list", list);
        return R.ok(out);
    }

    /**
     * 患者信息查询（供 HIS / 自助机调用）：体检号、身份证号、手机号任一带一个。
     */
    @PostMapping("/patient/query")
    @Operation(summary = "患者信息查询")
    public R<Map<String, Object>> patientQuery(@RequestBody String body, HttpServletRequest request) {
        AppKey key = authService.authenticate(request, body);
        String visitNo = jsonValue(body, "visitNo", "peNo");
        String idCard = jsonValue(body, "idCardNo", "idCard");
        String phone = jsonValue(body, "phone");
        if (visitNo == null && idCard == null && phone == null) {
            throw new BizException(BizCode.PARAM_ERROR, "visitNo / idCardNo / phone 至少提供一个");
        }
        StringBuilder sql = new StringBuilder("SELECT person_id, pe_no, name, sex_flag, age, birthday, id_card_no,"
                + " phone, work_unit, unit_code, exam_date, report_status FROM pe_person WHERE IFNULL(is_deleted,0)=0 ");
        List<Object> args = new ArrayList<>();
        if (visitNo != null) {
            sql.append(" AND pe_no=? ");
            args.add(visitNo);
        } else if (idCard != null) {
            sql.append(" AND id_card_no=? ");
            args.add(idCard);
        } else {
            sql.append(" AND phone=? ");
            args.add(phone);
        }
        sql.append(" ORDER BY person_id DESC LIMIT 20");
        List<Map<String, Object>> rows = jdbc.queryForList(sql.toString(), args.toArray());
        touchKey(key);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", rows.size());
        out.put("list", rows);
        return R.ok(out);
    }

    /**
     * 预约状态回调：外部排期系统改约/取消后同步体检系统预约单状态。
     */
    @PostMapping("/appointment/callback")
    @Operation(summary = "预约状态回调")
    public R<Map<String, Object>> appointmentCallback(@RequestBody String body, HttpServletRequest request) {
        long start = System.currentTimeMillis();
        AppKey key = authService.authenticate(request, body);
        String applyNo = jsonValue(body, "applyNo", "appointmentNo", "appointNo");
        String visitNo = jsonValue(body, "visitNo", "peNo");
        String status = jsonValue(body, "status", "appointStatus");
        if ((applyNo == null && visitNo == null) || status == null) {
            throw new BizException(BizCode.PARAM_ERROR, "applyNo（或 visitNo）与 status 都必填");
        }
        Integer exists = jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.TABLES WHERE TABLE_SCHEMA=DATABASE()"
                + " AND TABLE_NAME='exam_appointment'", Integer.class);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("applyNo", applyNo);
        out.put("visitNo", visitNo);
        out.put("status", status);
        if (exists != null && exists > 0) {
            int n = applyNo != null
                    ? jdbc.update("UPDATE exam_appointment SET appoint_status=?, updated_at=NOW() WHERE appointment_no=?",
                            Integer.parseInt(status), applyNo)
                    : jdbc.update("UPDATE exam_appointment SET appoint_status=?, updated_at=NOW() WHERE visit_no=?",
                            Integer.parseInt(status), visitNo);
            out.put("updated", n);
            if (n == 0) {
                out.put("message", "未找到对应预约单，回调仅留痕");
            }
        } else {
            out.put("updated", 0);
            out.put("message", "本机构未启用预约模块，回调仅留痕");
        }
        touchKey(key);
        receiveLogService.log(institutionOf(key), "APPOINT_CALLBACK", body, String.valueOf(out),
                System.currentTimeMillis() - start, true);
        return R.ok(out);
    }

    /**
     * 鉴权自检：验证 AppKey 与签名是否可用。
     */
    @GetMapping("/ping")
    @Operation(summary = "接入自检")
    public R<Map<String, Object>> ping(HttpServletRequest request) {
        AppKey key = authService.authenticate(request, "");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("appKey", key.getAppKey());
        out.put("systemCode", key.getSystemCode());
        out.put("institutionId", institutionOf(key));
        out.put("serverTime", System.currentTimeMillis());
        touchKey(key);
        return R.ok(out);
    }

    // ==================== 内部 ====================

    private static Long institutionOf(AppKey key) {
        return key.getInstitutionId() == null ? DEFAULT_INSTITUTION : key.getInstitutionId();
    }

    private static String systemOf(AppKey key, String def) {
        return key.getSystemCode() == null || key.getSystemCode().isBlank() ? def : key.getSystemCode();
    }

    private static Object[] prepend(Object head, List<Object> rest) {
        List<Object> all = new ArrayList<>();
        all.add(head);
        all.addAll(rest);
        return all.toArray();
    }

    /**
     * 报文结果是否为「全部成功」：有 failed 明细即视为失败，便于报文日志与今日失败口径一致。
     */
    private static boolean isAllOk(Map<String, Object> received) {
        Object failed = received.get("failed");
        if (failed instanceof List) {
            return ((List<?>) failed).isEmpty();
        }
        return true;
    }

    /**
     * 响应体转 JSON 文本落日志（避免 Map.toString 在详情里不可读）。
     */
    private static String toJson(Object obj) {
        try {
            return MAPPER.writeValueAsString(obj);
        } catch (Exception e) {
            return String.valueOf(obj);
        }
    }

    private void touchKey(AppKey key) {
        try {
            jdbc.update("UPDATE sys_app_key SET last_used_at=NOW(), call_count=IFNULL(call_count,0)+1 WHERE id=?",
                    key.getId());
        } catch (Exception e) {
            log.debug("更新密钥调用统计失败: {}", e.getMessage());
        }
    }

    /**
     * 极简 JSON 取值（对外报文结构固定，避免为单个字段引入对象模型）。
     */
    private static String jsonValue(String body, String... keys) {
        if (body == null) {
            return null;
        }
        try {
            com.fasterxml.jackson.databind.JsonNode n = MAPPER.readTree(body);
            for (String k : keys) {
                if (n.hasNonNull(k)) {
                    return n.get(k).asText();
                }
            }
        } catch (Exception e) {
            return null;
        }
        return null;
    }

    private static final com.fasterxml.jackson.databind.ObjectMapper MAPPER =
            new com.fasterxml.jackson.databind.ObjectMapper();
}
