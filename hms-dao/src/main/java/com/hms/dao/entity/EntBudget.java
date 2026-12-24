package com.hms.dao.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import java.math.BigDecimal;

/**
 * EntBudget 实体。字段与数据库表一一对应，逻辑删除由 @TableLogic 处理。
 *
 * @author hms
 */
@Data
@TableName("ent_budget")
public class EntBudget {

    /** id */
    @TableId(value = "id", type = IdType.ASSIGN_ID)
    private Long id;

    /** company_id */
    private Long companyId;

    /** budget_year */
    private Integer budgetYear;

    /** total_amount */
    private BigDecimal totalAmount;

    /** used_amount */
    private BigDecimal usedAmount;

    /** 可选套餐范围 */
    private String packageIds;

    /** per_capita_limit */
    private BigDecimal perCapitaLimit;

    /** status */
    private Integer status;
}
