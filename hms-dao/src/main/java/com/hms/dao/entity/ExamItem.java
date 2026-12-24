package com.hms.dao.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * ExamItem 实体。字段与数据库表一一对应，逻辑删除由 @TableLogic 处理。
 *
 * @author hms
 */
@Data
@TableName("exam_item")
public class ExamItem {

    /** id */
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    /** institution_id */
    private Long institutionId;

    /** 项目编码，与LIS/PACS对齐 */
    private String itemCode;

    /** item_name */
    private String itemName;

    /** 1检验 2检查 3影像 4一般检查 5问卷 */
    private Integer itemType;

    /** 1数值 2定性 3文本 4影像所见 */
    private Integer resultType;

    /** 标准单位 */
    private String unit;

    /** 参考下限 */
    private BigDecimal refLower;

    /** 参考上限 */
    private BigDecimal refUpper;

    /** 参考范围原文 */
    private String refText;

    /** 0不限 1男 2女 */
    private Integer genderLimit;

    /** age_lower */
    private Integer ageLower;

    /** age_upper */
    private Integer ageUpper;

    /** 标本类型 */
    private String specimenType;

    /** 执行科室 */
    private Long deptId;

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
