package com.hms.common.util;

import org.slf4j.MDC;

import java.util.UUID;

/**
 * traceId 工具类，基于 MDC 传递，支持跨线程复制。
 *
 * @author hms
 */
public final class TraceIdUtil {

    public static final String TRACE_ID = "traceId";

    private TraceIdUtil() {
    }

    /**
     * 获取当前链路ID，不存在则生成。
     *
     * @return traceId
     */
    public static String get() {
        String id = MDC.get(TRACE_ID);
        if (id == null || id.isEmpty()) {
            id = UUID.randomUUID().toString().replace("-", "");
            MDC.put(TRACE_ID, id);
        }
        return id;
    }

    /**
     * 设置链路ID。
     *
     * @param traceId 链路ID
     */
    public static void set(String traceId) {
        MDC.put(TRACE_ID, traceId);
    }

    /**
     * 清除链路ID。
     */
    public static void clear() {
        MDC.remove(TRACE_ID);
    }

    /**
     * 生成新的链路ID（用于请求入口）。
     *
     * @return 新traceId
     */
    public static String generate() {
        String id = UUID.randomUUID().toString().replace("-", "");
        MDC.put(TRACE_ID, id);
        return id;
    }
}
