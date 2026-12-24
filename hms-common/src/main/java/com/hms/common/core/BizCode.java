package com.hms.common.core;

/**
 * 业务码段位定义。
 * 1xxxx 参数与校验，2xxxx 业务规则，3xxxx 权限与核验，4xxxx 外部系统，5xxxx 系统异常。
 *
 * @author hms
 */
public final class BizCode {

    public static final String SUCCESS = "0";

    // 1xxxx 参数与校验
    public static final String PARAM_ERROR = "10000";
    public static final String PARAM_ENUM_ERROR = "10001";
    public static final String PARAM_NOT_FOUND = "10002";

    // 2xxxx 业务规则
    public static final String BIZ_ERROR = "20000";
    public static final String VISIT_STATUS_ILLEGAL = "20001";
    public static final String SCHEDULE_FULL = "20002";
    public static final String REPORT_SIGNED = "20003";
    public static final String POSITIVE_CLOSED = "20004";
    public static final String POSITIVE_DOWNGRADE_NEED_REASON = "20005";
    /** 资源冲突（如被引用不可删除） */
    public static final String CONFLICT = "40900";

    // 3xxxx 权限与核验
    public static final String NO_LOGIN = "30000";
    public static final String NO_PERMISSION = "30001";
    public static final String DATA_SCOPE_DENIED = "30002";
    public static final String FACE_VERIFY_FAIL = "40301";
    public static final String COMPANY_SCOPE_DENIED = "40302";

    // 4xxxx 外部系统
    public static final String EXTERNAL_ERROR = "40000";
    public static final String SIGN_INVALID = "40001";
    public static final String REPLAY_ATTACK = "40002";

    // 5xxxx 系统异常
    public static final String SYSTEM_ERROR = "50000";

    private BizCode() {
    }
}
