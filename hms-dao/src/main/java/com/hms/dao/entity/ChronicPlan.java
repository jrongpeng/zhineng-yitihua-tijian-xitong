package com.hms.dao.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import java.time.LocalDateTime;

/**
 * ChronicPlan 实体。字段与数据库表一一对应，逻辑删除由 @TableLogic 处理。
 *
 * @author hms
 */
@Data
@TableName("chronic_plan")
public class ChronicPlan {

    /** id */
    @TableId(value = "id", type = IdType.ASSIGN_ID)
    private Long id;

    /** archive_id */
    private Long archiveId;

    /** disease_code */
    private String diseaseCode;

    /** risk_id */
    private Long riskId;

    /** 饮食、运动、监测、随访频次 */
    private String interventionJson;

    /** follow_interval_days */
    private Integer followIntervalDays;

    /** manager_id */
    private Long managerId;

    /** 1执行中 2已完成 3已终止 */
    private Integer planStatus;

    /** start_time */
    private LocalDateTime startTime;

    /** end_time */
    private LocalDateTime endTime;
}
