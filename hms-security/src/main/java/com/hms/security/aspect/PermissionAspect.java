package com.hms.security.aspect;

import com.hms.common.core.BizCode;
import com.hms.common.exception.BizException;
import com.hms.security.annotation.RequiresPerm;
import com.hms.security.context.LoginUser;
import com.hms.security.context.LoginUserContext;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.annotation.Before;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 功能权限切面：校验当前用户是否持有 RequiresPerm 指定的权限标识。
 *
 * @author hms
 */
@Aspect
@Component
@Order(10)
public class PermissionAspect {

    /**
     * 在标注 RequiresPerm 的方法执行前校验权限。
     *
     * @param perm 权限注解
     */
    @Before("@annotation(perm)")
    public void check(RequiresPerm perm) {
        LoginUser user = LoginUserContext.get();
        if (user == null) {
            throw new BizException(BizCode.NO_LOGIN, "请先登录");
        }
        List<String> permissions = user.getPermissions();
        if (permissions == null || !permissions.contains(perm.value())) {
            throw new BizException(BizCode.NO_PERMISSION, "无操作权限：" + perm.value());
        }
    }
}
