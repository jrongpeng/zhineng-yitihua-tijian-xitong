package com.hms.admin.service;

import com.hms.service.v2.SysParamService;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.printing.Orientation;
import org.apache.pdfbox.printing.PDFPageable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import javax.print.PrintService;
import javax.print.PrintServiceLookup;
import java.awt.print.PrinterJob;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 真实打印调度：把「单据」变成真正出纸或真正落地 PDF。
 *
 * <p>流程：iText 模板服务生成 PDF → 按系统参数决定目的地</p>
 * <ul>
 *   <li>{@code print.printer.name} 有值：解析本机打印机后交给 javax.print 送纸（PDFBox 栅格化）；</li>
 *   <li>留空（或打印机不存在）：走虚拟打印机，把 PDF 存进 {@code print.pdf.dir} 并回传完整路径。</li>
 * </ul>
 *
 * <p>每次出单都落一条 {@code pe_print_task} 记录，printer_name 里写真实打印机名或「虚拟打印机(PDF)」，
 * 便于打印记录页与现场排查对账。</p>
 */
@Service
public class PrintDispatchService {

    private static final Logger log = LoggerFactory.getLogger(PrintDispatchService.class);

    /** 单据类型 → pe_print_task.print_type（1 导检单 / 2 条码单 / 4 检查单 / 5 个人报告 / 6 电子申请单）。 */
    private static final Map<String, Integer> TYPE_CODES = Map.of(
            "GUIDE", 1, "BARCODE", 2, "CHECK_SHEET", 4, "REPORT", 5, "ELECTRONIC_REQUEST", 6, "SETTLEMENT", 10
    );
    private static final Map<String, String> TYPE_LABELS = Map.of(
            "GUIDE", "导检单", "BARCODE", "条码单", "CHECK_SHEET", "检查单", "REPORT", "个人报告",
            "ELECTRONIC_REQUEST", "电子申请单", "SETTLEMENT", "体检结算单"
    );

    private static final String VIRTUAL_PRINTER_NAME = "虚拟打印机(PDF)";
    /** 打印任务主键本地序号；-1 表示尚未按库中最大值初始化 */
    private final AtomicLong idSeq = new AtomicLong(-1L);
    private static final ExecutorService PRINT_POOL = Executors.newSingleThreadExecutor((r) -> {
        Thread t = new Thread(r, "hms-print-worker");
        t.setDaemon(true);
        return t;
    });

    private final PdfTemplateService pdfTemplateService;
    private final SysParamService paramService;
    private final JdbcTemplate jdbc;

    public PrintDispatchService(PdfTemplateService pdfTemplateService, SysParamService paramService, JdbcTemplate jdbc) {
        this.pdfTemplateService = pdfTemplateService;
        this.paramService = paramService;
        this.jdbc = jdbc;
    }

    /** 当前出纸配置：打印机、解析结果、虚拟打印目录、生效模式。 */
    public Map<String, Object> settings() {
        String printer = param(SysParamService.KEY_PRINT_PRINTER);
        PrintService resolved = resolvePrinter(printer);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("printerParam", printer);
        out.put("printer", resolved == null ? "" : resolved.getName());
        out.put("printerFound", resolved != null);
        out.put("pdfDir", pdfDir());
        out.put("mode", resolved == null ? "PDF" : "PRINTER");
        out.put("modeLabel", resolved == null ? "虚拟打印机（PDF 落地）" : "真实打印机：" + resolved.getName());
        out.put("virtualPrinterName", VIRTUAL_PRINTER_NAME);
        return out;
    }

