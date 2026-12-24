package com.hms.common.util;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 雪花ID生成器单元测试。
 *
 * @author hms
 */
class SnowflakeIdWorkerTest {

    @Test @DisplayName("单实例生成10万个ID无重复")
    void unique() {
        SnowflakeIdWorker worker = new SnowflakeIdWorker(1, 1);
        Set<Long> ids = new HashSet<>(100000);
        for (int i = 0; i < 100000; i++) {
            ids.add(worker.nextId());
        }
        assertEquals(100000, ids.size());
    }

    @Test @DisplayName("ID为正数且递增")
    void increasing() {
        SnowflakeIdWorker worker = new SnowflakeIdWorker(2, 1);
        long prev = worker.nextId();
        for (int i = 0; i < 1000; i++) {
            long cur = worker.nextId();
            assertTrue(cur > prev);
            assertTrue(cur > 0);
            prev = cur;
        }
    }

    @Test @DisplayName("不同机器ID生成不冲突")
    void multiWorker() {
        SnowflakeIdWorker w1 = new SnowflakeIdWorker(1, 1);
        SnowflakeIdWorker w2 = new SnowflakeIdWorker(2, 1);
        Set<Long> ids = new HashSet<>();
        for (int i = 0; i < 10000; i++) {
            ids.add(w1.nextId());
            ids.add(w2.nextId());
        }
        assertEquals(20000, ids.size());
    }
}
