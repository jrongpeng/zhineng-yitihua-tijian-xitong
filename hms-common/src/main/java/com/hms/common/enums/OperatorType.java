package com.hms.common.enums;

import com.hms.common.core.BizCode;
import com.hms.common.exception.BizException;

import java.util.Arrays;

/**
 * 结果比较操作符。仅允许追加新编码，禁止修改或复用已废弃编码。
 * 版本 V1.0 / 2026-12-05
 *
 * @author hms
 */
public enum OperatorType implements BaseEnum {

    LT(1, "小于"),
    LE(2, "小于等于"),
    GT(3, "大于"),
    GE(4, "大于等于"),
    EQ(5, "等于"),
    BETWEEN(6, "区间"),
    NONE(7, "无操作符");

    private final int code;
    private final String desc;

    OperatorType(int code, String desc) {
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
    public static OperatorType of(int code) {
        return Arrays.stream(values()).filter(e -> e.code == code).findFirst()
                .orElseThrow(() -> new BizException(BizCode.PARAM_ENUM_ERROR, "非法的结果比较操作符编码：" + code));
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