    /** 本机可用打印机清单（参数中心 / 打印面板可直接选）。 */
    public List<Map<String, Object>> printers() {
        List<Map<String, Object>> out = new ArrayList<>();
        PrintService def = PrintServiceLookup.lookupDefaultPrintService();
        String defName = def == null ? "" : def.getName();
        try {
            for (PrintService s : PrintServiceLookup.lookupPrintServices(null, null)) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("name", s.getName());
                m.put("default", s.getName().equals(defName));
                m.put("description", String.valueOf(s.getAttribute(javax.print.attribute.standard.PrinterInfo.class) == null
                        ? "" : s.getAttribute(javax.print.attribute.standard.PrinterInfo.class)));
                out.add(m);
            }
        } catch (Exception e) {
            log.warn("枚举打印机失败：{}", e.getMessage());
        }
        return out;
    }

    /**
     * 出单：渲染 PDF 后真实打印或落地保存。
     *
     * @param body 前端传入的渲染参数（type / person / combos / visitNo / fileName / printer 覆盖值）
     */
    public Map<String, Object> dispatch(Map<String, Object> body) throws IOException {
        String type = typeOf(body.get("type"));
        long started = System.currentTimeMillis();
        byte[] pdf;
        try {
            // 个人报告沿用榆中版模板（结果/参考值/结论由调用方按体检号装配后传入 body）
            pdf = "REPORT".equals(type)
                    ? pdfTemplateService.render("个人报告-榆中版", body)
                    : pdfTemplateService.render(type, body);
        } catch (Exception e) {
            throw new IOException("单据渲染失败：" + rootMessage(e), e);
        }

        String visitNo = text(body.get("visitNo"), text(personOf(body).get("visitNo"), ""));
        String personName = text(body.get("personName"), text(personOf(body).get("name"), ""));
        String jobName = text(body.get("fileName"), TYPE_LABELS.getOrDefault(type, "单据")
                + (visitNo.isEmpty() ? "" : "-" + visitNo));

        String printerParam = text(body.get("printer"), param(SysParamService.KEY_PRINT_PRINTER));
        PrintService service = resolvePrinter(printerParam);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("type", type);
        out.put("typeLabel", TYPE_LABELS.getOrDefault(type, "单据"));
        out.put("jobName", jobName);
        out.put("visitNo", visitNo);
        out.put("personName", personName);
        out.put("bytes", pdf.length);

        if (service != null) {
            try {
                int pages = printTo(service, pdf, jobName);
                out.put("mode", "PRINTER");
                out.put("printer", service.getName());
                out.put("pages", pages);
                out.put("message", "已送打印机「" + service.getName() + "」出纸 " + pages + " 页");
                out.put("durationMs", System.currentTimeMillis() - started);
                logTask(type, visitNo, personName, service.getName(), "已打印", null);
                return out;
            } catch (Exception e) {
                // 打印机故障（缺纸/脱机）时不吞掉任务：转存 PDF 并说明原因，现场可补打
                Path file = savePdf(pdf, type, jobName, visitNo);
                out.put("mode", "PDF");
                out.put("printer", service.getName());
                out.put("filePath", file.toString());
                out.put("fileName", file.getFileName().toString());
                out.put("message", "打印机「" + service.getName() + "」出纸失败（" + rootMessage(e) + "），已转存 PDF：" + file);
                out.put("durationMs", System.currentTimeMillis() - started);
                logTask(type, visitNo, personName, VIRTUAL_PRINTER_NAME, "已生成PDF", rootMessage(e));
                return out;
            }
        }

        Path file = savePdf(pdf, type, jobName, visitNo);
        out.put("mode", "PDF");
        out.put("filePath", file.toString());
        out.put("fileName", file.getFileName().toString());
        out.put("pdfDir", pdfDir());
        out.put("message", (printerParam.isBlank()
                ? "未配置打印机，已生成 PDF："
                : "打印机「" + printerParam + "」未找到，已生成 PDF：") + file);
        out.put("durationMs", System.currentTimeMillis() - started);
        logTask(type, visitNo, personName, VIRTUAL_PRINTER_NAME, "已生成PDF", null);
        return out;
    }

    /** PDF → 指定打印机（PDFBox 栅格化，A4 等比不裁切），最多等 120 秒。 */
    private int printTo(PrintService service, byte[] pdf, String jobName) throws Exception {
        Future<Integer> task = PRINT_POOL.submit(() -> {
            try (PDDocument doc = PDDocument.load(pdf)) {
                PrinterJob job = PrinterJob.getPrinterJob();
                job.setPrintService(service);
                job.setJobName(jobName);
                job.setPageable(new PDFPageable(doc, Orientation.AUTO, false, 1.0f));
                job.print();
                return doc.getNumberOfPages();
            }
        });
        try {
            return task.get(120, TimeUnit.SECONDS);
        } catch (java.util.concurrent.TimeoutException e) {
            task.cancel(true);
            throw new IOException("打印机 120 秒内未响应（可能脱机或缺纸）");
        } catch (java.util.concurrent.ExecutionException e) {
            throw new IOException(rootMessage(e.getCause() == null ? e : e.getCause()));
        }
    }

    /** 落地 PDF：目录取系统参数，文件名「单据-体检号-时间戳.pdf」。 */
    private Path savePdf(byte[] pdf, String type, String jobName, String visitNo) throws IOException {
        Path dir = Paths.get(pdfDir());
        try {
            Files.createDirectories(dir);
        } catch (IOException e) {
            dir = Paths.get(System.getProperty("user.home"), "hms-print");
            Files.createDirectories(dir);
        }
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss").format(new Date());
        String base = sanitize(TYPE_LABELS.getOrDefault(type, "单据")
                + (visitNo == null || visitNo.isBlank() ? "" : "-" + visitNo) + "-" + stamp);
        Path file = dir.resolve(base + ".pdf");
        int i = 1;
        while (Files.exists(file)) {
            file = dir.resolve(base + "-" + (++i) + ".pdf");
        }
        Files.write(file, pdf);
        return file;
    }

    private void logTask(String type, String visitNo, String personName, String printerName,
                         String statusName, String failReason) {
        String sql = "INSERT INTO pe_print_task (print_task_id,print_type,print_type_name,template_id,template_name," +
                "person_id,exam_no,person_name,print_count,print_status,print_status_name,printer_name," +
                "fail_reason,operator_id,operator_name,print_time,create_time) " +
                "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,NOW(),NOW())";
        Object[] args = {null, TYPE_CODES.getOrDefault(type, 1), TYPE_LABELS.getOrDefault(type, "单据"),
                "", "后端打印服务", "", visitNo, personName, 1, 1, statusName, printerName,
                failReason == null ? null : trim(failReason, 190), "", currentUser()};
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                args[0] = nextTaskId();
                jdbc.update(sql, args);
                return;
            } catch (Exception e) {
                // 主键冲突多半是重启后本地序号落后于库，重算后重试一次
                idSeq.set(-1L);
                if (attempt == 1) {
                    // 打印记录写失败不影响出纸结果
                    log.warn("写打印记录失败：{}", e.getMessage());
                }
            }
        }
    }

    /** 下一个打印任务主键：以库中当前最大值为基准自增，避免进程重启后主键冲突。 */
    private long nextTaskId() {
        if (idSeq.get() < 0) {
            synchronized (this) {
                if (idSeq.get() < 0) {
                    long base = 900000000000000000L;
                    try {
                        Long max = jdbc.queryForObject("SELECT COALESCE(MAX(print_task_id),0) FROM pe_print_task", Long.class);
                        if (max != null && max > base) base = max;
                    } catch (Exception e) {
                        log.warn("读取打印任务最大主键失败：{}", e.getMessage());
                    }
                    idSeq.set(base);
                }
            }
        }
        return idSeq.incrementAndGet();
    }

    /** 解析打印机：DEFAULT → 系统默认；名称精确匹配（忽略大小写）；空串/找不到 → null。 */
    private PrintService resolvePrinter(String name) {
        String want = name == null ? "" : name.trim();
        if (want.isEmpty()) return null;
        try {
            if ("DEFAULT".equalsIgnoreCase(want)) return PrintServiceLookup.lookupDefaultPrintService();
            for (PrintService s : PrintServiceLookup.lookupPrintServices(null, null)) {
                if (s.getName() != null && s.getName().equalsIgnoreCase(want)) return s;
            }
            for (PrintService s : PrintServiceLookup.lookupPrintServices(null, null)) {
                if (s.getName() != null && s.getName().toLowerCase().contains(want.toLowerCase())) return s;
            }
        } catch (Exception e) {
            log.warn("解析打印机「{}」失败：{}", want, e.getMessage());
        }
        return null;
    }

    private String pdfDir() {
        String v = param(SysParamService.KEY_PRINT_PDF_DIR);
        return v.isBlank() ? SysParamService.DEFAULT_PRINT_PDF_DIR : v.replace('\\', '/');
    }

    private String param(String key) {
        try {
            String v = paramService.get(SysParamService.DEFAULT_INSTITUTION_ID, key);
            return v == null ? "" : v.trim();
        } catch (Exception e) {
            return "";
        }
    }

    private String typeOf(Object raw) {
        String v = text(raw, "GUIDE").toUpperCase();
        switch (v) {
            case "1": case "导检单": return "GUIDE";
            case "2": case "条码单": return "BARCODE";
            case "4": case "检查单": return "CHECK_SHEET";
            case "5": case "个人报告": case "REPORT": case "PERSONAL_REPORT": case "PERSONAL_REPORT_YZ": return "REPORT";
            case "6": case "7": case "电子申请单": return "ELECTRONIC_REQUEST";
            case "10": case "结算单": case "体检结算单": case "SETTLEMENT": return "SETTLEMENT";
            default: return v;
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> personOf(Map<String, Object> body) {
        Object p = body.get("person");
        return p instanceof Map ? (Map<String, Object>) p : Map.of();
    }

    private String currentUser() {
        try {
            com.hms.security.context.LoginUser u = com.hms.security.context.LoginUserContext.get();
            return u == null || u.getUsername() == null ? "系统" : u.getUsername();
        } catch (Throwable e) {
            return "系统";
        }
    }

    private static String text(Object v, String def) {
        if (v == null) return def;
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? def : s;
    }

    private static String sanitize(String v) {
        return v.replaceAll("[\\\\/:*?\"<>|\\s]+", "_");
    }

    private static String trim(String v, int max) {
        return v.length() <= max ? v : v.substring(0, max);
    }

    private static String rootMessage(Throwable e) {
        Throwable t = e;
        while (t != null && t.getCause() != null && t.getCause() != t) t = t.getCause();
        String msg = t == null ? "" : String.valueOf(t.getMessage());
        return msg == null || msg.isBlank() ? (t == null ? "未知错误" : t.getClass().getSimpleName()) : msg;
    }
}
