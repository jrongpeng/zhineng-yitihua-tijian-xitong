package com.hms.dao.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/**
 * RoleMenu 实体。字段与数据库表一一对应，逻辑删除由 @TableLogic 处理。
 *
 * @author hms
 */
@Data
@TableName("sys_role_menu")
public class RoleMenu {

    /** id */
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    /** role_id */
    private Long roleId;

    /** menu_id */
    private Long menuId;
}
