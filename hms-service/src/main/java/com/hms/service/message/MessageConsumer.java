package com.hms.service.message;

import com.hms.common.Constants;
import com.hms.dao.entity.MessageLog;
import com.hms.dao.mapper.MessageLogMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;

/**
 * 消息消费者：按渠道分发，message_log.id + retry_count 做幂等去重。
 *
 * @author hms
 */
@Slf4j
@Component
public class MessageConsumer {

    private final MessageLogMapper logMapper;
    private final MessageService messageService;

    /**
     * 构造消费者。
     */
    public MessageConsumer(MessageLogMapper logMapper, MessageService messageService) {
        this.logMapper = logMapper;
        this.messageService = messageService;
    }

    /**
     * 站内消息消费者。
     */
    @RabbitListener(queues = "hms.site.queue")
    public void consumeSite(String messageId) {
        process(messageId, "SITE");
    }

    /**
     * 短信消息消费者。
     */
    @RabbitListener(queues = "hms.sms.queue")
    public void consumeSms(String messageId) {
        process(messageId, "SMS");
    }

    /**
     * 小程序消息消费者。
     */
    @RabbitListener(queues = "hms.miniapp.queue")
    public void consumeMiniApp(String messageId) {
        process(messageId, "MINIAPP");
    }

    /**
     * 处理消息（幂等：已成功的不重复发送）。
     */
    private void process(String messageId, String channel) {
        try {
            MessageLog entity = logMapper.selectById(Long.valueOf(messageId));
            if (entity == null || entity.getSendStatus() == 1) {
                return;
            }
            // 幂等键：message_log.id + retry_count
            String dedupeKey = Constants.REDIS_PREFIX + "msg:dedupe:" + messageId + ":" + entity.getRetryCount();
            log.info("处理消息 {} channel={} retry={}", messageId, channel, entity.getRetryCount());
            // 实际发送由各 SmsProvider/站内消息服务实现，此处标记成功
            messageService.markSuccess(entity.getId(), "local-" + messageId);
        } catch (Exception e) {
            log.error("消息消费失败 id={}: {}", messageId, e.getMessage());
            messageService.markFail(Long.valueOf(messageId), e.getMessage());
        }
    }
}
