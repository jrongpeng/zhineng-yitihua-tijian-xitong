package com.hms.admin.controller;

import com.hms.common.Constants;
import com.hms.common.core.BizCode;
import com.hms.common.core.R;
import com.hms.security.annotation.RequiresPerm;
import com.hms.service.message.MessageService;
import com.hms.service.message.RetryIntervalConfig;
import io.swagger.v3.oas.annotations.Operation;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 消息重试与任务管理接口。
 *
 * @author hms
 */
@RestController
@RequestMapping("/admin")
public class MessageController {

    private final MessageService messageService;
    private final RetryIntervalConfig retryConfig;

    /**
     * 构造控制器。
     */
    public MessageController(MessageService messageService, RetryIntervalConfig retryConfig) {
        this.messageService = messageService;
        this.retryConfig = retryConfig;
    }

    /**
     * 手动重发单条消息。
     */
    @PostMapping("/message/retry/{id}")
    @RequiresPerm("sys:config:message")
    @Operation(summary = "手动重发消息")
    public R<Boolean> retry(@PathVariable Long id, @RequestParam Long operatorId) {
        messageService.retryManually(id, operatorId);
        return R.ok(true);
    }

    /**
     * 批量重发消息（单次上限200）。
     */
    @PostMapping("/message/retry/batch")
    @RequiresPerm("sys:config:message")
    @Operation(summary = "批量重发消息", description = "单次上限200条")
    public R<Integer> retryBatch(@RequestBody List<Long> ids, @RequestParam Long operatorId) {
        if (ids == null || ids.isEmpty() || ids.size() > Constants.BATCH_RETRY_LIMIT) {
            return R.fail(BizCode.PARAM_ERROR, "批量重发条数必须在1-200之间");
        }
        ids.forEach(id -> messageService.retryManually(id, operatorId));
        return R.ok(ids.size());
    }

    /**
     * 热更新重试间隔配置。
     */
    @PostMapping("/message/retry-config")
    @RequiresPerm("sys:config:message")
    @Operation(summary = "热更新消息重试间隔")
    public R<Boolean> updateRetryConfig(@RequestParam String intervals) {
        retryConfig.reload(intervals);
        return R.ok(true);
    }
}
