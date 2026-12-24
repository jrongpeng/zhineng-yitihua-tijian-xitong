package com.hms.dao.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import java.time.LocalDateTime;

/**
 * KbShare 实体。字段与数据库表一一对应，逻辑删除由 @TableLogic 处理。
 *
 * @author hms
 */
@Data
@TableName("kb_share")
public class KbShare {

    /** id */
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    /** conclusion_id */
    private Long conclusionId;

    /** 1指定医生 2科室 */
    private Integer shareType;

    /** 医生ID或科室ID */
    private Long targetId;

    /** share_by */
    private Long shareBy;

    /** share_time */
    private LocalDateTime shareTime;

    /** expire_time */
    private LocalDateTime expireTime;

    /** 0已取消 1生效 */
    private Integer status;
}
