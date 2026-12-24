package com.hms.dao.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * ExamResult 实体。字段与数据库表一一对应，逻辑删除由 @TableLogic 处理。
 *
 * @author hms
 */
@Data
@TableName("exam_result")
public class ExamResult {

    /** id */
    @TableId(value = "id", type = IdType.ASSIGN_ID)
    private Long id;

    /** institution_id */
    private Long institutionId;

    /** campus_id */
    private Long campusId;

    /** visit_id */
    private Long visitId;

    /** order_item_id */
    private Long orderItemId;

    /** item_id */
    private Long itemId;

    /** item_code */
    private String itemCode;

    /** item_name */
    private String itemName;

    /** 1数值 2定性 3文本 4影像所见 */
    private Integer resultType;

    /** 原始结果文本，只读不可改写 */
    private String rawText;

    /** 1LT 2LE 3GT 4GE 5EQ 6BETWEEN 7NONE */
    private Integer operatorType;

    /** 解析后数值，科学计数法转Decimal */
    private BigDecimal valueDecimal;

    /** BETWEEN时上限 */
    private BigDecimal valueHigh;

    /** 标准化定性值：阴性/阳性/弱阳性 */
    private String valueText;

    /** 原始单位 */
    private String unit;

    /** 换算为标准单位后的值 */
    private BigDecimal stdValue;

    /** 参考范围原文 */
    private String refRange;

    /** 0正常 1偏高 2偏低 3阳性 4危急 */
    private Integer abnormalFlag;

    /** 1解析成功 2解析失败 3需人工确认 */
    private Integer parseStatus;

    /** 解析器版本 */
    private String parseVersion;

    /** 1接口 2手工 3补录 */
    private Integer sourceType;

    /** device_no */
    private String deviceNo;

    /** performer_id */
    private Long performerId;

    /** result_time */
    private LocalDateTime resultTime;

    /** 医生所见描述 */
    private String reportText;

    /** created_at */
    private LocalDateTime createdAt;

    /** updated_at */
    private LocalDateTime updatedAt;
}
