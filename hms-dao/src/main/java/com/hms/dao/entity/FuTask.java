package com.hms.dao.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import java.time.LocalDateTime;

/**
 * FuTask 实体。字段与数据库表一一对应，逻辑删除由 @TableLogic 处理。
 *
 * @author hms
 */
@Data
@TableName("fu_task")
public class FuTask {

    /** id */
    @TableId(value = "id", type = IdType.ASSIGN_ID)
    private Long id;

    /** institution_id */
    private Long institutionId;

    /** campus_id */
    private Long campusId;

    /** 1阳性随访 2复查提醒 3慢病随访 4积案处理 */
    private Integer taskType;

    /** visit_id */
    private Long visitId;

    /** positive_id */
    private Long positiveId;

    /** chronic_id */
    private Long chronicId;

    /** archive_id */
    private Long archiveId;

    /** 1负载均分 2固定分组 3院区归属 */
    private Integer assignRule;

    /** owner_id */
    private Long ownerId;

    /** group_id */
    private Long groupId;

    /** plan_time */
    private LocalDateTime planTime;

    /** due_time */
    private LocalDateTime dueTime;

    /** 1待处理 2进行中 3已完成 4已逾期 5已关闭 */
    private Integer taskStatus;

    /** overdue_days */
    private Integer overdueDays;

    /** overdue_level */
    private Integer overdueLevel;

    /** transfer_count */
    private Integer transferCount;

    /** close_result */
    private String closeResult;

    /** close_time */
    private LocalDateTime closeTime;

    /** created_by */
    private Long createdBy;

    /** created_at */
    private LocalDateTime createdAt;

    /** updated_at */
    private LocalDateTime updatedAt;
}
