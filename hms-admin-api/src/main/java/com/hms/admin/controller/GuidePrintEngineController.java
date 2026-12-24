package com.hms.admin.controller;

import com.hms.admin.service.GuidePrintCenter;
import com.hms.admin.service.GuideSlipLayout;
import com.hms.common.core.R;
import com.hms.service.v2.SysParamService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 导检单打印方式（系统参数 print.guide.engine）。
 *
 * <p>登记管理、现场登记等界面在打印 / 预览导检单前先读取本接口，由后端给出当前生效的出单通道：</p>
 * <ul>
 *   <li>JIMU：积木报表（JimuReport）在线设计稿直接输出；</li>
 *   <li>ITEXT：后端 iText PDF 模板生成 PDF 后打印；</li>
 *   <li>HTML：前端本地单据模板（slipTemplate）+ 隐藏 iframe 直出。</li>
 * </ul>
 *
 * <p>参数值保存在 sys_param（param_key = print.guide.engine），在「系统设置 → 系统参数中心」可改，
 * 保存后立即生效，无需重启。</p>
 */
@RestController
@RequestMapping("/admin/v2/print")
@Tag(name = "单据打印方式", description = "按系统参数决定导检单打印通道：积木报表 / iText / HTML")
public class GuidePrintEngineController {

    private final SysParamService paramService;

    public GuidePrintEngineController(SysParamService paramService) {
        this.paramService = paramService;
    }

    /** 当前生效的导检单打印方式 + 版式 + 中心抬头 + 可选枚举（供前端提示与参数中心展示）。 */
    @GetMapping("/guide-engine")
    @Operation(summary = "读取导检单打印方式与版式")
    public R<Map<String, Object>> guideEngine(@RequestParam(required = false) Long institutionId) {
        Long inst = institutionId == null ? SysParamService.DEFAULT_INSTITUTION_ID : institutionId;
        String engine = normalize(paramService.get(inst, SysParamService.KEY_GUIDE_PRINT_ENGINE));
        GuideSlipLayout layout = GuideSlipLayout.of(paramService.get(inst, SysParamService.KEY_GUIDE_LAYOUT));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("paramKey", SysParamService.KEY_GUIDE_PRINT_ENGINE);
        out.put("engine", engine);
        out.put("engineLabel", label(engine));
        out.put("defaultEngine", SysParamService.DEFAULT_GUIDE_PRINT_ENGINE);
        out.put("options", options());
        out.put("layoutKey", SysParamService.KEY_GUIDE_LAYOUT);
        out.put("layout", layout.getCode());
        out.put("layoutLabel", layout.getLabel());
        out.put("layoutTitle", layout.getTitle());
        out.put("layouts", GuideSlipLayout.options());
        out.putAll(GuidePrintCenter.from(paramService).toMap());
        return R.ok(out);
    }

    /** 版式清单：五套固定版式 + 自定义设计稿。 */
    @GetMapping("/guide-layouts")
    @Operation(summary = "导检单版式清单")
    public R<Map<String, Object>> guideLayouts(@RequestParam(required = false) Long institutionId) {
        Long inst = institutionId == null ? SysParamService.DEFAULT_INSTITUTION_ID : institutionId;
        GuideSlipLayout current = GuideSlipLayout.of(paramService.get(inst, SysParamService.KEY_GUIDE_LAYOUT));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("paramKey", SysParamService.KEY_GUIDE_LAYOUT);
        out.put("current", current.getCode());
        out.put("currentLabel", current.getLabel());
        out.put("defaultLayout", SysParamService.DEFAULT_GUIDE_LAYOUT);
        out.put("list", GuideSlipLayout.options());
        return R.ok(out);
    }

    /** 体检中心抬头：供前端 HTML 版式与打印预览取参数，避免前端写死机构名称。 */
    @GetMapping("/guide-center")
    @Operation(summary = "体检中心抬头信息")
    public R<Map<String, Object>> guideCenter() {
        Map<String, Object> out = new LinkedHashMap<>(GuidePrintCenter.from(paramService).toMap());
        out.put("nameKey", SysParamService.KEY_CENTER_NAME);
        out.put("nameEnKey", SysParamService.KEY_CENTER_NAME_EN);
        out.put("addrKey", SysParamService.KEY_CENTER_ADDR);
        out.put("telKey", SysParamService.KEY_CENTER_TEL);
        return R.ok(out);
    }

    private List<Map<String, Object>> options() {
        List<Map<String, Object>> list = new ArrayList<>();
        for (String e : SysParamService.GUIDE_PRINT_ENGINES) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("value", e);
            m.put("label", label(e));
            list.add(m);
        }
        return list;
    }

    private String label(String engine) {
        switch (engine) {
            case "ITEXT": return "iText PDF 模板";
            case "HTML": return "HTML 本地模板";
            default: return "积木报表";
        }
    }

    /** 兼容存量脏值：非枚举一律回落默认积木报表。 */
    private String normalize(String value) {
        String v = value == null ? "" : value.trim().toUpperCase();
        return SysParamService.GUIDE_PRINT_ENGINES.contains(v) ? v : SysParamService.DEFAULT_GUIDE_PRINT_ENGINE;
    }
}
