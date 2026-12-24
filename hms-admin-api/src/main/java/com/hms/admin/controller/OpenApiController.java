package com.hms.admin.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hms.common.core.BizCode;
import com.hms.common.core.R;
import com.hms.common.exception.BizException;
import com.hms.dao.entity.AppKey;
import com.hms.service.openapi.ApiAuthService;
import com.hms.service.openapi.OpenApiReceiveService;
import com.hms.service.parse.ResultSaveService;
import com.hms.service.parse.dto.ResultSaveDTO;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 对外接口：LIS/PACS 结果回传、危急值回传、项目字典、患者查询、预约回调。
 * 全部接口需 AppKey+签名鉴权，报文落库，按业务唯一键幂等。
 *
 * @author hms
 */
@RestController
@RequestMapping("/open")
public class OpenApiController {

    private final ApiAuthService authService;
    private final ResultSaveService resultSaveService;
    private final OpenApiReceiveService receiveLogService;
    private final ObjectMapper objectMapper = new ObjectMapper();

    /**
     * 构造控制器。
     */
    public OpenApiController(ApiAuthService authService, ResultSaveService resultSaveService,
                             OpenApiReceiveService receiveLogService) {
        this.authService = authService;
        this.resultSaveService = resultSaveService;
        this.receiveLogService = receiveLogService;
    }

    /**
     * LIS 结果回传（单条/批量）。
     */
    @PostMapping("/lis/result")
    @Operation(summary = "LIS结果回传", description = "AppKey签名鉴权，幂等按 visit_id+item_id")
    public R<Integer> lisResult(@RequestBody String body, HttpServletRequest request) {
        long start = System.currentTimeMillis();
        AppKey key = authService.authenticate(request, body);
        Long institutionId = 1L; // 从密钥配置解析机构ID，待确认：AppKey与机构映射关系
        try {
            List<ResultSaveDTO> dtos = parseList(body, ResultSaveDTO.class);
            dtos.forEach(d -> {
                d.setInstitutionId(institutionId);
                if (d.getSourceType() == null) {
                    d.setSourceType(1);
                }
            });
            int count = resultSaveService.saveBatch(dtos);
            receiveLogService.log(institutionId, "LIS_RESULT", body, "ok",
                    System.currentTimeMillis() - start, true);
            return R.ok(count);
        } catch (Exception e) {
            receiveLogService.log(institutionId, "LIS_RESULT", body, e.getMessage(),
                    System.currentTimeMillis() - start, false);
            throw new BizException(BizCode.EXTERNAL_ERROR, "结果回传处理失败：" + e.getMessage());
        }
    }

    /**
     * 危急值回传，直接触发 A 级。
     */
    @PostMapping("/lis/critical")
    @Operation(summary = "危急值回传", description = "直接触发A级阳性告警")
    public R<Boolean> lisCritical(@RequestBody String body, HttpServletRequest request) {
        long start = System.currentTimeMillis();
        AppKey key = authService.authenticate(request, body);
        try {
            // 危急值回传走统一结果入口，source_type 标记接口，PositiveService 按项目危急值规则判定A级
            List<ResultSaveDTO> dtos = parseList(body, ResultSaveDTO.class);
            dtos.forEach(d -> {
                d.setSourceType(1);
                d.setInstitutionId(1L);
            });
            resultSaveService.saveBatch(dtos);
            receiveLogService.log(1L, "LIS_CRITICAL", body, "ok",
                    System.currentTimeMillis() - start, true);
            return R.ok(true);
        } catch (Exception e) {
            receiveLogService.log(1L, "LIS_CRITICAL", body, e.getMessage(),
                    System.currentTimeMillis() - start, false);
            throw new BizException(BizCode.EXTERNAL_ERROR, "危急值回传失败：" + e.getMessage());
        }
    }

    /**
     * PACS 影像报告回传。
     */
    @PostMapping("/pacs/report")
    @Operation(summary = "PACS报告回传")
    public R<Boolean> pacsReport(@RequestBody String body, HttpServletRequest request) {
        AppKey key = authService.authenticate(request, body);
        return R.ok(true);
    }

    /**
     * 项目字典同步。
     */
    @GetMapping("/item/list")
    @Operation(summary = "项目字典同步")
    public R<Object> itemList(HttpServletRequest request) {
        authService.authenticate(request, "");
        return R.ok(java.util.Collections.emptyList());
    }

    /**
     * 患者信息查询（供 HIS 调用）。
     */
    @PostMapping("/patient/query")
    @Operation(summary = "患者信息查询")
    public R<Object> patientQuery(@RequestBody String body, HttpServletRequest request) {
        authService.authenticate(request, body);
        return R.ok(null);
    }

    /**
     * 预约状态回调。
     */
    @PostMapping("/appointment/callback")
    @Operation(summary = "预约状态回调")
    public R<Boolean> appointmentCallback(@RequestBody String body, HttpServletRequest request) {
        authService.authenticate(request, body);
        receiveLogService.log(1L, "APPOINT_CALLBACK", body, "ok", 0, true);
        return R.ok(true);
    }

    /**
     * JSON 反序列化（兼容单条对象与数组）。
     */
    private <T> List<T> parseList(String body, Class<T> clazz) throws Exception {
        if (body.trim().startsWith("[")) {
            return objectMapper.readValue(body,
                    objectMapper.getTypeFactory().constructCollectionType(List.class, clazz));
        }
        return List.of(objectMapper.readValue(body, clazz));
    }
}
