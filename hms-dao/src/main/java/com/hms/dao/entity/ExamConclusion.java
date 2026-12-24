package com.hms.dao.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import java.time.LocalDateTime;

/**
 * ExamConclusion 实体。字段与数据库表一一对应，逻辑删除由 @TableLogic 处理。
 *
 * @author hms
 */
@Data
@TableName("exam_conclusion")
public class ExamConclusion {

    /** id */
    @TableId(value = "id", type = IdType.ASSIGN_ID)
    private Long id;

    /** visit_id */
    private Long visitId;

    /** 1预总检 2总检 3总审 */
    private Integer conclusionType;

    /** conclusion_text */
    private String conclusionText;

    /** summary_text */
    private String summaryText;

    /** advice_text */
    private String adviceText;

    /** positive_level */
    private String positiveLevel;

    /** doctor_id */
    private Long doctorId;

    /** version */
    private Integer version;

    /** is_final */
    private Integer isFinal;

    /** created_at */
    private LocalDateTime createdAt;
}
