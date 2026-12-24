package com.hms.dao.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import java.time.LocalDateTime;

/**
 * UserDataScope 实体。字段与数据库表一一对应，逻辑删除由 @TableLogic 处理。
 *
 * @author hms
 */
@Data
@TableName("sys_user_data_scope")
public class UserDataScope {

    /** id */
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    /** user_id */
    private Long userId;

    /** 1完整查看 2仅项目结果 3不可查看 */
    private Integer dataLevel;

    /** 1全院 2指定院区 3指定科室 */
    private Integer scopeType;

    /** 院区或科室ID，逗号分隔 */
    private String scopeIds;

    /** 临时授权开始 */
    private LocalDateTime startTime;

    /** 临时授权结束，到期自动失效 */
    private LocalDateTime endTime;

    /** 授权人 */
    private Long grantBy;
}
