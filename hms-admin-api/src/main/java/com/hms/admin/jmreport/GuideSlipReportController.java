package com.hms.admin.jmreport;

import com.hms.common.core.R;
import com.hms.service.v2.SysParamService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 体检单据与 JimuReport 工作台衔接接口。
 *
 * <p>当前先落地导检单；条码单、结算单、检查单后续按同一模式接入对应 JimuReport 报表编码。</p>
 *
 * <p>响应中同时带回系统参数 print.guide.engine 解析出的打印方式（engine / engineLabel），
 * 前端据此决定是走积木报表、iText 还是本地 HTML 模板，避免各入口各写一套判断。</p>
 */
@RestController
@RequestMapping("/admin/v2/jmreport")
@Tag(name = "JimuReport 单据套打", description = "导检单等单据在积木报表中的预览/打印入口配置")
public class GuideSlipReportController {

    /** 导检单报表编码：与 JimuReport 工作台报表 code 保持一致。 */
    public static final String GUIDE_REPORT_CODE = "HMS_GUIDE_SLIP";

    /** 导检单报表主键：JimuReport 预览接口按主键加载，code 仅用于工作台检索。 */
    public static final String GUIDE_REPORT_ID = "hms-guide-slip-000000000000001";

    private final SysParamService paramService;

    public GuideSlipReportController(SysParamService paramService) {
        this.paramService = paramService;
    }

    @GetMapping("/guide-slip")
    @Operation(summary = "导检单 JimuReport 预览地址")
    public R<Map<String, Object>> guideSlip(@RequestParam(required = false) String visitNo) {
        String engine = paramService.get(SysParamService.DEFAULT_INSTITUTION_ID, SysParamService.KEY_GUIDE_PRINT_ENGINE);
        String layoutValue = paramService.get(SysParamService.DEFAULT_INSTITUTION_ID, SysParamService.KEY_GUIDE_LAYOUT);
        com.hms.admin.service.GuideSlipLayout layout = com.hms.admin.service.GuideSlipLayout.of(layoutValue);
        String reportCode = com.hms.admin.service.GuideSlipLayout.reportCode(layout);
        String reportId = com.hms.admin.service.GuideSlipLayout.reportId(layout);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("reportCode", reportCode);
        out.put("reportId", reportId);
        out.put("layout", layout.getCode());
        out.put("visitNo", visitNo == null ? "" : visitNo.trim());
        out.put("engine", engine);
        out.put("engineLabel", "ITEXT".equalsIgnoreCase(engine) ? "iText PDF 模板"
                : "HTML".equalsIgnoreCase(engine) ? "HTML 本地模板" : "积木报表");
        out.put("iframeUrl", buildViewUrl(reportId, visitNo));
        out.put("viewUrl", buildViewUrl(reportId, visitNo));
        return R.ok(out);
    }

    private String buildViewUrl(String reportId, String visitNo) {
        // 积木报表查看页按主键解析报表，传 code 会取不到报表（页面空白）
        String url = "/jmreport/view/" + reportId;
        if (visitNo != null && !visitNo.isBlank()) {
            url += "?visitNo=" + visitNo.trim();
        }
        return url;
    }
}
