package com.hms.admin.service;

import com.hms.common.core.BizCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * 复检流程支撑：在「复查轮次」之上补齐申请单、通知、预约、核验放行与质控统计。
 *
 * <p>为什么要有申请单：国家规定不得以赢利为目的对受检者重复检查、不得诱导需求，
 * 所以每一条复检项目都必须绑定一条异常结果作为指征，无指征不允许开单。</p>
 *
 * <p>状态机（flow_status）：
 * 10 待签章 → 20 待通知 → 30 已通知 → 40 已预约 → 50 已到检 → 60 检查中
 * → 70 已出结果 → 80 已出补充结论 → 90 已交付；95 逾期失访、99 已作废。</p>
 *
 * @author hms
 */
@Service
public class ReexamFlowService {

    private static final Logger LOGGER = LoggerFactory.getLogger(ReexamFlowService.class);

    /** 待签章 */
    public static final int S_WAIT_SIGN = 10;
    /** 待通知 */
    public static final int S_WAIT_NOTICE = 20;
    /** 已通知 */
    public static final int S_NOTIFIED = 30;
    /** 已预约 */
    public static final int S_APPOINTED = 40;
    /** 已到检 */
    public static final int S_ARRIVED = 50;
    /** 检查中 */
    public static final int S_EXAMINING = 60;
    /** 已出结果 */
    public static final int S_RESULT = 70;
    /** 已出补充结论 */
    public static final int S_CONCLUSION = 80;
    /** 已交付 */
    public static final int S_DELIVERED = 90;
    /** 逾期失访 */
    public static final int S_LOST = 95;
    /** 已作废 */
    public static final int S_CANCELLED = 99;

    /** 原标本复测：检验科内部质量活动，不重新采样、不收费、不进复检率 */
    public static final String MODE_L1 = "L1";
    /** 重新采样复查：完整流程（默认） */
    public static final String MODE_L2 = "L2";
    /** 同标本加项：同一条码加做项目 */
    public static final String MODE_L3 = "L3";

    /** 仍在办的申请单状态 */
    private static final List<Integer> OPEN = List.of(
            S_WAIT_SIGN, S_WAIT_NOTICE, S_NOTIFIED, S_APPOINTED, S_ARRIVED, S_EXAMINING, S_RESULT, S_CONCLUSION);

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final DateTimeFormatter BASIC_DAY = DateTimeFormatter.ofPattern("yyyyMMdd");

    private final JdbcTemplate jdbc;
    private final ReexamSupport reexam;
    /** 数据权限执行层（S2-P1-4）：复查台账按院区隔离。 */
    private final com.hms.admin.v2.DataScopeService dataScope;

    public ReexamFlowService(JdbcTemplate jdbc, ReexamSupport reexam, com.hms.admin.v2.DataScopeService dataScope) {
        this.jdbc = jdbc;
        this.reexam = reexam;
        this.dataScope = dataScope;
    }

    /** 业务异常：带业务码，controller 直接映射成 R.fail。 */
    public static class FlowException extends RuntimeException {

        private final String code;

        public FlowException(String code, String message) {
            super(message);
            this.code = code;
        }

        public String getCode() {
            return code;
        }
    }

    public static String flowStatusName(int st) {
        return switch (st) {
            case S_WAIT_SIGN -> "待签章";
            case S_WAIT_NOTICE -> "待通知";
            case S_NOTIFIED -> "已通知";
            case S_APPOINTED -> "已预约";
            case S_ARRIVED -> "已到检";
            case S_EXAMINING -> "检查中";
            case S_RESULT -> "已出结果";
            case S_CONCLUSION -> "已出补充结论";
            case S_DELIVERED -> "已交付";
            case S_LOST -> "逾期失访";
            case S_CANCELLED -> "已作废";
            default -> "未知";
        };
    }

    // =====================================================================
    // 1. 开单
    // =====================================================================

    /**
     * 开复检申请单：每个项目必须带异常指征（引用结果或人工描述），A类不得开单。
     *
     * <p>主单与明细必须同事务：明细写失败时不能留下没有项目的空单。</p>
     */
    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> apply(Map<String, Object> body) {
        String visitNo = str(body.get("visitNo"));
        if (visitNo.isEmpty()) throw new FlowException(BizCode.PARAM_ERROR, "缺少体检号");
        Map<String, Object> person = person(visitNo);
        if (person == null) throw new FlowException(BizCode.PARAM_ERROR, "未找到体检号：" + visitNo);

        String level = str(body.get("abnormalLevel")).toUpperCase(Locale.ROOT);
        if ("A".equals(level)) {
            throw new FlowException(BizCode.BIZ_ERROR,
                    "A类重要异常结果须走危急值告知与转诊流程（30分钟内告知、终止体检），不得开复检单");
        }
        String type = def(str(body.get("recheckType")), "2");
        if (!List.of("1", "2", "3").contains(type)) {
            throw new FlowException(BizCode.PARAM_ERROR, "复检类型只能是 1当场复测 / 2近期复查 / 3远期随访");
        }
        String mode = def(str(body.get("recheckMode")), MODE_L2);
        if (!List.of(MODE_L1, MODE_L2, MODE_L3).contains(mode)) {
            throw new FlowException(BizCode.PARAM_ERROR, "复检模式只能是 L1原标本复测 / L2重新采样复查 / L3同标本加项");
        }
        String source = def(str(body.get("applySource")), MODE_L1.equals(mode) ? "2" : "1");
        int round = intOf(body.get("roundNo"), reexam.currentRound(visitNo));
        List<Map<String, Object>> rawItems = items(body.get("items"));
        if (rawItems.isEmpty()) {
            throw new FlowException(BizCode.PARAM_ERROR, "复检项目不能为空：至少一条，且必须带异常指征");
        }

        String applyDoctor = def(str(body.get("applyDoctor")), str(body.get("userName")));
        if (applyDoctor.isEmpty()) throw new FlowException(BizCode.PARAM_ERROR, "缺少开单医师");
        String reason = str(body.get("reason"));
        String planDate = str(body.get("planDate"));

        List<Map<String, Object>> resolved = new ArrayList<>();
        for (Map<String, Object> it : rawItems) {
            resolved.add(resolveItem(visitNo, round, it));
        }

        LocalDate today = LocalDate.now();
        LocalDate windowStart = null;
        LocalDate windowEnd = null;
        boolean fasting = false;
        BigDecimal amount = BigDecimal.ZERO;
        List<String> names = new ArrayList<>();
        for (Map<String, Object> r : resolved) {
            LocalDate ws = today.plusDays(intOf(r.get("minDays"), 1));
            LocalDate we = today.plusDays(intOf(r.get("maxDays"), 7));
            if (windowStart == null || ws.isBefore(windowStart)) windowStart = ws;
            if (windowEnd == null || we.isAfter(windowEnd)) windowEnd = we;
            fasting = fasting || intOf(r.get("fastingFlag"), 0) == 1;
            amount = amount.add(new BigDecimal(str(r.get("price")).isEmpty() ? "0" : str(r.get("price"))));
            names.add(str(r.get("itemName")));
        }
        if (!planDate.isEmpty()) {
            LocalDate pd = parseDay(planDate);
            if (pd == null) throw new FlowException(BizCode.PARAM_ERROR, "计划日期格式应为 yyyy-MM-dd");
            if (pd.isBefore(windowStart)) {
                throw new FlowException(BizCode.BIZ_ERROR,
                        "计划日期早于该项目的复检窗口（最早 " + windowStart.format(DAY) + "），请按窗口期安排");
            }
            // 允许医生安排远期复检（如「一月」「三月」窗口）：只要不早于窗口起点即可，
            // 顺延截止日期到计划日期，避免一开单就被判逾期；最远一年，防止误填。
            LocalDate maxPlan = today.plusDays(365);
            if (pd.isAfter(maxPlan)) {
                throw new FlowException(BizCode.BIZ_ERROR,
                        "计划日期最远不超过 " + maxPlan.format(DAY) + "（一年内），请重新选择");
            }
            if (pd.isAfter(windowEnd)) {
                windowEnd = pd;
            }
        }
        if (reason.isEmpty()) {
            reason = String.join("、", names) + " 结果异常，建议复检";
        }
        boolean charge = resolved.stream().anyMatch(r -> intOf(r.get("chargeFlag"), 0) == 1);
        if (MODE_L1.equals(mode) || MODE_L3.equals(mode)) {
            validateSameSpecimen(mode, resolved);
        }

        Long applyId = null;
        String applyNo = null;
        for (int attempt = 0; attempt < 5 && applyId == null; attempt++) {
            applyNo = nextApplyNo();
            try {
                jdbc.update("INSERT INTO pe_reexam_apply (apply_no, visit_no, person_id, person_name, sex_flag, age, phone,"
                                + " hospital_area_flag, institution_id, campus_id, source_round_no, recheck_type, recheck_mode,"
                                + " apply_source, abnormal_level, apply_doctor, apply_doctor_title, apply_time, sign_status,"
                                + " window_start, window_end, due_date, flow_status, notice_status, charge_flag, charge_amount,"
                                + " recheck_reason, operator)"
                                + " VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,NOW(),0,?,?,?,?,0,?,?,?,?)",
                        applyNo, visitNo, person.get("person_id"), person.get("name"), person.get("sex_flag"),
                        person.get("age"), person.get("phone"), person.get("hospital_area_flag"),
                        body.get("institutionId"), body.get("campusId"), round, type, mode, source,
                        level.isEmpty() ? null : level, applyDoctor, str(body.get("applyDoctorTitle")),
                        windowStart.format(DAY), windowEnd.format(DAY), windowEnd.format(DAY),
                        S_WAIT_SIGN, charge ? 1 : 0, amount, reason, applyDoctor);
                applyId = jdbc.queryForObject("SELECT id FROM pe_reexam_apply WHERE apply_no=?", Long.class, applyNo);
            } catch (org.springframework.dao.DuplicateKeyException e) {
                LOGGER.warn("[REEXAM-FLOW] 单号冲突重试 {}", applyNo);
            }
        }
        if (applyId == null) throw new FlowException(BizCode.SYSTEM_ERROR, "生成复检单号失败，请重试");

        for (Map<String, Object> r : resolved) {
            jdbc.update("INSERT INTO pe_reexam_apply_item (apply_id, visit_no, dept_name, item_code, item_name, unit,"
                            + " ref_range, specimen_type, container, barcode_no, collect_time, stability_hours,"
                            + " collect_condition, rerun_reason, indication_result_id, indication_round_no, indication_value,"
                            + " indication_hint, indication_source, indication_text, window_min_days, window_max_days,"
                            + " fasting_flag, charge_flag, price, exec_status)"
                            + " VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,0)",
                    applyId, visitNo, r.get("deptName"), r.get("itemCode"), r.get("itemName"), r.get("unit"),
                    r.get("refRange"), r.get("specimenType"), r.get("container"), r.get("barcodeNo"),
                    r.get("collectTime"), r.get("stabilityHours"), r.get("collectCondition"), r.get("rerunReason"),
                    r.get("indicationResultId"), r.get("indicationRoundNo"), r.get("indicationValue"),
                    r.get("indicationHint"), r.get("indicationSource"), r.get("indicationText"), r.get("minDays"),
                    r.get("maxDays"), r.get("fastingFlag"), r.get("chargeFlag"), r.get("price"));
        }
        LOGGER.info("[REEXAM-FLOW] 开单 {} 体检号 {} 模式 {} 项目 {} 项", applyNo, visitNo, mode, resolved.size());
        Map<String, Object> out = detail(applyId);
        out.put("fasting", fasting);
        out.put("windowStart", windowStart.format(DAY));
        out.put("windowEnd", windowEnd.format(DAY));
        return out;
    }

