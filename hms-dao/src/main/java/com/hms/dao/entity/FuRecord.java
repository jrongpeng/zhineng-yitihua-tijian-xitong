package com.hms.dao.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import java.time.LocalDateTime;

/**
 * FuRecord 实体。字段与数据库表一一对应，逻辑删除由 @TableLogic 处理。
 *
 * @author hms
 */
@Data
@TableName("fu_record")
public class FuRecord {

    /** id */
    @TableId(value = "id", type = IdType.ASSIGN_ID)
    private Long id;

    /** task_id */
    private Long taskId;

    /** visit_id */
    private Long visitId;

    /** archive_id */
    private Long archiveId;

    /** 1电话 2短信 3小程序 4面访 */
    private Integer contactType;

    /** 1已联系 2未接通 3拒访 4已就医 */
    private Integer contactResult;

    /** content */
    private String content;

    /** 下次随访时间 */
    private LocalDateTime nextTime;

    /** operator_id */
    private Long operatorId;

    /** operate_time */
    private LocalDateTime operateTime;
}
