package com.hms.admin.controller;

import com.hms.common.core.R;
import com.hms.security.context.LoginUser;
import com.hms.security.context.LoginUserContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 体检系统扩展接口（打印 / 样本 / 单位业务 / 基础数据选项）。
 *
 * <p>对应《体检系统_前后端生成提示词》P2/P4/P5/P10-P13 与《功能规划与表结构》。
 * 统一响应 R，接口前缀 /api/medicare，操作人取登录上下文（未登录回落"系统"）。</p>
 *
 * @author hms
 */
@RestController
@RequestMapping("/api/medicare")
@Tag(name = "体检扩展业务", description = "打印工作台 / 样本采集确认 / 单位名单套餐结算")
public class MedicareController {

    private final JdbcTemplate jdbc;
    private final AtomicLong idSeq = new AtomicLong(System.currentTimeMillis());

    public MedicareController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // ==================== 通用工具 ====================

    private static String s(Object o, String d) { return o == null ? d : String.valueOf(o); }
    private static int i(Object o, int d) { return o == null ? d : ((Number) o).intValue(); }
    private static BigDecimal bd(Object o) {
        if (o == null) return BigDecimal.ZERO;
        return new BigDecimal(String.valueOf(o));
    }
    private static Map<String, Object> m(Object... kv) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) map.put(String.valueOf(kv[i]), kv[i + 1]);
        return map;
    }
    private long nextId() { return idSeq.incrementAndGet(); }
    private String operator() {
        LoginUser u = LoginUserContext.get();
        return u == null || u.getUsername() == null ? "系统" : u.getUsername();
    }
    private String now() { return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new Date()); }
    private List<Map<String, Object>> rows(String sql, Object... args) {
        try { return jdbc.queryForList(sql, args); }
        catch (Exception e) { return new ArrayList<>(); }
    }
    private List<Map<String, Object>> mapRows(List<Map<String, Object>> src) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : src) {
            Map<String, Object> m = new LinkedHashMap<>();
            r.forEach((k, v) -> m.put(toCamel(k), v));
            out.add(m);
        }
        return out;
    }
    private static String toCamel(String s) {
        StringBuilder b = new StringBuilder();
        boolean up = false;
        for (char c : s.toCharArray()) {
            if (c == '_') { up = true; continue; }
            b.append(up ? Character.toUpperCase(c) : c);
            up = false;
        }
        return b.toString();
    }
    private Map<String, Object> page(List<Map<String, Object>> all, int current, int size) {
        int total = all.size();
        int from = Math.max(0, (current - 1) * size);
        int to = Math.min(total, from + size);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("records", mapRows(from <= to ? all.subList(from, to) : Collections.emptyList()));
        out.put("total", total);
        out.put("current", current);
        out.put("size", size);
        return out;
    }

    // ==================== 打印工作台（P2 / P3）====================

    /** 待打印人员：取真实登记订单（可按体检日期/单位/状态过滤）。 */
    @GetMapping("/printTask/pending")
    @Operation(summary = "待打印人员")
    public R<List<Map<String, Object>>> printPending(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String examDate,
            @RequestParam(required = false) String orgId) {
        StringBuilder sql = new StringBuilder(
                "SELECT o.order_id, o.person_id, o.pe_no, p.name AS person_name, p.sex_flag, p.age, " +
                "p.work_unit AS org_name, o.package_name, o.status, o.register_time, p.exam_date, " +
                "(SELECT COUNT(*) FROM pe_print_task t WHERE t.exam_no=o.pe_no) AS print_count " +
                "FROM pe_exam_order o LEFT JOIN pe_person p ON CAST(p.person_id AS CHAR)=CAST(o.person_id AS CHAR) WHERE 1=1 ");
        List<Object> args = new ArrayList<>();
        if (keyword != null && !keyword.isBlank()) {
            sql.append("AND (o.pe_no LIKE ? OR p.name LIKE ?) ");
            args.add("%" + keyword + "%"); args.add("%" + keyword + "%");
        }
        if (examDate != null && !examDate.isBlank()) {
            sql.append("AND p.exam_date=? "); args.add(examDate);
        }
        if (orgId != null && !orgId.isBlank()) {
            sql.append("AND p.unit_id=? "); args.add(orgId);
        }
        sql.append("ORDER BY o.register_time DESC LIMIT 200");
        return R.ok(mapRows(jdbc.queryForList(sql.toString(), args.toArray())));
    }

    /** 批量打印：按人员+单据类型生成任务与明细。 */
    @PostMapping("/printTask/print")
    @Operation(summary = "批量打印（生成任务与明细）")
    public R<Map<String, Object>> printBatch(@RequestBody Map<String, Object> body) {
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> persons = (List<Map<String, Object>>) body.get("persons");
        int printType = i(body.get("printType"), 1);
        String printer = s(body.get("printerName"), "");
        String templateId = s(body.get("templateId"), "");
        String templateName = s(body.get("templateName"), "");
        int ok = 0, fail = 0;
        List<String> fails = new ArrayList<>();
        if (persons == null) persons = Collections.emptyList();
        for (Map<String, Object> p : persons) {
            try {
                long tid = nextId();
                String examNo = s(p.get("examNo") != null ? p.get("examNo") : p.get("peNo"), "");
                String personId = s(p.get("personId"), "");
                String personName = s(p.get("personName"), "");
                jdbc.update("INSERT INTO pe_print_task (print_task_id,print_type,print_type_name,template_id,template_name," +
                                "person_id,exam_no,person_name,print_count,print_status,print_status_name,printer_name," +
                                "operator_id,operator_name,print_time,create_time) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                        tid, printType, printTypeName(printType), templateId, templateName,
                        personId, examNo, personName, 1, 1, "已打印", printer, "", operator(), now(), now());
                // 明细：取该订单下未废弃的项目
                int sort = 0;
                long orderId = 0;
                try { orderId = Long.parseLong(s(p.get("orderId"), "0")); } catch (Exception ignored) { }
                for (Map<String, Object> it : rows("SELECT source_id, name_snapshot, dept_name_snapshot " +
                        "FROM pe_order_item WHERE order_id=? AND discard_flag=0 ORDER BY sort_no, item_id", orderId)) {
                    String code = s(it.get("source_id"), "");
                    jdbc.update("INSERT INTO pe_print_task_item (task_item_id,print_task_id,ref_type,ref_id,ref_code," +
                                    "ref_name,hospital_department_name,barcode,sort,create_time) VALUES (?,?,?,?,?,?,?,?,?,?)",
                            nextId(), tid, 2, code, code, s(it.get("name_snapshot"), ""),
                            s(it.get("dept_name_snapshot"), ""), examNo + "-" + code, sort++, now());
                }
                ok++;
            } catch (Exception e) {
                fail++; fails.add(s(p.get("examNo"), "") + ":" + e.getMessage());
            }
        }
        Map<String, Object> out = m("success", ok, "fail", fail, "failReason", String.join("；", fails));
        return R.ok(out);
    }

    /** 补打：次数+1，必填原因。 */
    @PostMapping("/printTask/reprint")
    @Operation(summary = "补打")
    public R<?> printReprint(@RequestBody Map<String, Object> body) {
        long id = Long.parseLong(s(body.get("printTaskId"), "0"));
        String reason = s(body.get("reprintReason"), "").trim();
        if (reason.isEmpty()) return R.fail("400", "补打原因必填");
        try {
            jdbc.update("UPDATE pe_print_task SET print_count=print_count+1, reprint_flag=1, reprint_reason=?, " +
                            "print_status=1, print_status_name='已打印', operator_name=?, print_time=?, update_time=NOW() " +
                            "WHERE print_task_id=?", reason, operator(), now(), id);
            return R.ok(m("printTaskId", id));
        } catch (Exception e) { return R.fail("500", "补打失败：" + e.getMessage()); }
    }

    /** 打印记录分页。 */
    @GetMapping("/printTask/page")
    @Operation(summary = "打印记录分页")
    public R<Map<String, Object>> printPage(
            @RequestParam(defaultValue = "1") int current, @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) Integer printType,
            @RequestParam(required = false) Integer reprintFlag) {
        StringBuilder sql = new StringBuilder("SELECT * FROM pe_print_task WHERE 1=1 ");
        List<Object> args = new ArrayList<>();
        if (keyword != null && !keyword.isBlank()) {
            sql.append("AND (exam_no LIKE ? OR person_name LIKE ?) ");
            args.add("%" + keyword + "%"); args.add("%" + keyword + "%");
        }
        if (printType != null) { sql.append("AND print_type=? "); args.add(printType); }
        if (reprintFlag != null) { sql.append("AND reprint_flag=? "); args.add(reprintFlag); }
        sql.append("ORDER BY print_time DESC, print_task_id DESC");
        return R.ok(page(mapRows(jdbc.queryForList(sql.toString(), args.toArray())), current, size));
    }

    /** 打印任务明细（含条码）。 */
    @GetMapping("/printTask/{id}/items")
    @Operation(summary = "打印任务明细")
    public R<List<Map<String, Object>>> printItems(@PathVariable String id) {
        return R.ok(mapRows(rows("SELECT * FROM pe_print_task_item WHERE print_task_id=? ORDER BY sort, task_item_id", id)));
    }

    private static String printTypeName(int t) {
        switch (t) {
            case 1: return "导检单";
            case 2: return "条码单";
            case 3: return "检验条码";
            case 4: return "检查单";
            case 5: return "报告";
            case 6: return "电子申请单";
            default: return "其他";
        }
    }

    // ==================== 样本采集 / 确认（P4 / P5 / P6）====================

    /** 待采集项目：按体检号/科室/样本类型，取订单项目关联体检项目的 specimen_type。 */
    @GetMapping("/sample/pending")
    @Operation(summary = "待采集项目")
    public R<List<Map<String, Object>>> samplePending(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String deptName,
            @RequestParam(required = false) Integer sampleType) {
        StringBuilder sql = new StringBuilder(
                "SELECT o.pe_no AS exam_no, p.name AS person_name, i.item_name AS examination_item_name, " +
                "i.item_code AS examination_item_code, p.person_id, p.work_unit AS org_name, p.age, " +
                "CASE p.sex_flag WHEN '1' THEN '男' WHEN '2' THEN '女' ELSE '' END AS sex_name, " +
                "i.specimen_type AS sample_type, i.exec_dept_name AS hospital_department_name, " +
                "CASE i.specimen_type WHEN 1 THEN '血' WHEN 2 THEN '尿' WHEN 3 THEN '便' ELSE '其他' END AS sample_type_name, " +
                "CASE i.specimen_type WHEN 2 THEN '尿杯' WHEN 3 THEN '便盒' ELSE '紫管' END AS container_name " +
                "FROM pe_order_item oi JOIN pe_exam_order o ON o.order_id=oi.order_id " +
                "LEFT JOIN pe_person p ON CAST(p.person_id AS CHAR)=CAST(o.person_id AS CHAR) " +
                "JOIN pe_combo_item ci ON ci.combo_code=oi.source_id " +
                "JOIN pe_exam_item i ON i.item_code=ci.item_code " +
                "WHERE oi.discard_flag=0 AND oi.item_type='2' ");
        List<Object> args = new ArrayList<>();
        if (keyword != null && !keyword.isBlank()) {
            sql.append("AND (o.pe_no LIKE ? OR p.name LIKE ?) ");
            args.add("%" + keyword + "%"); args.add("%" + keyword + "%");
        }
        if (deptName != null && !deptName.isBlank()) {
            sql.append("AND i.exec_dept_name LIKE ? "); args.add("%" + deptName + "%");
        }
        if (sampleType != null) { sql.append("AND i.specimen_type=? "); args.add(sampleType); }
        sql.append("ORDER BY o.register_time DESC, i.exec_dept_name, i.item_code LIMIT 500");
        return R.ok(mapRows(jdbc.queryForList(sql.toString(), args.toArray())));
    }

    /** 采集：按 (样本类型+容器) 合管，生成样本号+条码+明细。 */
    @PostMapping("/sample/collect")
    @Operation(summary = "采集（合管生成样本）")
    public R<Map<String, Object>> sampleCollect(@RequestBody Map<String, Object> body) {
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) body.get("items");
        if (items == null || items.isEmpty()) return R.fail("400", "请选择待采集项目");
        String collectBy = s(body.get("collectBy"), operator());
        String collectTime = s(body.get("collectTime"), now());
        String prefix = new SimpleDateFormat("yyMMdd").format(new Date());
        int ok = 0;
        List<Long> sampleIds = new ArrayList<>();
        for (Map<String, Object> it : items) {
            try {
                String examNo = s(it.get("examNo"), "");
                String itemCode = s(it.get("examinationItemCode"), "");
                // 重复采集检查
                Long dup = jdbc.queryForObject("SELECT COUNT(*) FROM pe_sample_item si JOIN pe_sample s ON s.sample_id=si.sample_id " +
                        "WHERE s.exam_no=? AND si.examination_item_id=? AND s.collect_status<>9", Long.class, examNo, itemCode);
                if (dup != null && dup > 0) continue;
                int st = i(it.get("sampleType"), 4);
                String container = s(it.get("containerName"), "紫管");
                long sid = nextId();
                String sampleNo = nextSampleNo(prefix, st);
                jdbc.update("INSERT INTO pe_sample (sample_id,sample_no,barcode,sample_type,sample_type_name,container_name," +
                                "person_id,exam_no,person_name,sex_name,age,org_name,collect_status,collect_status_name," +
                                "collect_by,collect_time,create_time) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                        sid, sampleNo, sampleNo, st, sampleTypeName(st), container,
                        s(it.get("personId"), ""), examNo, s(it.get("personName"), ""),
                        s(it.get("sexName"), ""), it.get("age") == null ? null : i(it.get("age"), 0),
                        s(it.get("orgName"), ""), 1, "已采集", collectBy, collectTime, now());
                jdbc.update("INSERT INTO pe_sample_item (sample_item_id,sample_id,examination_item_id,examination_item_code," +
                                "examination_item_name,hospital_department_name,result_status,create_time) VALUES (?,?,?,?,?,?,?,?)",
                        nextId(), sid, itemCode, itemCode, s(it.get("examinationItemName"), ""),
                        s(it.get("hospitalDepartmentName"), ""), 0, now());
                sampleIds.add(sid); ok++;
            } catch (Exception ignored) { }
        }
        return R.ok(m("success", ok, "sampleIds", sampleIds));
    }

    /** 确认 / 送检 / 作废：批量更新样本状态。 */
    @PostMapping("/sample/confirm")
    @Operation(summary = "样本状态流转（确认/送检/作废）")
    public R<Map<String, Object>> sampleConfirm(@RequestBody Map<String, Object> body) {
        @SuppressWarnings("unchecked")
        List<Object> ids = (List<Object>) body.get("sampleIds");
        String action = s(body.get("action"), "confirm");
        String reason = s(body.get("reason"), "").trim();
        if (ids == null || ids.isEmpty()) return R.fail("400", "请选择样本");
        if ("cancel".equals(action) && reason.isEmpty()) return R.fail("400", "作废原因必填");
        int ok = 0;
        for (Object id : ids) {
            try {
                int n;
                if ("send".equals(action)) {
                    // 仅已确认(2)可送检 -> 3
                    n = jdbc.update("UPDATE pe_sample SET collect_status=3, collect_status_name='已送检', send_time=? " +
                            "WHERE sample_id=? AND collect_status=2", now(), id);
                } else if ("cancel".equals(action)) {
                    // 作废：记录原因 -> 9
                    n = jdbc.update("UPDATE pe_sample SET collect_status=9, collect_status_name='已作废', remark=? " +
                            "WHERE sample_id=? AND collect_status IN (1,2)", reason, id);
                } else {
                    // 仅已采集(1)可确认 -> 2
                    n = jdbc.update("UPDATE pe_sample SET collect_status=2, collect_status_name='已确认', " +
                            "confirm_by=?, confirm_time=? WHERE sample_id=? AND collect_status=1", operator(), now(), id);
                }
                ok += n;
            } catch (Exception ignored) { }
        }
        return R.ok(m("success", ok));
    }

    /** 样本查询分页。 */
    @GetMapping("/sample/page")
    @Operation(summary = "样本查询分页")
    public R<Map<String, Object>> samplePage(
            @RequestParam(defaultValue = "1") int current, @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) Integer collectStatus,
            @RequestParam(required = false) Integer sampleType) {
        StringBuilder sql = new StringBuilder("SELECT * FROM pe_sample WHERE 1=1 ");
        List<Object> args = new ArrayList<>();
        if (keyword != null && !keyword.isBlank()) {
            sql.append("AND (sample_no LIKE ? OR barcode LIKE ? OR exam_no LIKE ? OR person_name LIKE ?) ");
            for (int k = 0; k < 4; k++) args.add("%" + keyword + "%");
        }
        if (collectStatus != null) { sql.append("AND collect_status=? "); args.add(collectStatus); }
        if (sampleType != null) { sql.append("AND sample_type=? "); args.add(sampleType); }
        sql.append("ORDER BY create_time DESC, sample_id DESC");
        return R.ok(page(mapRows(jdbc.queryForList(sql.toString(), args.toArray())), current, size));
    }

    /** 样本明细。 */
    @GetMapping("/sample/{id}/items")
    @Operation(summary = "样本关联项目")
    public R<List<Map<String, Object>>> sampleItems(@PathVariable String id) {
        return R.ok(mapRows(rows("SELECT * FROM pe_sample_item WHERE sample_id=? ORDER BY sample_item_id", id)));
    }

    private String nextSampleNo(String prefix, int type) {
        // 当日流水：取当日同类型最大号 +1（简单可靠，避免额外表）
        Long max = jdbc.queryForObject("SELECT MAX(sample_no) FROM pe_sample WHERE sample_no LIKE ?",
                Long.class, prefix + type + "%");
        long seq = 1;
        if (max != null) {
            String s = String.valueOf(max);
            if (s.length() >= 10) { try { seq = Long.parseLong(s.substring(s.length() - 4)) + 1; } catch (Exception ignored) { } }
        }
        return prefix + type + String.format("%04d", seq % 10000);
    }

    private static String sampleTypeName(int t) {
        switch (t) { case 1: return "血"; case 2: return "尿"; case 3: return "便"; default: return "其他"; }
    }

    // 单位业务与选项接口见 MedicareOrgController（同类拆分，保持单文件可维护）
}
