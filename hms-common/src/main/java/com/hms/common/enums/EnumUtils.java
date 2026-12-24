package com.hms.common.enums;

import com.hms.common.exception.BizException;
import com.hms.common.core.BizCode;

import java.util.Arrays;

/**
 * 枚举工具类：按编码转换，非法值抛业务异常。
 *
 * @author hms
 */
public final class EnumUtils {

    private EnumUtils() {
    }

    /**
     * 校验编码是否属于指定枚举。
     *
     * @param enumClass 枚举类型
     * @param code      编码
     * @return 合法返回 true
     */
    public static boolean isValid(Class<? extends BaseEnum> enumClass, int code) {
        return enumClass != null && Arrays.stream(enumClass.getEnumConstants()).anyMatch(e -> e.getCode() == code);
    }

    /**
     * 按编码取枚举，非法值抛参数错误。
     *
     * @param enumClass 枚举类型
     * @param code      编码
     * @param <E>       枚举泛型
     * @return 枚举实例
     */
    public static <E extends BaseEnum> E of(Class<E> enumClass, int code) {
        return Arrays.stream(enumClass.getEnumConstants())
                .filter(e -> e.getCode() == code)
                .findFirst()
                .orElseThrow(() -> new BizException(BizCode.PARAM_ENUM_ERROR,
                        "非法的枚举编码：" + code + "，枚举：" + enumClass.getSimpleName()));
    }
}
