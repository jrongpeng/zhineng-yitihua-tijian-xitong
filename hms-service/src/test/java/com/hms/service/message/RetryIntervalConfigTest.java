package com.hms.service.message;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 消息重试间隔配置单元测试。
 *
 * @author hms
 */
class RetryIntervalConfigTest {

    private RetryIntervalConfig config;

    @BeforeEach
    void setUp() {
        config = new RetryIntervalConfig();
        config.reload("1m,5m,15m,30m,60m");
    }

    @Test @DisplayName("默认5次重试间隔解析正确")
    void parseIntervals() {
        assertEquals(5, config.getMaxRetry());
        assertEquals(Duration.ofMinutes(1), config.getInterval(1));
        assertEquals(Duration.ofMinutes(5), config.getInterval(2));
        assertEquals(Duration.ofMinutes(15), config.getInterval(3));
        assertEquals(Duration.ofMinutes(30), config.getInterval(4));
        assertEquals(Duration.ofMinutes(60), config.getInterval(5));
    }

    @Test @DisplayName("热更新配置生效")
    void hotReload() {
        config.reload("10s,20s");
        assertEquals(2, config.getMaxRetry());
        assertEquals(Duration.ofSeconds(10), config.getInterval(1));
        assertEquals(Duration.ofSeconds(20), config.getInterval(2));
    }

    @Test @DisplayName("超出次数取最后一次间隔")
    void clampInterval() {
        assertEquals(Duration.ofMinutes(60), config.getInterval(99));
    }

    @Test @DisplayName("空配置兜底为1分钟")
    void emptyConfigFallback() {
        config.reload("");
        assertEquals(1, config.getMaxRetry());
        assertEquals(Duration.ofMinutes(1), config.getInterval(1));
    }
}
