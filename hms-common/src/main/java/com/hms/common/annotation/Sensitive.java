package com.hms.common.annotation;

import com.hms.common.enums.DataLevel;
import com.hms.common.serialize.SensitiveSerializer;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 敏感字段脱敏注解，配合 Jackson 序列化器按数据权限级别脱敏。
 * 手机号中间4位、身份证中间8位、姓名保留姓。
 *
 * @author hms
 */
@Target({ElementType.FIELD, ElementType.METHOD})
@Retention(RetentionPolicy.RUNTIME)
@JsonSerialize(using = SensitiveSerializer.class)
public @interface Sensitive {

    /**
     * 脱敏类型。
     *
     * @return 类型
     */
    Type value();

    /**
     * 低于此级别脱敏，默认 RESULT_ONLY 及以下脱敏。
     *
     * @return 数据级别
     */
    DataLevel maskBelowLevel() default DataLevel.RESULT_ONLY;

    /**
     * 脱敏类型枚举。
     */
    enum Type {
        /** 姓名：保留姓 */
        NAME,
        /** 手机号：中间4位打码 */
        PHONE,
        /** 身份证：中间8位打码 */
        ID_CARD,
        /** 地址：保留前6位 */
        ADDRESS,
        /** 全隐藏 */
        ALL
    }
}
