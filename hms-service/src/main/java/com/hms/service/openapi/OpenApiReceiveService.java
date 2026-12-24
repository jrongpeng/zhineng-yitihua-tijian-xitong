package com.hms.service.openapi;

import com.hms.common.util.SnowflakeIdWorker;
import com.hms.common.util.TraceIdUtil;
import com.hms.dao.entity.ApiReceiveLog;
import com.hms.dao.mapper.ApiReceiveLogMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;

/**
 * 对外接口报文落库服务：请求体、响应体、耗时、结果、traceId。
 *
 * @author hms
 */
@Slf4j
@Service
public class OpenApiReceiveService {

    private final ApiReceiveLogMapper logMapper;
    private final SnowflakeIdWorker idWorker = new SnowflakeIdWorker();

    /**
     * 构造服务。
     */
    public OpenApiReceiveService(ApiReceiveLogMapper logMapper) {
        this.logMapper = logMapper;
    }

    /**
     * 记录报文。
     *
     * @param institutionId 机构ID
     * @param apiCode       接口编码
     * @param requestBody   请求体
     * @param responseBody  响应体
     * @param costMs        耗时
     * @param success       是否成功
     */
    public void log(Long institutionId, String apiCode, String requestBody,
                    String responseBody, long costMs, boolean success) {
        try {
            ApiReceiveLog entity = new ApiReceiveLog();
            entity.setId(idWorker.nextId());
            entity.setInstitutionId(institutionId == null ? 0L : institutionId);
            entity.setApiCode(apiCode);
            entity.setRequestBody(requestBody == null ? null : truncate(requestBody));
            entity.setResponseBody(responseBody == null ? null : truncate(responseBody));
            entity.setCostMs((int) costMs);
            entity.setResult(success ? 1 : 0);
            entity.setTraceId(TraceIdUtil.get());
            entity.setCreatedAt(LocalDateTime.now());
            logMapper.insert(entity);
        } catch (Exception e) {
            log.warn("接口报文落库失败: {}", e.getMessage());
        }
    }

    /**
     * 截断超长报文，避免字段溢出。
     */
    private String truncate(String text) {
        return text.length() > 60000 ? text.substring(0, 60000) : text;
    }
}
