package com.hms.dao.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import java.time.LocalDateTime;

/**
 * Role 实体。字段与数据库表一一对应，逻辑删除由 @TableLogic 处理。
 *
 * @author hms
 */
@Data
@TableName("sys_role")
public class Role {

    /** id */
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    /** institution_id */
    private Long institutionId;

    /** ADMIN/FRONT_DESK/DOCTOR/HEALTH_MANAGER/SERVICE/ENT_ADMIN */
    private String roleCode;

    /** role_name */
    private String roleName;

    /** 1院内 2企业 3客户 */
    private Integer roleType;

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
