package com.hms.dao.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * ExamCriticalRule 实体。字段与数据库表一一对应，逻辑删除由 @TableLogic 处理。
 *
 * @author hms
 */
@Data
@TableName("exam_critical_rule")
public class ExamCriticalRule {

    /** id */
    @TableId(value = "id", type = IdType.ASSIGN_ID)
    private Long id;

    /** institution_id */
    private Long institutionId;

    /** 项目编码 */
    private String itemCode;

    /** 1LT 2LE 3GT 4GE 5EQ 6BETWEEN */
    private Integer operatorType;

    /** value_low */
    private BigDecimal valueLow;

    /** value_high */
    private BigDecimal valueHigh;

    /** value_text */
    private String valueText;

    /** A危急/B高危 */
    private String positiveLevel;

    /** enabled */
    private Integer enabled;

    /** created_by */
    private Long createdBy;

    /** created_at */
    private LocalDateTime createdAt;
}
