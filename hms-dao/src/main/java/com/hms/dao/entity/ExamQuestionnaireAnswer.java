package com.hms.dao.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import java.time.LocalDateTime;

/**
 * ExamQuestionnaireAnswer 实体。字段与数据库表一一对应，逻辑删除由 @TableLogic 处理。
 *
 * @author hms
 */
@Data
@TableName("exam_questionnaire_answer")
public class ExamQuestionnaireAnswer {

    /** id */
    @TableId(value = "id", type = IdType.ASSIGN_ID)
    private Long id;

    /** institution_id */
    private Long institutionId;

    /** questionnaire_id */
    private Long questionnaireId;

    /** version */
    private Integer version;

    /** appointment_id */
    private Long appointmentId;

    /** archive_id */
    private Long archiveId;

    /** visit_id */
    private Long visitId;

    /** 作答明细 */
    private String answerJson;

    /** 1低 2中 3高 */
    private Integer riskLevel;

    /** 规则推荐 */
    private String recommendPackageIds;

    /** AI建议，含理由与来源标记 */
    private String aiRecommend;

    /** created_at */
    private LocalDateTime createdAt;
}
