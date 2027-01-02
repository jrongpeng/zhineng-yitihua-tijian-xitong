package com.hms.admin.v2;

import com.hms.common.util.SnowflakeIdWorker;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * V2 业务数据落库：结算单、折扣审批单、操作日志。
 *
 * <p>背景：V2Controller 原先这三类业务只写 {@link V2DataStore} 内存集合，重启即丢
 * （实测 exam_settlement 有行、接口却返回空）。本类把它们落到正式表
 * （exam_settlement / sys_discount_apply / sys_oper_log），列表接口以库为准，
 * 重启后数据与审批状态都在，且可用 SQL 直接核对。</p>
 *
 * @author hms
 */
@Component
public class V2PersistService {

    private static final Logger LOG = LoggerFactory.getLogger(V2PersistService.class);
    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    /** 默认机构：与 V2Controller.DEFAULT_INST 保持一致。 */
    public static final long INST = 1000000000000000001L;

    private final JdbcTemplate jdbc;
    private final SnowflakeIdWorker idWorker = new SnowflakeIdWorker();

    public V2PersistService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // ==================== 结算单 ====================

    /** 生成结算单落库（按 settlement_no 幂等，重复提交只刷新金额与状态）。 */
    public void insertSettlement(Map<String, Object> bill, String userName, String ip,
                                 String pageCode, String buttonCode) {
        String no = str(bill.get("settlementNo"), "");
        if (no.isEmpty()) {
            return;
        }
        try {
            jdbc.update("INSERT INTO exam_settlement(institution_id,id,settlement_no,visit_no,exam_type,"
                            + "original_amount,discount_mode,overall_discount,discount_amount,payable_amount,"
                            + "paid_amount,change_amount,pay_method,status,oper_user_name,oper_ip,page_code,button_code,created_at) "
                            + "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?) "
                            + "ON DUPLICATE KEY UPDATE status=VALUES(status),payable_amount=VALUES(payable_amount),"
                            + "paid_amount=VALUES(paid_amount),change_amount=VALUES(change_amount),"
                            + "discount_amount=VALUES(discount_amount),updated_at=NOW()",
                    INST, idWorker.nextId(), no, str(bill.get("visitNo"), ""), str(bill.get("examType"), "HEALTH"),
                    dec(bill.get("originalAmount")), intv(bill.get("discountMode"), 1),
                    dec(bill.get("effectiveDiscount")), dec(bill.get("discountAmount")),
                    dec(bill.get("payableAmount")), dec(bill.get("paidAmount")), dec(bill.get("changeAmount")),
                    str(bill.get("payMethod"), "cash"), intv(bill.get("status"), 1),
                    userName, ip, pageCode, buttonCode, str(bill.get("createdAt"), now()));
        } catch (Exception e) {
            LOG.error("[V2-PERSIST] 结算单落库失败 {}：{}", no, e.getMessage(), e);
            throw new IllegalStateException("结算单落库失败：" + e.getMessage(), e);
        }
    }

    /** 作废结算单：状态置 2 并留作废原因与时间。 */
    public int voidSettlement(String no, String reason) {
        if (no == null || no.isBlank()) {
            return 0;
        }
        return jdbc.update("UPDATE exam_settlement SET status=2, void_reason=?, void_time=NOW(), updated_at=NOW() "
                + "WHERE settlement_no=? AND is_deleted=0", reason, no);
    }

