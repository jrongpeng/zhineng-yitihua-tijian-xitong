package com.hms.common.exception;

import com.hms.common.core.BizCode;
import lombok.Getter;

import java.io.Serializable;

/**
 * 业务异常，携带业务码、提示信息与可选参数。
 *
 * @author hms
 */
@Getter
public class BizException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** 业务码 */
    private final String code;
    /** 可选参数，用于模板化提示 */
    private final Object[] args;

    /**
     * 使用默认业务规则错误码构造。
     *
     * @param message 错误信息
     */
    public BizException(String message) {
        this(BizCode.BIZ_ERROR, message, (Object[]) null);
    }

    /**
     * 使用指定业务码构造。
     *
     * @param code    业务码
     * @param message 错误信息
     */
    public BizException(String code, String message) {
        this(code, message, (Object[]) null);
    }

    /**
     * 使用指定业务码与参数构造。
     *
     * @param code    业务码
     * @param message 错误信息
     * @param args    可选参数
     */
    public BizException(String code, String message, Object... args) {
        super(message);
        this.code = code;
        this.args = args;
    }

    /**
     * 参数错误。
     *
     * @param message 错误信息
     * @return 业务异常
     */
    public static BizException param(String message) {
        return new BizException(BizCode.PARAM_ERROR, message);
    }
}
