package com.hms.security.face;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 第三方人脸比对提供者：预留 HTTP 调用实现。
 * 第三方实现按机构配置切换，敏感场景核验失败返回 40301。
 *
 * @author hms
 */
@Slf4j
@Component("thirdPartyFaceProvider")
public class ThirdPartyProvider implements FaceVerifyProvider {

    @Override
    public FaceVerifyResult verify(FaceVerifyRequest request) {
        // 第三方接口地址与密钥按机构从 sys_institution.sms_config 类似的加密配置中读取，
        // 当前工程未接入具体厂商，保留扩展点。
        log.warn("第三方人脸核验尚未配置具体厂商，拒绝核验");
        return FaceVerifyResult.builder()
                .pass(false)
                .failReason("第三方人脸核验服务未配置")
                .build();
    }

    @Override
    public int mode() {
        return 2;
    }
}
