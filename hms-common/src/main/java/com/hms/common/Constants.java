package com.hms.common;

/**
 * 全局常量定义，禁止魔法值。
 *
 * @author hms
 */
public final class Constants {

    public static final String TRACE_ID_HEADER = "X-Trace-Id";
    public static final String AUTHORIZATION_HEADER = "Authorization";
    public static final String BEARER_PREFIX = "Bearer ";
    public static final String REFRESH_TOKEN_TYPE = "refresh";
    public static final String ACCESS_TOKEN_TYPE = "access";

    /** 解析器版本号，落库 exam_result.parse_version */
    public static final String PARSE_VERSION = "V1.0.0";

    /** 号源扣减：UPDATE ... WHERE used_count < capacity */
    public static final int AFFECTED_ONE = 1;

    /** 批量操作上限 */
    public static final int BATCH_RETRY_LIMIT = 200;
    public static final int MESSAGE_MAX_RETRY = 5;
    public static final int ID_GENERATE_RETRY = 3;

    /** Redis key 前缀 */
    public static final String REDIS_PREFIX = "hms:";
    public static final String JWT_BLACKLIST_PREFIX = REDIS_PREFIX + "jwt:blacklist:";
    public static final String QUEUE_PREFIX = REDIS_PREFIX + "queue:";
    public static final String NONCE_PREFIX = REDIS_PREFIX + "nonce:";
    public static final String VISIT_NO_PREFIX = REDIS_PREFIX + "visitno:";

    /** 敏感场景 */
    public static final int SCENE_EXPORT = 1;
    public static final int SCENE_ENT_VIEW_REPORT = 2;
    public static final int SCENE_MINIAPP_VIEW_REPORT = 3;
    public static final int SCENE_BATCH_DOWNLOAD = 4;

    private Constants() {
    }
}
