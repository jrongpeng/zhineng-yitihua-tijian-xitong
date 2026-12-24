package com.hms.dao.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/**
 * EntAuth 实体。字段与数据库表一一对应，逻辑删除由 @TableLogic 处理。
 *
 * @author hms
 */
@Data
@TableName("ent_auth")
public class EntAuth {

    /** id */
    @TableId(value = "id", type = IdType.ASSIGN_ID)
    private Long id;

    /** company_id */
    private Long companyId;

    /** user_id */
    private Long userId;

    /** 1完整 2仅项目结果 3不可查看 */
    private Integer dataScope;

    /** need_face */
    private Integer needFace;

    /** status */
    private Integer status;
}
