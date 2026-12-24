package com.hms.dao.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/**
 * ExamQuestionnaire 实体。字段与数据库表一一对应，逻辑删除由 @TableLogic 处理。
 *
 * @author hms
 */
@Data
@TableName("exam_questionnaire")
public class ExamQuestionnaire {

    /** id */
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    /** institution_id */
    private Long institutionId;

    /** title */
    private String title;

    /** 题目与选项结构 */
    private String questionJson;

    /** 套餐推荐规则 */
    private String ruleJson;

    /** version */
    private Integer version;

    /** status */
    private Integer status;
}
