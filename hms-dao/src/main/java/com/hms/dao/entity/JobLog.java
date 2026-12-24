package com.hms.dao.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import java.time.LocalDateTime;

/**
 * JobLog 实体。字段与数据库表一一对应，逻辑删除由 @TableLogic 处理。
 *
 * @author hms
 */
@Data
@TableName("sys_job_log")
public class JobLog {

    /** id */
    @TableId(value = "id", type = IdType.ASSIGN_ID)
    private Long id;

    /** job_name */
    private String jobName;

    /** start_time */
    private LocalDateTime startTime;

    /** end_time */
    private LocalDateTime endTime;

    /** total_count */
    private Integer totalCount;

    /** success_count */
    private Integer successCount;

    /** fail_count */
    private Integer failCount;

    /** error_summary */
    private String errorSummary;

    /** created_at */
    private LocalDateTime createdAt;
}
