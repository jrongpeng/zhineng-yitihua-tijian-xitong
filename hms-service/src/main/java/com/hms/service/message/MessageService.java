package com.hms.service.message;

import com.hms.common.Constants;
import com.hms.common.core.BizCode;
import com.hms.common.exception.BizException;
import com.hms.common.util.SnowflakeIdWorker;
import com.hms.dao.entity.MessageLog;
import com.hms.dao.entity.MessageTemplate;
import com.hms.dao.mapper.MessageLogMapper;
import com.hms.dao.mapper.MessageTemplateMapper;
import com.hms.service.message.dto.MessageDTO;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Map;

/**
 * 消息服务：业务侧统一调用 send()，内部落 sys_message_log(status=0) 并投递 RabbitMQ。
 * 模板渲染失败不发送空内容，转 send_status=2 并记录 fail_reason。
 *
 * @author hms
 */
@Slf4j
@Service
public class MessageService {

    public static final String EXCHANGE = "hms.message.exchange";
    public static final String ROUTING_SITE = "msg.site";
    public static final String ROUTING_SMS = "msg.sms";
    public static final String ROUTING_MINIAPP = "msg.miniapp";

    private final MessageLogMapper logMapper;
    private final MessageTemplateMapper templateMapper;
    private final RabbitTemplate rabbitTemplate;
    private final RetryIntervalConfig retryConfig;
    private final SnowflakeIdWorker idWorker = new SnowflakeIdWorker();

    /**
     * 构造消息服务。
     */
    public MessageService(MessageLogMapper logMapper, MessageTemplateMapper templateMapper,
                          RabbitTemplate rabbitTemplate, RetryIntervalConfig retryConfig) {
        this.logMapper = logMapper;
        this.templateMapper = templateMapper;
        this.rabbitTemplate = rabbitTemplate;
        this.retryConfig = retryConfig;
    }

    /**
     * 发送消息：渲染模板 → 落库 → 投递 MQ。
     *
     * @param dto 消息请求
     * @return 消息日志ID
     */
    @Transactional(rollbackFor = Exception.class)
    public Long send(MessageDTO dto) {
        MessageTemplate template = templateMapper.selectOne(new LambdaQueryWrapper<MessageTemplate>()
                .eq(MessageTemplate::getInstitutionId, dto.getInstitutionId())
                .eq(MessageTemplate::getTemplateCode, dto.getTemplateCode())
                .eq(MessageTemplate::getChannel, dto.getChannel())
                .eq(MessageTemplate::getStatus, 1));
        if (template == null) {
            throw new BizException(BizCode.EXTERNAL_ERROR, "消息模板未配置：" + dto.getTemplateCode());
        }
        String content = render(template.getContent(), dto.getVariables());
        if (content == null) {
            // 模板变量缺失，落失败日志但不抛异常阻塞主流程
            MessageLog failLog = buildLog(dto, "模板变量缺失", 2);
            logMapper.insert(failLog);
            return failLog.getId();
        }
        MessageLog logEntity = buildLog(dto, content, 0);
        logMapper.insert(logEntity);
        try {
            rabbitTemplate.convertAndSend(EXCHANGE, routingKey(dto.getChannel()), logEntity.getId().toString());
        } catch (Exception e) {
            log.warn("MQ 投递失败，等待补偿任务重试: {}", e.getMessage());
        }
        return logEntity.getId();
    }

    /**
     * 手动重发：重置状态与重试次数，记录操作人与次数。
     *
     * @param messageId 消息日志ID
     * @param operatorId 操作人
     */
    @Transactional(rollbackFor = Exception.class)
    public void retryManually(Long messageId, Long operatorId) {
        MessageLog entity = logMapper.selectById(messageId);
        if (entity == null) {
            throw new BizException(BizCode.PARAM_NOT_FOUND, "消息不存在");
        }
        MessageLog upd = new MessageLog();
        upd.setId(messageId);
        upd.setSendStatus(0);
        upd.setRetryCount(0);
        upd.setNextRetryTime(LocalDateTime.now());
        upd.setManualRetryCount((entity.getManualRetryCount() == null ? 0 : entity.getManualRetryCount()) + 1);
        upd.setLastRetryBy(operatorId);
        logMapper.updateById(upd);
        rabbitTemplate.convertAndSend(EXCHANGE, routingKey(entity.getChannel()), String.valueOf(messageId));
    }

    /**
     * 记录一次发送失败，更新重试次数与下次重试时间，达5次置为3不再重试。
     *
     * @param messageId 消息ID
     * @param reason    失败原因
     */
    public void markFail(Long messageId, String reason) {
        MessageLog entity = logMapper.selectById(messageId);
        if (entity == null) {
            return;
        }
        int retry = (entity.getRetryCount() == null ? 0 : entity.getRetryCount()) + 1;
        MessageLog upd = new MessageLog();
        upd.setId(messageId);
        upd.setRetryCount(retry);
        upd.setFailReason(reason == null ? "" : reason.substring(0, Math.min(500, reason.length())));
        if (retry >= retryConfig.getMaxRetry()) {
            upd.setSendStatus(3);
            upd.setNextRetryTime(null);
        } else {
            upd.setSendStatus(2);
            upd.setNextRetryTime(LocalDateTime.now().plus(retryConfig.getInterval(retry)));
        }
        logMapper.updateById(upd);
    }

    /**
     * 标记发送成功。
     *
     * @param messageId 消息ID
     * @param thirdMsgId 第三方消息ID
     */
    public void markSuccess(Long messageId, String thirdMsgId) {
        MessageLog upd = new MessageLog();
        upd.setId(messageId);
        upd.setSendStatus(1);
        upd.setSentAt(LocalDateTime.now());
        upd.setThirdMsgId(thirdMsgId);
        logMapper.updateById(upd);
    }

    /**
     * 渲染模板变量，缺失变量返回 null。
     */
    private String render(String content, Map<String, String> variables) {
        if (content == null) {
            return null;
        }
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\{([a-z]+)\\}").matcher(content);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String key = m.group(1);
            String value = variables == null ? null : variables.get(key);
            if (value == null) {
                return null;
            }
            m.appendReplacement(sb, java.util.regex.Matcher.quoteReplacement(value));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    /**
     * 构造消息日志对象。
     */
    private MessageLog buildLog(MessageDTO dto, String content, int status) {
        MessageLog logEntity = new MessageLog();
        logEntity.setId(idWorker.nextId());
        logEntity.setInstitutionId(dto.getInstitutionId());
        logEntity.setTemplateCode(dto.getTemplateCode());
        logEntity.setChannel(dto.getChannel());
        logEntity.setReceiverType(dto.getReceiverType());
        logEntity.setReceiverId(dto.getReceiverId());
        logEntity.setReceiverAddr(dto.getReceiverAddr());
        logEntity.setBizType(dto.getBizType());
        logEntity.setBizId(dto.getBizId());
        logEntity.setContentSnapshot(content);
        logEntity.setSendStatus(status);
        logEntity.setRetryCount(0);
        logEntity.setManualRetryCount(0);
        logEntity.setCreatedAt(LocalDateTime.now());
        return logEntity;
    }

    /**
     * 渠道 → 路由键。
     */
    private String routingKey(int channel) {
        return switch (channel) {
            case 2 -> ROUTING_SMS;
            case 3 -> ROUTING_MINIAPP;
            default -> ROUTING_SITE;
        };
    }
}
