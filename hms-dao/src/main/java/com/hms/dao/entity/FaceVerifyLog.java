package com.hms.dao.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import java.time.LocalDateTime;

/**
 * FaceVerifyLog 实体。字段与数据库表一一对应，逻辑删除由 @TableLogic 处理。
 *
 * @author hms
 */
@Data
@TableName("sys_face_verify_log")
public class FaceVerifyLog {

    /** id */
    @TableId(value = "id", type = IdType.ASSIGN_ID)
    private Long id;

    /** institution_id */
    private Long institutionId;

    /** user_id */
    private Long userId;

    /** user_type */
    private Integer userType;

    /** 1数据导出 2企业查看报告 3小程序查看报告 4报告批量下载 */
    private Integer scene;

    /** 业务对象，如体检号、企业ID */
    private String bizId;

    /** 1通过 0失败 */
    private Integer verifyResult;

    /** 1仅抓拍 2第三方比对 */
    private Integer verifyMode;

    /** 第三方返回码 */
    private String thirdCode;

    /** 抓拍人像存储路径 */
    private String imagePath;

    /** image_hash */
    private String imageHash;

    /** ip */
    private String ip;

    /** device_info */
    private String deviceInfo;

    /** created_at */
    private LocalDateTime createdAt;
}
