package com.hms.security.context;

/**
 * 登录用户线程上下文。
 *
 * @author hms
 */
public final class LoginUserContext {

    private static final ThreadLocal<LoginUser> HOLDER = new ThreadLocal<>();

    private LoginUserContext() {
    }

    /**
     * 设置当前登录用户。
     *
     * @param user 登录用户
     */
    public static void set(LoginUser user) {
        HOLDER.set(user);
    }

    /**
     * 获取当前登录用户。
     *
     * @return 登录用户，未登录返回 null
     */
    public static LoginUser get() {
        return HOLDER.get();
    }

    /**
     * 清理上下文。
     */
    public static void clear() {
        HOLDER.remove();
    }
}
