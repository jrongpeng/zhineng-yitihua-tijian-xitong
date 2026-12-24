package com.hms.security.face;

import lombok.Builder;
import lombok.Data;

/**
 * 人脸核验结果。
 *
 * @author hms
 */
@Data
@Builder
public class FaceVerifyResult {

    /** 是否通过 */
    private boolean pass;
    /** 抓拍图相对路径 */
    private String imagePath;
    /** 图片 SHA-256 */
    private String imageHash;
    /** 第三方返回码 */
    private String thirdCode;
    /** 失败原因 */
    private String failReason;
}
