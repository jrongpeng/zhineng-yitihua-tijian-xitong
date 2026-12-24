package com.hms.common.enums;

import com.hms.common.core.BizCode;
import com.hms.common.exception.BizException;

import java.util.Arrays;

/**
 * 用户类型。仅允许追加新编码，禁止修改或复用已废弃编码。
 * 版本 V1.0 / 2026-12-05
 *
 * @author hms
 */
public enum UserType implements BaseEnum {

    IN_HOSPITAL(1, "院内"),
    ENTERPRISE(2, "企业"),
    CUSTOMER(3, "客户");

    private final int code;
    private final String desc;

    UserType(int code, String desc) {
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
    public static UserType of(int code) {
        return Arrays.stream(values()).filter(e -> e.code == code).findFirst()
                .orElseThrow(() -> new BizException(BizCode.PARAM_ENUM_ERROR, "非法的用户类型编码：" + code));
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
