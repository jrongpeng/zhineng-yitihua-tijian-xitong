package com.hms.dao.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import java.time.LocalDateTime;

/**
 * ExamAlert 实体。字段与数据库表一一对应，逻辑删除由 @TableLogic 处理。
 *
 * @author hms
 */
@Data
@TableName("exam_alert")
public class ExamAlert {

    /** id */
    @TableId(value = "id", type = IdType.ASSIGN_ID)
    private Long id;

    /** institution_id */
    private Long institutionId;

    /** campus_id */
    private Long campusId;

    /** positive_id */
    private Long positiveId;

    /** visit_id */
    private Long visitId;

    /** alert_level */
    private String alertLevel;

    /** 1后台弹窗 2站内 3短信 4小程序 5电话 */
    private Integer alertChannel;

    /** 1医生 2健康管理师 3管理员 4客户 */
    private Integer receiverType;

    /** receiver_id */
    private Long receiverId;

    /** 0待发 1成功 2失败 */
    private Integer sendStatus;

    /** retry_count */
    private Integer retryCount;

    /** 0未确认 1已确认 */
    private Integer ackStatus;

    /** ack_user_id */
    private Long ackUserId;

    /** ack_time */
    private LocalDateTime ackTime;

    /** created_at */
    private LocalDateTime createdAt;
}
