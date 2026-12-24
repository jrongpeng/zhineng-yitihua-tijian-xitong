package com.hms.security.face;

import lombok.Builder;
import lombok.Data;

/**
 * 人脸核验请求。
 *
 * @author hms
 */
@Data
@Builder
public class FaceVerifyRequest {

    private Long institutionId;
    private Long userId;
    private Integer userType;
    /** 场景：1数据导出 2企业查看报告 3小程序查看报告 4报告批量下载 */
    private Integer scene;
    /** 业务对象ID */
    private String bizId;
    /** 抓拍图片Base64 */
    private String imageBase64;
    /** 第三方比对模板ID */
    private String templateId;
    private String ip;
    private String deviceInfo;
}
