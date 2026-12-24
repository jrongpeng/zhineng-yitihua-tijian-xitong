package com.hms.security.face;

/**
 * 人脸核验提供者接口，按机构配置切换本地抓拍或第三方比对实现。
 *
 * @author hms
 */
public interface FaceVerifyProvider {

    /**
     * 执行人脸核验。
     *
     * @param request 核验请求
     * @return 核验结果
     */
    FaceVerifyResult verify(FaceVerifyRequest request);

    /**
     * 提供者类型标识：1仅抓拍 2第三方比对。
     *
     * @return 类型编码
     */
    int mode();
}
