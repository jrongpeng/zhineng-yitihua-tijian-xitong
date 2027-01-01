package com.hms.dao.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import java.time.LocalDateTime;

/**
 * AppKey 实体。字段与数据库表一一对应，逻辑删除由 @TableLogic 处理。
 *
 * @author hms
 */
@Data
@TableName("sys_app_key")
public class AppKey {

    /** id */
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    /** app_key */
    private String appKey;

    /** 加密存储 */
    private String appSecret;

    /** 旧密钥，保留24小时 */
    private String appSecretOld;

    /** rotate_at */
    private LocalDateTime rotateAt;

    /** IP白名单，支持CIDR，逗号分隔 */
    private String ipWhitelist;

    /** status */
    private Integer status;

    /** 对接机构 */
    private Long institutionId;

    /** 外部系统：LIS / PACS / HIS / DEVICE */
    private String systemCode;

    /** 接入名称 */
    private String appName;

    /** 最近调用时间 */
    private LocalDateTime lastUsedAt;

    /** 累计调用次数 */
    private Long callCount;
}
