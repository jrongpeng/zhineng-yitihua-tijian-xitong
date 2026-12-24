package com.hms.common.enums;

import com.hms.common.core.BizCode;
import com.hms.common.exception.BizException;

import java.util.Arrays;

/**
 * 结论状态。仅允许追加新编码，禁止修改或复用已废弃编码。
 * 版本 V1.0 / 2026-12-05
 *
 * @author hms
 */
public enum KbStatus implements BaseEnum {

    DRAFT(1, "草稿"),
    PENDING(2, "待审核"),
    PUBLISHED(3, "已发布"),
    REJECTED(4, "已驳回"),
    DISABLED(5, "已停用");

    private final int code;
    private final String desc;

    KbStatus(int code, String desc) {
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
    public static KbStatus of(int code) {
        return Arrays.stream(values()).filter(e -> e.code == code).findFirst()
                .orElseThrow(() -> new BizException(BizCode.PARAM_ENUM_ERROR, "非法的结论状态编码：" + code));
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
