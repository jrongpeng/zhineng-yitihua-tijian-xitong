package com.hms.dao.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import java.time.LocalDateTime;

/**
 * OrgInstitution 实体。字段与数据库表一一对应，逻辑删除由 @TableLogic 处理。
 *
 * @author hms
 */
@Data
@TableName("org_institution")
public class OrgInstitution {

    /** 机构ID */
    @TableId(value = "id", type = IdType.ASSIGN_ID)
    private Long id;

    /** 机构编码 */
    private String instCode;

    /** 机构名称 */
    private String instName;

    /** 1公立医院 2私立医院 3独立体检中心 */
    private Integer instType;

    /** contact_phone */
    private String contactPhone;

    /** address */
    private String address;

    /** 短信服务商 */
    private String smsProvider;

    /** 短信通道配置，加密存储 */
    private String smsConfig;

    /** 人脸核验总开关 */
    private Integer faceVerifyEnable;

    /** 告警总开关 0关 1开 */
    private Integer alertSwitch;

    /** 小程序报告查看是否需人脸核验 */
    private Integer miniappFaceEnable;

    /** 1启用 0停用 */
    private Integer status;

    /** created_by */
    private Long createdBy;

    /** created_at */
    private LocalDateTime createdAt;

    /** updated_by */
    private Long updatedBy;

    /** updated_at */
    private LocalDateTime updatedAt;

    /** is_deleted */
    @TableLogic
    private Integer isDeleted;
}
