package com.hms.dao.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/**
 * UserRole 实体。字段与数据库表一一对应，逻辑删除由 @TableLogic 处理。
 *
 * @author hms
 */
@Data
@TableName("sys_user_role")
public class UserRole {

    /** id */
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    /** user_id */
    private Long userId;

    /** role_id */
    private Long roleId;
}
