package com.hms.service.sample;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 条码与样本流转（P1-7）。
 *
 * <p>状态机：0 待采样 → 1 已采集 → 2 已确认 → 3 已送检 → 4 已上机 → 5 已回传；9 已作废。
 * 每一步都做前置状态校验（CAS 式 UPDATE），失败进 skipped，不做静默覆盖。
 * 条码/样本号由 BizCodeService 走 sys_no_seq 每日按样本类型生成，便于扫码枪识别与唯一性保障。</p>
 *
 * @author hms
 */
@Service
public class SampleFlowService {

    private static final Logger log = LoggerFactory.getLogger(SampleFlowService.class);
    private static final DateTimeFormatter DT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    public static final int ST_PENDING = 0;
    public static final int ST_COLLECTED = 1;
    public static final int ST_CONFIRMED = 2;
    public static final int ST_SENT = 3;
    public static final int ST_UPLOADED = 4;
    public static final int ST_REPORTED = 5;
    public static final int ST_VOID = 9;

    private final JdbcTemplate jdbc;

    public SampleFlowService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // ==================== 状态与动作定义 ====================

    /** 状态中文名：与 pe_sample.collect_status_name 落库值保持一致。 */
    public static String statusName(int st) {
        switch (st) {
            case ST_PENDING: return "待采样";
            case ST_COLLECTED: return "已采集";
            case ST_CONFIRMED: return "已确认";
            case ST_SENT: return "已送检";
            case ST_UPLOADED: return "已上机";
            case ST_REPORTED: return "已回传";
            case ST_VOID: return "已作废";
            default: return "未知";
        }
    }

    /** 当前状态可执行的下一步动作（前端按钮据此渲染）。 */
    public static List<Map<String, Object>> nextActions(int st) {
        List<Map<String, Object>> list = new ArrayList<>();
        switch (st) {
            case ST_COLLECTED:
                list.add(action("confirm", "确认采样", true, false, false));
                list.add(action("cancel", "作废", false, true, false));
                break;
            case ST_CONFIRMED:
                list.add(action("send", "送检登记", true, false, false));
                list.add(action("cancel", "作废", false, true, false));
                break;
            case ST_SENT:
                list.add(action("upload", "上机登记", true, false, true));
                list.add(action("cancel", "作废", false, true, false));
                break;
            case ST_UPLOADED:
                list.add(action("report", "结果回传", true, false, false));
                list.add(action("recall", "撤销上机", false, false, false));
                break;
            default:
                break;
        }
        return list;
    }

