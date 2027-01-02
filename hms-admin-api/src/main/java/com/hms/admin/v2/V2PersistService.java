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
    /** 数据权限：结算单写入当前院区（S2-P1-4 第二批）。 */
    private final DataScopeService dataScope;
    private final SnowflakeIdWorker idWorker = new SnowflakeIdWorker();

    public V2PersistService(JdbcTemplate jdbc, DataScopeService dataScope) {
        this.jdbc = jdbc;
        this.dataScope = dataScope;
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
                            + "paid_amount,change_amount,pay_method,status,oper_user_name,oper_ip,page_code,button_code,created_at,campus_id) "
                            + "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?) "
                            + "ON DUPLICATE KEY UPDATE status=VALUES(status),payable_amount=VALUES(payable_amount),"
                            + "paid_amount=VALUES(paid_amount),change_amount=VALUES(change_amount),"
                            + "discount_amount=VALUES(discount_amount),campus_id=VALUES(campus_id),updated_at=NOW()",
                    INST, idWorker.nextId(), no, str(bill.get("visitNo"), ""), str(bill.get("examType"), "HEALTH"),
                    dec(bill.get("originalAmount")), intv(bill.get("discountMode"), 1),
                    dec(bill.get("effectiveDiscount")), dec(bill.get("discountAmount")),
                    dec(bill.get("payableAmount")), dec(bill.get("paidAmount")), dec(bill.get("changeAmount")),
                    str(bill.get("payMethod"), "cash"), intv(bill.get("status"), 1),
                    userName, ip, pageCode, buttonCode, str(bill.get("createdAt"), now()), dataScope.currentCampusId());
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
        return pageSettlements(visitNo, 0, limit);
    }

    /** 结算单总数（与分页同条件）。 */
    public int countSettlements(String visitNo) {
        StringBuilder sql = new StringBuilder("SELECT COUNT(*) FROM exam_settlement WHERE is_deleted=0");
        List<Object> args = new ArrayList<>();
        if (visitNo != null && !visitNo.isBlank()) {
            sql.append(" AND visit_no=?");
            args.add(visitNo);
        }
        Integer n = jdbc.queryForObject(sql.toString(), Integer.class, args.toArray());
        return n == null ? 0 : n;
    }

    /** 结算单分页（服务端分页，供万级数据下的列表使用）。 */
    public List<Map<String, Object>> pageSettlements(String visitNo, int offset, int size) {
        StringBuilder sql = new StringBuilder("SELECT settlement_no,visit_no,exam_type,original_amount,"
                + "discount_amount,payable_amount,paid_amount,change_amount,pay_method,status,discount_mode,"
                + "effective_discount,void_reason,void_time,oper_user_name,created_at "
                + "FROM exam_settlement WHERE is_deleted=0");
        List<Object> args = new ArrayList<>();
        if (visitNo != null && !visitNo.isBlank()) {
            sql.append(" AND visit_no=?");
            args.add(visitNo);
        }
        sql.append(" ORDER BY created_at DESC, id DESC LIMIT ? OFFSET ?");
        args.add(Math.max(1, size));
        args.add(Math.max(0, offset));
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
        return pageDiscountApplies(0, limit);
    }

    /** 折扣审批单总数。 */
    public int countDiscountApplies() {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM sys_discount_apply WHERE is_deleted=0", Integer.class);
        return n == null ? 0 : n;
    }

    /** 折扣审批单分页。 */
    public List<Map<String, Object>> pageDiscountApplies(int offset, int size) {
        return jdbc.query("SELECT id,visit_no,apply_user_name,original_amount,apply_discount,apply_amount,"
                        + "apply_reason,approve_status,approver_name,approve_opinion,approve_time,created_at "
                        + "FROM sys_discount_apply WHERE is_deleted=0 ORDER BY created_at DESC, id DESC LIMIT ? OFFSET ?",
                new Object[]{Math.max(1, size), Math.max(0, offset)}, (rs, i) -> {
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
        return pageOperLogs(pageCode, buttonCode, keyword, 0, limit);
    }

    /** 操作日志总数（与分页同条件）。 */
    public int countOperLogs(String pageCode, String buttonCode, String keyword) {
        List<Object> args = new ArrayList<>();
        String where = operLogWhere(pageCode, buttonCode, keyword, args);
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM sys_oper_log WHERE 1=1" + where,
                Integer.class, args.toArray());
        return n == null ? 0 : n;
    }

    /** 操作日志分页（服务端分页，sys_oper_log 只增不减，不能靠 limit 500 兜住）。 */
    public List<Map<String, Object>> pageOperLogs(String pageCode, String buttonCode, String keyword,
                                                  int offset, int size) {
        List<Object> args = new ArrayList<>();
        String where = operLogWhere(pageCode, buttonCode, keyword, args);
        StringBuilder sql = new StringBuilder("SELECT id,user_name,job_no,module,page_code,button_code,action,"
                + "request_uri,ip,user_agent,result_code,trace_id,created_at FROM sys_oper_log WHERE 1=1" + where);
        sql.append(" ORDER BY created_at DESC, id DESC LIMIT ? OFFSET ?");
        args.add(Math.max(1, size));
        args.add(Math.max(0, offset));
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

    /** 操作日志检索条件（计数与分页共用；参数按调用顺序追加到 args）。 */
    private static String operLogWhere(String pageCode, String buttonCode, String keyword, List<Object> args) {
        StringBuilder where = new StringBuilder();
        if (pageCode != null && !pageCode.isBlank()) {
            where.append(" AND page_code=?");
            args.add(pageCode);
        }
        if (buttonCode != null && !buttonCode.isBlank()) {
            where.append(" AND button_code=?");
            args.add(buttonCode);
        }
        if (keyword != null && !keyword.isBlank()) {
            where.append(" AND (action LIKE ? OR request_uri LIKE ? OR user_name LIKE ?)");
            String like = "%" + keyword + "%";
            args.add(like);
            args.add(like);
            args.add(like);
        }
        return where.toString();
    }

    // ==================== 团体合同 / 合同套餐 / 名单 ====================

    /** 合同列表（库为准，支持团体客户、状态、关键字过滤）。 */
    public List<Map<String, Object>> listContracts(String companyId, Integer status, String keyword) {
        return pageContracts(companyId, status, keyword, null, null, null, 0, 500);
    }

    /** 合同分页（S2-P1-1）：条件与计数共用 contractWhere，避免两处口径不一致。 */
    public List<Map<String, Object>> pageContracts(String companyId, Integer status, String keyword,
                                                   String contractNo, String contractName, String companyName,
                                                   int offset, int size) {
        List<Object> args = new ArrayList<>();
        String where = contractWhere(companyId, status, keyword, contractNo, contractName, companyName, args);
        args.add(Math.max(size, 1));
        args.add(Math.max(offset, 0));
        return jdbc.query("SELECT id,contract_no,contract_name,company_id,company_name,"
                + "start_date,end_date,status,exam_type FROM grp_contract WHERE is_deleted=0" + where
                + " ORDER BY id DESC LIMIT ? OFFSET ?", args.toArray(), (rs, i) -> contractMap(rs));
    }

    /** 合同总数（与 pageContracts 同条件）。 */
    public int countContracts(String companyId, Integer status, String keyword,
                              String contractNo, String contractName, String companyName) {
        List<Object> args = new ArrayList<>();
        String where = contractWhere(companyId, status, keyword, contractNo, contractName, companyName, args);
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM grp_contract WHERE is_deleted=0" + where,
                Integer.class, args.toArray());
        return n == null ? 0 : n;
    }

    private static String contractWhere(String companyId, Integer status, String keyword,
                                       String contractNo, String contractName, String companyName,
                                       List<Object> args) {
        StringBuilder where = new StringBuilder();
        if (companyId != null && !companyId.isBlank()) {
            where.append(" AND company_id=?");
            args.add(parseLong(companyId));
        }
        if (status != null) {
            where.append(" AND status=?");
            args.add(status);
        }
        if (keyword != null && !keyword.isBlank()) {
            where.append(" AND (contract_name LIKE ? OR contract_no LIKE ? OR company_name LIKE ?)");
            String like = "%" + keyword + "%";
            args.add(like);
            args.add(like);
            args.add(like);
        }
        // 列头筛选：逐列 LIKE（与页面列一一对应，命中口径与前端本地过滤一致）
        if (contractNo != null && !contractNo.isBlank()) {
            where.append(" AND contract_no LIKE ?");
            args.add("%" + contractNo + "%");
        }
        if (contractName != null && !contractName.isBlank()) {
            where.append(" AND contract_name LIKE ?");
            args.add("%" + contractName + "%");
        }
        if (companyName != null && !companyName.isBlank()) {
            where.append(" AND company_name LIKE ?");
            args.add("%" + companyName + "%");
        }
        return where.toString();
    }

    private Map<String, Object> contractMap(java.sql.ResultSet rs) throws java.sql.SQLException {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", String.valueOf(rs.getLong("id")));
        m.put("contractNo", rs.getString("contract_no"));
        m.put("contractName", rs.getString("contract_name"));
        m.put("companyId", String.valueOf(rs.getLong("company_id")));
        m.put("companyName", rs.getString("company_name"));
        m.put("startDate", rs.getString("start_date"));
        m.put("endDate", rs.getString("end_date"));
        int st = rs.getInt("status");
        m.put("status", st);
        m.put("statusName", st == 1 ? "启用" : st == 2 ? "冻结" : "作废");
        m.put("examType", rs.getString("exam_type"));
        return m;
    }

    /** 合同详情：合同 + 套餐 + 名单。 */
    public Map<String, Object> contractDetail(String id) {
        Long cid = parseLong(id);
        if (cid == null) {
            return null;
        }
        List<Map<String, Object>> one = jdbc.query(
                "SELECT id,contract_no,contract_name,company_id,company_name,start_date,end_date,status,exam_type "
                        + "FROM grp_contract WHERE id=? AND is_deleted=0", new Object[]{cid},
                (rs, i) -> contractMap(rs));
        if (one.isEmpty()) {
            return null;
        }
        Map<String, Object> detail = new LinkedHashMap<>(one.get(0));
        detail.put("packages", listContractPackages(cid));
        detail.put("rosters", listRoster(cid));
        return detail;
    }

    /** 合同套餐列表。 */
    public List<Map<String, Object>> listContractPackages(Long contractId) {
        return jdbc.query("SELECT id,package_id,package_name,exam_type,price,share_scope FROM grp_contract_package "
                        + "WHERE contract_id=? AND is_deleted=0 ORDER BY id", new Object[]{contractId},
                (rs, i) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", String.valueOf(rs.getLong("id")));
                    m.put("packageId", String.valueOf(rs.getLong("package_id")));
                    m.put("packageName", rs.getString("package_name"));
                    m.put("examType", rs.getString("exam_type"));
                    m.put("price", rs.getBigDecimal("price"));
                    m.put("shareScope", rs.getInt("share_scope"));
                    m.put("shareScopeName", rs.getInt("share_scope") == 1 ? "分院独享" : "全院共享");
                    return m;
                });
    }

    /** 保存合同（按 id 幂等；contract_no 唯一）。 */
    public Map<String, Object> saveContract(Map<String, Object> c) {
        Long id = parseLong(str(c.get("id"), ""));
        if (id == null) {
            throw new IllegalArgumentException("合同 id 不能为空");
        }
        String companyId = str(c.get("companyId"), "0");
        String start = str(c.get("startDate"), "2027-01-01");
        String end = str(c.get("endDate"), "2027-12-31");
        if (start.isBlank()) {
            start = "2027-01-01";
        }
        if (end.isBlank()) {
            end = "2027-12-31";
        }
        try {
            jdbc.update("INSERT INTO grp_contract(id,institution_id,company_id,contract_no,contract_name,company_name,"
                            + "start_date,end_date,status,exam_type,created_by,created_at) "
                            + "VALUES(?,?,?,?,?,?,?,?,?,?,?,NOW()) "
                            + "ON DUPLICATE KEY UPDATE contract_name=VALUES(contract_name),company_name=VALUES(company_name),"
                            + "start_date=VALUES(start_date),end_date=VALUES(end_date),status=VALUES(status),"
                            + "exam_type=VALUES(exam_type),updated_at=NOW()",
                    id, INST, parseLong(companyId) == null ? 0L : parseLong(companyId),
                    str(c.get("contractNo"), "HT-" + java.time.LocalDate.now().getYear() + "-" + id),
                    str(c.get("contractName"), "新建团体合同"), str(c.get("companyName"), ""),
                    start, end, intv(c.get("status"), 1), str(c.get("examType"), "HEALTH"), 0L);
        } catch (Exception e) {
            LOG.error("[V2-PERSIST] 合同落库失败 {}：{}", id, e.getMessage(), e);
            throw new IllegalStateException("合同落库失败：" + e.getMessage(), e);
        }
        return c;
    }

    /** 合同状态变更。 */
    public int updateContractStatus(String id, int status) {
        Long cid = parseLong(id);
        if (cid == null) {
            return 0;
        }
        return jdbc.update("UPDATE grp_contract SET status=?, updated_at=NOW() WHERE id=? AND is_deleted=0", status, cid);
    }

    /** 名单批量落库（导入）。 */
    public void insertRosterRows(Long contractId, List<Map<String, Object>> rows) {
        if (rows == null || rows.isEmpty()) {
            return;
        }
        List<Object[]> batch = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            Long rid = parseLong(str(r.get("id"), ""));
            batch.add(new Object[]{
                    rid == null ? idWorker.nextId() : rid,
                    contractId,
                    str(r.get("name"), ""), str(r.get("idCard"), ""), str(r.get("deptName"), ""),
                    str(r.get("phone"), ""), str(r.get("packageName"), ""),
                    intv(r.get("matchStatus"), 3), str(r.get("matchedPackageId"), null),
                    str(r.get("archiveNo"), "")
            });
        }
        try {
            jdbc.batchUpdate("INSERT INTO grp_contract_roster(id,contract_id,name,id_card,dept_name,phone,"
                    + "package_name,match_status,matched_package_id,archive_no,created_at) "
                    + "VALUES(?,?,?,?,?,?,?,?,?,?,NOW()) "
                    + "ON DUPLICATE KEY UPDATE package_name=VALUES(package_name),match_status=VALUES(match_status),"
                    + "matched_package_id=VALUES(matched_package_id)", batch);
        } catch (Exception e) {
            LOG.error("[V2-PERSIST] 名单落库失败 {}：{}", contractId, e.getMessage(), e);
            throw new IllegalStateException("名单落库失败：" + e.getMessage(), e);
        }
    }

    /** 名单手工配对。 */
    public int matchRosterRow(String contractId, String rowId, String packageName, String userName) {
        Long rid = parseLong(rowId);
        Long cid = parseLong(contractId);
        if (rid == null || cid == null) {
            return 0;
        }
        return jdbc.update("UPDATE grp_contract_roster SET matched_package_id=?, package_name=?, match_status=2, "
                        + "match_user_name=?, match_time=NOW() WHERE id=? AND contract_id=? AND is_deleted=0",
                packageName, packageName, userName, rid, cid);
    }

    /** 合同名单列表。 */
    public List<Map<String, Object>> listRoster(Long contractId) {
        return jdbc.query("SELECT id,name,id_card,dept_name,phone,package_name,match_status,matched_package_id,"
                        + "archive_no,match_user_name,match_time FROM grp_contract_roster "
                        + "WHERE contract_id=? AND is_deleted=0 ORDER BY id", new Object[]{contractId},
                (rs, i) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", String.valueOf(rs.getLong("id")));
                    m.put("name", rs.getString("name"));
                    m.put("idCard", rs.getString("id_card"));
                    m.put("deptName", rs.getString("dept_name"));
                    m.put("phone", rs.getString("phone"));
                    m.put("packageName", rs.getString("package_name"));
                    int st = rs.getInt("match_status");
                    m.put("matchStatus", st);
                    m.put("matchStatusName", st == 1 ? "自动匹配" : st == 2 ? "手工配对" : "待配对");
                    m.put("matchedPackageId", rs.getString("matched_package_id"));
                    m.put("archiveNo", rs.getString("archive_no"));
                    m.put("matchUserName", rs.getString("match_user_name"));
                    m.put("matchTime", fmt(rs.getTimestamp("match_time")));
                    return m;
                });
    }

    /** 该证件号在名单里是否已存在（导入复用档案计数用）。 */
    public boolean rosterCardExists(Long contractId, String idCard) {
        if (idCard == null || idCard.isBlank()) {
            return false;
        }
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM grp_contract_roster "
                + "WHERE contract_id=? AND id_card=? AND is_deleted=0", Integer.class, contractId, idCard);
        return n != null && n > 0;
    }

    /** 全院可用套餐名（合同未配套餐时，名单自动匹配的兜底词典）。 */
    public List<String> listActivePackageNames() {
        return jdbc.query("SELECT package_name FROM pe_package WHERE status_flag=1 "
                        + "AND package_name IS NOT NULL AND package_name<>'' ORDER BY id LIMIT 300",
                (rs, i) -> rs.getString("package_name"));
    }

    /** 全院可用套餐（合同配方/手工配对下拉用）。 */
    public List<Map<String, Object>> listActivePackages() {
        return jdbc.query("SELECT id,package_name,package_price,exam_type_name FROM pe_package "
                        + "WHERE status_flag=1 AND package_name IS NOT NULL AND package_name<>'' "
                        + "ORDER BY id LIMIT 500",
                (rs, i) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("packageId", String.valueOf(rs.getLong("id")));
                    m.put("packageName", rs.getString("package_name"));
                    m.put("price", rs.getBigDecimal("package_price"));
                    m.put("examTypeName", rs.getString("exam_type_name"));
                    return m;
                });
    }

    /** 合同套餐保存（按 id 幂等）。 */
    public Map<String, Object> saveContractPackage(Map<String, Object> p) {
        Long contractId = parseLong(str(p.get("contractId"), ""));
        if (contractId == null) {
            throw new IllegalArgumentException("contractId 不能为空");
        }
        Long id = parseLong(str(p.get("id"), ""));
        if (id == null) {
            id = idWorker.nextId();
        }
        Long packageId = parseLong(str(p.get("packageId"), "0"));
        Long campusId = parseLong(str(p.get("campusId"), "0"));
        String pkgName = str(p.get("packageName"), "");
        if (pkgName.isBlank() && packageId != null && packageId > 0) {
            try {
                pkgName = jdbc.queryForObject("SELECT package_name FROM pe_package WHERE id=?",
                        String.class, packageId);
            } catch (Exception ignore) {
                pkgName = "";
            }
        }
        if (pkgName.isBlank()) {
            throw new IllegalArgumentException("套餐名称不能为空");
        }
        int share = intv(p.get("shareScope"), 2);
        try {
            jdbc.update("INSERT INTO grp_contract_package(id,contract_id,package_id,package_name,exam_type,price,"
                            + "share_scope,campus_id) VALUES(?,?,?,?,?,?,?,?) "
                            + "ON DUPLICATE KEY UPDATE package_id=VALUES(package_id),package_name=VALUES(package_name),"
                            + "exam_type=VALUES(exam_type),price=VALUES(price),share_scope=VALUES(share_scope),"
                            + "campus_id=VALUES(campus_id),is_deleted=0",
                    id, contractId, packageId == null ? 0L : packageId, pkgName,
                    str(p.get("examType"), "HEALTH"), dec(p.get("price")), share,
                    campusId == null ? 0L : campusId);
        } catch (Exception e) {
            LOG.error("[V2-PERSIST] 合同套餐落库失败 {}：{}", contractId, e.getMessage(), e);
            throw new IllegalStateException("合同套餐落库失败：" + e.getMessage(), e);
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", String.valueOf(id));
        m.put("contractId", String.valueOf(contractId));
        m.put("packageId", String.valueOf(packageId == null ? 0L : packageId));
        m.put("packageName", pkgName);
        m.put("examType", str(p.get("examType"), "HEALTH"));
        m.put("price", dec(p.get("price")));
        m.put("shareScope", share);
        m.put("shareScopeName", share == 1 ? "分院独享" : "全院共享");
        return m;
    }

    /** 合同套餐删除（逻辑删）。 */
    public int deleteContractPackage(String id) {
        Long pid = parseLong(id);
        if (pid == null) {
            return 0;
        }
        return jdbc.update("UPDATE grp_contract_package SET is_deleted=1 WHERE id=?", pid);
    }

    // ==================== 工具 ====================

    private static Long parseLong(String s) {
        if (s == null || s.isBlank()) {
            return null;
        }
        try {
            return Long.parseLong(s.trim());
        } catch (Exception e) {
            return null;
        }
    }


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
