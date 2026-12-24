package com.hms.service.queue;

import com.hms.common.Constants;
import com.hms.common.core.BizCode;
import com.hms.common.exception.BizException;
import com.hms.dao.entity.ExamOrderItem;
import com.hms.dao.mapper.ExamOrderItemMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 叫号服务：队列维度 院区+科室+日期，Redis List 存序号，Hash 存当前叫号状态。
 * 支持普通叫号、优先叫号（插入队首并记录原因）、过号重排（增加 call_count）、超时自动过号。
 *
 * @author hms
 */
@Slf4j
@Service
public class QueueService {

    @Value("${hms.queue.call-timeout-seconds:120}")
    private long callTimeoutSeconds;

    private final StringRedisTemplate redisTemplate;
    private final ExamOrderItemMapper orderItemMapper;

    /**
     * 构造叫号服务。
     */
    public QueueService(StringRedisTemplate redisTemplate, ExamOrderItemMapper orderItemMapper) {
        this.redisTemplate = redisTemplate;
        this.orderItemMapper = orderItemMapper;
    }

    /**
     * 生成队列 key。
     */
    private String queueKey(Long campusId, Long deptId) {
        String date = LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE);
        return Constants.QUEUE_PREFIX + campusId + ":" + deptId + ":" + date;
    }

    /**
     * 加入队列。
     *
     * @param campusId 院区
     * @param deptId   科室
     * @param orderItemId 检项ID
     */
    public Long enqueue(Long campusId, Long deptId, Long orderItemId) {
        String key = queueKey(campusId, deptId);
        Long seq = redisTemplate.opsForValue().increment(key + ":seq");
        redisTemplate.opsForList().rightPush(key + ":list", orderItemId + ":" + seq);
        redisTemplate.expire(key + ":list", 24, TimeUnit.HOURS);
        ExamOrderItem upd = new ExamOrderItem();
        upd.setId(orderItemId);
        upd.setQueueNo(seq.intValue());
        orderItemMapper.updateById(upd);
        return seq;
    }

    /**
     * 优先叫号：插入队首并记录原因。
     *
     * @param reason 优先原因（VIP/老人）
     */
    public void enqueuePriority(Long campusId, Long deptId, Long orderItemId, String reason) {
        String key = queueKey(campusId, deptId);
        redisTemplate.opsForList().leftPush(key + ":list", orderItemId + ":P:" + (reason == null ? "" : reason));
        log.info("优先叫号 orderItem={} reason={}", orderItemId, reason);
    }

    /**
     * 叫下一号。
     *
     * @return 叫号信息（orderItemId:seq），队列空返回 null
     */
    public String callNext(Long campusId, Long deptId) {
        String key = queueKey(campusId, deptId);
        String item = redisTemplate.opsForList().leftPop(key + ":list");
        if (item == null) {
            return null;
        }
        try {
            Long orderItemId = Long.valueOf(item.split(":")[0]);
            ExamOrderItem upd = new ExamOrderItem();
            upd.setId(orderItemId);
            upd.setCallCount(1);
            upd.setCalledAt(java.time.LocalDateTime.now());
            orderItemMapper.updateById(upd);
            redisTemplate.opsForValue().set(key + ":current", item, callTimeoutSeconds, TimeUnit.SECONDS);
        } catch (NumberFormatException e) {
            log.warn("叫号数据格式异常: {}", item);
        }
        return item;
    }

    /**
     * 过号重排：保留原序号，增加 call_count，重新入队尾。
     *
     * @param orderItemId 检项ID
     */
    public void recall(Long campusId, Long deptId, Long orderItemId) {
        String key = queueKey(campusId, deptId);
        ExamOrderItem item = orderItemMapper.selectById(orderItemId);
        if (item == null) {
            throw new BizException(BizCode.PARAM_NOT_FOUND, "检项不存在");
        }
        ExamOrderItem upd = new ExamOrderItem();
        upd.setId(orderItemId);
        upd.setCallCount((item.getCallCount() == null ? 0 : item.getCallCount()) + 1);
        orderItemMapper.updateById(upd);
        redisTemplate.opsForList().rightPush(key + ":list", orderItemId + ":" + item.getQueueNo());
    }

    /**
     * 获取队列长度。
     */
    public Long queueSize(Long campusId, Long deptId) {
        return redisTemplate.opsForList().size(queueKey(campusId, deptId) + ":list");
    }
}
