package com.hms.common.util;

import com.hms.common.exception.BizException;
import lombok.extern.slf4j.Slf4j;

/**
 * 雪花ID生成器，64位：符号位(1) + 时间戳(41) + 机器ID(10) + 序列号(12)。
 * 时钟回拨处理：回拨小于5ms等待，大于5ms抛异常并告警。
 *
 * @author hms
 */
@Slf4j
public final class SnowflakeIdWorker {

    /** 起始时间戳：2024-01-01 00:00:00 */
    public static final long EPOCH = 1704067200000L;
    /** 允许的最大时钟回拨毫秒 */
    public static final long MAX_BACKOFF_MS = 5L;

    /** 标准雪花布局：41位时间戳 + 5位数据中心 + 5位机器 + 12位序列 = 63位，保证 Long 正数 */
    private static final long WORKER_ID_BITS = 5L;
    private static final long DATACENTER_ID_BITS = 5L;
    private static final long SEQUENCE_BITS = 12L;
    private static final long MAX_WORKER_ID = ~(-1L << WORKER_ID_BITS);
    private static final long MAX_DATACENTER_ID = ~(-1L << DATACENTER_ID_BITS);
    private static final long SEQUENCE_MASK = ~(-1L << SEQUENCE_BITS);
    private static final long WORKER_ID_SHIFT = SEQUENCE_BITS;
    private static final long DATACENTER_ID_SHIFT = SEQUENCE_BITS + WORKER_ID_BITS;
    private static final long TIMESTAMP_SHIFT = SEQUENCE_BITS + WORKER_ID_BITS + DATACENTER_ID_BITS;

    private final long workerId;
    private final long datacenterId;
    private long lastTimestamp = -1L;
    private long sequence = 0L;

    /**
     * 构造雪花ID生成器。
     *
     * @param workerId     机器ID，0-1023
     * @param datacenterId 数据中心ID，0-1023
     */
    public SnowflakeIdWorker(long workerId, long datacenterId) {
        if (workerId < 0 || workerId > MAX_WORKER_ID || datacenterId < 0 || datacenterId > MAX_DATACENTER_ID) {
            throw new IllegalArgumentException("workerId/datacenterId 超出范围");
        }
        this.workerId = workerId;
        this.datacenterId = datacenterId;
    }

    /**
     * 默认构造器，使用进程哈希生成机器ID。
     */
    public SnowflakeIdWorker() {
        long hash = System.getProperty("user.name", "hms").hashCode();
        this.workerId = Math.abs(hash % 32);
        this.datacenterId = Math.abs((hash >> 8) % 32);
    }

    /**
     * 生成下一个ID（线程安全）。
     * 时钟回拨小于5ms自旋等待，超过5ms抛系统异常并记录告警日志。
     *
     * @return 雪花ID
     */
    public synchronized long nextId() {
        long current = System.currentTimeMillis();
        long diff = lastTimestamp - current;
        if (diff > 0) {
            if (diff <= MAX_BACKOFF_MS) {
                while (System.currentTimeMillis() <= lastTimestamp) {
                    // 等待时钟追上
                }
                current = System.currentTimeMillis();
            } else {
                log.error("【严重告警】雪花ID时钟回拨 {}ms，超过阈值 {}ms，拒绝生成ID", diff, MAX_BACKOFF_MS);
                throw new BizException("50000", "系统时钟异常，拒绝生成ID");
            }
        }
        if (current == lastTimestamp) {
            sequence = (sequence + 1) & SEQUENCE_MASK;
            if (sequence == 0) {
                while (System.currentTimeMillis() <= lastTimestamp) {
                    // 等待下一毫秒
                }
                current = System.currentTimeMillis();
            }
        } else {
            // 新毫秒序列号必须从0开始递增；单调递增不依赖随机起点，
            // 随机起点会造成同一毫秒内ID重复（已由单测覆盖）。
            sequence = 0L;
        }
        lastTimestamp = current;
        return ((current - EPOCH) << TIMESTAMP_SHIFT)
                | (datacenterId << DATACENTER_ID_SHIFT)
                | (workerId << WORKER_ID_SHIFT)
                | sequence;
    }
}