    /**
     * L1/L3 校验：原管条码必填、必须在稳定期内；L1 不得收费；L3 必须同一条码。
     */
    private void validateSameSpecimen(String mode, List<Map<String, Object>> items) {
        Set<String> barcodes = new LinkedHashSet<>();
        LocalDateTime now = LocalDateTime.now();
        for (Map<String, Object> r : items) {
            String code = str(r.get("barcodeNo"));
            if (code.isEmpty()) {
                throw new FlowException(BizCode.PARAM_ERROR,
                        MODE_L1.equals(mode) ? "原标本复测必须填写原管条码" : "同标本加项必须填写原管条码");
            }
            barcodes.add(code);
            String ct = str(r.get("collectTime"));
            LocalDateTime collect = toTime(ct.isEmpty() ? null : ct);
            if (collect == null) {
                throw new FlowException(BizCode.PARAM_ERROR, "必须填写采样时间，用于判断标本是否仍在稳定期");
            }
            int hours = intOf(r.get("stabilityHours"), 4);
            if (now.isAfter(collect.plusHours(hours))) {
                throw new FlowException(BizCode.BIZ_ERROR,
                        "「" + r.get("itemName") + "」标本采样于 " + ct + "，已超过 " + hours
                                + " 小时稳定期，不能原管复测，请改为重新采样");
            }
            if (MODE_L1.equals(mode) && intOf(r.get("chargeFlag"), 0) == 1) {
                throw new FlowException(BizCode.BIZ_ERROR, "原标本复测不得收费（同一标本重复检测不另行计费）");
            }
        }
        if (MODE_L3.equals(mode) && barcodes.size() > 1) {
            throw new FlowException(BizCode.PARAM_ERROR,
                    "同标本加项必须基于同一条码，当前出现 " + barcodes.size() + " 个条码");
        }
    }

    /** 解析单条明细：校验指征、校验重复开单、套窗口期字典。 */
    private Map<String, Object> resolveItem(String visitNo, int round, Map<String, Object> it) {
        String code = str(it.get("itemCode"));
        if (code.isEmpty()) throw new FlowException(BizCode.PARAM_ERROR, "复检项目缺少项目编码");
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("itemCode", code);
        r.put("itemName", str(it.get("itemName")));
        r.put("deptName", str(it.get("deptName")));
        r.put("unit", str(it.get("unit")));
        r.put("refRange", str(it.get("refRange")));
        r.put("indicationResultId", null);
        r.put("indicationRoundNo", round);
        r.put("indicationValue", "");
        r.put("indicationHint", "");
        r.put("indicationSource", "M");
        r.put("chargeFlag", intOf(it.get("chargeFlag"), 0));
        r.put("price", str(it.get("price")).isEmpty() ? "0" : str(it.get("price")));
        r.put("specimenType", str(it.get("specimenType")));
        r.put("container", str(it.get("container")));
        r.put("barcodeNo", str(it.get("barcodeNo")));
        // 采样时间：空串要写成 NULL，datetime 列不接受 ''（L2 重新采样本来就没有原管采样时间）
        String ctRaw = str(it.get("collectTime"));
        r.put("collectTime", ctRaw.isEmpty() ? null : ctRaw);
        r.put("stabilityHours", it.get("stabilityHours") == null ? null : intOf(it.get("stabilityHours"), 4));
        r.put("collectCondition", str(it.get("collectCondition")));
        r.put("rerunReason", str(it.get("rerunReason")));

        Long rid = longOf(it.get("indicationResultId"));
        if (rid != null) {
            List<Map<String, Object>> rs = jdbc.queryForList(
                    "SELECT i.id, i.dept_name, i.item_name, i.unit, i.ref_range, IFNULL(i.result_value,'') AS result_value,"
                            + " IFNULL(i.hint_level,'') AS hint_level, c.round_no"
                            + " FROM pe_dept_combo_item i JOIN pe_dept_combo c ON c.id=i.combo_id"
                            + " WHERE i.id=? AND i.visit_no=?", rid, visitNo);
            if (rs.isEmpty()) {
                throw new FlowException(BizCode.PARAM_ERROR, "指征结果不属于该体检号，不能作为复检依据：" + rid);
            }
            Map<String, Object> src = rs.get(0);
            r.put("indicationResultId", rid);
            r.put("indicationRoundNo", src.get("round_no"));
            r.put("indicationValue", str(src.get("result_value")));
            r.put("indicationHint", str(src.get("hint_level")));
            r.put("indicationSource", "R");
            if (str(r.get("itemName")).isEmpty()) r.put("itemName", str(src.get("item_name")));
            if (str(r.get("deptName")).isEmpty()) r.put("deptName", str(src.get("dept_name")));
            if (str(r.get("unit")).isEmpty()) r.put("unit", str(src.get("unit")));
            if (str(r.get("refRange")).isEmpty()) r.put("refRange", str(src.get("ref_range")));
        }

        String text = str(it.get("indicationText"));
        if (text.isEmpty()) {
            text = buildIndication(str(r.get("itemName")), str(r.get("indicationValue")),
                    str(r.get("unit")), str(r.get("refRange")), str(r.get("indicationHint")));
        }
        if (text.isEmpty()) {
            throw new FlowException(BizCode.BIZ_ERROR,
                    "「" + (str(r.get("itemName")).isEmpty() ? code : r.get("itemName"))
                            + "」未填写复检指征，不得无指征重复检查");
        }
        r.put("indicationText", text);

        Integer dup = jdbc.queryForObject("SELECT COUNT(*) FROM pe_reexam_apply a"
                        + " JOIN pe_reexam_apply_item i ON i.apply_id=a.id"
                        + " WHERE a.visit_no=? AND i.item_code=? AND IFNULL(a.is_deleted,0)=0"
                        + " AND a.flow_status IN (10,20,30,40,60,70,80)", Integer.class, visitNo, code);
        if (dup != null && dup > 0) {
            throw new FlowException(BizCode.CONFLICT, "「" + r.get("itemName") + "」已有在办复检单，请勿重复开单");
        }

        Integer minDays = null, maxDays = null, fasting = 0;
        List<Map<String, Object>> ws = jdbc.queryForList(
                "SELECT min_days, max_days, fasting_flag FROM pe_reexam_window WHERE item_code=? AND enabled=1", code);
        if (ws.isEmpty()) {
            ws = jdbc.queryForList("SELECT min_days, max_days, fasting_flag FROM pe_reexam_window WHERE item_code='*'");
        }
        if (!ws.isEmpty()) {
            minDays = intOf(ws.get(0).get("min_days"), 1);
            maxDays = intOf(ws.get(0).get("max_days"), 7);
            fasting = intOf(ws.get(0).get("fasting_flag"), 0);
        }
        r.put("minDays", minDays == null ? 1 : minDays);
        r.put("maxDays", maxDays == null ? 7 : maxDays);
        r.put("fastingFlag", fasting);
        return r;
    }

