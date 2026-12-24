package com.hms.dao.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import java.time.LocalDateTime;

/**
 * FuPlan 实体。字段与数据库表一一对应，逻辑删除由 @TableLogic 处理。
 *
 * @author hms
 */
@Data
@TableName("fu_plan")
public class FuPlan {

    /** id */
    @TableId(value = "id", type = IdType.ASSIGN_ID)
    private Long id;

    /** institution_id */
    private Long institutionId;

    /** campus_id */
    private Long campusId;

    /** plan_name */
    private String planName;

    /** 1阳性随访 2复查提醒 3慢病随访 */
    private Integer planType;

    /** 触发条件，如阳性等级、项目、复查周期 */
    private String triggerRule;

    /** interval_days */
    private Integer intervalDays;

    /** times */
    private Integer times;

    /** status */
    private Integer status;

    /** created_at */
    private LocalDateTime createdAt;
}
