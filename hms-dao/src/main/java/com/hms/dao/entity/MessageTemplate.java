package com.hms.dao.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/**
 * MessageTemplate 实体。字段与数据库表一一对应，逻辑删除由 @TableLogic 处理。
 *
 * @author hms
 */
@Data
@TableName("sys_message_template")
public class MessageTemplate {

    /** id */
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    /** institution_id */
    private Long institutionId;

    /** ALERT_A / ALERT_B / PRE_EXAM_NOTICE / RECHECK_REMIND */
    private String templateCode;

    /** 1站内 2短信 3小程序 */
    private Integer channel;

    /** title */
    private String title;

    /** 支持{name}{item}{date}变量 */
    private String content;

    /** status */
    private Integer status;
}
