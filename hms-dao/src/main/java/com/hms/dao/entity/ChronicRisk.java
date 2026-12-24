package com.hms.dao.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * ChronicRisk 实体。字段与数据库表一一对应，逻辑删除由 @TableLogic 处理。
 *
 * @author hms
 */
@Data
@TableName("chronic_risk")
public class ChronicRisk {

    /** id */
    @TableId(value = "id", type = IdType.ASSIGN_ID)
    private Long id;

    /** archive_id */
    private Long archiveId;

    /** visit_id */
    private Long visitId;

    /** 高血压/糖尿病/血脂异常/脂肪肝/高尿酸/肥胖/慢性肾病 */
    private String diseaseCode;

    /** 1低 2中 3高 */
    private Integer riskLevel;

    /** risk_score */
    private BigDecimal riskScore;

    /** risk_factors */
    private String riskFactors;

    /** assess_time */
    private LocalDateTime assessTime;
}
