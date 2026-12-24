package com.hms.dao.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import java.time.LocalDateTime;

/**
 * ExamReport 实体。字段与数据库表一一对应，逻辑删除由 @TableLogic 处理。
 *
 * @author hms
 */
@Data
@TableName("exam_report")
public class ExamReport {

    /** id */
    @TableId(value = "id", type = IdType.ASSIGN_ID)
    private Long id;

    /** visit_id */
    private Long visitId;

    /** visit_no */
    private String visitNo;

    /** report_no */
    private String reportNo;

    /** 1个人 2团体 */
    private Integer reportType;

    /** 1生成中 2已生成 3已发布 4已更正 5作废 */
    private Integer reportStatus;

    /** version */
    private Integer version;

    /** template_id */
    private Long templateId;

    /** publish_time */
    private LocalDateTime publishTime;

    /** publish_by */
    private Long publishBy;

    /** correct_reason */
    private String correctReason;

    /** origin_report_id */
    private Long originReportId;

    /** created_at */
    private LocalDateTime createdAt;
}
