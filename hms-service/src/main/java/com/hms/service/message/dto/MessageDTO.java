package com.hms.service.message.dto;

import lombok.Builder;
import lombok.Data;

import java.util.HashMap;
import java.util.Map;

/**
 * 消息发送请求对象。
 *
 * @author hms
 */
@Data
@Builder
public class MessageDTO {

    private Long institutionId;
    /** 模板编码：ALERT_A/ALERT_B/PRE_EXAM_NOTICE/RECHECK_REMIND */
    private String templateCode;
    /** 渠道：1站内 2短信 3小程序 */
    private Integer channel;
    /** 接收人类型：1医生 2健康管理师 3管理员 4客户 */
    private Integer receiverType;
    private Long receiverId;
    /** 接收地址：手机号或openid */
    private String receiverAddr;
    private String bizType;
    private String bizId;
    /** 模板变量 */
    @Builder.Default
    private Map<String, String> variables = new HashMap<>();

    /**
     * 添加模板变量。
     *
     * @param key   变量名
     * @param value 变量值
     */
    public void variable(String key, String value) {
        if (variables == null) {
            variables = new HashMap<>();
        }
        variables.put(key, value);
    }
}
