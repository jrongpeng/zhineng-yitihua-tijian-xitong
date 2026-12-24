package com.hms.dao.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import java.time.LocalDateTime;

/**
 * KbAuditLog 实体。字段与数据库表一一对应，逻辑删除由 @TableLogic 处理。
 *
 * @author hms
 */
@Data
@TableName("kb_audit_log")
public class KbAuditLog {

    /** id */
    @TableId(value = "id", type = IdType.ASSIGN_ID)
    private Long id;

    /** conclusion_id */
    private Long conclusionId;

    /** 1创建 2提交 3审核通过 4驳回 5修改 6停用 7删除 */
    private Integer action;

    /** before_snapshot */
    private String beforeSnapshot;

    /** after_snapshot */
    private String afterSnapshot;

    /** reason */
    private String reason;

    /** operator_id */
    private Long operatorId;

    /** operate_time */
    private LocalDateTime operateTime;
}
