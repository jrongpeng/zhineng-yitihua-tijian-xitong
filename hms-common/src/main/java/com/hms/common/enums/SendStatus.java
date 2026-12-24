package com.hms.common.enums;

import com.hms.common.core.BizCode;
import com.hms.common.exception.BizException;

import java.util.Arrays;

/**
 * 消息发送状态。仅允许追加新编码，禁止修改或复用已废弃编码。
 * 版本 V1.0 / 2026-12-05
 *
 * @author hms
 */
public enum SendStatus implements BaseEnum {

    WAITING(0, "待发"),
    SUCCESS(1, "成功"),
    FAIL(2, "失败"),
    MAX_RETRY(3, "已达最大重试");

    private final int code;
    private final String desc;

    SendStatus(int code, String desc) {
        this.code = code;
        this.desc = desc;
    }

    @Override public int getCode() { return code; }
    @Override public String getDesc() { return desc; }

    /**
     * 按编码获取枚举，非法值抛业务异常。
     *
     * @param code 编码
     * @return 枚举
     */
    public static SendStatus of(int code) {
        return Arrays.stream(values()).filter(e -> e.code == code).findFirst()
                .orElseThrow(() -> new BizException(BizCode.PARAM_ENUM_ERROR, "非法的消息发送状态编码：" + code));
    }

    /**
     * 判断编码是否合法。
     *
     * @param code 编码
     * @return 合法返回 true
     */
    public static boolean isValid(int code) {
        return Arrays.stream(values()).anyMatch(e -> e.code == code);
    }
}
