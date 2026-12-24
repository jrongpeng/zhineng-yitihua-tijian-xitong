package com.hms.dao.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import java.time.LocalDateTime;

/**
 * ExamRegister 实体。字段与数据库表一一对应，逻辑删除由 @TableLogic 处理。
 *
 * @author hms
 */
@Data
@TableName("exam_register")
public class ExamRegister {

    /** id */
    @TableId(value = "id", type = IdType.ASSIGN_ID)
    private Long id;

    /** institution_id */
    private Long institutionId;

    /** campus_id */
    private Long campusId;

    /** archive_id */
    private Long archiveId;

    /** appointment_id */
    private Long appointmentId;

    /** id_card_no */
    private String idCardNo;

    /** 1前台 2自助机 3小程序 */
    private Integer checkinType;

    /** checkin_time */
    private LocalDateTime checkinTime;

    /** 自助机为空 */
    private Long operatorId;

    /** device_no */
    private String deviceNo;

    /** created_at */
    private LocalDateTime createdAt;
}
