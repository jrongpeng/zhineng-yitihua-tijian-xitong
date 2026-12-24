package com.hms.security.face;

import com.hms.common.core.BizCode;
import com.hms.common.exception.BizException;
import com.hms.dao.entity.FaceVerifyLog;
import com.hms.dao.mapper.FaceVerifyLogMapper;
import com.hms.common.util.SnowflakeIdWorker;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 人脸核验服务：按机构配置选择 provider，核验后落 sys_face_verify_log。
 * 敏感场景（导出、企业查看）核验失败抛 40301。
 *
 * @author hms
 */
@Slf4j
@Service
public class FaceVerifyService {

    private final List<FaceVerifyProvider> providers;
    private final FaceVerifyLogMapper logMapper;
    private final SnowflakeIdWorker idWorker = new SnowflakeIdWorker();

    /**
     * 构造人脸核验服务。
     *
     * @param providers 所有 provider 实现
     * @param logMapper 核验日志 Mapper
     */
    public FaceVerifyService(List<FaceVerifyProvider> providers, FaceVerifyLogMapper logMapper) {
        this.providers = providers;
        this.logMapper = logMapper;
    }

    /**
     * 执行核验并留痕。
     *
     * @param request   核验请求
     * @param mode      1仅抓拍 2第三方比对
     * @param strict    敏感场景为 true，失败抛 40301
     * @return 核验结果
     */
    public FaceVerifyResult verify(FaceVerifyRequest request, int mode, boolean strict) {
        FaceVerifyProvider provider = providers.stream()
                .filter(p -> p.mode() == mode)
                .findFirst()
                .orElseThrow(() -> new BizException(BizCode.SYSTEM_ERROR, "人脸核验提供者未配置"));
        FaceVerifyResult result = provider.verify(request);
        saveLog(request, result, mode);
        if (strict && !result.isPass()) {
            throw new BizException(BizCode.FACE_VERIFY_FAIL, "身份核验未通过，无法继续操作");
        }
        return result;
    }

    /**
     * 落核验日志。
     */
    private void saveLog(FaceVerifyRequest request, FaceVerifyResult result, int mode) {
        try {
            FaceVerifyLog logEntity = new FaceVerifyLog();
            logEntity.setId(idWorker.nextId());
            logEntity.setInstitutionId(request.getInstitutionId());
            logEntity.setUserId(request.getUserId());
            logEntity.setUserType(request.getUserType());
            logEntity.setScene(request.getScene());
            logEntity.setBizId(request.getBizId());
            logEntity.setVerifyResult(result.isPass() ? 1 : 0);
            logEntity.setVerifyMode(mode);
            logEntity.setThirdCode(result.getThirdCode());
            logEntity.setImagePath(result.getImagePath());
            logEntity.setImageHash(result.getImageHash());
            logEntity.setIp(request.getIp());
            logEntity.setDeviceInfo(request.getDeviceInfo());
            logEntity.setCreatedAt(LocalDateTime.now());
            logMapper.insert(logEntity);
        } catch (Exception e) {
            log.warn("人脸核验日志落库失败: {}", e.getMessage());
        }
    }
}