    /** 结算单列表（库为准，按创建时间倒序）。 */
    public List<Map<String, Object>> listSettlements(String visitNo, int limit) {
        StringBuilder sql = new StringBuilder("SELECT settlement_no,visit_no,exam_type,original_amount,"
                + "discount_amount,payable_amount,paid_amount,change_amount,pay_method,status,discount_mode,"
                + "effective_discount,void_reason,void_time,oper_user_name,created_at "
                + "FROM exam_settlement WHERE is_deleted=0");
        List<Object> args = new ArrayList<>();
        if (visitNo != null && !visitNo.isBlank()) {
            sql.append(" AND visit_no=?");
            args.add(visitNo);
        }
        sql.append(" ORDER BY created_at DESC, id DESC LIMIT ?");
        args.add(Math.max(1, limit));
        return jdbc.query(sql.toString(), args.toArray(), (rs, i) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("settlementNo", rs.getString("settlement_no"));
            m.put("visitNo", rs.getString("visit_no"));
            m.put("examType", rs.getString("exam_type"));
            m.put("originalAmount", rs.getBigDecimal("original_amount"));
            m.put("discountAmount", rs.getBigDecimal("discount_amount"));
            m.put("payableAmount", rs.getBigDecimal("payable_amount"));
            m.put("paidAmount", rs.getBigDecimal("paid_amount"));
            m.put("changeAmount", rs.getBigDecimal("change_amount"));
            m.put("payMethod", rs.getString("pay_method"));
            int status = rs.getInt("status");
            m.put("status", status);
            m.put("statusName", status == 2 ? "已作废" : status == 1 ? "已结算" : "待结算");
            m.put("discountMode", rs.getInt("discount_mode"));
            m.put("effectiveDiscount", rs.getBigDecimal("effective_discount"));
            m.put("voidReason", rs.getString("void_reason"));
            m.put("voidTime", fmt(rs.getTimestamp("void_time")));
            m.put("operUserName", rs.getString("oper_user_name"));
            m.put("createdAt", fmt(rs.getTimestamp("created_at")));
            return m;
        });
    }

    // ==================== 折扣审批单 ====================

    /** 提交折扣申请落库。 */
    public void insertDiscountApply(Map<String, Object> apply) {
        String id = str(apply.get("id"), "");
        if (id.isEmpty()) {
            return;
        }
        try {
            jdbc.update("INSERT INTO sys_discount_apply(id,institution_id,apply_user_id,apply_user_name,visit_no,"
                            + "original_amount,apply_discount,apply_amount,apply_reason,approve_status,created_by,created_at) "
                            + "VALUES(?,?,?,?,?,?,?,?,?,?,?,?) "
                            + "ON DUPLICATE KEY UPDATE apply_discount=VALUES(apply_discount),apply_amount=VALUES(apply_amount),"
                            + "apply_reason=VALUES(apply_reason),updated_at=NOW()",
                    Long.parseLong(id), INST, 0L, str(apply.get("applyUserName"), "前台操作员"),
                    str(apply.get("visitNo"), ""), dec(apply.get("originalAmount")),
                    dec(apply.get("applyDiscount")), dec(apply.get("applyAmount")),
                    str(apply.get("applyReason"), ""), intv(apply.get("approveStatus"), 0), 0L,
                    str(apply.get("createdAt"), now()));
        } catch (Exception e) {
            LOG.error("[V2-PERSIST] 折扣审批单落库失败 {}：{}", id, e.getMessage(), e);
            throw new IllegalStateException("折扣审批单落库失败：" + e.getMessage(), e);
        }
    }

    /** 审批折扣申请：状态 1 通过 / 2 拒绝，留审批人、意见与时间。 */
    public int approveDiscount(String id, int status, String approverName, String opinion) {
        return jdbc.update("UPDATE sys_discount_apply SET approve_status=?, approver_id=0, approver_name=?, "
                + "approve_opinion=?, approve_time=NOW(), updated_at=NOW() WHERE id=?", status, approverName, opinion,
                Long.parseLong(id));
    }

    /** 该体检号是否有已通过的折扣审批（结算超限校验用，重启后依然有效）。 */
    public boolean hasApprovedApply(String visitNo) {
        if (visitNo == null || visitNo.isBlank()) {
            return false;
        }
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM sys_discount_apply "
                + "WHERE visit_no=? AND approve_status=1 AND is_deleted=0", Integer.class, visitNo);
        return n != null && n > 0;
    }

    /** 折扣审批单列表（库为准）。 */
    public List<Map<String, Object>> listDiscountApplies(int limit) {
        return jdbc.query("SELECT id,visit_no,apply_user_name,original_amount,apply_discount,apply_amount,"
                        + "apply_reason,approve_status,approver_name,approve_opinion,approve_time,created_at "
                        + "FROM sys_discount_apply WHERE is_deleted=0 ORDER BY created_at DESC, id DESC LIMIT ?",
                new Object[]{Math.max(1, limit)}, (rs, i) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", String.valueOf(rs.getLong("id")));
                    m.put("visitNo", rs.getString("visit_no"));
                    m.put("applyUserName", rs.getString("apply_user_name"));
                    m.put("originalAmount", rs.getBigDecimal("original_amount"));
                    m.put("applyDiscount", rs.getBigDecimal("apply_discount"));
                    m.put("applyAmount", rs.getBigDecimal("apply_amount"));
                    m.put("applyReason", rs.getString("apply_reason"));
                    int st = rs.getInt("approve_status");
                    m.put("approveStatus", st);
                    m.put("approveStatusName", st == 1 ? "通过" : st == 2 ? "拒绝" : "待审批");
                    m.put("approverName", rs.getString("approver_name"));
                    m.put("approveOpinion", rs.getString("approve_opinion"));
                    m.put("approveTime", fmt(rs.getTimestamp("approve_time")));
                    m.put("createdAt", fmt(rs.getTimestamp("created_at")));
                    return m;
                });
    }

    // ==================== 操作日志 ====================

    /** 操作日志落库（失败不阻断业务，只告警）。 */
    public void insertOperLog(Map<String, Object> m) {
        try {
            String param = str(m.get("requestParam"), "");
            if (param.length() > 2000) {
                param = param.substring(0, 2000);
            }
            jdbc.update("INSERT INTO sys_oper_log(id,institution_id,user_id,user_name,job_no,module,page_code,"
                            + "button_code,action,request_uri,request_param,ip,user_agent,result_code,cost_ms,trace_id,created_at) "
                            + "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    idWorker.nextId(), INST, null, str(m.get("userName"), "系统管理员"),
                    str(m.get("jobNo"), "A001"), str(m.get("module"), "v2"), str(m.get("pageCode"), ""),
                    str(m.get("buttonCode"), ""), str(m.get("action"), ""), str(m.get("requestUri"), ""),
                    param, str(m.get("ip"), ""), str(m.get("userAgent"), "-"),
                    str(m.get("resultCode"), "0"), 0, str(m.get("traceId"), null),
                    str(m.get("createdAt"), now()));
        } catch (Exception e) {
            LOG.warn("[V2-PERSIST] 操作日志落库失败（不影响业务）：{}", e.getMessage());
        }
    }

    /** 操作日志检索（库为准，按界面/按钮/关键字过滤）。 */
    public List<Map<String, Object>> listOperLogs(String pageCode, String buttonCode, String keyword, int limit) {
        StringBuilder sql = new StringBuilder("SELECT id,user_name,job_no,module,page_code,button_code,action,"
                + "request_uri,ip,user_agent,result_code,trace_id,created_at FROM sys_oper_log WHERE 1=1");
        List<Object> args = new ArrayList<>();
        if (pageCode != null && !pageCode.isBlank()) {
            sql.append(" AND page_code=?");
            args.add(pageCode);
        }
        if (buttonCode != null && !buttonCode.isBlank()) {
            sql.append(" AND button_code=?");
            args.add(buttonCode);
        }
        if (keyword != null && !keyword.isBlank()) {
            sql.append(" AND (action LIKE ? OR request_uri LIKE ? OR user_name LIKE ?)");
            String like = "%" + keyword + "%";
            args.add(like);
            args.add(like);
            args.add(like);
        }
        sql.append(" ORDER BY created_at DESC, id DESC LIMIT ?");
        args.add(Math.max(1, limit));
        return jdbc.query(sql.toString(), args.toArray(), (rs, i) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", String.valueOf(rs.getLong("id")));
            m.put("userName", rs.getString("user_name"));
            m.put("jobNo", rs.getString("job_no"));
            m.put("module", rs.getString("module"));
            m.put("pageCode", rs.getString("page_code"));
            m.put("buttonCode", rs.getString("button_code"));
            m.put("action", rs.getString("action"));
            m.put("requestUri", rs.getString("request_uri"));
            m.put("ip", rs.getString("ip"));
            m.put("userAgent", rs.getString("user_agent"));
            m.put("resultCode", rs.getString("result_code"));
            m.put("traceId", rs.getString("trace_id"));
            m.put("createdAt", fmt(rs.getTimestamp("created_at")));
            return m;
        });
    }

    // ==================== 工具 ====================

    private static String fmt(Timestamp ts) {
        return ts == null ? null : ts.toLocalDateTime().format(FMT);
    }

    private static String now() {
        return java.time.LocalDateTime.now().format(FMT);
    }

    private static String str(Object o, String d) {
        return o == null ? d : String.valueOf(o);
    }

    private static BigDecimal dec(Object o) {
        if (o == null) {
            return BigDecimal.ZERO;
        }
        if (o instanceof BigDecimal bd) {
            return bd;
        }
        try {
            return new BigDecimal(String.valueOf(o));
        } catch (Exception e) {
            return BigDecimal.ZERO;
        }
    }

    private static int intv(Object o, int d) {
        if (o == null) {
            return d;
        }
        if (o instanceof Number n) {
            return n.intValue();
        }
        try {
            return Integer.parseInt(String.valueOf(o).trim());
        } catch (Exception e) {
            return d;
        }
    }
}
