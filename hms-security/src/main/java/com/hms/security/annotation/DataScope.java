package com.hms.security.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 数据权限注解，标注在 Mapper 方法上，由 MyBatis 拦截器自动改写 SQL。
 * deptAlias/userAlias 指定 SQL 中部门表与用户表别名。
 *
 * @author hms
 */
@Target({ElementType.METHOD, ElementType.TYPE})
@Retention(RetentionPolicy.RUNTIME)
public @interface DataScope {

    /**
     * 部门表别名。
     *
     * @return 别名
     */
    String deptAlias() default "d";

    /**
     * 用户表别名。
     *
     * @return 别名
     */
    String userAlias() default "u";
}