    private String buildIndication(String itemName, String value, String unit, String ref, String hint) {
        if (value.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(itemName);
        if (sb.length() == 0) return "";
        sb.append(" ").append(value);
        if (!unit.isEmpty()) sb.append(" ").append(unit);
        if (!ref.isEmpty()) sb.append("（参考区间 ").append(ref).append("）");
        if (!hint.isEmpty()) sb.append(" 阳性(").append(hint).append(")");
        return sb.toString();
    }

    // =====================================================================
    // 2. 签章 / 通知 / 预约 / 到检核验
    // =====================================================================

    /** 签章：重新采样复查须副主任医师以上；原管复测/同标本加项由检验科负责人审核即可。 */
    public Map<String, Object> sign(long applyId, Map<String, Object> body) {
        Map<String, Object> ap = require(applyId);
        int st = intOf(ap.get("flow_status"), 0);
        if (st != S_WAIT_SIGN) {
            throw new FlowException(BizCode.BIZ_ERROR, "当前状态「" + flowStatusName(st) + "」不可签章");
        }
        String doctor = str(body.get("doctor"));
        String title = str(body.get("title"));
        if (doctor.isEmpty()) throw new FlowException(BizCode.PARAM_ERROR, "缺少签章医师");
        String mode = str(ap.get("recheck_mode"));
        boolean labInner = MODE_L1.equals(mode) || MODE_L3.equals(mode);
        if (labInner && title.isEmpty()) {
            throw new FlowException(BizCode.PARAM_ERROR, "缺少审核人职称（检验科复测由检验科负责人审核）");
        }
        if (!labInner && !title.contains("主任医师")) {
            throw new FlowException(BizCode.BIZ_ERROR,
                    "重新采样复查须由副主任医师以上签章（当前职称：" + (title.isEmpty() ? "未填写" : title) + "）");
        }
        int next = labInner ? S_APPOINTED : S_WAIT_NOTICE;
        jdbc.update("UPDATE pe_reexam_apply SET sign_status=1, sign_doctor=?, sign_doctor_title=?, sign_time=NOW(),"
                        + " sign_sn=?, flow_status=? WHERE id=?",
                doctor, title, str(body.get("signSn")), next, applyId);
        Map<String, Object> out = detail(applyId);
        out.put("next", labInner
                ? "检验科受理标本并录入复测结果（原管复测不通知受检者、不收费）"
                : "打印/发送复检通知单并登记通知留痕");
        return out;
    }

    /** 通知留痕：每发一次写一条，成功发送后状态推进到「已通知」。 */
    public Map<String, Object> notice(long applyId, Map<String, Object> body) {
        Map<String, Object> ap = require(applyId);
        if (intOf(ap.get("sign_status"), 0) != 1) {
            throw new FlowException(BizCode.BIZ_ERROR, "申请单未签章，不能通知受检者");
        }
        int st = intOf(ap.get("flow_status"), 0);
        if (st == S_CANCELLED) throw new FlowException(BizCode.BIZ_ERROR, "申请单已作废");
        String type = def(str(body.get("noticeType")), "1");
        String target = def(str(body.get("noticeTarget")), "1");
        int sendResult = intOf(body.get("sendResult"), 1);
        int confirm = intOf(body.get("confirmStatus"), 0);
        String content = str(body.get("content"));
        if (content.isEmpty()) content = defaultNoticeContent(applyId, ap);
        jdbc.update("INSERT INTO pe_reexam_notice (apply_id, visit_no, notice_type, notice_target, receiver_name,"
                        + " receiver_phone, content, send_time, send_result, confirm_status, confirm_time, receipt,"
                        + " operator, operator_id) VALUES (?,?,?,?,?,?,?,NOW(),?,?,?,?,?,?)",
                applyId, ap.get("visit_no"), type, target, str(body.get("receiverName")),
                maskPhone(str(body.get("receiverPhone"))), content, sendResult, confirm,
                confirm > 0 ? LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")) : null,
                str(body.get("receipt")), str(body.get("operator")), body.get("operatorId"));

        int noticeStatus = sendResult != 1 ? 0 : (confirm == 1 ? 2 : (confirm == 2 ? 3 : 1));
        Integer newStatus = st;
        if (sendResult == 1 && st < S_NOTIFIED) newStatus = S_NOTIFIED;
        jdbc.update("UPDATE pe_reexam_apply SET notice_status=?, flow_status=? WHERE id=?", noticeStatus, newStatus, applyId);
        Map<String, Object> out = detail(applyId);
        out.put("timely", isNoticeTimely(applyId));
        return out;
    }

    /** 预约：空腹项目只能约上午；已约满时段提示。 */
    public Map<String, Object> appoint(long applyId, Map<String, Object> body) {
        Map<String, Object> ap = require(applyId);
        int st = intOf(ap.get("flow_status"), 0);
        if (st < S_NOTIFIED || st > S_APPOINTED) {
            throw new FlowException(BizCode.BIZ_ERROR, "当前状态「" + flowStatusName(st) + "」不可预约，请先完成通知");
        }
        String date = str(body.get("appointDate"));
        String slot = str(body.get("timeSlot"));
        LocalDate d = parseDay(date);
        if (d == null) throw new FlowException(BizCode.PARAM_ERROR, "预约日期格式应为 yyyy-MM-dd");
        if (d.isBefore(LocalDate.now())) throw new FlowException(BizCode.PARAM_ERROR, "预约日期不能早于今天");
        LocalDate due = parseDay(str(ap.get("due_date")));
        if (due != null && d.isAfter(due)) {
            throw new FlowException(BizCode.BIZ_ERROR, "预约日期超出复检窗口（最晚 " + due.format(DAY) + "）");
        }
        Integer fasting = jdbc.queryForObject(
                "SELECT IFNULL(MAX(fasting_flag),0) FROM pe_reexam_apply_item WHERE apply_id=?", Integer.class, applyId);
        if (fasting != null && fasting == 1 && !isMorning(slot)) {
            throw new FlowException(BizCode.BIZ_ERROR, "该单含空腹项目，只能预约上午时段");
        }
        jdbc.update("UPDATE pe_reexam_apply SET appoint_date=?, time_slot=?, flow_status=? WHERE id=?",
                date, slot, S_APPOINTED, applyId);
        Map<String, Object> out = detail(applyId);
        out.put("fasting", fasting != null && fasting == 1);
        return out;
    }

    /**
     * 到检核验：比对身份证，通过后自动建复查批次（轮次+1、原值快照），
     * 并把 batch_id 回写到申请单，状态推进到「已到检」。
     */
    public Map<String, Object> verify(long applyId, Map<String, Object> body) {
        Map<String, Object> ap = require(applyId);
        int st = intOf(ap.get("flow_status"), 0);
        if (st == S_CANCELLED) throw new FlowException(BizCode.BIZ_ERROR, "申请单已作废，不能到检");
        if (st == S_LOST) throw new FlowException(BizCode.BIZ_ERROR, "申请单已逾期失访，请先重新开单或恢复");
        if (st >= S_ARRIVED && st <= S_CONCLUSION) {
            Map<String, Object> out = detail(applyId);
            out.put("alreadyArrived", true);
            return out;
        }
        if (st < S_NOTIFIED) {
            throw new FlowException(BizCode.BIZ_ERROR, "申请单尚未通知，不能办理到检");
        }
        String visitNo = str(ap.get("visit_no"));
        String operator = str(body.get("operator"));
        String mode = str(ap.get("recheck_mode"));
        if (MODE_L1.equals(mode) || MODE_L3.equals(mode)) {
            // 原管复测/同标本加项不重新采样：免身份核验、不建复查轮次，受理即「已到检」
            jdbc.update("UPDATE pe_reexam_apply SET verify_type='3', verify_result='1', verify_operator=?, verify_time=NOW(),"
                            + " arrive_time=IFNULL(arrive_time, NOW()), flow_status=? WHERE id=?",
                    operator, S_ARRIVED, applyId);
            Map<String, Object> out = detail(applyId);
            out.put("message", MODE_L1.equals(mode) ? "原标本复测已受理（不重新采样）" : "同标本加项已受理（沿用原条码）");
            out.put("batchId", null);
            return out;
        }
        String type = def(str(body.get("verifyType")), "1");
        String input = str(body.get("idCardNo"));
        Map<String, Object> person = person(visitNo);
        String stored = person == null ? "" : str(person.get("id_card_no"));
        boolean ok;
        String message;
        if (stored.isEmpty() || input.isEmpty()) {
            ok = intOf(body.get("force"), 0) == 1;
            message = ok ? "档案无身份证号，按人工核对放行" : "缺少可核对的身份证号，请人工核对后强制放行";
            type = "3";
        } else if (normalizeId(stored).equals(normalizeId(input))) {
            ok = true;
            message = "身份证核对通过";
        } else if (intOf(body.get("force"), 0) == 1) {
            ok = true;
            type = "3";
            message = "身份证不一致，已按人工核对放行（" + str(body.get("forceReason")) + "）";
        } else {
            ok = false;
            message = "身份证与体检档案不一致，禁止开始复检（防止替检）";
        }
        if (!ok) {
            jdbc.update("UPDATE pe_reexam_apply SET verify_type=?, verify_result='2', verify_operator=?, verify_time=NOW()"
                    + " WHERE id=?", type, operator, applyId);
            throw new FlowException(BizCode.FACE_VERIFY_FAIL, message);
        }

        Long batchId = longOf(ap.get("batch_id"));
        if (batchId == null) {
            List<String> codes = jdbc.queryForList(
                    "SELECT item_code FROM pe_reexam_apply_item WHERE apply_id=? ORDER BY id", String.class, applyId);
            Map<String, Object> created = reexam.createBatch(visitNo, str(ap.get("recheck_reason")),
                    str(ap.get("appoint_date")), null, codes, operator);
            batchId = longOf(created.get("batchId"));
            if (batchId != null) {
                jdbc.update("UPDATE pe_reexam_batch SET apply_id=? WHERE id=?", applyId, batchId);
            }
        }
        jdbc.update("UPDATE pe_reexam_apply SET verify_type=?, verify_result='1', verify_operator=?, verify_time=NOW(),"
                        + " arrive_time=NOW(), batch_id=?, flow_status=? WHERE id=?",
                type, operator, batchId, S_ARRIVED, applyId);
        Map<String, Object> out = detail(applyId);
        out.put("message", message);
        out.put("batchId", batchId);
        return out;
    }

    /** 检查开始：科室开始录结果。 */
    public Map<String, Object> start(long applyId, Map<String, Object> body) {
        Map<String, Object> ap = require(applyId);
        int st = intOf(ap.get("flow_status"), 0);
        if (st != S_ARRIVED) throw new FlowException(BizCode.BIZ_ERROR, "只有「已到检」的申请单可以开始检查");
        jdbc.update("UPDATE pe_reexam_apply SET flow_status=?, operator=? WHERE id=?",
                S_EXAMINING, def(str(body.get("operator")), str(ap.get("operator"))), applyId);
        return detail(applyId);
    }

    // =====================================================================
    // 3. 结果回写 / 补充结论 / 交付
    // =====================================================================

    /** 结果回写：从本轮科室结果回填明细，并判定转阴/好转/无变化/加重/新增异常。 */
    public Map<String, Object> finish(long applyId, Map<String, Object> body) {
        Map<String, Object> ap = require(applyId);
        int st = intOf(ap.get("flow_status"), 0);
        if (st < S_ARRIVED) throw new FlowException(BizCode.BIZ_ERROR, "尚未到检，不能回写结果");
        Long batchId = longOf(ap.get("batch_id"));
        if (batchId == null) {
            return finishLab(applyId);
        }
        Integer round = null;
        if (batchId != null) {
            List<Integer> rs = jdbc.queryForList("SELECT round_no FROM pe_reexam_batch WHERE id=?", Integer.class, batchId);
            if (!rs.isEmpty()) round = rs.get(0);
        }
        if (round == null) throw new FlowException(BizCode.BIZ_ERROR, "未找到复查批次，无法回写结果");
        String visitNo = str(ap.get("visit_no"));

        int done = 0, total = 0;
        for (Map<String, Object> it : jdbc.queryForList(
                "SELECT id, item_code, indication_value, indication_hint, ref_range FROM pe_reexam_apply_item"
                        + " WHERE apply_id=? ORDER BY id", applyId)) {
            total++;
            Long itemId = longOf(it.get("id"));
            List<Map<String, Object>> rs = jdbc.queryForList(
                    "SELECT i.id, IFNULL(i.result_value,'') AS result_value, IFNULL(i.hint_level,'') AS hint_level"
                            + " FROM pe_dept_combo_item i JOIN pe_dept_combo c ON c.id=i.combo_id"
                            + " WHERE i.visit_no=? AND IFNULL(c.round_no,1)=? AND i.item_code=?"
                            + " AND IFNULL(i.result_value,'')<>'' ORDER BY i.id DESC LIMIT 1",
                    visitNo, round, str(it.get("item_code")));
            if (rs.isEmpty()) {
                jdbc.update("UPDATE pe_reexam_apply_item SET exec_status=0 WHERE id=?", itemId);
                continue;
            }
            Map<String, Object> r = rs.get(0);
            updateItemResult(it, itemId, str(r.get("result_value")), str(r.get("hint_level")), r.get("id"));
            done++;
        }
        if (done == 0) {
            throw new FlowException(BizCode.BIZ_ERROR, "本次轮次还没有录到复检结果，请先在科室体检录入");
        }
        int newStatus = done >= total ? S_RESULT : S_EXAMINING;
        jdbc.update("UPDATE pe_reexam_apply SET flow_status=? WHERE id=?", newStatus, applyId);
        jdbc.update("UPDATE pe_reexam_batch SET exam_status='2' WHERE id=? AND exam_status IN ('0','1')", batchId);
        Map<String, Object> out = detail(applyId);
        out.put("done", done);
        out.put("total", total);
        out.put("criticalAlerts", criticalAlerts(applyId));
        return out;
    }

    /** 检验科录入原管复测/加项结果（L1/L3 用，不经过科室体检）。 */
    public Map<String, Object> recordResult(long applyId, Map<String, Object> body) {
        Map<String, Object> ap = require(applyId);
        String mode = str(ap.get("recheck_mode"));
        if (!MODE_L1.equals(mode) && !MODE_L3.equals(mode)) {
            throw new FlowException(BizCode.BIZ_ERROR, "只有原标本复测/同标本加项可在此录入结果，重新采样请到科室体检录入");
        }
        int st = intOf(ap.get("flow_status"), 0);
        if (st < S_ARRIVED) throw new FlowException(BizCode.BIZ_ERROR, "标本尚未受理，不能录入结果");
        List<Map<String, Object>> list = items(body.get("items"));
        if (list.isEmpty()) throw new FlowException(BizCode.PARAM_ERROR, "缺少结果明细");
        for (Map<String, Object> one : list) {
            Long itemId = longOf(one.get("itemId"));
            if (itemId == null) throw new FlowException(BizCode.PARAM_ERROR, "缺少明细ID");
            List<Map<String, Object>> rs = jdbc.queryForList(
                    "SELECT id, item_code, indication_value, indication_hint, ref_range FROM pe_reexam_apply_item"
                            + " WHERE id=? AND apply_id=?", itemId, applyId);
            if (rs.isEmpty()) throw new FlowException(BizCode.PARAM_ERROR, "明细不属于该申请单：" + itemId);
            String value = str(one.get("resultValue"));
            if (value.isEmpty()) throw new FlowException(BizCode.PARAM_ERROR, "复测结果不能为空");
            updateItemResult(rs.get(0), itemId, value, str(one.get("resultHint")), null);
        }
        Map<String, Object> out = detail(applyId);
        out.put("criticalAlerts", criticalAlerts(applyId));
        return out;
    }

    /** 原管复测/加项的结果汇总（无复查批次）。 */
    private Map<String, Object> finishLab(long applyId) {
        int done = 0, total = 0;
        for (Map<String, Object> it : jdbc.queryForList(
                "SELECT id, IFNULL(result_value,'') AS result_value, IFNULL(exec_status,0) AS exec_status"
                        + " FROM pe_reexam_apply_item WHERE apply_id=? ORDER BY id", applyId)) {
            total++;
            if (!str(it.get("result_value")).isEmpty() && intOf(it.get("exec_status"), 0) == 1) done++;
        }
        if (done == 0) {
            throw new FlowException(BizCode.BIZ_ERROR, "还没有录入复测结果，请先由检验科录入");
        }
        int newStatus = done >= total ? S_RESULT : S_EXAMINING;
        jdbc.update("UPDATE pe_reexam_apply SET flow_status=? WHERE id=?", newStatus, applyId);
        Map<String, Object> out = detail(applyId);
        out.put("done", done);
        out.put("total", total);
        out.put("criticalAlerts", criticalAlerts(applyId));
        return out;
    }

    /** 回写一条明细：变化判定 + 数值变化率 + 危急值识别。 */
    private void updateItemResult(Map<String, Object> src, long itemId, String value, String hint, Object resultId) {
        String flag = reexam.changeFlag(value, hint, str(src.get("indication_value")),
                str(src.get("indication_hint")), "", str(src.get("ref_range")));
        java.math.BigDecimal cur = ReexamSupport.num(value);
        java.math.BigDecimal prev = ReexamSupport.num(src.get("indication_value"));
        java.math.BigDecimal delta = null;
        if (cur != null && prev != null && prev.signum() != 0) {
            delta = cur.subtract(prev).multiply(new java.math.BigDecimal("100"))
                    .divide(prev, 2, java.math.RoundingMode.HALF_UP);
        }
        String crit = detectCritical(str(src.get("item_code")), cur);
        jdbc.update("UPDATE pe_reexam_apply_item SET result_value=?, result_hint=?, result_id=?, exec_status=1,"
                        + " change_flag=?, result_numeric=?, prev_numeric=?, delta_pct=?, critical_flag=?, critical_level=?"
                        + " WHERE id=?",
                value, hint, resultId, flag, cur, prev, delta, crit == null ? 0 : 1, crit, itemId);
    }

    /** 按 exam_critical_rule 判危急值，返回 A/B 级别，未命中返回 null。 */
    private String detectCritical(String itemCode, java.math.BigDecimal v) {
        if (itemCode == null || itemCode.isEmpty() || v == null) return null;
        List<Map<String, Object>> rules = jdbc.queryForList(
                "SELECT operator_type, value_low, value_high, positive_level FROM exam_critical_rule"
                        + " WHERE item_code=? AND IFNULL(enabled,1)=1", itemCode);
        for (Map<String, Object> r : rules) {
            java.math.BigDecimal lo = ReexamSupport.num(r.get("value_low"));
            java.math.BigDecimal hi = ReexamSupport.num(r.get("value_high"));
            java.math.BigDecimal t = lo != null ? lo : hi;
            int op = intOf(r.get("operator_type"), 0);
            boolean hit = switch (op) {
                case 1 -> t != null && v.compareTo(t) < 0;
                case 2 -> t != null && v.compareTo(t) <= 0;
                case 3 -> t != null && v.compareTo(t) > 0;
                case 4 -> t != null && v.compareTo(t) >= 0;
                case 5 -> t != null && v.compareTo(t) == 0;
                case 6 -> lo != null && hi != null && v.compareTo(lo) >= 0 && v.compareTo(hi) <= 0;
                default -> false;
            };
            if (hit) return def(str(r.get("positive_level")), "B");
        }
        return null;
    }

    /** 危急值清单：命中的项目必须立即电话告知，不等整个流程走完。 */
    private List<Map<String, Object>> criticalAlerts(long applyId) {
        return jdbc.queryForList("SELECT item_code, item_name, result_value, critical_level, indication_value"
                + " FROM pe_reexam_apply_item WHERE apply_id=? AND critical_flag=1 ORDER BY id", applyId);
    }

    /** 补充/修订结论：报告升版（初检V1、第1次复查V2…），原版本不覆盖。 */
    public Map<String, Object> conclusion(long applyId, Map<String, Object> body) {
        Map<String, Object> ap = require(applyId);
        int st = intOf(ap.get("flow_status"), 0);
        if (st < S_RESULT) throw new FlowException(BizCode.BIZ_ERROR, "复检结果未全部回写，不能出补充结论");
        String text = str(body.get("conclusion"));
        if (text.isEmpty()) throw new FlowException(BizCode.PARAM_ERROR, "补充结论不能为空");
        String doctor = str(body.get("doctor"));
        if (doctor.isEmpty()) throw new FlowException(BizCode.PARAM_ERROR, "缺少签署医师");
        String title = str(body.get("title"));
        String mode = str(ap.get("recheck_mode"));
        boolean labInner = MODE_L1.equals(mode) || MODE_L3.equals(mode);
        if (!labInner && !title.isEmpty() && !title.contains("主任医师")) {
            throw new FlowException(BizCode.BIZ_ERROR, "补充结论须由副主任医师以上签署");
        }
        Long batchId = longOf(ap.get("batch_id"));
        if (labInner || batchId == null) {
            // 原管复测/加项不产生新的报告版本，结论作为原报告附注
            jdbc.update("UPDATE pe_reexam_apply SET conclusion=?, flow_status=? WHERE id=?",
                    text, S_CONCLUSION, applyId);
            Map<String, Object> out = detail(applyId);
            out.put("reportVersion", str(ap.get("report_version")));
            out.put("note", "原管复测不升报告版本，结论记入原报告附注");
            return out;
        }
        int round = 2;
        List<Integer> rs0 = jdbc.queryForList("SELECT round_no FROM pe_reexam_batch WHERE id=?", Integer.class, batchId);
        if (!rs0.isEmpty()) round = rs0.get(0);
        String version = "V" + round;
        jdbc.update("UPDATE pe_reexam_apply SET conclusion=?, report_version=?, flow_status=? WHERE id=?",
                text, version, S_CONCLUSION, applyId);
        if (batchId != null) {
            jdbc.update("UPDATE pe_reexam_batch SET exam_status='3', remark=?, report_version=?, sign_doctor=?,"
                    + " sign_time=NOW() WHERE id=?", text, version, doctor, batchId);
        }
        Map<String, Object> out = detail(applyId);
        out.put("reportNo", ReexamSupport.reportNo(str(ap.get("visit_no")), round));
        out.put("reportVersion", version);
        return out;
    }

    /** 交付：报告/通知已给到受检者，闭环。 */
    public Map<String, Object> deliver(long applyId, Map<String, Object> body) {
        Map<String, Object> ap = require(applyId);
        int st = intOf(ap.get("flow_status"), 0);
        if (st != S_CONCLUSION) throw new FlowException(BizCode.BIZ_ERROR, "只有「已出补充结论」的申请单可以交付");
        jdbc.update("UPDATE pe_reexam_apply SET flow_status=?, operator=? WHERE id=?",
                S_DELIVERED, def(str(body.get("operator")), str(ap.get("operator"))), applyId);
        return detail(applyId);
    }

    /** 作废：需理由，已交付的不能作废。 */
    public Map<String, Object> cancel(long applyId, Map<String, Object> body) {
        Map<String, Object> ap = require(applyId);
        int st = intOf(ap.get("flow_status"), 0);
        if (!OPEN.contains(st)) {
            throw new FlowException(BizCode.BIZ_ERROR, "「" + flowStatusName(st) + "」状态不可作废");
        }
        String reason = str(body.get("reason"));
        if (reason.isEmpty()) throw new FlowException(BizCode.PARAM_ERROR, "作废必须填写理由");
        jdbc.update("UPDATE pe_reexam_apply SET flow_status=?, is_deleted=1, remark=? WHERE id=?",
                S_CANCELLED, "作废：" + reason, applyId);
        return detail(applyId);
    }

    /**
     * 页面回显用：该体检号最新一张在办复检单（含明细）。没有则 found=false。
     *
     * <p>复检管理页重新打开时要能看到「已生成」的单号、项目、理由与复检窗口，
     * 不能每次进来都是空白再重复开单。</p>
     */
    public Map<String, Object> currentByVisit(String visitNo) {
        if (visitNo == null || visitNo.isBlank()) throw new FlowException(BizCode.PARAM_ERROR, "缺少体检号");
        List<Long> ids = jdbc.queryForList("SELECT id FROM pe_reexam_apply WHERE visit_no=?"
                        + " AND IFNULL(is_deleted,0)=0 AND IFNULL(recheck_mode,'L2')='L2'"
                        + " AND flow_status IN (10,20,30,40,50,60,70,80) ORDER BY id DESC LIMIT 1",
                Long.class, visitNo);
        if (ids.isEmpty()) {
            Map<String, Object> empty = new LinkedHashMap<>();
            empty.put("visitNo", visitNo);
            empty.put("found", false);
            return empty;
        }
        Map<String, Object> out = detail(ids.get(0));
        out.put("found", true);
        return out;
    }

    // =====================================================================
    // 4. 现场登记放行 / 台账 / 通知单 / 统计
    // =====================================================================

    /** 现场登记调取：按体检号或身份证查待办复检单。 */
    public Map<String, Object> pending(String visitNo, String idCardNo) {
        Map<String, Object> out = new LinkedHashMap<>();
        String no = visitNo;
        if (no.isEmpty() && !idCardNo.isEmpty()) {
            List<String> ns = jdbc.queryForList(
                    "SELECT pe_no FROM pe_person WHERE id_card_no=? AND IFNULL(pe_no,'')<>'' ORDER BY person_id DESC LIMIT 1",
                    String.class, idCardNo);
            if (!ns.isEmpty()) no = ns.get(0);
        }
        List<Map<String, Object>> applies = new ArrayList<>();
        if (!no.isEmpty()) {
            applies = jdbc.queryForList("SELECT id, apply_no, visit_no, person_name, recheck_type, recheck_mode, abnormal_level,"
                            + " flow_status, notice_status, DATE_FORMAT(appoint_date,'%Y-%m-%d') AS appoint_date, time_slot,"
                            + " DATE_FORMAT(due_date,'%Y-%m-%d') AS due_date, DATE_FORMAT(window_start,'%Y-%m-%d') AS window_start,"
                            + " DATE_FORMAT(window_end,'%Y-%m-%d') AS window_end"
                            + " FROM pe_reexam_apply WHERE visit_no=? AND IFNULL(is_deleted,0)=0"
                            + " AND IFNULL(recheck_mode,'L2')='L2'"
                            + " AND flow_status IN (30,40,50,60,70) ORDER BY id DESC", no);
            for (Map<String, Object> a : applies) {
                a.put("flowStatusName", flowStatusName(intOf(a.get("flow_status"), 0)));
                a.put("recheckModeName", modeName(str(a.get("recheck_mode"))));
                a.put("items", jdbc.queryForList("SELECT item_code, item_name, dept_name, indication_text,"
                        + " window_min_days, window_max_days, fasting_flag, exec_status, collect_condition"
                        + " FROM pe_reexam_apply_item WHERE apply_id=? ORDER BY id", a.get("id")));
            }
        }
        out.put("visitNo", no);
        out.put("applies", applies);
        return out;
    }

    /** 项目放行校验：没有在办申请单或不在授权清单内，一律拒绝。 */
    public Map<String, Object> gate(String visitNo, String itemCode) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("visitNo", visitNo);
        out.put("itemCode", itemCode);
        if (visitNo.isEmpty() || itemCode.isEmpty()) {
            throw new FlowException(BizCode.PARAM_ERROR, "缺少体检号或项目编码");
        }
        List<Map<String, Object>> rs = jdbc.queryForList(
                "SELECT a.id, a.apply_no, a.flow_status, a.recheck_mode, i.fasting_flag, i.exec_status"
                        + " FROM pe_reexam_apply a JOIN pe_reexam_apply_item i ON i.apply_id=a.id"
                        + " WHERE a.visit_no=? AND i.item_code=? AND IFNULL(a.is_deleted,0)=0"
                        + " AND IFNULL(a.recheck_mode,'L2')='L2'"
                        + " AND a.flow_status IN (50,60,70)", visitNo, itemCode);
        boolean allow = !rs.isEmpty();
        out.put("allow", allow);
        if (allow) {
            out.put("applyId", rs.get(0).get("id"));
            out.put("applyNo", rs.get(0).get("apply_no"));
            out.put("fasting", intOf(rs.get(0).get("fasting_flag"), 0) == 1);
        } else {
            Integer any = jdbc.queryForObject("SELECT COUNT(*) FROM pe_reexam_apply WHERE visit_no=?"
                    + " AND IFNULL(is_deleted,0)=0 AND IFNULL(recheck_mode,'L2')='L2'"
                    + " AND flow_status IN (10,20,30,40,60,70,80)", Integer.class, visitNo);
            out.put("reason", any != null && any > 0
                    ? "该体检号有复检单但尚未到检或该项目不在授权范围，请先办理复检到检"
                    : "该体检号没有在办复检单，不能按复检方式执行，请走加项流程");
        }
        return out;
    }

