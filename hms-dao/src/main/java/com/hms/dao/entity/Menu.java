package com.hms.dao.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/**
 * Menu 实体。字段与数据库表一一对应，逻辑删除由 @TableLogic 处理。
 *
 * @author hms
 */
@Data
@TableName("sys_menu")
public class Menu {

    /** id */
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    /** parent_id */
    private Long parentId;

    /** 权限标识，如 exam:register:add */
    private String menuCode;

    /** menu_name */
    private String menuName;

    /** 1目录 2菜单 3按钮 */
    private Integer menuType;

    /** path */
    private String path;

    /** component */
    private String component;

    /** icon */
    private String icon;

    /** sort_no */
    private Integer sortNo;
}
