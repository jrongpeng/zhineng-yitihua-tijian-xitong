package com.hms.dao.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import java.math.BigDecimal;

/**
 * KbConclusionRule 实体。字段与数据库表一一对应，逻辑删除由 @TableLogic 处理。
 *
 * @author hms
 */
@Data
@TableName("kb_conclusion_rule")
public class KbConclusionRule {

    /** id */
    @TableId(value = "id", type = IdType.ASSIGN_ID)
    private Long id;

    /** conclusion_id */
    private Long conclusionId;

    /** item_code */
    private String itemCode;

    /** 1数值区间 2比较符 3定性相等 4文本包含 5组合 */
    private Integer conditionType;

    /** 1LT 2LE 3GT 4GE 5EQ 6BETWEEN */
    private Integer operatorType;

    /** value_low */
    private BigDecimal valueLow;

    /** value_high */
    private BigDecimal valueHigh;

    /** value_text */
    private String valueText;

    /** gender_limit */
    private Integer genderLimit;

    /** age_lower */
    private Integer ageLower;

    /** age_upper */
    private Integer ageUpper;

    /** 组合条件分组，同组AND，跨组OR */
    private String logicGroup;

    /** 数值越小优先级越高 */
    private Integer priority;

    /** 互斥组，同组只取优先级最高 */
    private String exclusiveGroup;

    /** status */
    private Integer status;
}
