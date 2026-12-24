package com.hms.common.core;

import com.hms.common.util.TraceIdUtil;
import lombok.Data;

import java.io.Serializable;

/**
 * 统一接口返回体。code 为字符串，0 成功，其余为业务码。
 *
 * @param <T> 业务数据类型
 * @author hms
 */
@Data
public class R<T> implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 业务码：0 成功 */
    private String code;
    /** 提示信息 */
    private String message;
    /** 业务数据 */
    private T data;
    /** 链路追踪ID */
    private String traceId;
    /** 服务端时间戳（毫秒） */
    private Long timestamp;

    /**
     * 构造成功返回体。
     *
     * @param data 业务数据，可为空
     * @param <T>  数据类型
     * @return 成功返回体
     */
    public static <T> R<T> ok(T data) {
        R<T> r = new R<>();
        r.setCode(BizCode.SUCCESS);
        r.setMessage("success");
        r.setData(data);
        r.setTraceId(TraceIdUtil.get());
        r.setTimestamp(System.currentTimeMillis());
        return r;
    }

    /**
     * 构造成功返回体（无数据）。
     *
     * @return 成功返回体
     */
    public static R<Void> ok() {
        return ok(null);
    }

    /**
     * 构造失败返回体。
     *
     * @param code    业务码
     * @param message 错误信息
     * @param <T>     数据类型
     * @return 失败返回体
     */
    public static <T> R<T> fail(String code, String message) {
        R<T> r = new R<>();
        r.setCode(code);
        r.setMessage(message);
        r.setTraceId(TraceIdUtil.get());
        r.setTimestamp(System.currentTimeMillis());
        return r;
    }
}
