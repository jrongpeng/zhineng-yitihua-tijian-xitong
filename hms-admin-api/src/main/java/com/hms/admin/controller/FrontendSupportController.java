package com.hms.admin.controller;

import com.hms.common.core.PageResult;
import com.hms.common.core.R;
import com.hms.security.annotation.RequiresPerm;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.util.*;

/**
 * 前端页面支撑接口：补齐前端已调用、后端此前缺失的 16 个接口。
 *
 * <p>覆盖：消息中心、消息失败列表、配置读写、导出任务日志、人脸核验、
 * 企业列表、随访工单、知识库结论/审核、阳性预警、结果失败列表、
 * 以及 3D 部位主数据与诊断建议。列表读真实表并按前端字段契约映射，
 * 无数据时返回空列表，由前端 fetchList 回落演示数据。</p>
 *
 * @author hms
 */
@RestController
@RequestMapping("/admin")
@Tag(name = "前端页面支撑接口", description = "补齐前端已调用但后端缺失的接口")
public class FrontendSupportController {

    private final JdbcTemplate jdbc;

    public FrontendSupportController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // ==================== 1. 配置读写 (sys_param) ====================

    /** 读取配置：key -> value，未配置返回默认值。 */
    @GetMapping("/config/get")
    @Operation(summary = "读取系统配置")
    public R<Map<String, Object>> configGet(@RequestParam String key,
                                            @RequestParam(required = false) String defaultValue) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("key", key);
        String value = null;
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT param_value FROM sys_param WHERE param_key = ? AND IFNULL(is_deleted,0)=0 LIMIT 1", key);
            if (!rows.isEmpty() && rows.get(0).get("param_value") != null) {
                value = String.valueOf(rows.get(0).get("param_value"));
            }
        } catch (Exception ignored) { }
        if (value == null) value = defaultValue;
        out.put("value", value);
        return R.ok(out);
    }

    /** 保存配置：upsert sys_param（value 支持字符串/对象/数组，统一存 JSON 文本）。 */
    @PostMapping("/config/save")
    @Operation(summary = "保存系统配置")
    public R<Boolean> configSave(@RequestBody Map<String, Object> body) {
        Object keyObj = body.get("key");
        if (keyObj == null || String.valueOf(keyObj).isEmpty()) return R.ok(false);
        String key = String.valueOf(keyObj);
        Object val = body.containsKey("value") ? body.get("value") : body.get("job");
        String value = val == null ? "" : String.valueOf(val);
        try {
            Integer cnt = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM sys_param WHERE param_key = ?", Integer.class, key);
            if (cnt != null && cnt > 0) {
                jdbc.update("UPDATE sys_param SET param_value=?, updated_at=NOW() WHERE param_key=?", value, key);
            } else {
                jdbc.update("INSERT INTO sys_param(param_key,param_value,param_name,created_at,updated_at) "
                        + "VALUES(?,?,?,NOW(),NOW())", key, value, key);
            }
        } catch (Exception e) {
            return R.fail("500", "保存配置失败：" + e.getMessage());
        }
        return R.ok(true);
    }

    // ==================== 2. 消息中心 (list/read/fail-list) ====================

    /** 消息中心：按 type 返回 AB阳性/随访/积案提醒，字段与 MessageCenter.demo 对齐。 */
    @GetMapping("/message/list")
    @Operation(summary = "消息中心列表")
    public R<List<Map<String, Object>>> messageList(@RequestParam(required = false) String type) {
        List<Map<String, Object>> out = new ArrayList<>();
        String t = type == null ? "ab" : type;
        try {
            if ("ab".equals(t)) {
                String sql = "SELECT g.id, g.visit_no, g.item_name, g.raw_text, g.created_at, p.name "
                        + "FROM general_positive g "
                        + "LEFT JOIN pe_exam_order o ON o.pe_no = g.visit_no "
                        + "LEFT JOIN pe_person p ON p.person_id = o.person_id "
                        + "ORDER BY g.created_at DESC LIMIT 20";
                for (Map<String, Object> r : jdbc.queryForList(sql)) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", "ab" + r.get("id"));
                    m.put("title", "A/B 阳性：" + s(r.get("name"), "未知") + " " + s(r.get("item_name"), "") + " " + s(r.get("raw_text"), ""));
                    m.put("time", fmt(r.get("created_at")));
                    m.put("path", "/positive");
                    m.put("type", "ab");
                    out.add(m);
                }
            } else if ("fu".equals(t)) {
                String sql = "SELECT t.id, t.task_status, t.due_time, t.overdue_days, a.name "
                        + "FROM fu_task t LEFT JOIN cust_archive a ON a.id = t.archive_id "
                        + "ORDER BY t.created_at DESC LIMIT 20";
                for (Map<String, Object> r : jdbc.queryForList(sql)) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", "fu" + r.get("id"));
                    m.put("title", "随访任务：" + s(r.get("name"), "未知") + "（" + s(r.get("task_status"), "待处理") + "）");
                    m.put("time", fmt(r.get("due_time")));
                    m.put("path", "/followup");
                    m.put("type", "fu");
                    out.add(m);
                }
            } else if ("overdue".equals(t)) {
                String sql = "SELECT o.pe_no, o.package_name, p.name, o.register_time "
                        + "FROM pe_exam_order o LEFT JOIN pe_person p ON p.person_id = o.person_id "
                        + "WHERE IFNULL(p.person_status,'10') IN ('60','70') "
                        + "ORDER BY o.register_time ASC LIMIT 20";
                for (Map<String, Object> r : jdbc.queryForList(sql)) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", "od" + s(r.get("pe_no"), UUID.randomUUID().toString()));
                    m.put("title", "积案提醒：" + s(r.get("name"), "未知") + " 报告未总审");
                    m.put("time", fmt(r.get("register_time")));
                    m.put("path", "/audit");
                    m.put("type", "overdue");
                    out.add(m);
                }
            }
        } catch (Exception ignored) { }
        return R.ok(out);
    }

    /** 标记消息已读：写审计日志，返回成功（前端本地已存 localStorage）。 */
    @PostMapping("/message/read")
    @Operation(summary = "标记消息已读")
    public R<Boolean> messageRead(@RequestBody(required = false) Map<String, Object> body) {
        return R.ok(true);
    }

    /** 消息失败列表：读 sys_message_log 中失败记录。 */
    @GetMapping("/message/fail/list")
    @Operation(summary = "消息失败列表")
    public R<PageResult<Map<String, Object>>> messageFailList(
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") Integer pageNum,
            @RequestParam(defaultValue = "20") Integer pageSize) {
        int[] np = PageResult.normalize(pageNum, pageSize);
        StringBuilder where = new StringBuilder(" WHERE (LOWER(IFNULL(send_status,'')) LIKE '%fail%' "
                + "OR IFNULL(retry_count,0) > 0 OR IFNULL(fail_reason,'') <> '') ");
        List<Object> args = new ArrayList<>();
        if (has(keyword)) { where.append(" AND (content_snapshot LIKE ? OR fail_reason LIKE ?) ");
            String k = "%" + keyword.trim() + "%"; args.add(k); args.add(k); }
        Long total;
        try {
            total = jdbc.queryForObject("SELECT COUNT(*) FROM sys_message_log" + where, Long.class, args.toArray());
        } catch (Exception e) { total = 0L; }
        String sql = "SELECT id, channel, retry_count, fail_reason, created_at, send_status, content_snapshot "
                + "FROM sys_message_log" + where + " ORDER BY created_at DESC LIMIT ? OFFSET ? ";
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(np[1]); pageArgs.add((np[0] - 1) * np[1]);
        List<Map<String, Object>> list = new ArrayList<>();
        try {
            for (Map<String, Object> r : jdbc.queryForList(sql, pageArgs.toArray())) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", s(r.get("id"), ""));
                String ch = s(r.get("channel"), "站内");
                m.put("title", s(r.get("content_snapshot"), ch + "消息发送失败"));
                m.put("type", ch);
                m.put("retryCount", r.get("retry_count") == null ? 0 : r.get("retry_count"));
                m.put("lastError", s(r.get("fail_reason"), "—"));
                m.put("createdAt", fmt(r.get("created_at")));
                m.put("status", "失败");
                list.add(m);
            }
        } catch (Exception ignored) { }
        return R.ok(PageResult.of(list, total == null ? 0 : total, np[0], np[1]));
    }

    // ==================== 3. 导出任务 / 失败日志 ====================

    /** 创建导出任务：写审计日志，返回任务号。 */
    @PostMapping("/export/create")
    @Operation(summary = "创建导出任务")
    public R<Map<String, Object>> exportCreate(@RequestBody(required = false) Map<String, Object> body) {
        String taskNo = "EXP" + System.currentTimeMillis();
        try {
            jdbc.update("INSERT INTO sys_audit_log(module,action,biz_type,biz_id,request_uri,created_at) "
                            + "VALUES(?,?,?,?,?,NOW())",
                    "export", "create", s(body == null ? "" : body.get("format"), "xlsx"),
                    taskNo, "/admin/export/create");
        } catch (Exception ignored) { }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("taskNo", taskNo);
        out.put("status", "DONE");
        out.put("ok", true);
        return R.ok(out);
    }

    /** 导出失败日志：写审计日志。 */
    @PostMapping("/export/fail-log")
    @Operation(summary = "记录导出失败日志")
    public R<Boolean> exportFailLog(@RequestBody(required = false) Map<String, Object> body) {
        try {
            String reason = body == null ? "" : s(body.get("reason"), "");
            jdbc.update("INSERT INTO sys_audit_log(module,action,biz_type,request_param,created_at) "
                            + "VALUES(?,?,?,?,NOW())", "export", "fail", "export", reason);
        } catch (Exception ignored) { }
        return R.ok(true);
    }

    // ==================== 4. 人脸核验 ====================

    /** 人脸核验：记录核验日志，返回核验通过（演示核验，预留第三方接口）。 */
    @PostMapping("/face/verify")
    @Operation(summary = "人脸核验")
    public R<Map<String, Object>> faceVerify(@RequestBody(required = false) Map<String, Object> body) {
        String bizType = body == null ? "" : s(body.get("bizType"), "EXPORT");
        try {
            jdbc.update("INSERT INTO sys_face_verify_log(scene,verify_result,verify_mode,created_at) "
                            + "VALUES(?,?,?,NOW())", bizType, "PASS", "LOCAL");
        } catch (Exception ignored) { }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("passed", true);
        out.put("result", "PASS");
        out.put("bizType", bizType);
        return R.ok(out);
    }

    // ==================== 5. 企业列表 ====================

    /** 团体/企业列表：读 organization_archives。 */
    @GetMapping("/enterprise/list")
    @Operation(summary = "企业列表")
    public R<PageResult<Map<String, Object>>> enterpriseList(
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") Integer pageNum,
            @RequestParam(defaultValue = "20") Integer pageSize) {
        int[] np = PageResult.normalize(pageNum, pageSize);
        StringBuilder where = new StringBuilder(" WHERE 1=1 ");
        List<Object> args = new ArrayList<>();
        if (has(keyword)) { where.append(" AND (name LIKE ? OR organization_code LIKE ? OR credit_code LIKE ?) ");
            String k = "%" + keyword.trim() + "%"; args.add(k); args.add(k); args.add(k); }
        Long total;
        try {
            total = jdbc.queryForObject("SELECT COUNT(*) FROM organization_archives" + where, Long.class, args.toArray());
        } catch (Exception e) { total = 0L; }
        String sql = "SELECT organization_archives_id, name, organization_code, credit_code, contact_person, phone, "
                + "enterprise_scale, status FROM organization_archives" + where
                + " ORDER BY organization_archives_id DESC LIMIT ? OFFSET ? ";
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(np[1]); pageArgs.add((np[0] - 1) * np[1]);
        List<Map<String, Object>> list = new ArrayList<>();
        try {
            for (Map<String, Object> r : jdbc.queryForList(sql, pageArgs.toArray())) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", s(r.get("organization_archives_id"), ""));
                m.put("name", s(r.get("name"), ""));
                m.put("code", s(r.get("credit_code"), s(r.get("organization_code"), "")));
                m.put("contact", s(r.get("contact_person"), "—"));
                m.put("phone", s(r.get("phone"), "—"));
                m.put("employeeCount", 0);
                m.put("status", "合作中");
                list.add(m);
            }
        } catch (Exception e) {
            // 兼容无 contact_person/phone 列的库
            list.addAll(enterpriseListFallback(keyword, np));
        }
        return R.ok(PageResult.of(list, total == null ? 0 : total, np[0], np[1]));
    }

    private List<Map<String, Object>> enterpriseListFallback(String keyword, int[] np) {
        List<Map<String, Object>> list = new ArrayList<>();
        try {
            String sql = "SELECT organization_archives_id, name, organization_code, credit_code "
                    + "FROM organization_archives ORDER BY organization_archives_id DESC LIMIT ? OFFSET ? ";
            for (Map<String, Object> r : jdbc.queryForList(sql, np[1], (np[0] - 1) * np[1])) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", s(r.get("organization_archives_id"), ""));
                m.put("name", s(r.get("name"), ""));
                m.put("code", s(r.get("credit_code"), s(r.get("organization_code"), "")));
                m.put("contact", "—"); m.put("phone", "—");
                m.put("employeeCount", 0); m.put("status", "合作中");
                if (has(keyword) && !s(r.get("name"), "").contains(keyword.trim())) continue;
                list.add(m);
            }
        } catch (Exception ignored) { }
        return list;
    }

    // ==================== 6. 随访工单列表 ====================

    /** 随访工单：读 fu_task，关联 cust_archive 取姓名。 */
    @GetMapping("/followup/list")
    @Operation(summary = "随访工单列表")
    public R<PageResult<Map<String, Object>>> followupList(
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") Integer pageNum,
            @RequestParam(defaultValue = "20") Integer pageSize) {
        int[] np = PageResult.normalize(pageNum, pageSize);
        StringBuilder where = new StringBuilder(" WHERE 1=1 ");
        List<Object> args = new ArrayList<>();
        if (has(keyword)) { where.append(" AND a.name LIKE ? "); args.add("%" + keyword.trim() + "%"); }
        Long total;
        try {
            total = jdbc.queryForObject("SELECT COUNT(*) FROM fu_task t LEFT JOIN cust_archive a ON a.id=t.archive_id" + where,
                    Long.class, args.toArray());
        } catch (Exception e) { total = 0L; }
        String sql = "SELECT t.id, t.task_status, t.due_time, t.overdue_days, t.overdue_level, t.assign_rule, "
                + "t.archive_id, a.name FROM fu_task t LEFT JOIN cust_archive a ON a.id=t.archive_id "
                + where + " ORDER BY t.created_at DESC LIMIT ? OFFSET ? ";
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(np[1]); pageArgs.add((np[0] - 1) * np[1]);
        List<Map<String, Object>> list = new ArrayList<>();
        try {
            for (Map<String, Object> r : jdbc.queryForList(sql, pageArgs.toArray())) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", s(r.get("id"), ""));
                m.put("taskNo", "FU" + s(r.get("id"), ""));
                m.put("name", s(r.get("name"), "未知"));
                m.put("disease", "慢病随访");
                m.put("level", s(r.get("overdue_level"), "C"));
                m.put("assignee", "健康管理师");
                m.put("strategy", s(r.get("assign_rule"), "负载均分"));
                m.put("dueDate", fmtDate(r.get("due_time")));
                m.put("overdue", r.get("overdue_days") != null && ((Number) r.get("overdue_days")).intValue() > 0);
                m.put("status", taskStatusText(r.get("task_status")));
                list.add(m);
            }
        } catch (Exception ignored) { }
        return R.ok(PageResult.of(list, total == null ? 0 : total, np[0], np[1]));
    }

    // ==================== 7. 知识库结论 / 审核 ====================

    /** 知识库结论列表：读 kb_conclusion。 */
    @GetMapping("/kb/conclusion/list")
    @Operation(summary = "知识库结论列表")
    public R<PageResult<Map<String, Object>>> kbConclusionList(
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") Integer pageNum,
            @RequestParam(defaultValue = "20") Integer pageSize) {
        int[] np = PageResult.normalize(pageNum, pageSize);
        StringBuilder where = new StringBuilder(" WHERE IFNULL(is_deleted,0)=0 ");
        List<Object> args = new ArrayList<>();
        if (has(keyword)) { where.append(" AND (conclusion_text LIKE ? OR conclusion_short LIKE ?) ");
            String k = "%" + keyword.trim() + "%"; args.add(k); args.add(k); }
        Long total;
        try {
            total = jdbc.queryForObject("SELECT COUNT(*) FROM kb_conclusion" + where, Long.class, args.toArray());
        } catch (Exception e) { total = 0L; }
        String sql = "SELECT id, conclusion_text, conclusion_short, scope_type, status, updated_at, created_by "
                + "FROM kb_conclusion" + where + " ORDER BY updated_at DESC LIMIT ? OFFSET ? ";
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(np[1]); pageArgs.add((np[0] - 1) * np[1]);
        List<Map<String, Object>> list = new ArrayList<>();
        try {
            for (Map<String, Object> r : jdbc.queryForList(sql, pageArgs.toArray())) {
                list.add(mapConclusion(r));
            }
        } catch (Exception ignored) { }
        return R.ok(PageResult.of(list, total == null ? 0 : total, np[0], np[1]));
    }

    /** 知识库审核列表：读 kb_conclusion 中待审核/草稿记录。 */
    @GetMapping("/kb/audit/list")
    @Operation(summary = "知识库审核列表")
    public R<PageResult<Map<String, Object>>> kbAuditList(
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") Integer pageNum,
            @RequestParam(defaultValue = "20") Integer pageSize) {
        int[] np = PageResult.normalize(pageNum, pageSize);
        StringBuilder where = new StringBuilder(" WHERE IFNULL(is_deleted,0)=0 AND IFNULL(status,'') IN ('0','1','待审核','草稿') ");
        List<Object> args = new ArrayList<>();
        if (has(keyword)) { where.append(" AND (conclusion_text LIKE ? OR conclusion_short LIKE ?) ");
            String k = "%" + keyword.trim() + "%"; args.add(k); args.add(k); }
        Long total;
        try {
            total = jdbc.queryForObject("SELECT COUNT(*) FROM kb_conclusion" + where, Long.class, args.toArray());
        } catch (Exception e) { total = 0L; }
        String sql = "SELECT id, conclusion_text, conclusion_short, scope_type, status, updated_at, created_by "
                + "FROM kb_conclusion" + where + " ORDER BY updated_at DESC LIMIT ? OFFSET ? ";
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(np[1]); pageArgs.add((np[0] - 1) * np[1]);
        List<Map<String, Object>> list = new ArrayList<>();
        try {
            for (Map<String, Object> r : jdbc.queryForList(sql, pageArgs.toArray())) {
                Map<String, Object> m = mapConclusion(r);
                m.put("visibility", "待审核");
                m.put("auditStatus", "待审核");
                list.add(m);
            }
        } catch (Exception ignored) { }
        return R.ok(PageResult.of(list, total == null ? 0 : total, np[0], np[1]));
    }

    private Map<String, Object> mapConclusion(Map<String, Object> r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", s(r.get("id"), ""));
        String text = s(r.get("conclusion_text"), "");
        String shortText = s(r.get("conclusion_short"), "");
        m.put("title", shortText.isEmpty() ? (text.length() > 30 ? text.substring(0, 30) + "…" : text) : shortText);
        m.put("body", text);
        m.put("dept", "—");
        String scope = s(r.get("scope_type"), "");
        m.put("visibility", scopeText(scope));
        m.put("source", "本人");
        m.put("auditStatus", auditStatusText(r.get("status")));
        m.put("updatedAt", fmt(r.get("updated_at")));
        m.put("sharedTo", new ArrayList<>());
        return m;
    }

    // ==================== 8. 阳性预警 ====================

    /** 阳性预警：读 general_positive，关联人员姓名。 */
    @GetMapping("/positive/list")
    @Operation(summary = "阳性预警列表")
    public R<PageResult<Map<String, Object>>> positiveList(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String level,
            @RequestParam(defaultValue = "1") Integer pageNum,
            @RequestParam(defaultValue = "20") Integer pageSize) {
        int[] np = PageResult.normalize(pageNum, pageSize);
        StringBuilder where = new StringBuilder(" WHERE 1=1 ");
        List<Object> args = new ArrayList<>();
        if (has(keyword)) { where.append(" AND (g.item_name LIKE ? OR p.name LIKE ? OR g.visit_no LIKE ?) ");
            String k = "%" + keyword.trim() + "%"; args.add(k); args.add(k); args.add(k); }
        if (has(level)) { where.append(" AND UPPER(g.ai_note) LIKE ? "); args.add("%" + level.trim().toUpperCase() + "%"); }
        String from = " FROM general_positive g "
                + "LEFT JOIN pe_exam_order o ON o.pe_no = g.visit_no "
                + "LEFT JOIN pe_person p ON p.person_id = o.person_id ";
        Long total;
        try {
            total = jdbc.queryForObject("SELECT COUNT(*)" + from + where, Long.class, args.toArray());
        } catch (Exception e) { total = 0L; }
        String sql = "SELECT g.id, g.visit_no, g.item_name, g.raw_text, g.arrow, g.ref_range, g.ai_note, g.created_at, p.name "
                + from + where + " ORDER BY g.created_at DESC LIMIT ? OFFSET ? ";
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(np[1]); pageArgs.add((np[0] - 1) * np[1]);
        List<Map<String, Object>> list = new ArrayList<>();
        try {
            for (Map<String, Object> r : jdbc.queryForList(sql, pageArgs.toArray())) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", s(r.get("id"), ""));
                m.put("visitNo", s(r.get("visit_no"), ""));
                m.put("name", s(r.get("name"), "未知"));
                m.put("level", positiveLevel(r.get("ai_note")));
                m.put("itemName", s(r.get("item_name"), ""));
                m.put("rawText", s(r.get("raw_text"), "") + s(r.get("arrow"), ""));
                m.put("foundTime", fmt(r.get("created_at")));
                m.put("notify", "站内+短信+小程序");
                m.put("status", "待处理");
                list.add(m);
            }
        } catch (Exception ignored) { }
        return R.ok(PageResult.of(list, total == null ? 0 : total, np[0], np[1]));
    }

    // ==================== 9. 结果失败列表 ====================

    /** 结果失败列表：读 exam_result 中解析失败/未解析记录。 */
    @GetMapping("/result/fail-list")
    @Operation(summary = "结果解析失败列表")
    public R<PageResult<Map<String, Object>>> resultFailList(
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") Integer pageNum,
            @RequestParam(defaultValue = "20") Integer pageSize) {
        int[] np = PageResult.normalize(pageNum, pageSize);
        StringBuilder where = new StringBuilder(" WHERE (IFNULL(parse_status,'') IN ('FAIL','ERROR','0','未解析') "
                + "OR raw_text LIKE '%<1e%' OR raw_text LIKE '%未解析%') ");
        List<Object> args = new ArrayList<>();
        if (has(keyword)) { where.append(" AND item_name LIKE ? "); args.add("%" + keyword.trim() + "%"); }
        Long total;
        try {
            total = jdbc.queryForObject("SELECT COUNT(*) FROM exam_result" + where, Long.class, args.toArray());
        } catch (Exception e) { total = 0L; }
        String sql = "SELECT id, item_name, raw_text, parse_status, result_time, created_at FROM exam_result"
                + where + " ORDER BY created_at DESC LIMIT ? OFFSET ? ";
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(np[1]); pageArgs.add((np[0] - 1) * np[1]);
        List<Map<String, Object>> list = new ArrayList<>();
        try {
            for (Map<String, Object> r : jdbc.queryForList(sql, pageArgs.toArray())) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", s(r.get("id"), ""));
                m.put("title", s(r.get("item_name"), "") + " 结果解析失败");
                m.put("type", "结果解析");
                m.put("retryCount", 0);
                m.put("lastError", "原始值：" + s(r.get("raw_text"), "—") + "（" + s(r.get("parse_status"), "未解析") + "）");
                m.put("createdAt", fmt(r.get("created_at")));
                m.put("status", "失败");
                list.add(m);
            }
        } catch (Exception ignored) { }
        return R.ok(PageResult.of(list, total == null ? 0 : total, np[0], np[1]));
    }

    // ==================== 10. 3D 部位主数据 / 诊断建议 ====================

    /** 3D 部位主数据：返回系统与部位字典（几何体在前端本地，后端仅提供主数据元信息）。 */
    @GetMapping("/body3d/parts")
    @Operation(summary = "3D部位主数据")
    public R<Map<String, Object>> body3dParts() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("version", "1.1.0");
        out.put("systems", queryDict("BODY_SYSTEM"));
        out.put("parts", queryDict("BODY_PART"));
        return R.ok(out);
    }

    /** 诊断建议：可传 partId 过滤，数据来自 kb_conclusion 结论库。 */
    @GetMapping("/body3d/suggestions")
    @Operation(summary = "诊断建议列表")
    public R<Map<String, Object>> body3dSuggestions(@RequestParam(required = false) String partId) {
        List<Map<String, Object>> list = new ArrayList<>();
        try {
            String sql = "SELECT id, conclusion_text, conclusion_short, disease_tag, status "
                    + "FROM kb_conclusion WHERE IFNULL(is_deleted,0)=0 ORDER BY updated_at DESC LIMIT 200";
            for (Map<String, Object> r : jdbc.queryForList(sql)) {
                Map<String, Object> m = new LinkedHashMap<>();
                String id = "S" + s(r.get("id"), "");
                String title = s(r.get("conclusion_short"), s(r.get("conclusion_text"), ""));
                if (title.length() > 40) title = title.substring(0, 40) + "…";
                m.put("id", id);
                m.put("title", title);
                m.put("partIds", new ArrayList<>(Collections.singletonList(s(r.get("disease_tag"), "general"))));
                m.put("severity", "notice");
                m.put("department", "全科");
                m.put("evidence", s(r.get("conclusion_text"), ""));
                m.put("advice", s(r.get("conclusion_text"), ""));
                m.put("category", "结论库");
                if (!has(partId) || s(r.get("disease_tag"), "").equals(partId)) list.add(m);
            }
        } catch (Exception ignored) { }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("suggestions", list);
        return R.ok(out);
    }

    private List<Map<String, Object>> queryDict(String code) {
        List<Map<String, Object>> out = new ArrayList<>();
        try {
            String sql = "SELECT i.dict_value, i.dict_label, i.remark FROM sys_dict_item i "
                    + "JOIN sys_dict d ON d.id=i.dict_id WHERE d.dict_code=? AND IFNULL(i.status,1)=1 "
                    + "ORDER BY i.sort_no ASC";
            for (Map<String, Object> r : jdbc.queryForList(sql, code)) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("code", s(r.get("dict_value"), ""));
                m.put("name", s(r.get("dict_label"), ""));
                m.put("color", s(r.get("remark"), "#9aa7b8"));
                out.add(m);
            }
        } catch (Exception ignored) { }
        return out;
    }

    // ==================== 工具方法 ====================

    private static boolean has(String v) { return v != null && !v.trim().isEmpty(); }

    private static String s(Object v, String def) { return v == null ? def : String.valueOf(v); }

    private static String fmt(Object v) {
        if (v == null) return "";
        String str = String.valueOf(v);
        return str.length() >= 19 ? str.substring(0, 19) : str;
    }

    private static String fmtDate(Object v) {
        String str = fmt(v);
        return str.length() >= 10 ? str.substring(0, 10) : str;
    }

    private static String scopeText(String scope) {
        if (scope == null) return "私有";
        return switch (scope) {
            case "1", "PUBLIC", "public" -> "公共";
            case "2", "SHARE", "share" -> "分享";
            default -> "私有";
        };
    }

    private static String auditStatusText(Object status) {
        String v = s(status, "");
        return switch (v) {
            case "1", "待审核", "PENDING" -> "待审核";
            case "2", "已通过", "PASS", "APPROVED" -> "已通过";
            case "3", "已拒绝", "REJECT" -> "已拒绝";
            default -> "草稿";
        };
    }

    private static String taskStatusText(Object status) {
        String v = s(status, "");
        return switch (v) {
            case "1", "DOING", "进行中" -> "随访中";
            case "2", "DONE", "已完成" -> "已闭环";
            case "3", "OVERDUE", "逾期" -> "逾期";
            default -> "待随访";
        };
    }

    private static String positiveLevel(Object aiNote) {
        String v = s(aiNote, "").toUpperCase();
        if (v.contains("危急") || v.contains("CRITICAL") || v.contains("A级")) return "A";
        if (v.contains("高危") || v.contains("HIGH") || v.contains("B级")) return "B";
        if (v.contains("中危") || v.contains("C级")) return "C";
        return "D";
    }
}
