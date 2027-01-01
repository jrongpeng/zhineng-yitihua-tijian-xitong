package com.hms.dao.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import java.time.LocalDateTime;

/**
 * 对外接口失败补偿任务：报文留底、可重复重试。
 *
 * @author hms
 */
@Data
@TableName("pe_api_retry_task")
public class ApiRetryTask {

    /** id */
    @TableId(value = "id", type = IdType.ASSIGN_ID)
    private Long id;

    /** 接口编码：LIS_RESULT / LIS_CRITICAL / PACS_REPORT */
    private String apiCode;

    /** 外部系统编码 */
    private String systemCode;

    /** 幂等键：体检号 + 外部项目编码 + 结果时间 */
    private String idempotentKey;

    /** 机构 */
    private Long institutionId;

    /** 原始报文（单条 JSON） */
    private String payload;

    /** 失败原因 */
    private String failReason;

    /** 已重试次数 */
    private Integer retryCount;

    /** 最多重试次数 */
    private Integer maxRetry;

    /** 0待重试 1重试成功 2放弃 */
    private Integer status;

    /** 下次重试时间 */
    private LocalDateTime nextRetryAt;

    /** createdAt */
    private LocalDateTime createdAt;

    /** updatedAt */
    private LocalDateTime updatedAt;
}
