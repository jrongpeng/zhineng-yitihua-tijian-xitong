package com.hms.common.enums;

/**
 * 枚举基类，所有枚举以 int code 存库，禁止字符串存库。
 *
 * @author hms
 */
public interface BaseEnum {

    /**
     * 获取数字编码。
     *
     * @return 编码
     */
    int getCode();

    /**
     * 获取中文描述。
     *
     * @return 描述
     */
    String getDesc();
}
