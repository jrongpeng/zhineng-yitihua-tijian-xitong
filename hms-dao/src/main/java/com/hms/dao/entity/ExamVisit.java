package com.hms.dao.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import java.time.LocalDateTime;

/**
 * ExamVisit 实体。字段与数据库表一一对应，逻辑删除由 @TableLogic 处理。
 *
 * @author hms
 */
@Data
@TableName("exam_visit")
public class ExamVisit {

    /** id */
    @TableId(value = "id", type = IdType.ASSIGN_ID)
    private Long id;

    /** institution_id */
    private Long institutionId;

    /** campus_id */
    private Long campusId;

    /** 冗余，参与体检号生成 */
    private Integer campusCode;

    /** 档案号-院区码-日期-流水，全局唯一 */
    private String visitNo;

    /** archive_id */
    private Long archiveId;

    /** appointment_id */
    private Long appointmentId;

    /** company_id */
    private Long companyId;

    /** package_id */
    private Long packageId;

    /** 快照 */
    private String packageName;

    /** 1个人 2团体 3职业体检 */
    private Integer visitType;

    /** 见状态机枚举 */
    private Integer visitStatus;

    /** 到检时间 */
    private LocalDateTime checkinTime;

    /** 检完时间 */
    private LocalDateTime finishTime;

    /** 报告发布时间 */
    private LocalDateTime reportTime;

    /** 总检医生 */
    private Long chiefDoctorId;

    /** 总审医生 */
    private Long auditDoctorId;

    /** pre_chief_time */
    private LocalDateTime preChiefTime;

    /** chief_time */
    private LocalDateTime chiefTime;

    /** audit_time */
    private LocalDateTime auditTime;

    /** 本次最高阳性等级 A/B/C/D */
    private String positiveLevel;

    /** positive_count */
    private Integer positiveCount;

    /** 弃检项数 */
    private Integer giveUpCount;

    /** remark */
    private String remark;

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
