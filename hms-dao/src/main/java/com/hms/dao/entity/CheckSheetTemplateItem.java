package com.hms.dao.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 检查单模板明细实体，对应 pe_check_sheet_template_item。
 *
 * @author hms
 */
@Data
@TableName("pe_check_sheet_template_item")
public class CheckSheetTemplateItem {

    /** 明细ID（雪花ID） */
    @TableId(value = "item_id", type = IdType.INPUT)
    @JsonSerialize(using = ToStringSerializer.class)
    private Long itemId;

    /** 所属检查单模板ID */
    @JsonSerialize(using = ToStringSerializer.class)
    private Long checkSheetTemplateId;

    /** 类型：1组合项目/2体检项目/3分组标题/4固定文本 */
    private Integer itemType;

    /** 类型名称 */
    private String itemTypeName;

    /** 引用ID（组合项目/体检项目） */
    private String refId;

    /** 引用编码 */
    private String refCode;

    /** 引用名称快照 */
    private String refName;

    /** 所属科室ID */
    private String hospitalDepartmentId;

    /** 所属科室名称 */
    private String hospitalDepartmentName;

    /** 分组标题 */
    private String groupTitle;

    /** 打印显示名（可改写原名） */
    private String displayName;

    /** 显示顺序 */
    private Integer sort;

    /** 是否打印：1是/0否 */
    private Integer printFlag;

    /** 是否打印名称 */
    private String printFlagName;

    /** 是否另起一页：1是/0否 */
    private Integer newPageFlag;

    /** 另起一页名称 */
    private String newPageFlagName;

    /** 创建时间 */
    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    /** 更新时间 */
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;
}
