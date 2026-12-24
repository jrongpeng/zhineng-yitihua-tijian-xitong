package com.hms.admin.controller;

import com.hms.common.core.R;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.util.*;

/**
 * 人员体检状态字典：11 种状态及颜色，前端所有人员信息字色统一从此处取，不硬编码。
 */
@RestController
@RequestMapping("/admin/v2/person-status")
@Tag(name = "人员状态字典", description = "11 种体检状态与颜色")
public class PersonStatusController {

    private final JdbcTemplate jdbc;

    public PersonStatusController(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    @GetMapping("/dict")
    @Operation(summary = "11 种人员状态字典（含颜色）")
    public R<List<Map<String, Object>>> dict() {
        return R.ok(jdbc.queryForList("SELECT status_code statusCode,status_name statusName,status_color statusColor,"
                + "sort,can_report_flag canReportFlag,allow_back_flag allowBackFlag,memo "
                + "FROM pe_person_status_dict ORDER BY sort"));
    }

    /** 批量取全部人员当前状态色：键为体检号 / 人员ID / 证件号，供各列表页统一着色。 */
    @GetMapping("/colors")
    @Operation(summary = "全部人员状态色映射")
    public R<Map<String, Object>> colors() {
        List<Map<String, Object>> rs = jdbc.queryForList(
                "SELECT p.pe_no,p.person_id,p.id_card_no,IFNULL(p.person_status,'10') person_status,"
                        + "IFNULL(d.status_name,'登记') status_name,IFNULL(d.status_color,'#86909C') status_color "
                        + "FROM pe_person p LEFT JOIN pe_person_status_dict d "
                        + "ON d.status_code=IFNULL(p.person_status,'10')");
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map<String, Object> r : rs) {
            Object st = m("personStatus", r.get("person_status"), "statusName", r.get("status_name"),
                    "statusColor", r.get("status_color"));
            if (r.get("pe_no") != null) out.put(String.valueOf(r.get("pe_no")), st);
            if (r.get("person_id") != null) out.put(String.valueOf(r.get("person_id")), st);
            if (r.get("id_card_no") != null) out.put(String.valueOf(r.get("id_card_no")), st);
        }
        return R.ok(out);
    }

    private static Map<String, Object> m(Object... kv) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) out.put(String.valueOf(kv[i]), kv[i + 1]);
        return out;
    }

    /** 按体检号取人员当前状态，便于列表接口补齐状态色。 */
    @GetMapping("/of")
    @Operation(summary = "按体检号查询人员状态")
    public R<Map<String, Object>> of(@RequestParam String visitNo) {
        List<Map<String, Object>> rs = jdbc.queryForList("SELECT p.person_status personStatus,d.status_name statusName,"
                + "d.status_color statusColor FROM pe_person p LEFT JOIN pe_person_status_dict d "
                + "ON d.status_code=p.person_status WHERE p.pe_no=? ORDER BY p.person_id DESC LIMIT 1", visitNo);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("personStatus", "10");
        out.put("statusName", "登记");
        out.put("statusColor", "#86909C");
        if (!rs.isEmpty()) out.putAll(rs.get(0));
        return R.ok(out);
    }
}
