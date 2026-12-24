package com.hms.common.enums;

import com.hms.common.core.BizCode;
import com.hms.common.exception.BizException;

import java.util.Arrays;

/**
 * 阳性等级枚举。A=危急 B=高危 C=中危 D=低危；数据库存 A/B/C/D 字符，
 * 枚举 code 用于排序与比较（数字越小越严重）。
 * 版本 V1.0 / 2026-12-05
 *
 * @author hms
 */
public enum PositiveLevel implements BaseEnum {

    A(1, "A", "危急"),
    B(2, "B", "高危"),
    C(3, "C", "中危"),
    D(4, "D", "低危");

    private final int code;
    private final String letter;
    private final String desc;

    PositiveLevel(int code, String letter, String desc) {
        this.code = code;
        this.letter = letter;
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
     * 获取落库字符。
     *
     * @return A/B/C/D
     */
    public String getLetter() {
        return letter;
    }

    /**
     * 按数字编码获取枚举。
     *
     * @param code 编码
     * @return 枚举
     */
    public static PositiveLevel of(int code) {
        return Arrays.stream(values()).filter(e -> e.code == code).findFirst()
                .orElseThrow(() -> new BizException(BizCode.PARAM_ENUM_ERROR, "非法的阳性等级编码：" + code));
    }

    /**
     * 按落库字符获取枚举。
     *
     * @param letter A/B/C/D
     * @return 枚举
     */
    public static PositiveLevel ofLetter(String letter) {
        return Arrays.stream(values()).filter(e -> e.letter.equalsIgnoreCase(letter)).findFirst()
                .orElseThrow(() -> new BizException(BizCode.PARAM_ENUM_ERROR, "非法的阳性等级：" + letter));
    }

    /**
     * 判断字符是否合法。
     *
     * @param letter 字符
     * @return 合法返回 true
     */
    public static boolean isValid(String letter) {
        return letter != null && Arrays.stream(values()).anyMatch(e -> e.letter.equals(letter));
    }

    /**
     * 取更严重等级（数字小者优先），用于更新体检主表最高阳性等级。
     *
     * @param a 等级A，可空
     * @param b 等级B，可空
     * @return 更严重等级；两者皆空返回 null
     */
    public static PositiveLevel higher(PositiveLevel a, PositiveLevel b) {
        if (a == null) {
            return b;
        }
        if (b == null) {
            return a;
        }
        return a.code <= b.code ? a : b;
    }
}
