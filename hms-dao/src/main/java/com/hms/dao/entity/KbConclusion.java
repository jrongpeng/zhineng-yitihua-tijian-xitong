package com.hms.dao.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import java.time.LocalDateTime;

/**
 * KbConclusion 实体。字段与数据库表一一对应，逻辑删除由 @TableLogic 处理。
 *
 * @author hms
 */
@Data
@TableName("kb_conclusion")
public class KbConclusion {

    /** id */
    @TableId(value = "id", type = IdType.ASSIGN_ID)
    private Long id;

    /** institution_id */
    private Long institutionId;

    /** 结论正文，支持{变量}占位 */
    private String conclusionText;

    /** 报告摘要用语 */
    private String conclusionShort;

    /** 1私有 2科室共享 3公共 */
    private Integer scopeType;

    /** 创建医生 */
    private Long ownerDoctorId;

    /** owner_dept_id */
    private Long ownerDeptId;

    /** 适用院区，公共可为空表示全院 */
    private String campusIds;

    /** 关联慢病标签 */
    private String diseaseTag;

    /** 1草稿 2待审核 3已发布 4已驳回 5已停用 */
    private Integer status;

    /** version */
    private Integer version;

    /** hit_count */
    private Integer hitCount;

    /** adopt_count */
    private Integer adoptCount;

    /** audit_user_id */
    private Long auditUserId;

    /** audit_time */
    private LocalDateTime auditTime;

    /** audit_remark */
    private String auditRemark;

    /** is_deleted */
    @TableLogic
    private Integer isDeleted;

    /** delete_user_id */
    private Long deleteUserId;

    /** delete_reason */
    private String deleteReason;

    /** deleted_at */
    private LocalDateTime deletedAt;

    /** created_by */
    private Long createdBy;

    /** created_at */
    private LocalDateTime createdAt;

    /** updated_by */
    private Long updatedBy;

    /** updated_at */
    private LocalDateTime updatedAt;
}
