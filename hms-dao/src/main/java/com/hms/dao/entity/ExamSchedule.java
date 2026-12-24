package com.hms.dao.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import java.time.LocalDate;

/**
 * ExamSchedule 实体。字段与数据库表一一对应，逻辑删除由 @TableLogic 处理。
 *
 * @author hms
 */
@Data
@TableName("exam_schedule")
public class ExamSchedule {

    /** id */
    @TableId(value = "id", type = IdType.ASSIGN_ID)
    private Long id;

    /** institution_id */
    private Long institutionId;

    /** campus_id */
    private Long campusId;

    /** schedule_date */
    private LocalDate scheduleDate;

    /** 08:00-08:30 */
    private String timeSlot;

    /** 号源总数 */
    private Integer capacity;

    /** 已用号源 */
    private Integer usedCount;

    /** 0停诊 1开放 */
    private Integer status;
}
