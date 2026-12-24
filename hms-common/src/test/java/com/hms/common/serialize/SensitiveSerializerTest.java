package com.hms.common.serialize;

import com.hms.common.annotation.Sensitive;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 脱敏序列化器单元测试。
 *
 * @author hms
 */
class SensitiveSerializerTest {

    @Test @DisplayName("姓名保留姓")
    void maskName() {
        assertEquals("张**", SensitiveSerializer.mask("张三丰", Sensitive.Type.NAME));
    }

    @Test @DisplayName("手机号中间4位")
    void maskPhone() {
        assertEquals("138****5678", SensitiveSerializer.mask("13812345678", Sensitive.Type.PHONE));
    }

    @Test @DisplayName("身份证中间8位")
    void maskIdCard() {
        assertEquals("3301********1234",
                SensitiveSerializer.mask("330101199001011234", Sensitive.Type.ID_CARD));
    }

    @Test @DisplayName("空值不处理")
    void maskNull() {
        assertNull(SensitiveSerializer.mask(null, Sensitive.Type.PHONE));
        assertEquals("", SensitiveSerializer.mask("", Sensitive.Type.NAME));
    }
}
