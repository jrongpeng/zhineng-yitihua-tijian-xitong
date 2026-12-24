package com.hms.common.enums;

import com.hms.common.core.BizCode;
import com.hms.common.exception.BizException;

import java.util.Arrays;

/**
 * 体检状态机枚举。编码以 10 递增，仅允许追加新编码，禁止修改或复用废弃编码。
 * 版本 V1.0 / 2026-12-05
 *
 * @author hms
 */
public enum VisitStatus implements BaseEnum {

    APPOINTED(10, "已预约"),
    REGISTERED(20, "已登记"),
    EXAMINING(30, "在检"),
    EXAM_FINISHED(40, "检完"),
    PRE_CHIEF_DONE(50, "预总检完成"),
    CHIEF_DONE(60, "总检完成"),
    AUDIT_DONE(70, "总审完成"),
    REPORT_PUBLISHED(80, "报告已发布"),
    FOLLOWUP_CLOSED(90, "随访闭环"),
    VOID(99, "已作废");

    private final int code;
    private final String desc;

    VisitStatus(int code, String desc) {
        this.code = code;
        this.desc = desc;
    }

    @Override
    public int getCode() {
        return code;
    }

    @Override
    public String getDesc() {
        return desc;
    }

    /**
     * 按编码获取枚举，非法编码抛业务异常。
     *
     * @param code 编码
     * @return 枚举
     */
    public static VisitStatus of(int code) {
        return Arrays.stream(values()).filter(e -> e.code == code).findFirst()
                .orElseThrow(() -> new BizException(BizCode.PARAM_ENUM_ERROR, "非法的体检状态编码：" + code));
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
