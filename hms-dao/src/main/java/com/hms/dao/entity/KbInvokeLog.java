package com.hms.dao.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import java.time.LocalDateTime;

/**
 * KbInvokeLog 实体。字段与数据库表一一对应，逻辑删除由 @TableLogic 处理。
 *
 * @author hms
 */
@Data
@TableName("kb_invoke_log")
public class KbInvokeLog {

    /** id */
    @TableId(value = "id", type = IdType.ASSIGN_ID)
    private Long id;

    /** institution_id */
    private Long institutionId;

    /** visit_id */
    private Long visitId;

    /** visit_no */
    private String visitNo;

    /** conclusion_id */
    private Long conclusionId;

    /** rule_id */
    private Long ruleId;

    /** 命中项目编码 */
    private String matchItemCodes;

    /** 命中值与规则快照 */
    private String matchDetail;

    /** 1采纳 2修改 3驳回 */
    private Integer invokeResult;

    /** modify_before */
    private String modifyBefore;

    /** modify_after */
    private String modifyAfter;

    /** modify_reason */
    private String modifyReason;

    /** operator_id */
    private Long operatorId;

    /** invoke_time */
    private LocalDateTime invokeTime;
}
