package com.hms.common.enums;

import com.hms.common.core.BizCode;
import com.hms.common.exception.BizException;

import java.util.Arrays;

/**
 * 告警渠道。仅允许追加新编码，禁止修改或复用已废弃编码。
 * 版本 V1.0 / 2026-12-05
 *
 * @author hms
 */
public enum AlertChannel implements BaseEnum {

    POPUP(1, "后台弹窗"),
    SITE(2, "站内"),
    SMS(3, "短信"),
    MINIAPP(4, "小程序"),
    PHONE(5, "电话");

    private final int code;
    private final String desc;

    AlertChannel(int code, String desc) {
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
    public static AlertChannel of(int code) {
        return Arrays.stream(values()).filter(e -> e.code == code).findFirst()
                .orElseThrow(() -> new BizException(BizCode.PARAM_ENUM_ERROR, "非法的告警渠道编码：" + code));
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
