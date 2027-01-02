package com.hms.admin.controller;

import com.hms.common.core.R;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 阳性待处理提醒（右下角弹窗消息）。
 *
 * <p>数据来源：总检阳性发现 general_positive 中的 A/B 级记录，首次查询时增量物化到
 * {@code pe_positive_notice}，随后按 read_flag / closed_flag 维护弹窗生命周期：
 * 已读（不再弹出）、全部已读、关闭单条、全部关闭。</p>
 */
@RestController
@RequestMapping("/admin/v2/positive-notice")
@Tag(name = "阳性待处理提醒", description = "阳性管理 A/B 类待处理提醒弹窗：列表、已读、全部已读、关闭")
public class PositiveNoticeController {

    private static final Logger log = LoggerFactory.getLogger(PositiveNoticeController.class);

    /** 单次从阳性发现物化的最大条数，避免首次进入刷出过多提醒 */
    private static final int SYNC_LIMIT = 30;

    private final JdbcTemplate jdbc;
    /** 数据权限执行层（S2-P1-4）：不可查看直接空集，指定院区按 campus_id 过滤。 */
    private final com.hms.admin.v2.DataScopeService dataScope;

    public PositiveNoticeController(JdbcTemplate jdbc, com.hms.admin.v2.DataScopeService dataScope) {
        this.jdbc = jdbc;
        this.dataScope = dataScope;
    }

    // ==================== 待处理列表（弹窗轮询） ====================

    /** 待处理提醒：read_flag=0 且 closed_flag=0，按时间倒序，返回脱敏姓名。 */
    @GetMapping("/pending")
    @Operation(summary = "待处理提醒列表")
    public R<Map<String, Object>> pending(@RequestParam(defaultValue = "5") Integer limit) {
        syncFromPositive();
        int size = Math.min(Math.max(limit == null ? 5 : limit, 1), 20);
        // S2-P1-4 数据权限：不可查看不弹；指定院区只弹本院区的提醒
        com.hms.admin.v2.DataScopeService.Scope scope = dataScope.current();
        Map<String, Object> out = new LinkedHashMap<>();
        if (scope.denied()) {
            out.put("list", new ArrayList<>());
            out.put("unreadCount", 0);
            out.put("aCount", 0);
            out.put("bCount", 0);
            out.put("dataScope", scope.toMap());
            return R.ok(out);
        }
        String campusWhere = "";
        List<Object> base = new ArrayList<>();
        if (!scope.allCampus()) {
            StringBuilder in = new StringBuilder();
            for (Long cid : scope.campusIds) {
                if (in.length() > 0) in.append(',');
                in.append('?');
                base.add(cid);
            }
            campusWhere = " AND campus_id IN (" + in + ")";
        }
        List<Map<String, Object>> list = new ArrayList<>();
        try {
            String sql = "SELECT notice_id, notice_no, visit_no, person_name, level, msg_type, msg_content, "
                    + "item_name, result_value, read_flag, closed_flag, handle_status, created_at "
                    + "FROM pe_positive_notice "
                    + "WHERE is_deleted = 0 AND read_flag = 0 AND closed_flag = 0 " + campusWhere
                    + " ORDER BY created_at DESC, notice_id DESC LIMIT ?";
            List<Object> args = new ArrayList<>(base);
            args.add(size);
            for (Map<String, Object> r : jdbc.queryForList(sql, args.toArray())) {
                list.add(toVO(r));
            }
        } catch (Exception e) {
            log.warn("[POSITIVE-NOTICE] 查询待处理提醒失败: {}", e.getMessage());
        }
        out.put("list", list);
        out.put("unreadCount", count("SELECT COUNT(*) FROM pe_positive_notice "
                + "WHERE is_deleted = 0 AND read_flag = 0 AND closed_flag = 0" + campusWhere, base));
        out.put("aCount", count("SELECT COUNT(*) FROM pe_positive_notice "
                + "WHERE is_deleted = 0 AND read_flag = 0 AND closed_flag = 0 AND level = 'A'" + campusWhere, base));
        out.put("bCount", count("SELECT COUNT(*) FROM pe_positive_notice "
                + "WHERE is_deleted = 0 AND read_flag = 0 AND closed_flag = 0 AND level = 'B'" + campusWhere, base));
        out.put("dataScope", scope.toMap());
        return R.ok(out);
    }

