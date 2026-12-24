package com.hms.common.util;

import cn.hutool.crypto.digest.DigestUtil;

/**
 * 哈希工具：身份证号/手机号哈希用于跨院区匹配，统一 SHA-256。
 *
 * @author hms
 */
public final class HashUtil {

    private HashUtil() {
    }

    /**
     * SHA-256 十六进制哈希。
     *
     * @param value 原文
     * @return 哈希值
     */
    public static String sha256(String value) {
        return value == null ? null : DigestUtil.sha256Hex(value);
    }
}
