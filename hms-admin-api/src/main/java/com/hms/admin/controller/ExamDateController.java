package com.hms.admin.controller;

import com.hms.common.core.R;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 体检日期确认：登记时为空，来检确认 / 科室首个项目已检 / 自助机打印时回填当天。
 */
@RestController
@Tag(name = "体检日期", description = "体检日期回填与来检确认")
public class ExamDateController {

    private final ExamDateService examDateService;

    public ExamDateController(ExamDateService examDateService) { this.examDateService = examDateService; }

    /** 来检确认：回填体检日期，并把人员状态推进到在检。 */
    @PostMapping("/admin/v2/exam-date/confirm")
    @Operation(summary = "来检确认（回填体检日期）")
    public R<Map<String, Object>> confirm(@RequestBody Map<String, Object> body) {
        String visitNo = String.valueOf(body.getOrDefault("visitNo", ""));
        String source = String.valueOf(body.getOrDefault("source", "ARRIVE_CONFIRM"));
        String date = examDateService.ensureToday(visitNo, true);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("visitNo", visitNo);
        out.put("examDate", date);
        out.put("source", source);
        return R.ok(out);
    }

    /** 自助机打印导检单/条码单时调用；已有体检日期不会被覆盖。 */
    @PostMapping("/kiosk/exam-date/confirm")
    @Operation(summary = "自助机打印时回填体检日期")
    public R<Map<String, Object>> kioskConfirm(@RequestBody Map<String, Object> body) {
        String visitNo = String.valueOf(body.getOrDefault("visitNo", ""));
        String idCard = String.valueOf(body.getOrDefault("idCard", ""));
        String date = examDateService.ensureTodayByIdCardOrVisitNo(visitNo, idCard);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("visitNo", visitNo);
        out.put("examDate", date);
        return R.ok(out);
    }
}
