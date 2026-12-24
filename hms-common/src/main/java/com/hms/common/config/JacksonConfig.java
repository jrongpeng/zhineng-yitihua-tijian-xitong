package com.hms.common.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.module.SimpleModule;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.fasterxml.jackson.datatype.jsr310.ser.LocalDateTimeSerializer;
import com.fasterxml.jackson.datatype.jsr310.ser.LocalDateSerializer;
import com.fasterxml.jackson.datatype.jsr310.deser.LocalDateTimeDeserializer;
import com.fasterxml.jackson.datatype.jsr310.deser.LocalDateDeserializer;
import org.springframework.boot.autoconfigure.jackson.Jackson2ObjectMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * 全局 Jackson 配置：Long 型 ID 序列化为 String 防止前端精度丢失，
 * 时间统一 yyyy-MM-dd HH:mm:ss / yyyy-MM-dd。
 *
 * @author hms
 */
@Configuration
public class JacksonConfig {

    public static final String DATE_TIME_PATTERN = "yyyy-MM-dd HH:mm:ss";
    public static final String DATE_PATTERN = "yyyy-MM-dd";

    /**
     * 自定义 Jackson 构建器。
     *
     * @return 自定义器
     */
    @Bean
    public Jackson2ObjectMapperBuilderCustomizer jacksonCustomizer() {
        return builder -> {
            SimpleModule module = new SimpleModule();
            module.addSerializer(Long.class, ToStringSerializer.instance);
            module.addSerializer(Long.TYPE, ToStringSerializer.instance);
            module.addSerializer(java.sql.Date.class, ToStringSerializer.instance);
            JavaTimeModule timeModule = new JavaTimeModule();
            DateTimeFormatter dtf = DateTimeFormatter.ofPattern(DATE_TIME_PATTERN);
            DateTimeFormatter df = DateTimeFormatter.ofPattern(DATE_PATTERN);
            timeModule.addSerializer(LocalDateTime.class, new LocalDateTimeSerializer(dtf));
            timeModule.addDeserializer(LocalDateTime.class, new LocalDateTimeDeserializer(dtf));
            timeModule.addSerializer(LocalDate.class, new LocalDateSerializer(df));
            timeModule.addDeserializer(LocalDate.class, new LocalDateDeserializer(df));
            builder.modulesToInstall(module, timeModule);
        };
    }
}
