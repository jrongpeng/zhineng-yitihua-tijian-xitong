package com.hms.common.serialize;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.JsonSerializer;
import com.fasterxml.jackson.databind.SerializerProvider;
import com.hms.common.annotation.Sensitive;
import com.hms.common.context.DataLevelContext;

import java.io.IOException;

/**
 * 脱敏序列化器，根据当前线程数据权限级别决定是否脱敏。
 * FULL 不脱敏；RESULT_ONLY/NONE 按字段类型脱敏。
 *
 * @author hms
 */
public class SensitiveSerializer extends JsonSerializer<String> {

    @Override
    public void serialize(String value, JsonGenerator gen, SerializerProvider serializers) throws IOException {
        if (value == null) {
            gen.writeNull();
            return;
        }
        Sensitive anno = findAnnotation(gen);
        if (anno == null || DataLevelContext.isFull()) {
            gen.writeString(value);
            return;
        }
        gen.writeString(mask(value, anno.value()));
    }

    /**
     * 从当前序列化上下文查找字段上的 Sensitive 注解。
     *
     * @param gen JsonGenerator
     * @return 注解，未找到返回 null
     */
    private Sensitive findAnnotation(JsonGenerator gen) {
        try {
            if (gen.getOutputContext().getCurrentName() == null) {
                return null;
            }
            Object currentValue = gen.getCurrentValue();
            if (currentValue == null) {
                return null;
            }
            String fieldName = gen.getOutputContext().getCurrentName();
            return currentValue.getClass().getDeclaredField(fieldName).getAnnotation(Sensitive.class);
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 按类型执行脱敏。
     *
     * @param value 原值
     * @param type  脱敏类型
     * @return 脱敏后字符串
     */
    public static String mask(String value, Sensitive.Type type) {
        if (value == null || value.isEmpty()) {
            return value;
        }
        switch (type) {
            case NAME:
                if (value.length() <= 1) {
                    return value;
                }
                return value.charAt(0) + "**";
            case PHONE:
                if (value.length() <= 7) {
                    return value.replaceAll("(\\d{3})\\d*", "$1****");
                }
                return value.substring(0, 3) + "****" + value.substring(value.length() - 4);
            case ID_CARD:
                if (value.length() <= 8) {
                    return "********";
                }
                return value.substring(0, 4) + "********" + value.substring(value.length() - 4);
            case ADDRESS:
                if (value.length() <= 6) {
                    return "******";
                }
                return value.substring(0, 6) + "******";
            case ALL:
                return "******";
            default:
                return value;
        }
    }
}
