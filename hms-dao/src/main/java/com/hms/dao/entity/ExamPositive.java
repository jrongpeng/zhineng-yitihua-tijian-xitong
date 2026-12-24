package com.hms.dao.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import java.time.LocalDateTime;

/**
 * ExamPositive 实体。字段与数据库表一一对应，逻辑删除由 @TableLogic 处理。
 *
 * @author hms
 */
@Data
@TableName("exam_positive")
public class ExamPositive {

    /** id */
    @TableId(value = "id", type = IdType.ASSIGN_ID)
    private Long id;

    /** institution_id */
    private Long institutionId;

    /** campus_id */
    private Long campusId;

    /** visit_id */
    private Long visitId;

    /** result_id */
    private Long resultId;

    /** item_id */
    private Long itemId;

    /** item_code */
    private String itemCode;

    /** A/B/C/D */
    private String positiveLevel;

    /** 判定依据说明 */
    private String judgeRule;

    /** 是否人工调整 */
    private Integer isManual;

    /** adjust_user_id */
    private Long adjustUserId;

    /** adjust_reason */
    private String adjustReason;

    /** 0待处理 1已通知 2已闭环 */
    private Integer alertStatus;

    /** close_user_id */
    private Long closeUserId;

    /** close_time */
    private LocalDateTime closeTime;

    /** close_remark */
    private String closeRemark;

    /** created_at */
    private LocalDateTime createdAt;
}
