package com.hms.dao.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import java.time.LocalDateTime;
import java.time.LocalDate;

/**
 * ChronicMedication 实体。字段与数据库表一一对应，逻辑删除由 @TableLogic 处理。
 *
 * @author hms
 */
@Data
@TableName("chronic_medication")
public class ChronicMedication {

    /** id */
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    /** plan_id */
    private Long planId;

    /** archive_id */
    private Long archiveId;

    /** drug_name */
    private String drugName;

    /** dosage */
    private String dosage;

    /** frequency */
    private String frequency;

    /** start_date */
    private LocalDate startDate;

    /** end_date */
    private LocalDate endDate;

    /** record_by */
    private Long recordBy;

    /** record_time */
    private LocalDateTime recordTime;
}
