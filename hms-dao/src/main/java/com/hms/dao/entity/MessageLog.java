package com.hms.dao.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import java.time.LocalDateTime;

/**
 * MessageLog 实体。字段与数据库表一一对应，逻辑删除由 @TableLogic 处理。
 *
 * @author hms
 */
@Data
@TableName("sys_message_log")
public class MessageLog {

    /** id */
    @TableId(value = "id", type = IdType.ASSIGN_ID)
    private Long id;

    /** institution_id */
    private Long institutionId;

    /** template_code */
    private String templateCode;

    /** channel */
    private Integer channel;

    /** receiver_type */
    private Integer receiverType;

    /** receiver_id */
    private Long receiverId;

    /** 手机号或openid，脱敏存储 */
    private String receiverAddr;

    /** biz_type */
    private String bizType;

    /** biz_id */
    private String bizId;

    /** content_snapshot */
    private String contentSnapshot;

    /** 0待发 1成功 2失败 3已达最大重试 */
    private Integer sendStatus;

    /** retry_count */
    private Integer retryCount;

    /** next_retry_time */
    private LocalDateTime nextRetryTime;

    /** fail_reason */
    private String failReason;

    /** third_msg_id */
    private String thirdMsgId;

    /** sent_at */
    private LocalDateTime sentAt;

    /** 手动重发次数 */
    private Integer manualRetryCount;

    /** 最后重发操作人 */
    private Long lastRetryBy;

    /** created_at */
    private LocalDateTime createdAt;
}