    /** 提醒详情（弹窗「查看详情」）。 */
    @GetMapping("/detail")
    @Operation(summary = "提醒详情")
    public R<Map<String, Object>> detail(@RequestParam Long id) {
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT notice_id, notice_no, visit_no, person_name, level, msg_type, msg_content, "
                            + "item_name, result_value, read_flag, closed_flag, handle_status, campus_id, "
                            + "read_time, read_by, created_at FROM pe_positive_notice "
                            + "WHERE notice_id = ? AND is_deleted = 0", id);
            if (rows.isEmpty()) return R.fail("40400", "提醒不存在");
            // S2-P1-4：不在本人院区范围内则拒绝，避免绕过列表直接看详情
            com.hms.admin.v2.DataScopeService.Scope scope = dataScope.current();
            if (scope.denied()) return R.fail("40300", "当前账号不具备阳性提醒查看权限");
            if (!scope.allCampus() && !inCampus(scope, rows.get(0).get("campus_id"))) {
                return R.fail("40300", "无权查看该院区的提醒");
            }
            return R.ok(toVO(rows.get(0)));
        } catch (Exception e) {
            return R.fail("50000", "查询提醒详情失败：" + e.getMessage());
        }
    }

    /** 行 campus_id 是否落在授权院区集合内（NULL 视为未打标，放行）。 */
    private boolean inCampus(com.hms.admin.v2.DataScopeService.Scope scope, Object campusId) {
        if (campusId == null) return true;
        long cid = ((Number) campusId).longValue();
        return scope.campusIds.contains(cid);
    }

    /** 已读单条：已读后不再出现在弹窗。 */
    @PostMapping("/read")
    @Operation(summary = "标记单条已读")
    public R<Boolean> read(@RequestBody(required = false) Map<String, Object> body) {
        Long id = longOf(body == null ? null : body.get("id"));
        if (id == null) return R.fail("40000", "缺少提醒ID");
        int n = jdbc.update("UPDATE pe_positive_notice SET read_flag = 1, read_time = NOW(), read_by = ? "
                + "WHERE notice_id = ? AND read_flag = 0 AND is_deleted = 0", str(body.get("operator"), "system"), id);
        return R.ok(n > 0);
    }

    /** 全部已读：当前全部待处理提醒置为已读。 */
    @PostMapping("/read-all")
    @Operation(summary = "全部已读")
    public R<Integer> readAll(@RequestBody(required = false) Map<String, Object> body) {
        int n = jdbc.update("UPDATE pe_positive_notice SET read_flag = 1, read_time = NOW(), read_by = ? "
                + "WHERE read_flag = 0 AND closed_flag = 0 AND is_deleted = 0",
                str(body == null ? null : body.get("operator"), "system"));
        return R.ok(n);
    }

    /** 关闭提醒：传 ids 关闭指定条目，不传或空数组表示全部关闭。 */
    @PostMapping("/close")
    @Operation(summary = "关闭提醒/全部关闭")
    public R<Integer> close(@RequestBody(required = false) Map<String, Object> body) {
        String operator = str(body == null ? null : body.get("operator"), "system");
        List<?> ids = body == null ? null : (List<?>) body.get("ids");
        if (ids == null || ids.isEmpty()) {
            int n = jdbc.update("UPDATE pe_positive_notice SET closed_flag = 1, closed_time = NOW(), closed_by = ? "
                    + "WHERE closed_flag = 0 AND is_deleted = 0", operator);
            return R.ok(n);
        }
        StringBuilder in = new StringBuilder();
        List<Object> args = new ArrayList<>();
        args.add(operator);
        for (Object o : ids) {
            Long id = longOf(o);
            if (id == null) continue;
            if (in.length() > 0) in.append(',');
            in.append('?');
            args.add(id);
        }
        if (args.size() == 1) return R.ok(0);
        int n = jdbc.update("UPDATE pe_positive_notice SET closed_flag = 1, closed_time = NOW(), closed_by = ? "
                + "WHERE closed_flag = 0 AND is_deleted = 0 AND notice_id IN (" + in + ")", args.toArray());
        return R.ok(n);
    }

    // ==================== 管理列表（可选，查询/验收用） ====================

    /** 提醒清单：status=UNREAD/READ/CLOSED，keyword 匹配体检号/姓名/项目。 */
    @GetMapping("/list")
    @Operation(summary = "提醒清单（分页）")
    public R<Map<String, Object>> list(@RequestParam(required = false) String keyword,
                                       @RequestParam(required = false) String status,
                                       @RequestParam(defaultValue = "1") Integer pageNum,
                                       @RequestParam(defaultValue = "20") Integer pageSize) {
        int page = Math.max(pageNum == null ? 1 : pageNum, 1);
        int size = Math.min(Math.max(pageSize == null ? 20 : pageSize, 1), 200);
        // S2-P1-4 数据权限：不可查看直接空集；指定院区按 campus_id 过滤
        com.hms.admin.v2.DataScopeService.Scope scope = dataScope.current();
        if (scope.denied()) {
            Map<String, Object> empty = new LinkedHashMap<>();
            empty.put("list", new ArrayList<>());
            empty.put("total", 0);
            empty.put("pageNum", page);
            empty.put("pageSize", size);
            empty.put("dataScope", scope.toMap());
            return R.ok(empty);
        }
        StringBuilder where = new StringBuilder(" WHERE is_deleted = 0 ");
        List<Object> args = new ArrayList<>();
        if (!scope.allCampus()) {
            StringBuilder in = new StringBuilder();
            for (Long cid : scope.campusIds) {
                if (in.length() > 0) in.append(',');
                in.append('?');
                args.add(cid);
            }
            where.append(" AND campus_id IN (").append(in).append(')');
        }
        if (has(keyword)) {
            where.append(" AND (visit_no LIKE ? OR person_name LIKE ? OR item_name LIKE ?) ");
            String k = "%" + keyword.trim() + "%";
            args.add(k);
            args.add(k);
            args.add(k);
        }
        if ("UNREAD".equalsIgnoreCase(status)) where.append(" AND read_flag = 0 AND closed_flag = 0 ");
        else if ("READ".equalsIgnoreCase(status)) where.append(" AND read_flag = 1 AND closed_flag = 0 ");
        else if ("CLOSED".equalsIgnoreCase(status)) where.append(" AND closed_flag = 1 ");
        Integer total;
        try {
            total = jdbc.queryForObject("SELECT COUNT(*) FROM pe_positive_notice" + where, Integer.class, args.toArray());
        } catch (Exception e) {
            total = 0;
        }
        List<Map<String, Object>> list = new ArrayList<>();
        try {
            List<Object> pageArgs = new ArrayList<>(args);
            pageArgs.add(size);
            pageArgs.add((page - 1) * size);
            String sql = "SELECT notice_id, notice_no, visit_no, person_name, level, msg_type, msg_content, "
                    + "item_name, result_value, read_flag, closed_flag, handle_status, created_at "
                    + "FROM pe_positive_notice" + where + " ORDER BY created_at DESC LIMIT ? OFFSET ?";
            for (Map<String, Object> r : jdbc.queryForList(sql, pageArgs.toArray())) {
                list.add(toVO(r));
            }
        } catch (Exception e) {
            log.warn("[POSITIVE-NOTICE] 查询提醒清单失败: {}", e.getMessage());
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("list", list);
        out.put("total", total == null ? 0 : total);
        out.put("pageNum", page);
        out.put("pageSize", size);
        out.put("dataScope", scope.toMap());
        return R.ok(out);
    }

    // ==================== 物化与工具方法 ====================

    /**
     * 从总检阳性发现增量生成提醒：general_positive A/B 级、尚未生成过提醒的记录。
     * 等级判定优先取 ai_note 中的等级描述，缺省按 B 类待处理处理。
     */
    private void syncFromPositive() {
        // 待处理（未读且未关闭）提醒充足时不再生成，避免每次轮询都把历史阳性刷成新提醒
        if (count("SELECT COUNT(*) FROM pe_positive_notice "
                + "WHERE is_deleted = 0 AND read_flag = 0 AND closed_flag = 0") >= 10) {
            return;
        }
        String sql = """
                INSERT INTO pe_positive_notice
                    (notice_no, positive_id, visit_no, person_name, level, msg_type, msg_content,
                     item_name, result_value, institution_id, campus_id, source_type, created_at)
                SELECT CONCAT('PN', t.id), t.id, t.visit_no, t.pname, t.lv,
                       CONCAT('阳性管理', t.lv, '类待处理提醒'),
                       CONCAT('[', t.item_name, ']', t.val),
                       t.item_name, t.val, 1, 1, 'SYSTEM', t.created_at
                FROM (
                    SELECT x.id, x.visit_no, x.pname, x.lv, x.item_name, x.val, x.created_at
                    FROM (
                        SELECT g.id,
                               g.visit_no,
                               g.item_name,
                               g.created_at,
                               CONCAT(IFNULL(g.raw_text, ''), IFNULL(g.arrow, '')) AS val,
                               IFNULL(p.name, '未知') AS pname,
                               CASE WHEN UPPER(IFNULL(g.ai_note, '')) REGEXP 'A级|危急|CRITICAL' THEN 'A' ELSE 'B' END AS lv,
                               ROW_NUMBER() OVER (PARTITION BY g.visit_no
                                                  ORDER BY (g.raw_text REGEXP '[^0-9.]') DESC, g.created_at DESC, g.id DESC) AS rn
                        FROM general_positive g
                        LEFT JOIN pe_exam_order o ON o.pe_no = g.visit_no
                        LEFT JOIN pe_person p ON p.person_id = o.person_id
                        LEFT JOIN pe_positive_notice n ON n.positive_id = g.id
                        WHERE g.enabled = 1
                          AND n.positive_id IS NULL
                          AND IFNULL(g.raw_text, '') <> ''
                    ) x
                    WHERE x.rn = 1
                    ORDER BY x.created_at DESC
                    LIMIT ?
                ) t
                """;
        try {
            int n = jdbc.update(sql, SYNC_LIMIT);
            if (n > 0) log.info("[POSITIVE-NOTICE] 同步生成 {} 条待处理提醒", n);
        } catch (Exception e) {
            log.warn("[POSITIVE-NOTICE] 同步阳性提醒失败: {}", e.getMessage());
        }
    }

    private Map<String, Object> toVO(Map<String, Object> r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", str(r.get("notice_id"), ""));
        m.put("noticeNo", str(r.get("notice_no"), ""));
        m.put("examNo", str(r.get("visit_no"), ""));
        m.put("name", maskName(str(r.get("person_name"), "")));
        m.put("level", str(r.get("level"), "B"));
        m.put("msgType", str(r.get("msg_type"), ""));
        m.put("msgContent", str(r.get("msg_content"), ""));
        m.put("itemName", str(r.get("item_name"), ""));
        m.put("resultValue", str(r.get("result_value"), ""));
        m.put("read", "1".equals(str(r.get("read_flag"), "0")));
        m.put("closed", "1".equals(str(r.get("closed_flag"), "0")));
        m.put("handleStatus", str(r.get("handle_status"), "PENDING"));
        m.put("createdAt", fmt(r.get("created_at")));
        if (r.containsKey("read_time")) m.put("readTime", fmt(r.get("read_time")));
        if (r.containsKey("read_by")) m.put("readBy", str(r.get("read_by"), ""));
        return m;
    }

    /** 姓名脱敏：冯****璐 / 张***三 / 李**。 */
    private static String maskName(String name) {
        if (name == null || name.isEmpty()) return "***";
        int len = name.length();
        if (len == 1) return name + "**";
        if (len == 2) return name.charAt(0) + "***" + name.charAt(1);
        return name.charAt(0) + "****" + name.substring(len - 1);
    }

    private int count(String sql) {
        try {
            Integer n = jdbc.queryForObject(sql, Integer.class);
            return n == null ? 0 : n;
        } catch (Exception e) {
            return 0;
        }
    }

    /** 带参数计数（院区过滤用）。 */
    private int count(String sql, List<Object> args) {
        try {
            Integer n = jdbc.queryForObject(sql, Integer.class, args.toArray());
            return n == null ? 0 : n;
        } catch (Exception e) {
            return 0;
        }
    }

    private static boolean has(String v) {
        return v != null && !v.trim().isEmpty();
    }

    private static String str(Object v, String def) {
        return v == null ? def : String.valueOf(v);
    }

    private static String fmt(Object v) {
        if (v == null) return "";
        String s = String.valueOf(v).replace('T', ' ');
        return s.length() >= 19 ? s.substring(0, 19) : s;
    }

    private static Long longOf(Object v) {
        if (v == null) return null;
        try {
            return Long.parseLong(String.valueOf(v).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