    /** 复检通知单打印数据（合规要素齐全，可直接给打印模板）。 */
    public Map<String, Object> noticeSlip(long applyId) {
        Map<String, Object> ap = require(applyId);
        String visitNo = str(ap.get("visit_no"));
        Map<String, Object> person = person(visitNo);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("title", "复检通知单");
        out.put("applyNo", ap.get("apply_no"));
        out.put("visitNo", visitNo);
        out.put("person", person);
        out.put("recheckType", recheckTypeName(str(ap.get("recheck_type"))));
        out.put("recheckMode", str(ap.get("recheck_mode")));
        out.put("recheckModeName", modeName(str(ap.get("recheck_mode"))));
        out.put("abnormalLevel", str(ap.get("abnormal_level")));
        out.put("reason", str(ap.get("recheck_reason")));
        out.put("windowStart", str(ap.get("window_start")));
        out.put("windowEnd", str(ap.get("window_end")));
        out.put("dueDate", str(ap.get("due_date")));
        out.put("appointDate", str(ap.get("appoint_date")));
        out.put("timeSlot", str(ap.get("time_slot")));
        out.put("applyDoctor", str(ap.get("apply_doctor")));
        out.put("signDoctor", str(ap.get("sign_doctor")));
        out.put("printTime", LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")));
        List<Map<String, Object>> items = jdbc.queryForList(
                "SELECT item_code, item_name, dept_name, indication_text, window_min_days, window_max_days,"
                        + " fasting_flag, charge_flag, price, specimen_type, container, barcode_no,"
                        + " collect_time, collect_condition, rerun_reason"
                        + " FROM pe_reexam_apply_item WHERE apply_id=? ORDER BY id", applyId);
        out.put("items", items);
        boolean labInner = MODE_L1.equals(str(ap.get("recheck_mode"))) || MODE_L3.equals(str(ap.get("recheck_mode")));
        boolean fasting = items.stream().anyMatch(i -> intOf(i.get("fasting_flag"), 0) == 1);
        List<String> notes = new ArrayList<>();
        if (labInner) {
            notes.add("本次为" + modeName(str(ap.get("recheck_mode"))) + "，沿用原标本，无需重新采血");
            notes.add("标本条码：" + str(items.isEmpty() ? "" : items.get(0).get("barcode_no")));
            notes.add("同一标本重复检测不另行收费");
        } else {
            if (fasting) notes.add("本次含空腹项目，请于检查前 8~12 小时禁食，可少量饮水");
            notes.add("请携带本人身份证原件，现场将进行身份核验");
            notes.add("请在 " + str(ap.get("window_end")) + " 前完成复检，逾期结果判读会受影响");
            notes.add("如无法按期前来，请提前电话改约；无故逾期将记录为失访并纳入随访管理");
            notes.add("本通知单仅限本人使用，复检项目以本单列明项目为准，不得替换或增减");
        }
        out.put("notes", notes);
        return out;
    }

    /** 台账分页查询。 */
    public Map<String, Object> list(Map<String, Object> q) {
        int page = Math.max(1, intOf(q.get("page"), 1));
        int size = Math.min(200, Math.max(1, intOf(q.get("size"), 20)));
        com.hms.admin.v2.DataScopeService.Scope scope = dataScope.current();
        if (scope.denied()) {
            Map<String, Object> empty = new LinkedHashMap<>();
            empty.put("list", new ArrayList<>());
            empty.put("total", 0);
            empty.put("page", page);
            empty.put("size", size);
            empty.put("dataScope", scope.toMap());
            return empty;
        }
        StringBuilder where = new StringBuilder(" WHERE a.is_deleted=0");
        List<Object> args = new ArrayList<>();
        if (!scope.allCampus()) {
            StringBuilder in = new StringBuilder();
            for (Long cid : scope.campusIds) {
                if (in.length() > 0) in.append(',');
                in.append('?');
                args.add(cid);
            }
            where.append(" AND a.campus_id IN (").append(in).append(')');
        }
        String visitNo = str(q.get("visitNo"));
        if (!visitNo.isEmpty()) { where.append(" AND a.visit_no LIKE ?"); args.add("%" + visitNo + "%"); }
        String name = str(q.get("name"));
        if (!name.isEmpty()) { where.append(" AND a.person_name LIKE ?"); args.add("%" + name + "%"); }
        String doctor = str(q.get("doctor"));
        if (!doctor.isEmpty()) { where.append(" AND a.apply_doctor=?"); args.add(doctor); }
        String level = str(q.get("abnormalLevel"));
        if (!level.isEmpty()) { where.append(" AND a.abnormal_level=?"); args.add(level); }
        String type = str(q.get("recheckType"));
        if (!type.isEmpty()) { where.append(" AND a.recheck_type=?"); args.add(type); }
        String mode = str(q.get("recheckMode"));
        if (!mode.isEmpty()) { where.append(" AND a.recheck_mode=?"); args.add(mode); }
        String flow = str(q.get("flowStatus"));
        if (!flow.isEmpty()) { where.append(" AND a.flow_status=?"); args.add(intOf(flow, 0)); }
        String from = str(q.get("dateFrom"));
        if (!from.isEmpty()) { where.append(" AND a.apply_time >= ?"); args.add(from + " 00:00:00"); }
        String to = str(q.get("dateTo"));
        if (!to.isEmpty()) { where.append(" AND a.apply_time <= ?"); args.add(to + " 23:59:59"); }
        if (intOf(q.get("overdue"), 0) == 1) {
            where.append(" AND a.flow_status IN (10,20,30,40) AND a.due_date < CURDATE()");
        }
        Integer total = jdbc.queryForObject("SELECT COUNT(*) FROM pe_reexam_apply a" + where, Integer.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(size);
        pageArgs.add((page - 1) * size);
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT a.id, a.apply_no, a.visit_no, a.person_name, a.sex_flag, a.age, a.recheck_type,"
                        + " a.recheck_mode, a.apply_source, a.abnormal_level,"
                        + " a.flow_status, a.notice_status, a.sign_status, a.apply_doctor, a.sign_doctor,"
                        + " DATE_FORMAT(a.apply_time,'%Y-%m-%d %H:%i') AS apply_time,"
                        + " DATE_FORMAT(a.appoint_date,'%Y-%m-%d') AS appoint_date, a.time_slot,"
                        + " DATE_FORMAT(a.window_start,'%Y-%m-%d') AS window_start,"
                        + " DATE_FORMAT(a.window_end,'%Y-%m-%d') AS window_end,"
                        + " DATE_FORMAT(a.due_date,'%Y-%m-%d') AS due_date, a.report_version, a.charge_amount,"
                        + " (SELECT COUNT(*) FROM pe_reexam_apply_item i WHERE i.apply_id=a.id) AS item_count,"
                        + " (SELECT COUNT(*) FROM pe_reexam_apply_item i WHERE i.apply_id=a.id AND i.exec_status=1) AS done_count,"
                        + " (SELECT COUNT(*) FROM pe_reexam_apply_item i WHERE i.apply_id=a.id AND i.critical_flag=1) AS critical_count"
                        + " FROM pe_reexam_apply a" + where + " ORDER BY a.id DESC LIMIT ? OFFSET ?", pageArgs.toArray());
        for (Map<String, Object> r : rows) {
            int st = intOf(r.get("flow_status"), 0);
            r.put("flowStatusName", flowStatusName(st));
            r.put("recheckTypeName", recheckTypeName(str(r.get("recheck_type"))));
            r.put("recheckModeName", modeName(str(r.get("recheck_mode"))));
            r.put("overdue", (st == S_WAIT_SIGN || st == S_WAIT_NOTICE || st == S_NOTIFIED || st == S_APPOINTED)
                    && str(r.get("due_date")).compareTo(LocalDate.now().format(DAY)) < 0);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", total == null ? 0 : total);
        out.put("page", page);
        out.put("size", size);
        out.put("rows", rows);
        out.put("dataScope", scope.toMap());
        return out;
    }

    /** 质控统计：复检及时率 / 完成率 / 失访率 / A、B类告知及时率。 */
    public Map<String, Object> stats(String from, String to) {
        String start = from == null || from.isBlank() ? LocalDate.now().minusMonths(1).format(DAY) : from;
        String end = to == null || to.isBlank() ? LocalDate.now().format(DAY) : to;
        Map<String, Object> overall = jdbc.queryForMap(
                "SELECT COUNT(*) AS total,"
                        + " SUM(CASE WHEN flow_status IN (50,60,70,80,90) THEN 1 ELSE 0 END) AS arrived,"
                        + " SUM(CASE WHEN arrive_time IS NOT NULL AND due_date IS NOT NULL"
                        + "      AND DATE(arrive_time) <= due_date THEN 1 ELSE 0 END) AS on_time,"
                        + " SUM(CASE WHEN flow_status IN (70,80,90) THEN 1 ELSE 0 END) AS completed,"
                        + " SUM(CASE WHEN flow_status=95 THEN 1 ELSE 0 END) AS lost,"
                        + " SUM(CASE WHEN flow_status=99 THEN 1 ELSE 0 END) AS cancelled,"
                        + " SUM(CASE WHEN flow_status IN (10,20,30,40) AND due_date < CURDATE() THEN 1 ELSE 0 END) AS overdue,"
                        + " SUM(CASE WHEN sign_status=1 THEN 1 ELSE 0 END) AS signed,"
                        + " SUM(CASE WHEN charge_flag=1 THEN charge_amount ELSE 0 END) AS charge_amount"
                        + " FROM pe_reexam_apply WHERE is_deleted=0 AND DATE(apply_time) BETWEEN ? AND ?"
                        + " AND IFNULL(recheck_mode,'L2')='L2'", start, end);
        long total = lng(overall.get("total"));
        long arrived = lng(overall.get("arrived"));
        long completed = lng(overall.get("completed"));
        long lost = lng(overall.get("lost"));
        long cancelled = lng(overall.get("cancelled"));
        long valid = Math.max(1, total - cancelled);
        Map<String, Object> metric = new LinkedHashMap<>();
        metric.put("total", total);
        metric.put("arrived", arrived);
        metric.put("completed", completed);
        metric.put("overdue", lng(overall.get("overdue")));
        metric.put("lost", lost);
        metric.put("signed", lng(overall.get("signed")));
        metric.put("chargeAmount", overall.get("charge_amount"));
        metric.put("timelyRate", rate(lng(overall.get("on_time")), arrived));
        metric.put("completeRate", rate(completed, valid));
        metric.put("lostRate", rate(lost, valid));
        metric.put("signRate", rate(lng(overall.get("signed")), total));

        List<Map<String, Object>> byLevel = jdbc.queryForList(
                "SELECT IFNULL(abnormal_level,'未分级') AS level, COUNT(*) AS total,"
                        + " SUM(CASE WHEN EXISTS (SELECT 1 FROM pe_reexam_notice n WHERE n.apply_id=a.id"
                        + "      AND n.send_result=1 AND TIMESTAMPDIFF(MINUTE, a.apply_time, n.send_time)"
                        + "      <= CASE WHEN a.abnormal_level='A' THEN 30 ELSE 1440 END) THEN 1 ELSE 0 END) AS timely,"
                        + " SUM(CASE WHEN flow_status IN (70,80,90) THEN 1 ELSE 0 END) AS completed"
                        + " FROM pe_reexam_apply a WHERE a.is_deleted=0 AND DATE(a.apply_time) BETWEEN ? AND ?"
                        + " AND IFNULL(a.recheck_mode,'L2')='L2'"
                        + " GROUP BY IFNULL(abnormal_level,'未分级') ORDER BY level", start, end);
        for (Map<String, Object> r : byLevel) {
            r.put("timelyRate", rate(lng(r.get("timely")), lng(r.get("total"))));
            r.put("completeRate", rate(lng(r.get("completed")), lng(r.get("total"))));
        }
        List<Map<String, Object>> byType = jdbc.queryForList(
                "SELECT recheck_type, COUNT(*) AS total, SUM(CASE WHEN flow_status IN (70,80,90) THEN 1 ELSE 0 END) AS completed"
                        + " FROM pe_reexam_apply WHERE is_deleted=0 AND DATE(apply_time) BETWEEN ? AND ?"
                        + " AND IFNULL(recheck_mode,'L2')='L2' GROUP BY recheck_type", start, end);
        for (Map<String, Object> r : byType) {
            r.put("typeName", recheckTypeName(str(r.get("recheck_type"))));
            r.put("completeRate", rate(lng(r.get("completed")), lng(r.get("total"))));
        }
        List<Map<String, Object>> byMode = jdbc.queryForList(
                "SELECT IFNULL(recheck_mode,'L2') AS mode, COUNT(*) AS total,"
                        + " SUM(CASE WHEN flow_status IN (70,80,90) THEN 1 ELSE 0 END) AS completed,"
                        + " SUM(CASE WHEN charge_amount>0 THEN 1 ELSE 0 END) AS charged"
                        + " FROM pe_reexam_apply WHERE is_deleted=0 AND DATE(apply_time) BETWEEN ? AND ?"
                        + " GROUP BY IFNULL(recheck_mode,'L2') ORDER BY mode", start, end);
        for (Map<String, Object> r : byMode) {
            r.put("modeName", modeName(str(r.get("mode"))));
            r.put("completeRate", rate(lng(r.get("completed")), lng(r.get("total"))));
        }
        Map<String, Object> lab = jdbc.queryForMap(
                "SELECT COUNT(DISTINCT a.id) AS total,"
                        + " COUNT(DISTINCT CASE WHEN a.flow_status IN (70,80,90) THEN a.id END) AS completed,"
                        + " SUM(CASE WHEN i.critical_flag=1 THEN 1 ELSE 0 END) AS critical_items,"
                        + " SUM(CASE WHEN i.charge_flag=1 THEN 1 ELSE 0 END) AS charged_items"
                        + " FROM pe_reexam_apply a LEFT JOIN pe_reexam_apply_item i ON i.apply_id=a.id"
                        + " WHERE a.is_deleted=0 AND DATE(a.apply_time) BETWEEN ? AND ?"
                        + " AND IFNULL(a.recheck_mode,'L2') IN ('L1','L3')", start, end);
        Map<String, Object> labMetric = new LinkedHashMap<>();
        labMetric.put("applyCount", lng(lab.get("total")));
        labMetric.put("completed", lng(lab.get("completed")));
        labMetric.put("criticalItems", lng(lab.get("critical_items")));
        labMetric.put("chargedItems", lng(lab.get("charged_items")));
        labMetric.put("note", "原标本复测(L1)不计入复检率与失访率，单独统计；L1 收费项应为 0");
        labMetric.put("byMode", byMode.stream()
                .filter(m -> MODE_L1.equals(str(m.get("mode"))) || MODE_L3.equals(str(m.get("mode"))))
                .collect(java.util.stream.Collectors.toList()));
        List<Map<String, Object>> byDept = jdbc.queryForList(
                "SELECT IFNULL(i.dept_name,'未指定') AS dept_name, COUNT(*) AS total,"
                        + " SUM(CASE WHEN i.exec_status=1 THEN 1 ELSE 0 END) AS done"
                        + " FROM pe_reexam_apply_item i JOIN pe_reexam_apply a ON a.id=i.apply_id"
                        + " WHERE a.is_deleted=0 AND DATE(a.apply_time) BETWEEN ? AND ?"
                        + " GROUP BY IFNULL(i.dept_name,'未指定') ORDER BY total DESC", start, end);
        for (Map<String, Object> r : byDept) {
            r.put("doneRate", rate(lng(r.get("done")), lng(r.get("total"))));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("dateFrom", start);
        out.put("dateTo", end);
        out.put("overall", metric);
        out.put("byLevel", byLevel);
        out.put("byType", byType);
        out.put("byMode", byMode);
        out.put("lab", labMetric);
        out.put("byDept", byDept);
        out.put("noticeDeadline", "A类30分钟内告知、B类24小时内告知（可按机构制度在 SQL 中调整）");
        return out;
    }

    /** 逾期扫描：把过了承诺日仍未到检的置为逾期失访，返回处理条数。 */
    public Map<String, Object> overdueScan() {
        int n = jdbc.update("UPDATE pe_reexam_apply SET flow_status=? WHERE IFNULL(is_deleted,0)=0"
                + " AND flow_status IN (10,20,30,40) AND due_date IS NOT NULL AND due_date < CURDATE()", S_LOST);
        LOGGER.info("[REEXAM-FLOW] 逾期扫描：{} 条置为逾期失访", n);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("updated", n);
        out.put("status", flowStatusName(S_LOST));
        return out;
    }

    // =====================================================================
    // 5. 窗口期字典
    // =====================================================================

    public List<Map<String, Object>> windows(String keyword) {
        if (keyword == null || keyword.isBlank()) {
            return jdbc.queryForList("SELECT * FROM pe_reexam_window ORDER BY item_code");
        }
        return jdbc.queryForList("SELECT * FROM pe_reexam_window WHERE item_code LIKE ? OR item_name LIKE ?"
                + " ORDER BY item_code", "%" + keyword + "%", "%" + keyword + "%");
    }

    public Map<String, Object> saveWindow(Map<String, Object> body) {
        String code = str(body.get("itemCode"));
        if (code.isEmpty()) throw new FlowException(BizCode.PARAM_ERROR, "缺少项目编码");
        int min = intOf(body.get("minDays"), 1);
        int max = intOf(body.get("maxDays"), 7);
        if (min < 0 || max < min) throw new FlowException(BizCode.PARAM_ERROR, "窗口天数不合法：须满足 0 ≤ 最早 ≤ 最晚");
        Integer exists = jdbc.queryForObject("SELECT COUNT(*) FROM pe_reexam_window WHERE item_code=?", Integer.class, code);
        if (exists != null && exists > 0) {
            jdbc.update("UPDATE pe_reexam_window SET item_name=?, dept_name=?, min_days=?, max_days=?,"
                            + " fasting_flag=?, note=?, enabled=? WHERE item_code=?",
                    str(body.get("itemName")), str(body.get("deptName")), min, max,
                    intOf(body.get("fastingFlag"), 0), str(body.get("note")), intOf(body.get("enabled"), 1), code);
        } else {
            jdbc.update("INSERT INTO pe_reexam_window (item_code, item_name, dept_name, min_days, max_days,"
                            + " fasting_flag, note, enabled) VALUES (?,?,?,?,?,?,?,?)",
                    code, str(body.get("itemName")), str(body.get("deptName")), min, max,
                    intOf(body.get("fastingFlag"), 0), str(body.get("note")), intOf(body.get("enabled"), 1));
        }
        return jdbc.queryForMap("SELECT * FROM pe_reexam_window WHERE item_code=?", code);
    }

    // =====================================================================
    // 内部方法
    // =====================================================================

    public Map<String, Object> detail(long applyId) {
        Map<String, Object> ap = require(applyId);
        int st = intOf(ap.get("flow_status"), 0);
        ap.put("flowStatusName", flowStatusName(st));
        ap.put("recheckTypeName", recheckTypeName(str(ap.get("recheck_type"))));
        ap.put("recheckModeName", modeName(str(ap.get("recheck_mode"))));
        ap.put("items", jdbc.queryForList("SELECT id, dept_name, item_code, item_name, unit, ref_range,"
                + " specimen_type, container, barcode_no, collect_time, stability_hours, collect_condition, rerun_reason,"
                + " indication_result_id, indication_value, indication_hint, indication_source, indication_text,"
                + " window_min_days, window_max_days, fasting_flag, charge_flag, price, exec_status,"
                + " result_value, result_hint, change_flag, result_numeric, prev_numeric, delta_pct,"
                + " critical_flag, critical_level FROM pe_reexam_apply_item WHERE apply_id=? ORDER BY id", applyId));
        ap.put("notices", jdbc.queryForList("SELECT id, notice_type, notice_target, receiver_name, receiver_phone,"
                + " content, DATE_FORMAT(send_time,'%Y-%m-%d %H:%i') AS send_time, send_result, confirm_status,"
                + " operator FROM pe_reexam_notice WHERE apply_id=? ORDER BY id", applyId));
        ap.put("timely", isNoticeTimely(applyId));
        return ap;
    }

    private Map<String, Object> require(long applyId) {
        List<Map<String, Object>> rs = jdbc.queryForList("SELECT a.*, DATE_FORMAT(a.window_start,'%Y-%m-%d') AS window_start_s,"
                + " DATE_FORMAT(a.window_end,'%Y-%m-%d') AS window_end_s, DATE_FORMAT(a.due_date,'%Y-%m-%d') AS due_date_s,"
                + " DATE_FORMAT(a.appoint_date,'%Y-%m-%d') AS appoint_date_s FROM pe_reexam_apply a WHERE a.id=?", applyId);
        if (rs.isEmpty()) throw new FlowException(BizCode.PARAM_NOT_FOUND, "复检申请单不存在：" + applyId);
        Map<String, Object> ap = new LinkedHashMap<>(rs.get(0));
        ap.put("window_start", ap.get("window_start_s"));
        ap.put("window_end", ap.get("window_end_s"));
        ap.put("due_date", ap.get("due_date_s"));
        ap.put("appoint_date", ap.get("appoint_date_s"));
        return ap;
    }

    private Map<String, Object> person(String visitNo) {
        List<Map<String, Object>> ps = jdbc.queryForList("SELECT person_id, pe_no, name, sex_flag, age, phone,"
                + " id_card_no, hospital_area_flag, work_unit, DATE_FORMAT(register_date,'%Y-%m-%d') AS register_date"
                + " FROM pe_person WHERE pe_no=? ORDER BY person_id DESC LIMIT 1", visitNo);
        if (ps.isEmpty()) return null;
        Map<String, Object> p = new LinkedHashMap<>(ps.get(0));
        p.put("sexName", "2".equals(str(p.get("sex_flag"))) ? "女" : "男");
        return p;
    }

    private Boolean isNoticeTimely(long applyId) {
        try {
            Map<String, Object> row = jdbc.queryForMap("SELECT a.abnormal_level, a.apply_time,"
                    + " (SELECT MIN(n.send_time) FROM pe_reexam_notice n WHERE n.apply_id=a.id AND n.send_result=1) AS first_send"
                    + " FROM pe_reexam_apply a WHERE a.id=?", applyId);
            LocalDateTime applyTime = toTime(row.get("apply_time"));
            LocalDateTime firstSend = toTime(row.get("first_send"));
            if (applyTime == null || firstSend == null) return false;
            long minutes = java.time.Duration.between(applyTime, firstSend).toMinutes();
            return minutes <= ("A".equals(str(row.get("abnormal_level"))) ? 30 : 1440);
        } catch (Exception e) {
            return null;
        }
    }

    private static LocalDateTime toTime(Object o) {
        if (o == null) return null;
        if (o instanceof java.sql.Timestamp ts) return ts.toLocalDateTime();
        if (o instanceof LocalDateTime ldt) return ldt;
        if (o instanceof java.util.Date d) return new java.sql.Timestamp(d.getTime()).toLocalDateTime();
        try {
            return LocalDateTime.parse(str(o), DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
        } catch (Exception e) {
            /* 继续尝试其他格式 */
        }
        for (String p : new String[]{"yyyy-MM-dd HH:mm", "yyyy-MM-dd'T'HH:mm", "yyyy/MM/dd HH:mm:ss"}) {
            try {
                return LocalDateTime.parse(str(o).replace('/', '-'), DateTimeFormatter.ofPattern(p));
            } catch (Exception ignore) {
                /* 试下一个 */
            }
        }
        return null;
    }

    private String defaultNoticeContent(long applyId, Map<String, Object> ap) {
        List<String> names = jdbc.queryForList("SELECT item_name FROM pe_reexam_apply_item WHERE apply_id=?",
                String.class, applyId);
        return "尊敬的 " + str(ap.get("person_name")) + "：您本次体检中 " + String.join("、", names)
                + " 结果异常，建议于 " + str(ap.get("window_start")) + " 至 " + str(ap.get("window_end"))
                + " 期间回院复检，来院请携带身份证。";
    }

    private String nextApplyNo() {
        String prefix = "FCR" + LocalDate.now().format(BASIC_DAY);
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM pe_reexam_apply WHERE apply_no LIKE ?",
                Integer.class, prefix + "%");
        return prefix + String.format("%03d", (n == null ? 0 : n) + 1);
    }

    public static String recheckTypeName(String t) {
        return switch (t == null ? "" : t) {
            case "1" -> "当场复测";
            case "3" -> "远期随访";
            default -> "近期复查";
        };
    }

    public static String modeName(String m) {
        return switch (m == null ? "" : m) {
            case MODE_L1 -> "原标本复测";
            case MODE_L3 -> "同标本加项";
            default -> "重新采样复查";
        };
    }

    private static boolean isMorning(String slot) {
        if (slot == null || slot.isBlank()) return false;
        String s = slot.trim();
        if (s.contains("下午") || s.contains("晚")) return false;
        if (s.contains("上午") || s.contains("早")) return true;
        try {
            int h = Integer.parseInt(s.split("[:：]")[0].replaceAll("\\D", ""));
            return h < 12;
        } catch (Exception e) {
            return false;
        }
    }

    private static String normalizeId(String id) {
        return id == null ? "" : id.trim().toUpperCase(Locale.ROOT).replace(" ", "");
    }

    private static String maskPhone(String phone) {
        if (phone == null || phone.length() < 7) return phone;
        return phone.substring(0, 3) + "****" + phone.substring(phone.length() - 4);
    }

    private static double rate(long num, long den) {
        if (den <= 0) return 0d;
        return Math.round(num * 10000d / den) / 100d;
    }

    private static long lng(Object o) {
        if (o instanceof Number n) return n.longValue();
        try {
            return Long.parseLong(str(o));
        } catch (Exception e) {
            return 0L;
        }
    }

    private static LocalDate parseDay(String s) {
        if (s == null || s.isBlank()) return null;
        try {
            return LocalDate.parse(s.trim().substring(0, Math.min(10, s.trim().length())));
        } catch (Exception e) {
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> items(Object o) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (o instanceof List<?> l) {
            for (Object x : l) {
                if (x instanceof Map<?, ?> m) out.add((Map<String, Object>) m);
            }
        }
        return out;
    }

    private static Long longOf(Object o) {
        if (o instanceof Number n) return n.longValue();
        String s = str(o);
        if (s.isEmpty()) return null;
        try {
            return Long.parseLong(s);
        } catch (Exception e) {
            return null;
        }
    }

    private static int intOf(Object o, int d) {
        Long v = longOf(o);
        return v == null ? d : v.intValue();
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }

    private static String def(String v, String d) {
        return v == null || v.isEmpty() ? d : v;
    }
}

