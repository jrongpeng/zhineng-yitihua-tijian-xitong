package com.hms.admin.controller;

import com.hms.common.core.R;
import com.hms.admin.service.PdfTemplateService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * 统一 PDF 模板填充接口。
 *
 * <p>导检单、条码单、检查单、个人报告、团体报告全部通过本接口按模板生成 PDF。</p>
 */
@RestController
@RequestMapping("/admin/v2/pdf-template")
@Tag(name = "PDF 模板填充", description = "导检单/条码单/检查单/个人报告/团体报告统一 PDF 生成")
public class PdfTemplateController {

    private final PdfTemplateService service;

    public PdfTemplateController(PdfTemplateService service) {
        this.service = service;
    }

    @GetMapping("/types")
    @Operation(summary = "PDF 模板类型清单")
    public R<Map<String, Object>> types() {
        return R.ok(Map.of("list", service.types()));
    }

    /** 渲染 PDF。body.type 指定模板；download=true 时以下载方式返回。 */
    @PostMapping("/render")
    @Operation(summary = "按模板填充生成 PDF")
    public ResponseEntity<byte[]> render(@RequestBody Map<String, Object> body) {
        try {
            String type = string(body.get("type"), "GUIDE");
            byte[] pdf = service.render(type, body);
            String fileName = string(body.get("fileName"), defaultFileName(type));
            if (!fileName.toLowerCase().endsWith(".pdf")) fileName += ".pdf";

            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_PDF);
            headers.setContentLength(pdf.length);
            boolean download = Boolean.parseBoolean(string(body.get("download"), "false"));
            ContentDisposition cd = download
                    ? ContentDisposition.attachment().filename(fileName, StandardCharsets.UTF_8).build()
                    : ContentDisposition.inline().filename(fileName, StandardCharsets.UTF_8).build();
            headers.setContentDisposition(cd);
            headers.add("X-Content-Type-Options", "nosniff");
            return new ResponseEntity<>(pdf, headers, HttpStatus.OK);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().header("X-Error-Message", safeHeader(e.getMessage())).build();
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .header("X-Error-Message", safeHeader(e.getMessage())).build();
        }
    }

    private String defaultFileName(String type) {
        String v = type == null ? "GUIDE" : type.toUpperCase();
        switch (v) {
            case "2": case "BARCODE": return "标本条码单";
            case "4": case "CHECK_SHEET": return "检查单";
            case "5": case "PERSONAL_REPORT": return "个人体检报告";
            case "8": case "GROUP_REPORT": return "团体体检报告";
            case "6": case "7": case "ELECTRONIC_REQUEST": return "电子申请单";
            default: return "健康体检导检单";
        }
    }

    private String string(Object v, String d) {
        if (v == null) return d;
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? d : s;
    }

    private String safeHeader(String v) {
        String s = string(v, "PDF 生成失败");
        return s.replaceAll("[\\r\\n]+", " ").substring(0, Math.min(180, s.length()));
    }
}
