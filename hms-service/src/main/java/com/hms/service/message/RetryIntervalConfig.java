package com.hms.service.message;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * 消息重试间隔配置：hms.message.retry-intervals=1m,5m,15m,30m,60m，支持热更新。
 * 由于工程不引入 Spring Cloud，这里通过 setter + @Value 实现配置注入，
 * 后台修改配置后调用 reload 即可热更新。
 *
 * @author hms
 */
@Slf4j
@Component
public class RetryIntervalConfig {

    @Value("${hms.message.retry-intervals:1m,5m,15m,30m,60m}")
    private String intervalsText;

    private volatile List<Duration> intervals = new ArrayList<>();

    /**
     * 初始化后解析配置。
     */
    @jakarta.annotation.PostConstruct
    public void init() {
        reload(intervalsText);
    }

    /**
     * 重新加载间隔配置（后台热更新调用）。
     *
     * @param text 逗号分隔的间隔，如 1m,5m,15m
     */
    public void reload(String text) {
        List<Duration> parsed = new ArrayList<>();
        if (text != null) {
            for (String part : text.split(",")) {
                String s = part.trim();
                if (s.isEmpty()) {
                    continue;
                }
                try {
                    char unit = s.charAt(s.length() - 1);
                    long value = Long.parseLong(s.substring(0, s.length() - 1));
                    parsed.add(switch (unit) {
                        case 'm' -> Duration.ofMinutes(value);
                        case 'h' -> Duration.ofHours(value);
                        case 's' -> Duration.ofSeconds(value);
                        default -> Duration.ofMinutes(value);
                    });
                } catch (Exception e) {
                    log.warn("非法的重试间隔配置: {}", s);
                }
            }
        }
        if (parsed.isEmpty()) {
            parsed.add(Duration.ofMinutes(1));
        }
        this.intervals = parsed;
        log.info("消息重试间隔已加载: {}", parsed);
    }

    /**
     * 获取第 n 次重试的间隔（n 从 1 开始）。
     *
     * @param retryCount 已重试次数
     * @return 间隔
     */
    public Duration getInterval(int retryCount) {
        int idx = Math.max(0, Math.min(retryCount - 1, intervals.size() - 1));
        return intervals.get(idx);
    }

    /**
     * 最大重试次数 = 间隔配置数量。
     *
     * @return 最大重试次数
     */
    public int getMaxRetry() {
        return intervals.size();
    }
}
