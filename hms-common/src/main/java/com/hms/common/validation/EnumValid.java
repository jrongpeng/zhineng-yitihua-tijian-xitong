package com.hms.common.validation;

import com.hms.common.enums.BaseEnum;
import jakarta.validation.Constraint;
import jakarta.validation.Payload;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 枚举编码合法性校验注解。
 *
 * @author hms
 */
@Target({ElementType.FIELD, ElementType.PARAMETER, ElementType.METHOD})
@Retention(RetentionPolicy.RUNTIME)
@Constraint(validatedBy = EnumValidValidator.class)
public @interface EnumValid {

    /**
     * 枚举类型。
     *
     * @return 枚举 class
     */
    Class<? extends BaseEnum> enumClass();

    /**
     * 校验失败消息。
     *
     * @return 消息
     */
    String message() default "枚举编码非法";

    /**
     * 分组。
     *
     * @return 分组
     */
    Class<?>[] groups() default {};

    /**
     * 载荷。
     *
     * @return 载荷
     */
    Class<? extends Payload>[] payload() default {};
}
