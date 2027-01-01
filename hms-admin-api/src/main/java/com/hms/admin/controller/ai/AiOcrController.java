package com.hms.admin.controller.ai;

import com.hms.admin.service.ai.AiOcrService;
import com.hms.common.core.R;
import com.hms.security.annotation.RequiresPerm;
import com.hms.security.context.LoginUser;
import com.hms.security.context.LoginUserContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * AI 能力中心（P2-5）：报告 OCR 结构化。
 *
 * <p>接口前缀 {@code /admin/v2/ai/ocr}。贴一段报告文字（扫描件文字层、外院 PDF 复制出来都行）
 * 拆成指标明细；解析不出的行保留原文供人工对照。确认后只落 {@code ai_ocr_item}，
 * 不直接写体检业务表，避免污染正式结果。</p>
 *
 * @author hms
 */
@RestController
@RequestMapping("/admin/v2/ai/ocr")
@Tag(name = "AI 报告 OCR", description = "报告文字结构化、明细修正与确认")
public class AiOcrController {

    private static final Logger log = LoggerFactory.getLogger(AiOcrController.class);

    private final AiOcrService ocr;

    public AiOcrController(AiOcrService ocr) {
        this.ocr = ocr;
    }

    @PostConstruct
    public void bootstrap() {
        try {
            ocr.initTables();
            log.info("AI OCR 自检完成：ai_ocr_task / ai_ocr_item 就绪");
        } catch (Exception e) {
            log.warn("AI OCR 自检失败：{}", e.getMessage());
        }
    }

    @GetMapping("/sample")
    @RequiresPerm("exam:register:list")
    @Operation(summary = "样例报告文本")
    public R<Map<String, Object>> sample() {
        return R.ok(ocr.sample());
    }

    @PostMapping("/parse")
    @RequiresPerm("exam:register:list")
    @Operation(summary = "解析报告文字并入库")
    public R<Map<String, Object>> parse(@RequestBody Map<String, Object> body) {
        try {
            return R.ok(ocr.parse(body, operator()));
        } catch (IllegalArgumentException e) {
            return R.fail("400", e.getMessage());
        } catch (Exception e) {
            log.error("OCR 解析失败：{}", e.getMessage(), e);
            return R.fail("500", "解析失败：" + e.getMessage());
        }
    }

    @GetMapping("/page")
    @RequiresPerm("exam:register:list")
    @Operation(summary = "识别台账")
    public R<Map<String, Object>> page(@RequestParam(required = false) String keyword,
                                       @RequestParam(required = false) Integer statusFlag,
                                       @RequestParam(required = false) String dateFrom,
                                       @RequestParam(required = false) String dateTo,
                                       @RequestParam(defaultValue = "1") Integer page,
                                       @RequestParam(defaultValue = "20") Integer size) {
        return R.ok(ocr.page(keyword, statusFlag, dateFrom, dateTo,
                page == null ? 1 : page, size == null ? 20 : size));
    }

    @GetMapping("/task/{taskId}")
    @RequiresPerm("exam:register:list")
    @Operation(summary = "识别详情（含明细）")
    public R<Map<String, Object>> task(@PathVariable String taskId) {
        try {
            return R.ok(ocr.task(taskId));
        } catch (IllegalArgumentException e) {
            return R.fail("404", e.getMessage());
        }
    }

    @PostMapping("/task/{taskId}/confirm")
    @RequiresPerm("exam:register:list")
    @Operation(summary = "确认明细（可带人工修正后的明细）")
    public R<Map<String, Object>> confirm(@PathVariable String taskId,
                                          @RequestBody(required = false) Map<String, Object> body) {
        try {
            Object raw = body == null ? null : body.get("items");
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> items = raw instanceof List ? (List<Map<String, Object>>) raw : null;
            return R.ok(ocr.confirm(taskId, items, operator()));
        } catch (IllegalArgumentException e) {
            return R.fail("404", e.getMessage());
        }
    }

    @DeleteMapping("/task/{taskId}")
    @RequiresPerm("exam:register:list")
    @Operation(summary = "删除识别记录")
    public R<Map<String, Object>> remove(@PathVariable String taskId) {
        return ocr.remove(taskId) ? R.ok(Map.of("deleted", 1)) : R.fail("404", "记录不存在");
    }

    private String operator() {
        try {
            LoginUser u = LoginUserContext.get();
            if (u != null && u.getUsername() != null) {
                return u.getUsername();
            }
        } catch (Exception ignore) {
            // 无上下文时用系统名兜底
        }
        return "system";
    }
}
