package com.hms.dao.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import java.time.LocalDateTime;

/**
 * AuditLog 实体。字段与数据库表一一对应，逻辑删除由 @TableLogic 处理。
 *
 * @author hms
 */
@Data
@TableName("sys_audit_log")
public class AuditLog {

    /** id */
    @TableId(value = "id", type = IdType.ASSIGN_ID)
    private Long id;

    /** institution_id */
    private Long institutionId;

    /** user_id */
    private Long userId;

    /** user_name */
    private String userName;

    /** module */
    private String module;

    /** action */
    private String action;

    /** biz_type */
    private String bizType;

    /** biz_id */
    private String bizId;

    /** 本次访问的数据权限级别 */
    private Integer dataLevel;

    /** request_uri */
    private String requestUri;

    /** request_method */
    private String requestMethod;

    /** 敏感字段脱敏后记录 */
    private String requestParam;

    /** result_code */
    private String resultCode;

    /** ip */
    private String ip;

    /** user_agent */
    private String userAgent;

    /** trace_id */
    private String traceId;

    /** cost_ms */
    private Integer costMs;

    /** created_at */
    private LocalDateTime createdAt;
}
