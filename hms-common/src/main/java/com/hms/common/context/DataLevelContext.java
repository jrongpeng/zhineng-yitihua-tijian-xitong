package com.hms.common.context;

import com.hms.common.enums.DataLevel;

/**
 * 数据权限级别线程上下文，由安全模块在鉴权后设置，响应结束后清理。
 * 未设置时按最严格处理（NONE），避免越权泄露。
 *
 * @author hms
 */
public final class DataLevelContext {

    private static final ThreadLocal<DataLevel> HOLDER = new ThreadLocal<>();

    private DataLevelContext() {
    }

    /**
     * 设置当前线程数据级别。
     *
     * @param level 数据级别
     */
    public static void set(DataLevel level) {
        HOLDER.set(level);
    }

    /**
     * 获取当前线程数据级别。
     *
     * @return 数据级别，未设置返回 NONE
     */
    public static DataLevel get() {
        DataLevel level = HOLDER.get();
        return level == null ? DataLevel.NONE : level;
    }

    /**
     * 判断当前是否为完整查看级别。
     *
     * @return 是返回 true
     */
    public static boolean isFull() {
        return get() == DataLevel.FULL;
    }

    /**
     * 清理上下文，防止线程复用导致串号。
     */
    public static void clear() {
        HOLDER.remove();
    }
}
