package com.hms.dao.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import java.time.LocalDateTime;

/**
 * ApiReceiveLog 实体。字段与数据库表一一对应，逻辑删除由 @TableLogic 处理。
 *
 * @author hms
 */
@Data
@TableName("api_receive_log")
public class ApiReceiveLog {

    /** id */
    @TableId(value = "id", type = IdType.ASSIGN_ID)
    private Long id;

    /** institution_id */
    private Long institutionId;

    /** api_code */
    private String apiCode;

    /** request_body */
    private String requestBody;

    /** response_body */
    private String responseBody;

    /** cost_ms */
    private Integer costMs;

    /** 1成功 0失败 */
    private Integer result;

    /** trace_id */
    private String traceId;

    /** created_at */
    private LocalDateTime createdAt;
}
