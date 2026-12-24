package com.hms.admin.controller;

import com.hms.admin.service.PrintDispatchService;
import com.hms.common.core.R;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 真实打印服务接口。
 *
 * <p>出纸目的地由系统参数决定：print.printer.name 有值 → 真机打印；
 * 留空或打印机不存在 → 虚拟打印机，PDF 落到 print.pdf.dir 并回传文件路径。</p>
 */
@RestController
@RequestMapping("/admin/v2/print")
@Tag(name = "真实打印服务", description = "按系统参数送打印机出纸，未配置打印机时生成 PDF 落地")
public class PrintDispatchController {

    private final PrintDispatchService service;

    public PrintDispatchController(PrintDispatchService service) {
        this.service = service;
    }

    @GetMapping("/settings")
    @Operation(summary = "当前出纸配置（打印机 / 虚拟打印目录 / 生效模式）")
    public R<Map<String, Object>> settings() {
        return R.ok(service.settings());
    }

    @GetMapping("/printers")
    @Operation(summary = "本机打印机清单")
    public R<List<Map<String, Object>>> printers() {
        return R.ok(service.printers());
    }

    /** 出单：body.type 单据类型，body.person/combos 渲染数据，body.printer 可临时覆盖打印机。 */
    @PostMapping("/dispatch")
    @Operation(summary = "真实打印或生成 PDF")
    public R<Map<String, Object>> dispatch(@RequestBody Map<String, Object> body) {
        try {
            return R.ok(service.dispatch(body));
        } catch (Exception e) {
            return R.fail("500", e.getMessage() == null ? "打印失败" : e.getMessage());
        }
    }
}
