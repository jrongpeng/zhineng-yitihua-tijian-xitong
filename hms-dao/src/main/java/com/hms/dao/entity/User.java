package com.hms.dao.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import java.time.LocalDateTime;

/**
 * User 实体。字段与数据库表一一对应，逻辑删除由 @TableLogic 处理。
 *
 * @author hms
 */
@Data
@TableName("sys_user")
public class User {

    /** id */
    @TableId(value = "id", type = IdType.ASSIGN_ID)
    private Long id;

    /** institution_id */
    private Long institutionId;

    /** 所属院区，可为空表示全院 */
    private Long campusId;

    /** username */
    private String username;

    /** BCrypt */
    private String password;

    /** real_name */
    private String realName;

    /** phone */
    private String phone;

    /** dept_id */
    private Long deptId;

    /** 1院内 2企业 3客户 */
    private Integer userType;

    /** 人脸底库ID，可空 */
    private String faceTemplateId;

    /** login_fail_count */
    private Integer loginFailCount;

    /** lock_until */
    private LocalDateTime lockUntil;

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
