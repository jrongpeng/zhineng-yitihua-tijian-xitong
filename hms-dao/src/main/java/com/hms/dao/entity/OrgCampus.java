package com.hms.dao.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import java.time.LocalDateTime;

/**
 * OrgCampus 实体。字段与数据库表一一对应，逻辑删除由 @TableLogic 处理。
 *
 * @author hms
 */
@Data
@TableName("org_campus")
public class OrgCampus {

    /** 院区ID */
    @TableId(value = "id", type = IdType.ASSIGN_ID)
    private Long id;

    /** institution_id */
    private Long institutionId;

    /** 院区标识：总院0 东院1 西院2，可配置 */
    private Integer campusCode;

    /** campus_name */
    private String campusName;

    /** 是否总院 1是 */
    private Integer isMain;

    /** 是否档案总库 1是，仅总院为1 */
    private Integer archiveRoot;

    /** 叫号屏与语音配置 */
    private String queueConfig;

    /** status */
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
