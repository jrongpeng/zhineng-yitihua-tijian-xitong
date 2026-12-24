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
 * 检查单模板主表实体，对应 pe_check_sheet_template。
 * 雪花 ID 以字符串序列化，避免前端精度丢失。
 *
 * @author hms
 */
@Data
@TableName("pe_check_sheet_template")
public class CheckSheetTemplate {

    /** 检查单模板ID（雪花ID） */
    @TableId(value = "check_sheet_template_id", type = IdType.INPUT)
    @JsonSerialize(using = ToStringSerializer.class)
    private Long checkSheetTemplateId;

    /** 模板编码，唯一，如 JCD100001 */
    private String templateCode;

    /** 模板名称 */
    private String templateName;

    /** 字母索引，拼音首字母 */
    private String alphabet;

    /** 院区ID，空表示全院通用 */
    private String hospitalId;

    /** 院区名称（冗余） */
    private String hospitalName;

    /** 体检类别编码 */
    private Integer examinationCategory;

    /** 体检类别名称 */
    private String examinationCategoryName;

    /** 性别限制：3不限/2女/1男 */
    private Integer sexLimit;

    /** 性别限制名称 */
    private String sexLimitName;

    /** 婚姻限制编码 */
    private Integer maritalStatus;

    /** 婚姻限制名称 */
    private String maritalStatusName;

    /** 是否默认模板：1是/0否 */
    private Integer defaultFlag;

    /** 是否默认名称 */
    private String defaultFlagName;

    /** 状态：1启用/0停用 */
    private Integer activeFlag;

    /** 状态名称 */
    private String activeFlagName;

    /** 排序号 */
    private Integer sort;

    /** 备注 */
    private String memo;

    /** 创建时间 */
    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    /** 更新时间 */
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;

    /** 创建人 */
    @TableField(fill = FieldFill.INSERT)
    private String createBy;

    /** 更新人 */
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private String updateBy;
}
