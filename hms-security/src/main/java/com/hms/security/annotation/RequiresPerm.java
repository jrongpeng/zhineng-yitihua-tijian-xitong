package com.hms.security.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 功能权限注解，如 exam:register:add，基于 sys_menu.menu_code 与角色关联判断。
 *
 * @author hms
 */
@Target({ElementType.METHOD, ElementType.TYPE})
@Retention(RetentionPolicy.RUNTIME)
public @interface RequiresPerm {

    /**
     * 权限标识。
     *
     * @return 权限码
     */
    String value();
}