    private static Map<String, Object> action(String code, String label, boolean primary, boolean needReason, boolean needMachine) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("action", code);
        m.put("label", label);
        m.put("primary", primary);
        m.put("needReason", needReason);
        m.put("needMachine", needMachine);
        return m;
    }

    // ==================== 扫码定位 ====================

    /**
     * 扫码查询：先按条码/样本号精确命中，未命中再按体检号模糊命中（一把扫体检号也能查到名下所有样本）。
     * 返回 { found, mode(barcode|examNo|none), samples:[样本], sample:首条 }
     */
    public Map<String, Object> scan(String code) {
        Map<String, Object> out = new LinkedHashMap<>();
        String c = code == null ? "" : code.trim();
        out.put("code", c);
        out.put("found", false);
        out.put("mode", "none");
        out.put("samples", new ArrayList<>());
        out.put("sample", null);
        if (c.isEmpty()) return out;

        List<Map<String, Object>> list = query("SELECT " + SAMPLE_COLS + " FROM pe_sample "
                + "WHERE barcode=? OR sample_no=? ORDER BY sample_id DESC LIMIT 5", c, c);
        String mode = "barcode";
        if (list.isEmpty()) {
            list = query("SELECT " + SAMPLE_COLS + " FROM pe_sample "
                    + "WHERE exam_no=? ORDER BY sample_id DESC LIMIT 20", c);
            mode = "examNo";
        }
        if (list.isEmpty()) return out;

        // 补 nextActions / 时间轴摘要
        for (Map<String, Object> r : list) {
            int st = num(r.get("collectStatus"));
            r.put("collectStatus", st);
            r.put("statusName", statusName(st));
            r.put("nextActions", nextActions(st));
        }
        out.put("found", true);
        out.put("mode", mode);
        out.put("samples", list);
        Map<String, Object> first = list.get(0);
        out.put("sample", first);
        out.put("items", items(String.valueOf(first.get("sampleId"))));
        out.put("timeline", timeline(String.valueOf(first.get("sampleId")), first));
        return out;
    }

    // ==================== 状态流转 ====================

    /**
     * 执行状态流转。action: confirm / send / upload / report / cancel / recall。
     * 返回 { success, skipped:[{sampleId, reason}] }
     */
    public Map<String, Object> flow(List<String> ids, String action, String machineNo, String remark, String operator) {
        Map<String, Object> out = new LinkedHashMap<>();
        int ok = 0;
        List<Map<String, Object>> skipped = new ArrayList<>();
        if (ids == null) ids = new ArrayList<>();
        String op = operator == null || operator.isEmpty() ? "系统" : operator;
        String now = nowStr();

        for (String id : ids) {
            int n;
            try {
                n = switch (action == null ? "" : action) {
                    case "confirm" -> jdbc.update("UPDATE pe_sample SET collect_status=?, collect_status_name=?, "
                                    + "confirm_by=?, confirm_time=? WHERE sample_id=? AND collect_status=?",
                            ST_CONFIRMED, statusName(ST_CONFIRMED), op, now, id, ST_COLLECTED);
                    case "send" -> jdbc.update("UPDATE pe_sample SET collect_status=?, collect_status_name=?, "
                                    + "send_by=?, send_time=? WHERE sample_id=? AND collect_status=?",
                            ST_SENT, statusName(ST_SENT), op, now, id, ST_CONFIRMED);
                    case "upload" -> jdbc.update("UPDATE pe_sample SET collect_status=?, collect_status_name=?, "
                                    + "upload_by=?, upload_time=?, machine_no=? WHERE sample_id=? AND collect_status=?",
                            ST_UPLOADED, statusName(ST_UPLOADED), op, now,
                            machineNo == null || machineNo.isBlank() ? "未指定" : machineNo.trim(), id, ST_SENT);
                    case "report" -> jdbc.update("UPDATE pe_sample SET collect_status=?, collect_status_name=?, "
                                    + "report_by=?, report_time=? WHERE sample_id=? AND collect_status=?",
                            ST_REPORTED, statusName(ST_REPORTED), op, now, id, ST_UPLOADED);
                    case "cancel" -> jdbc.update("UPDATE pe_sample SET collect_status=?, collect_status_name=?, "
                                    + "void_by=?, void_time=?, remark=? WHERE sample_id=? AND collect_status IN (?,?,?,?,?)",
                            ST_VOID, statusName(ST_VOID), op, now,
                            remark == null ? "" : remark.trim(), id,
                            ST_PENDING, ST_COLLECTED, ST_CONFIRMED, ST_SENT, ST_UPLOADED);
                    case "recall" -> jdbc.update("UPDATE pe_sample SET collect_status=?, collect_status_name=?, "
                                    + "upload_by=NULL, upload_time=NULL, machine_no=NULL WHERE sample_id=? AND collect_status=?",
                            ST_SENT, statusName(ST_SENT), id, ST_UPLOADED);
                    default -> 0;
                };
            } catch (Exception e) {
                n = 0;
                log.warn("[SAMPLE-FLOW] {} 执行失败 id={}: {}", action, id, e.getMessage());
            }
            if (n > 0) {
                ok++;
            } else {
                Map<String, Object> sk = new LinkedHashMap<>();
                sk.put("sampleId", id);
                sk.put("reason", reasonOf(action, id));
                skipped.add(sk);
            }
        }
        out.put("success", ok);
        out.put("action", action);
        out.put("skipped", skipped);
        return out;
    }

    /** 流转失败原因：按当前状态给出可读说明，避免前端只看到 0。 */
    private String reasonOf(String action, String id) {
        Integer st;
        try {
            st = jdbc.queryForObject("SELECT collect_status FROM pe_sample WHERE sample_id=?", Integer.class, id);
        } catch (Exception e) {
            return "样本不存在";
        }
        if (st == null) return "样本不存在";
        if (st == ST_VOID) return "样本已作废";
        String need = switch (action == null ? "" : action) {
            case "confirm" -> "已采集";
            case "send" -> "已确认";
            case "upload" -> "已送检";
            case "report" -> "已上机";
            case "recall" -> "已上机";
            case "cancel" -> "待采样/已采集/已确认/已送检/已上机";
            default -> "";
        };
        return "当前状态「" + statusName(st) + "」不可执行，需为「" + need + "」";
    }

    // ==================== 查询 ====================

    public Map<String, Object> page(int current, int size, String keyword, Integer collectStatus, Integer sampleType) {
        StringBuilder where = new StringBuilder(" WHERE 1=1 ");
        List<Object> args = new ArrayList<>();
        if (keyword != null && !keyword.isBlank()) {
            where.append("AND (sample_no LIKE ? OR barcode LIKE ? OR exam_no LIKE ? OR person_name LIKE ?) ");
            for (int k = 0; k < 4; k++) args.add("%" + keyword.trim() + "%");
        }
        if (collectStatus != null) { where.append("AND collect_status=? "); args.add(collectStatus); }
        if (sampleType != null) { where.append("AND sample_type=? "); args.add(sampleType); }

        Long total = 0L;
        try {
            total = jdbc.queryForObject("SELECT COUNT(*) FROM pe_sample" + where, Long.class, args.toArray());
        } catch (Exception e) {
            log.warn("[SAMPLE-FLOW] count 失败: {}", e.getMessage());
        }
        int from = Math.max(0, (current - 1) * size);
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(size);
        pageArgs.add(from);
        List<Map<String, Object>> list = query("SELECT " + SAMPLE_COLS + " FROM pe_sample" + where
                + " ORDER BY sample_id DESC LIMIT ? OFFSET ?", pageArgs.toArray());
        for (Map<String, Object> r : list) {
            int st = num(r.get("collectStatus"));
            r.put("collectStatus", st);
            r.put("statusName", statusName(st));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("records", list);
        out.put("total", total == null ? 0 : total);
        out.put("current", current);
        out.put("size", size);
        return out;
    }

    public Map<String, Object> detail(String id) {
        List<Map<String, Object>> list = query("SELECT " + SAMPLE_COLS + " FROM pe_sample WHERE sample_id=?", id);
        if (list.isEmpty()) return null;
        Map<String, Object> sample = list.get(0);
        int st = num(sample.get("collectStatus"));
        sample.put("collectStatus", st);
        sample.put("statusName", statusName(st));
        sample.put("nextActions", nextActions(st));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("sample", sample);
        out.put("items", items(id));
        out.put("timeline", timeline(id, sample));
        return out;
    }

    public List<Map<String, Object>> items(String id) {
        return query("SELECT sample_item_id AS sampleItemId, sample_id AS sampleId, "
                + "examination_item_id AS examinationItemId, examination_item_code AS examinationItemCode, "
                + "examination_item_name AS examinationItemName, hospital_department_name AS hospitalDepartmentName, "
                + "result_status AS resultStatus, create_time AS createTime "
                + "FROM pe_sample_item WHERE sample_id=? ORDER BY sample_item_id", id);
    }

    /** 时间轴：按落库时间字段拼节点，未发生的节点 time 为 null（前端灰显）。 */
    public List<Map<String, Object>> timeline(String id, Map<String, Object> sample) {
        if (sample == null) {
            List<Map<String, Object>> one = query("SELECT " + SAMPLE_COLS + " FROM pe_sample WHERE sample_id=?", id);
            sample = one.isEmpty() ? null : one.get(0);
        }
        List<Map<String, Object>> nodes = new ArrayList<>();
        if (sample == null) return nodes;
        nodes.add(node("采集", String.valueOf(sample.get("collectBy")), sample.get("collectTime")));
        nodes.add(node("确认", String.valueOf(sample.get("confirmBy")), sample.get("confirmTime")));
        nodes.add(node("送检", String.valueOf(sample.get("sendBy")), sample.get("sendTime")));
        nodes.add(node("上机", String.valueOf(sample.get("uploadBy")), sample.get("uploadTime")));
        nodes.add(node("回传", String.valueOf(sample.get("reportBy")), sample.get("reportTime")));
        String voidTime = str(sample.get("voidTime"));
        if (voidTime != null && !voidTime.isBlank()) {
            nodes.add(node("作废", String.valueOf(sample.get("voidBy")), voidTime));
        }
        return nodes;
    }

    private static Map<String, Object> node(String label, String by, Object time) {
        Map<String, Object> m = new LinkedHashMap<>();
        String t = time == null ? "" : String.valueOf(time);
        boolean done = !t.isEmpty() && !"null".equals(t);
        m.put("label", label);
        m.put("by", "null".equals(by) || by.isEmpty() ? "" : by);
        m.put("time", done ? t : "");
        m.put("done", done);
        return m;
    }

    /** 概览：各状态样本数 + 今日采集/送检/上机/回传/作废 + 今日平均 TAT（分钟）。 */
    public Map<String, Object> overview() {
        Map<String, Object> out = new LinkedHashMap<>();
        long pending = 0, collected = 0, confirmed = 0, sent = 0, uploaded = 0, reported = 0, voided = 0;
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT collect_status AS st, COUNT(*) AS c FROM pe_sample GROUP BY collect_status");
            for (Map<String, Object> r : rows) {
                int st = num(r.get("st"));
                long c = r.get("c") == null ? 0 : ((Number) r.get("c")).longValue();
                switch (st) {
                    case ST_PENDING: pending = c; break;
                    case ST_COLLECTED: collected = c; break;
                    case ST_CONFIRMED: confirmed = c; break;
                    case ST_SENT: sent = c; break;
                    case ST_UPLOADED: uploaded = c; break;
                    case ST_REPORTED: reported = c; break;
                    case ST_VOID: voided = c; break;
                    default: break;
                }
            }
        } catch (Exception e) {
            log.warn("[SAMPLE-FLOW] 概览统计失败: {}", e.getMessage());
        }
        out.put("pending", pending);
        out.put("collected", collected);
        out.put("confirmed", confirmed);
        out.put("sent", sent);
        out.put("uploaded", uploaded);
        out.put("reported", reported);
        out.put("voided", voided);
        out.put("total", pending + collected + confirmed + sent + uploaded + reported + voided);

        Map<String, Object> today = new LinkedHashMap<>();
        try {
            today = jdbc.queryForMap("SELECT "
                    + "IFNULL(SUM(collect_time IS NOT NULL AND DATE(collect_time)=CURDATE()),0) AS collectCnt, "
                    + "IFNULL(SUM(send_time IS NOT NULL AND DATE(send_time)=CURDATE()),0) AS sendCnt, "
                    + "IFNULL(SUM(upload_time IS NOT NULL AND DATE(upload_time)=CURDATE()),0) AS uploadCnt, "
                    + "IFNULL(SUM(report_time IS NOT NULL AND DATE(report_time)=CURDATE()),0) AS reportCnt, "
                    + "IFNULL(SUM(void_time IS NOT NULL AND DATE(void_time)=CURDATE()),0) AS voidCnt "
                    + "FROM pe_sample");
        } catch (Exception e) {
            log.warn("[SAMPLE-FLOW] 今日统计失败: {}", e.getMessage());
        }
        Map<String, Object> t = new LinkedHashMap<>();
        t.put("collect", num(today.get("collectCnt")));
        t.put("send", num(today.get("sendCnt")));
        t.put("upload", num(today.get("uploadCnt")));
        t.put("report", num(today.get("reportCnt")));
        t.put("void", num(today.get("voidCnt")));
        out.put("today", t);

        Object avg = null;
        try {
            avg = jdbc.queryForObject("SELECT ROUND(AVG(TIMESTAMPDIFF(MINUTE, collect_time, report_time))) "
                    + "FROM pe_sample WHERE collect_time IS NOT NULL AND report_time IS NOT NULL "
                    + "AND DATE(report_time)=CURDATE()", Object.class);
        } catch (Exception e) {
            log.warn("[SAMPLE-FLOW] TAT 统计失败: {}", e.getMessage());
        }
        out.put("avgTatMinutes", avg == null ? 0 : num(avg));
        return out;
    }

    /** 打印登记：累加打印次数与最后打印时间（条码补打留痕）。 */
    public int markPrinted(List<String> ids) {
        int ok = 0;
        String now = nowStr();
        for (String id : ids) {
            try {
                ok += jdbc.update("UPDATE pe_sample SET print_count=IFNULL(print_count,0)+1, print_time=? "
                        + "WHERE sample_id=?", now, id);
            } catch (Exception e) {
                log.warn("[SAMPLE-FLOW] 打印登记失败 id={}: {}", id, e.getMessage());
            }
        }
        return ok;
    }

    // ==================== 内部工具 ====================

    /** 统一样本列（驼峰别名，前端直接消费）。 */
    private static final String SAMPLE_COLS =
            "sample_id AS sampleId, sample_no AS sampleNo, barcode, sample_type AS sampleType, "
                    + "sample_type_name AS sampleTypeName, container_name AS containerName, person_id AS personId, "
                    + "exam_no AS examNo, person_name AS personName, sex_name AS sexName, age, org_name AS orgName, "
                    + "collect_status AS collectStatus, collect_status_name AS collectStatusName, "
                    + "collect_by AS collectBy, collect_time AS collectTime, confirm_by AS confirmBy, "
                    + "confirm_time AS confirmTime, send_by AS sendBy, send_time AS sendTime, "
                    + "upload_by AS uploadBy, upload_time AS uploadTime, machine_no AS machineNo, "
                    + "report_by AS reportBy, report_time AS reportTime, void_by AS voidBy, void_time AS voidTime, "
                    + "print_count AS printCount, print_time AS printTime, remark, "
                    + "create_time AS createTime, update_time AS updateTime";

    private List<Map<String, Object>> query(String sql, Object... args) {
        try {
            return jdbc.queryForList(sql, args);
        } catch (Exception e) {
            log.warn("[SAMPLE-FLOW] 查询失败 {}: {}", sql, e.getMessage());
            return new ArrayList<>();
        }
    }

    private static int num(Object o) {
        if (o == null) return 0;
        if (o instanceof Number n) return n.intValue();
        try {
            return Integer.parseInt(String.valueOf(o));
        } catch (Exception e) {
            return 0;
        }
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    private static String nowStr() {
        return LocalDateTime.now().format(DT);
    }
}
