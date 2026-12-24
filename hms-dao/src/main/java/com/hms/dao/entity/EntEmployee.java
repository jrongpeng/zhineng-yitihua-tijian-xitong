package com.hms.dao.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import java.time.LocalDateTime;

/**
 * EntEmployee 实体。字段与数据库表一一对应，逻辑删除由 @TableLogic 处理。
 *
 * @author hms
 */
@Data
@TableName("ent_employee")
public class EntEmployee {

    /** id */
    @TableId(value = "id", type = IdType.ASSIGN_ID)
    private Long id;

    /** company_id */
    private Long companyId;

    /** archive_id */
    private Long archiveId;

    /** name */
    private String name;

    /** id_card_no */
    private String idCardNo;

    /** phone */
    private String phone;

    /** dept_name */
    private String deptName;

    /** job_no */
    private String jobNo;

    /** 1在职 2离职 */
    private Integer empStatus;

    /** resign_time */
    private LocalDateTime resignTime;

    /** 员工是否允许企业查看，员工可在小程序关闭 */
    private Integer canViewReport;

    /** import_batch */
    private String importBatch;
}
