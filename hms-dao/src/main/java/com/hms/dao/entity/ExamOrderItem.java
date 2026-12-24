package com.hms.dao.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import java.time.LocalDateTime;

/**
 * ExamOrderItem 实体。字段与数据库表一一对应，逻辑删除由 @TableLogic 处理。
 *
 * @author hms
 */
@Data
@TableName("exam_order_item")
public class ExamOrderItem {

    /** id */
    @TableId(value = "id", type = IdType.ASSIGN_ID)
    private Long id;

    /** institution_id */
    private Long institutionId;

    /** campus_id */
    private Long campusId;

    /** visit_id */
    private Long visitId;

    /** item_id */
    private Long itemId;

    /** item_code */
    private String itemCode;

    /** item_name */
    private String itemName;

    /** dept_id */
    private Long deptId;

    /** 条码号，与LIS/PACS对齐 */
    private String barcodeNo;

    /** 0待执行 1已采集 2已出结果 3弃检 */
    private Integer execStatus;

    /** collect_user_id */
    private Long collectUserId;

    /** collect_time */
    private LocalDateTime collectTime;

    /** 0未采集 1已采集 2已签收 3不合格 */
    private Integer specimenStatus;

    /** give_up_reason */
    private String giveUpReason;

    /** 叫号序号 */
    private Integer queueNo;

    /** 叫号次数 */
    private Integer callCount;

    /** called_at */
    private LocalDateTime calledAt;

    /** created_at */
    private LocalDateTime createdAt;

    /** updated_at */
    private LocalDateTime updatedAt;
}
