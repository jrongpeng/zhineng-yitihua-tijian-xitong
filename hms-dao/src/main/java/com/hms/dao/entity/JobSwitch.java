package com.hms.dao.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/**
 * JobSwitch 实体。字段与数据库表一一对应，逻辑删除由 @TableLogic 处理。
 *
 * @author hms
 */
@Data
@TableName("sys_job_switch")
public class JobSwitch {

    /** id */
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    /** job_name */
    private String jobName;

    /** enabled */
    private Integer enabled;

    /** remark */
    private String remark;
}
