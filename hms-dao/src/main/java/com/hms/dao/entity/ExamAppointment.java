package com.hms.dao.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.LocalDate;

/**
 * ExamAppointment 实体。字段与数据库表一一对应，逻辑删除由 @TableLogic 处理。
 *
 * @author hms
 */
@Data
@TableName("exam_appointment")
public class ExamAppointment {

    /** id */
    @TableId(value = "id", type = IdType.ASSIGN_ID)
    private Long id;

    /** institution_id */
    private Long institutionId;

    /** campus_id */
    private Long campusId;

    /** appointment_no */
    private String appointmentNo;

    /** 老客户直接关联 */
    private Long archiveId;

    /** name */
    private String name;

    /** gender */
    private Integer gender;

    /** birthday */
    private LocalDate birthday;

    /** id_card_no */
    private String idCardNo;

    /** phone */
    private String phone;

    /** package_id */
    private Long packageId;

    /** 下单时套餐与价格快照 */
    private String packageSnapshot;

    /** schedule_id */
    private Long scheduleId;

    /** appoint_date */
    private LocalDate appointDate;

    /** time_slot */
    private String timeSlot;

    /** company_id */
    private Long companyId;

    /** budget_used */
    private BigDecimal budgetUsed;

    /** 0待支付 1已支付 2企业额度 3无需支付 */
    private Integer payStatus;

    /** 检前告知是否已读 */
    private Integer noticeRead;

    /** 1待检 2已到检 3已改约 4已取消 5爽约 */
    private Integer appointStatus;

    /** cancel_reason */
    private String cancelReason;

    /** created_by */
    private Long createdBy;

    /** created_at */
    private LocalDateTime createdAt;

    /** updated_by */
    private Long updatedBy;

    /** updated_at */
    private LocalDateTime updatedAt;

    /** is_deleted */
    @TableLogic
    private Integer isDeleted;
}
