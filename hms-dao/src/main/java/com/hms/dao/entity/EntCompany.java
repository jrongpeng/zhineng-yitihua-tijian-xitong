package com.hms.dao.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import java.time.LocalDate;

/**
 * EntCompany 实体。字段与数据库表一一对应，逻辑删除由 @TableLogic 处理。
 *
 * @author hms
 */
@Data
@TableName("ent_company")
public class EntCompany {

    /** id */
    @TableId(value = "id", type = IdType.ASSIGN_ID)
    private Long id;

    /** institution_id */
    private Long institutionId;

    /** company_name */
    private String companyName;

    /** credit_code */
    private String creditCode;

    /** contact_name */
    private String contactName;

    /** contact_phone */
    private String contactPhone;

    /** contract_start */
    private LocalDate contractStart;

    /** contract_end */
    private LocalDate contractEnd;

    /** status */
    private Integer status;
}
