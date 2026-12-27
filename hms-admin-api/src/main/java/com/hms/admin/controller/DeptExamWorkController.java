package com.hms.admin.controller;

import com.hms.admin.service.DeptOrder;
import com.hms.common.core.BizCode;
import com.hms.common.core.R;
import com.hms.security.context.LoginUser;
import com.hms.security.context.LoginUserContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 科室体检1（医生工作站）页面的后端能力：三个视图 + 录入类动作。
 *
 * <p>视图一「刷号接诊」：本科室候检队列（人 + 应检组合 + 已检项 + 接诊状态）；
 * 视图二「体检录入」：刷号取人、组合项目切换、逐项录入、提交 / 弃检 / 修改；
 * 视图三「已检台账」：已检与弃检记录 + 逐项结果，支持补录、撤销弃检、同步总检、删除。</p>
 *
 * <p>数据来源：pe_order_item / pe_order_item_sub 首次访问时物化到
 * pe_dept_combo / pe_dept_combo_item，后续读取与写入都落这两张表；
 * 科室小结与建议落 dept_result_summary。</p>
 *
 * @author hms
 */
@RestController
@RequestMapping("/admin/v2/dept-exam")
@Tag(name = "科室体检1", description = "科室候检队列、组合项目录入、弃检、已检台账")
public class DeptExamWorkController {

    private static final Logger log = LoggerFactory.getLogger(DeptExamWorkController.class);

    private final JdbcTemplate jdbc;
    private final com.hms.admin.service.ComboCodeSupport comboCodeSupport;
    private final com.hms.security.jwt.JwtTokenService jwtTokenService;
    private final com.hms.admin.service.ReexamSupport reexamSupport;
    private final ExamDateService examDateService;
    private final AtomicLong idSeq = new AtomicLong(System.currentTimeMillis() + 4_000_000L);

    public DeptExamWorkController(JdbcTemplate jdbc,
                                  com.hms.admin.service.ComboCodeSupport comboCodeSupport,
                                  com.hms.security.jwt.JwtTokenService jwtTokenService,
                                  com.hms.admin.service.ReexamSupport reexamSupport,
                                  ExamDateService examDateService) {
        this.jdbc = jdbc;
        this.comboCodeSupport = comboCodeSupport;
        this.jwtTokenService = jwtTokenService;
        this.reexamSupport = reexamSupport;
        this.examDateService = examDateService;
    }

    private List<Map<String, Object>> rows(String sql, Object... args) {
        try { return jdbc.queryForList(sql, args); } catch (Exception e) { log.warn("SQL 失败: {}", e.getMessage()); return new ArrayList<>(); }
    }
    private static String s(Object o) { return o == null ? "" : String.valueOf(o); }
    private static int i(Object o, int d) {
        if (o == null) return d;
        if (o instanceof Number n) return n.intValue();
        try { return new BigDecimal(String.valueOf(o).trim()).intValue(); } catch (Exception e) { return d; }
    }
    private String operator() {
        LoginUser u = LoginUserContext.get();
        if (u != null && u.getUsername() != null && !u.getUsername().isBlank()) return u.getUsername();
        // 兜底：过滤器未构建上下文（例如异步线程 / 过滤器未注册）时，直接从 Authorization 头解析 JWT，
        // 否则管理员会被当成匿名用户，可检科室查成 0 条，科室体检1 显示「无可检科室」
        try {
            org.springframework.web.context.request.ServletRequestAttributes attrs =
                    (org.springframework.web.context.request.ServletRequestAttributes)
                            org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();
            if (attrs != null) {
                String auth = attrs.getRequest().getHeader("Authorization");
                if (auth != null && auth.startsWith("Bearer ")) {
                    var claims = jwtTokenService.parse(auth.substring(7));
                    String name = claims.get("username", String.class);
                    if (name != null && !name.isBlank()) return name;
                } else {
                    log.warn("[DEPT-EXAM] 请求未携带 Authorization: Bearer，按匿名处理（页面里的 localStorage.hms_token 为空？）uri={}",
                            attrs.getRequest().getRequestURI());
                }
            }
        } catch (Exception e) {
            // 解析失败（最常见：token 已过期，access token 有效期 7200s）按匿名处理
            log.warn("[DEPT-EXAM] token 解析失败，按匿名处理：{}", e.getMessage());
        }
        return "系统";
    }
    private String now() { return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new Date()); }

    /** 当前登录人可检科室：管理员看全部科室；医生按操作人员主数据中的可检科室过滤。 */
    @Operation(summary = "当前操作人员可检科室")
    @GetMapping("/allowed-depts")
    public R<?> allowedDepts() {
        // 匿名（没带 token 或 token 已过期）时不再返回空表：明确报「未登录」，避免界面显示成「无可检科室」误导成权限没配
        if ("系统".equals(operator())) {
            throw new com.hms.common.exception.BizException(BizCode.NO_LOGIN,
                    "未登录或登录已过期，请重新登录后在系统内打开科室体检1");
        }
        List<Map<String, Object>> depts = resolveAllowedDepts();
        String current = depts.isEmpty() ? "" : s(depts.get(0).get("name"));
        return R.ok(Map.of("records", depts, "current", current));
    }

    private List<Map<String, Object>> resolveAllowedDepts() {
        String username = operator();
        boolean admin = isAdmin(username);
        if (admin) {
            List<Map<String, Object>> all = rows("SELECT dept_code AS code, dept_name AS name, 0 AS `primary`"
                    + " FROM pe_exam_dept WHERE IFNULL(status_flag,1)=1 ORDER BY sort_no, id");
            log.info("[DEPT-EXAM] allowed-depts operator={} admin={} rows={}", username, true, all.size());
            return all;
        }

        List<Map<String, Object>> ops = rows("SELECT o.exam_dept_code AS examDeptCode,"
                + " o.exam_dept_name AS examDeptName, o.inspect_dept_codes AS inspectCodes,"
                + " o.inspect_dept_names AS inspectNames"
                + " FROM md_operator o"
                + " WHERE IFNULL(o.status_flag,1)=1 AND o.operator_code=?"
                + " LIMIT 1", username);
        if (ops.isEmpty()) {
            log.info("[DEPT-EXAM] allowed-depts operator={} admin={} 未在 md_operator 中配置，返回空", username, false);
            return new ArrayList<>();
        }

        Map<String, Object> op = ops.get(0);
        List<String> names = splitCsv(s(op.get("inspectNames")));
        String primaryName = s(op.get("examDeptName"));
        if (!primaryName.isEmpty()) names.add(primaryName);
        names = names.stream().filter(x -> !x.isEmpty()).distinct().collect(java.util.stream.Collectors.toList());

        List<Map<String, Object>> depts = new ArrayList<>();
        if (!names.isEmpty()) {
            String in = String.join(",", Collections.nCopies(names.size(), "?"));
            depts = rows("SELECT dept_code AS code, dept_name AS name"
                    + " FROM pe_exam_dept WHERE IFNULL(status_flag,1)=1 AND dept_name IN (" + in + ")"
                    + " ORDER BY sort_no, id", names.toArray());
        }
        if (depts.isEmpty()) {
            List<String> codes = splitCsv(s(op.get("inspectCodes")));
            String primaryCode = s(op.get("examDeptCode"));
            if (!primaryCode.isEmpty()) codes.add(primaryCode);
            codes = codes.stream().filter(x -> !x.isEmpty()).distinct().collect(java.util.stream.Collectors.toList());
            if (!codes.isEmpty()) {
                String in = String.join(",", Collections.nCopies(codes.size(), "?"));
                depts = rows("SELECT dept_code AS code, dept_name AS name"
                        + " FROM pe_exam_dept WHERE IFNULL(status_flag,1)=1 AND dept_code IN (" + in + ")"
                        + " ORDER BY sort_no, id", codes.toArray());
            }
        }
        // 主科室标记在 Java 侧完成：exam_dept_name 为空时不再拼接占位符，避免参数个数与 SQL 不一致导致整条查询失败
        for (Map<String, Object> d : depts) {
            boolean primary = (!primaryName.isEmpty() && primaryName.equals(s(d.get("name"))))
                    || (primaryName.isEmpty() && s(op.get("examDeptCode")).equals(s(d.get("code"))));
            d.put("primary", primary ? 1 : 0);
        }
        depts.sort((a, b) -> Integer.compare(-intOf(a.get("primary")), -intOf(b.get("primary"))));
        log.info("[DEPT-EXAM] allowed-depts operator={} admin={} rows={}", username, false, depts.size());
        return depts;
    }

    /** 是否管理员：兼容 sys_user_role 角色表缺失/未落角色的环境，兜底看用户主表角色列。 */
    private boolean isAdmin(String username) {
        if (username == null || username.isBlank() || "系统".equals(username)) return false;
        String roleIn = "('ADMIN','SUPER_ADMIN','SYS_ADMIN','SYSTEM_ADMIN')";
        if (!rows("SELECT r.role_code FROM sys_user_role ur"
                + " JOIN sys_user u ON u.id=ur.user_id"
                + " LEFT JOIN sys_role r ON r.id=ur.role_id"
                + " WHERE u.username=? AND UPPER(IFNULL(r.role_code,'')) IN " + roleIn + " LIMIT 1", username).isEmpty()) {
            return true;
        }
        return !rows("SELECT 1 FROM sys_user WHERE username=?"
                + " AND UPPER(IFNULL(role_code,'')) IN " + roleIn + " LIMIT 1", username).isEmpty();
    }

    private int intOf(Object v) {
        try { return v == null ? 0 : Integer.parseInt(String.valueOf(v)); } catch (Exception e) { return 0; }
    }

    private List<String> splitCsv(String value) {
        List<String> out = new ArrayList<>();
        if (value == null || value.isBlank()) return out;
        for (String part : value.split("[,，]")) {
            String v = part.trim();
            if (!v.isEmpty()) out.add(v);
        }
        return out;
    }

    private List<String> allowedDeptNames() {
        return resolveAllowedDepts().stream().map(d -> s(d.get("name"))).collect(java.util.stream.Collectors.toList());
    }

    private void requireAllowedDept(String dept) {
        List<String> names = allowedDeptNames();
        if (names.isEmpty()) {
            throw new com.hms.common.exception.BizException(BizCode.NO_PERMISSION, "当前操作人员未配置可检科室");
        }
        if (dept == null || dept.isBlank() || !names.contains(dept.trim())) {
            throw new com.hms.common.exception.BizException(BizCode.NO_PERMISSION, "无权查看该科室：" + dept);
        }
    }

    /** 把登记单里的组合项目物化成本科室的工作项（幂等）。 */
    private void materialize(String visitNo, String dept) {
        materialize(visitNo, dept, 1);
    }

    /**
     * 物化本科室组合项目。
     *
     * @param round 轮次：1 初检（按订单快照拆小项）；&gt;1 复查（组合与小项已在建复查批次时
     *              按上一轮带原值快照复制，这里不再从订单重新生成，避免把初检项目整单塞进复查）
     */
    private void materialize(String visitNo, String dept, int round) {
        if (dept.isBlank()) return;
        if (round > 1) return;
        try {
            if (visitNo == null || visitNo.isBlank()) {
                jdbc.update("INSERT IGNORE INTO pe_dept_combo (visit_no, round_no, person_id, person_name, dept_name, combo_code,"
                        + " combo_name, item_count, done_count, exam_status)"
                        + " SELECT p.pe_no, 1, p.person_id, p.name, oi.dept_name_snapshot,"
                        + " IFNULL(NULLIF(oi.source_id,''), CONCAT('C', oi.item_id)), oi.name_snapshot,"
                        + " (SELECT COUNT(*) FROM pe_order_item_sub x WHERE x.item_id=oi.item_id), 0, '0'"
                        + " FROM pe_order_item oi"
                        + " JOIN pe_exam_order e ON e.order_id=oi.order_id"
                        + " JOIN pe_person p ON p.person_id=e.person_id"
                        + " WHERE IFNULL(p.is_deleted,0)=0 AND IFNULL(oi.item_type,'2')<>'1' AND oi.dept_name_snapshot=?", dept);
            } else {
                jdbc.update("INSERT IGNORE INTO pe_dept_combo (visit_no, round_no, person_id, person_name, dept_name, combo_code,"
                        + " combo_name, item_count, done_count, exam_status)"
                        + " SELECT p.pe_no, 1, p.person_id, p.name, oi.dept_name_snapshot,"
                        + " IFNULL(NULLIF(oi.source_id,''), CONCAT('C', oi.item_id)), oi.name_snapshot,"
                        + " (SELECT COUNT(*) FROM pe_order_item_sub x WHERE x.item_id=oi.item_id), 0, '0'"
                        + " FROM pe_order_item oi"
                        + " JOIN pe_exam_order e ON e.order_id=oi.order_id"
                        + " JOIN pe_person p ON p.person_id=e.person_id"
                        + " WHERE p.pe_no=? AND IFNULL(p.is_deleted,0)=0"
                        + "   AND IFNULL(oi.item_type,'2')<>'1' AND oi.dept_name_snapshot=?", visitNo, dept);
            }

            String visitCond = (visitNo == null || visitNo.isBlank()) ? "" : " AND c.visit_no=?";
            List<Object> args = new ArrayList<>();
            args.add(dept);
            if (!visitCond.isEmpty()) args.add(visitNo);
            // 组合项既可能是顶层行（手工自选），也可能挂在套餐父行下（套餐登记）；两种都纳入物化
            List<Map<String, Object>> combos = rows("SELECT c.id, c.visit_no AS visit, c.combo_code, c.combo_name, oi.item_id FROM pe_dept_combo c"
                    + " JOIN pe_order_item oi ON oi.order_id=(SELECT MAX(e.order_id) FROM pe_exam_order e"
                    + "   JOIN pe_person p ON p.person_id=e.person_id WHERE p.pe_no=c.visit_no)"
                    + "   AND IFNULL(oi.item_type,'2')<>'1' AND oi.dept_name_snapshot=c.dept_name"
                    + "   AND IFNULL(NULLIF(oi.source_id,''), CONCAT('C', oi.item_id))=c.combo_code"
                    + " WHERE c.dept_name=? AND IFNULL(c.round_no,1)=1" + visitCond, args.toArray());
            for (Map<String, Object> c : combos) {
                Long comboId = ((Number) c.get("id")).longValue();
                Integer n = 0;
                try { n = jdbc.queryForObject("SELECT COUNT(*) FROM pe_dept_combo_item WHERE combo_id=?", Integer.class, comboId); } catch (Exception ignored) { }
                if (n != null && n > 0) continue;
                Object itemId = c.get("item_id");
                String comboCode = s(c.get("combo_code"));
                String canonicalCode = comboCode.isEmpty() ? "" : comboCodeSupport.resolve(comboCode);
                // 组合模板里的项目编码：同名项目（如「其他」「白细胞」）择优时优先落在本组合里那一条
                Set<String> tplCodes = new HashSet<>();
                if (!canonicalCode.isEmpty()) {
                    for (Map<String, Object> tr : rows("SELECT item_code FROM pe_combo_item WHERE combo_code=?", canonicalCode)) {
                        tplCodes.add(s(tr.get("item_code")));
                    }
                }
                // 1) 优先按订单快照 pe_order_item_sub 拆解小项：
                //    一条快照只生成一条小项（名称取快照，编码/单位/参考值按名称唯一匹配），
                //    不能再用 item_name 直接 LEFT JOIN 体检项目表，否则同名项目会把一行复制成多行
                if (!tplCodes.isEmpty() || itemId != null) {
                    List<Map<String, Object>> subs = itemId == null ? new ArrayList<>()
                            : rows("SELECT sub_name, sort_no FROM pe_order_item_sub WHERE item_id=? ORDER BY sort_no, id", itemId);
                    for (Map<String, Object> sb : subs) {
                        String nm = s(sb.get("sub_name"));
                        if (nm.isBlank()) continue;
                        Map<String, Object> it = pickExamItem(nm, dept, tplCodes);
                        Object sortNo = sb.get("sort_no");
                        String subCode = it == null ? null : s(it.get("item_code"));
                        jdbc.update("INSERT INTO pe_dept_combo_item (combo_id, visit_no, dept_name, item_code, item_name,"
                                        + " unit, ref_range, templates, sort_no) VALUES (?,?,?,?,?,?,?,?,?)",
                                comboId, c.get("visit"), dept,
                                subCode,
                                nm,
                                it == null ? null : it.get("unit"),
                                it == null ? null : it.get("ref_range"),
                                null,   /* 结果模板不落快照，读取时按 item_code 实时取 dept_result_template */
                                sortNo == null ? 10 : sortNo);
                    }
                }
                Integer cnt = null;
                try { cnt = jdbc.queryForObject("SELECT COUNT(*) FROM pe_dept_combo_item WHERE combo_id=?", Integer.class, comboId); } catch (Exception ignored) { }
                // 2) 用组合模板补齐缺失小项（按 item_code 判重，幂等）：
                //    套餐登记时 pe_order_item_sub 常只下传了部分小项（如耳鼻喉科只有 6 条、模板 9~10 条），
                //    或完全没下传；不补齐科室工作站就只看到一部分项目，表现为「扫不出来体检项目」
                if (!canonicalCode.isEmpty()) {
                    jdbc.update("INSERT INTO pe_dept_combo_item (combo_id, visit_no, dept_name, item_code, item_name,"
                            + " unit, ref_range, templates, sort_no)"
                            + " SELECT ?, ?, ?, ci.item_code, i.item_name, i.unit, i.ref_range,"
                            + "   NULL, ci.sort_no*10"
                            + " FROM pe_combo_item ci LEFT JOIN pe_exam_item i ON i.item_code=ci.item_code"
                            + " WHERE ci.combo_code=? AND NOT EXISTS (SELECT 1 FROM pe_dept_combo_item d"
                            + "   WHERE d.combo_id=? AND d.item_code=ci.item_code)"
                            + " ORDER BY ci.sort_no, ci.id",
                            comboId, c.get("visit"), dept, canonicalCode, comboId);
                    try { cnt = jdbc.queryForObject("SELECT COUNT(*) FROM pe_dept_combo_item WHERE combo_id=?", Integer.class, comboId); } catch (Exception ignored) { }
                }
                if (cnt == null || cnt == 0) {
                    // 模板也没有小项的组合作单项处理，保证录入界面至少有一行可填
                    jdbc.update("INSERT INTO pe_dept_combo_item (combo_id, visit_no, dept_name, item_name, sort_no)"
                            + " VALUES (?,?,?,?,10)", comboId, c.get("visit"), dept, c.get("combo_name"));
                    cnt = 1;
                }
                jdbc.update("UPDATE pe_dept_combo SET item_count=? WHERE id=?", cnt, comboId);
            }
        } catch (Exception e) {
            log.warn("科室工作项物化失败 {} / {}: {}", visitNo, dept, e.getMessage());
        }
    }

    /**
     * 批量取项目结果模板：item_code → "a|b"（多条用 | 连接）。
     * 数据源只有一处 —— 「主数据 · 体检项目」维护的 dept_result_template（status_flag=1）；
     * 项目没维护就没有，绝不再拼造「正常范围」之类的假模板。
     */
    private Map<String, String> tplMap(Collection<String> itemCodes) {
        Map<String, String> out = new HashMap<>();
        if (itemCodes == null || itemCodes.isEmpty()) return out;
        String placeholders = String.join(",", Collections.nCopies(itemCodes.size(), "?"));
        try {
            List<Map<String, Object>> list = jdbc.queryForList(
                    "SELECT item_code, template_text FROM dept_result_template"
                            + " WHERE status_flag=1 AND IFNULL(template_text,'')<>''"
                            + " AND item_code IN (" + placeholders + ")"
                            + " ORDER BY item_code, sort_no, id", itemCodes.toArray());
            for (Map<String, Object> r : list) {
                String code = s(r.get("item_code"));
                String txt = s(r.get("template_text"));
                if (code.isBlank() || txt.isBlank()) continue;
                out.merge(code, txt, (a, b) -> a + "|" + b);
            }
        } catch (Exception e) {
            log.warn("读取结果模板失败: {}", e.getMessage());
        }
        return out;
    }

    /**
     * 按项目名称挑唯一一条体检项目：同名多条时优先「本组合模板里的编码」→「同科室」→「启用」→「编码最小」，
     * 保证一条快照只对应一条项目，不会因为同名把行数放大。
     */
    private Map<String, Object> pickExamItem(String itemName, String dept, Set<String> preferCodes) {
        try {
            List<Map<String, Object>> list = rows("SELECT item_code, unit, ref_range, default_result, dept_name"
                    + " FROM pe_exam_item WHERE item_name=? ORDER BY item_code", itemName);
            if (list.isEmpty()) return null;
            for (Map<String, Object> m : list) {
                if (preferCodes != null && preferCodes.contains(s(m.get("item_code")))) return m;
            }
            for (Map<String, Object> m : list) {
                if (dept != null && dept.equals(s(m.get("dept_name")))) return m;
            }
            return list.get(0);
        } catch (Exception e) {
            log.warn("匹配体检项目失败 {}: {}", itemName, e.getMessage());
            return null;
        }
    }

    /** 未指定科室时，把该体检号本人全部组合物化（入口默认科室兜底用）。 */
    private void materializeAll(String visitNo) {
        materializeAll(visitNo, 1);
    }

    private void materializeAll(String visitNo, int round) {
        if (visitNo == null || visitNo.isBlank()) return;
        if (round > 1) return; // 复查轮次的组合已随批次创建复制完成
        try {
            List<Map<String, Object>> depts = rows("SELECT DISTINCT oi.dept_name_snapshot AS d FROM pe_order_item oi"
                    + " JOIN pe_exam_order e ON e.order_id=oi.order_id"
                    + " JOIN pe_person p ON p.person_id=e.person_id"
                    + " WHERE p.pe_no=? AND IFNULL(oi.item_type,'2')<>'1' AND IFNULL(oi.dept_name_snapshot,'')<>''", visitNo);
            for (Map<String, Object> m : depts) materialize(visitNo, s(m.get("d")));
        } catch (Exception e) { log.warn("物化全部组合失败: {}", e.getMessage()); }
    }

    /** 科室别名归一：把订单快照里的旧/异写科室名替换为主数据 pe_combo.exec_dept_name 的标准写法。 */
    private void normalizeDeptSnapshot(String dept) {
        try {
            // 别名 -> 标准科室名；按主数据中实际出现的标准名维护
            Map<String, String> alias = new LinkedHashMap<>();
            alias.put("耳鼻咽喉科", "耳鼻喉科");
            alias.put("耳鼻喉科", "耳鼻喉科");
            for (Map.Entry<String, String> e : alias.entrySet()) {
                if (e.getKey().equals(e.getValue())) continue;
                jdbc.update("UPDATE pe_order_item SET dept_name_snapshot=? WHERE item_type='2' AND dept_name_snapshot=?",
                        e.getValue(), e.getKey());
            }
            // 快照科室为空时，回退组合主数据 pe_combo.exec_dept_name 补齐（标准编码写法，走索引）
            jdbc.update("UPDATE pe_order_item oi JOIN pe_combo pc ON pc.combo_code=oi.source_id "
                    + "SET oi.dept_name_snapshot=pc.exec_dept_name "
                    + "WHERE IFNULL(oi.dept_name_snapshot,'')='' AND IFNULL(pc.exec_dept_name,'')<>''");
            // 兼容历史数据里 source_id 写成 pe_combo.id 的行：先按数字过滤再按主键关联，避免整表跨表扫描拖慢刷号
            jdbc.update("UPDATE pe_order_item oi JOIN pe_combo pc ON pc.id=CAST(oi.source_id AS UNSIGNED) "
                    + "SET oi.dept_name_snapshot=pc.exec_dept_name "
                    + "WHERE IFNULL(oi.dept_name_snapshot,'')='' AND oi.source_id REGEXP '^[0-9]+$' "
                    + "  AND IFNULL(pc.exec_dept_name,'')<>''");
        } catch (Exception ignored) { }
    }

    /** 视图一：本科室候检队列 + KPI。 */
    @Operation(summary = "本科室候检队列")
    @GetMapping("/queue")
    public R<?> queue(@RequestParam String dept,
                      @RequestParam(defaultValue = "") String date,
                      @RequestParam(defaultValue = "") String status) {
        if (dept.isBlank()) return R.fail(BizCode.PARAM_ERROR, "缺少科室");
        requireAllowedDept(dept);
        materialize(null, dept);

        // 复查轮次：同一个人在同一科室可能出现初检 + 多次复查，队列按每人每科室的最新轮次展示
        StringBuilder where = new StringBuilder(" WHERE c.dept_name=? AND IFNULL(c.is_deleted,0)=0"
                + " AND IFNULL(c.round_no,1)=(SELECT IFNULL(MAX(r.round_no),1) FROM pe_dept_combo r"
                + "   WHERE r.visit_no=c.visit_no AND r.dept_name=c.dept_name AND IFNULL(r.is_deleted,0)=0)");
        List<Object> args = new ArrayList<>();
        args.add(dept);
        if (!date.isBlank()) { where.append(" AND DATE(p.exam_date)=?"); args.add(date); }

        String having = "";
        if ("待接诊".equals(status)) having = " HAVING SUM(CASE WHEN c.exam_status='0' THEN 1 ELSE 0 END)=COUNT(*)";
        else if ("已完成".equals(status)) having = " HAVING SUM(CASE WHEN c.exam_status IN ('2','3') THEN 1 ELSE 0 END)=COUNT(*)";
        else if ("录入中".equals(status)) having = " HAVING SUM(CASE WHEN c.exam_status IN ('0','2','3') THEN 1 ELSE 0 END)<COUNT(*)";

        String base = "SELECT c.visit_no AS no, MAX(c.person_name) AS name,"
                + " CASE MAX(p.sex_flag) WHEN '2' THEN '女' ELSE '男' END AS sex, MAX(p.age) AS age,"
                + " IFNULL(MAX(p.work_unit),'') AS unit, DATE_FORMAT(MAX(p.exam_date),'%Y-%m-%d') AS day,"
                + " COUNT(*) AS comboCount, SUM(c.done_count) AS doneItems, SUM(c.item_count) AS totalItems,"
                + " SUM(CASE WHEN c.exam_status='3' THEN 1 ELSE 0 END) AS discardCount,"
                + " CASE WHEN SUM(CASE WHEN c.exam_status='0' THEN 1 ELSE 0 END)=COUNT(*) THEN '待接诊'"
                + "   WHEN SUM(CASE WHEN c.exam_status IN ('2','3') THEN 1 ELSE 0 END)=COUNT(*) THEN '已完成'"
                + "   ELSE '录入中' END AS examStatus"
                + " FROM pe_dept_combo c LEFT JOIN pe_person p ON p.person_id=c.person_id"
                + where + " GROUP BY c.visit_no" + having
                + " ORDER BY MAX(p.exam_date) DESC, MAX(c.person_name)";

        List<Map<String, Object>> list = rows(base, args.toArray());
        for (Map<String, Object> m : list) {
            List<Map<String, Object>> cs = rows("SELECT id AS comboId, combo_code AS code, combo_name AS name,"
                    + " item_count AS itemCount, done_count AS doneCount, exam_status AS examStatus, IFNULL(round_no,1) AS roundNo,"
                    + " IFNULL(doctor,'') AS doctor, IFNULL(DATE_FORMAT(exam_time,'%Y-%m-%d %H:%i'),'') AS examTime,"
                    + " IFNULL(discard_reason,'') AS discardReason"
                    + " FROM pe_dept_combo WHERE visit_no=? AND dept_name=? AND IFNULL(is_deleted,0)=0"
                    + " AND IFNULL(round_no,1)=(SELECT IFNULL(MAX(r.round_no),1) FROM pe_dept_combo r"
                    + "   WHERE r.visit_no=? AND r.dept_name=? AND IFNULL(r.is_deleted,0)=0) ORDER BY id",
                    s(m.get("no")), dept, s(m.get("no")), dept);
            for (Map<String, Object> c : cs) c.put("statusText", statusText(s(c.get("examStatus"))));
            m.put("combos", cs);
        }
        Map<String, Object> kpi = new LinkedHashMap<>();
        int waiting = 0, undone = 0, done = 0, discarded = 0;
        for (Map<String, Object> m : list) {
            int total = i(m.get("totalItems"), 0), d = i(m.get("doneItems"), 0);
            undone += Math.max(0, total - d);
            if ("待接诊".equals(s(m.get("examStatus")))) waiting++;
            if ("已完成".equals(s(m.get("examStatus")))) done++;
            discarded += i(m.get("discardCount"), 0);
        }
        kpi.put("waiting", waiting); kpi.put("undone", undone); kpi.put("done", done); kpi.put("discarded", discarded);
        return R.ok(Map.of("records", list, "kpi", kpi, "dept", dept));
    }

    /** 视图二：刷号取人 + 本科室组合项目 + 逐项结果。 */
    @Operation(summary = "刷号取人（本科室组合项目与逐项结果）")
    @GetMapping("/entry")
    public R<?> entry(@RequestParam String no, @RequestParam(required = false) String dept,
                      @RequestParam(required = false) String round) {
        if (no.isBlank()) return R.fail(BizCode.PARAM_ERROR, "缺少体检号或科室");
        // 科室名归一：别名（耳鼻咽喉科）先归一并写回订单快照
        normalizeDeptSnapshot(dept);
        String queryDept = dept == null ? "" : dept.trim();
        requireAllowedDept(queryDept);
        int currentRound = reexamSupport.currentRound(no);
        int rn = round == null || round.isBlank() ? currentRound : Math.max(1, i(round, currentRound));
        if (queryDept.isBlank()) {
            // 未传科室时按本人全部组合返回，前端再按组合所属科室展示
            materializeAll(no, rn);
        } else {
            materialize(no, queryDept, rn);
        }

        List<Map<String, Object>> ps = rows("SELECT p.person_id AS personId, p.pe_no AS no, p.name,"
                + " CASE p.sex_flag WHEN '2' THEN '女' ELSE '男' END AS sex, p.age, p.birthday,"
                + " p.marriage_flag AS marryFlag, IFNULL(p.work_unit,'') AS unit, p.phone,"
                + " DATE_FORMAT(p.exam_date,'%Y-%m-%d') AS day, p.dept_name AS dept,"
                + " (SELECT e.package_name FROM pe_exam_order e WHERE e.person_id=p.person_id ORDER BY e.order_id DESC LIMIT 1) AS cls"
                + " FROM pe_person p WHERE p.pe_no=? AND IFNULL(p.is_deleted,0)=0 ORDER BY p.person_id DESC LIMIT 1", no);
        if (ps.isEmpty()) return R.fail(BizCode.PARAM_NOT_FOUND, "未找到体检号：" + no);
        Map<String, Object> person = new LinkedHashMap<>(ps.get(0));

        List<Map<String, Object>> combos = rows("SELECT id AS comboId, combo_code AS code, combo_name AS name,"
                + " dept_name AS dept, item_count AS itemCount, done_count AS doneCount, exam_status AS examStatus,"
                + " IFNULL(round_no,1) AS roundNo, batch_id AS batchId,"
                + " IFNULL(doctor,'') AS doctor, IFNULL(DATE_FORMAT(exam_time,'%Y-%m-%d %H:%i'),'') AS examTime,"
                + " IFNULL(discard_reason,'') AS discardReason, synced_flag AS syncedFlag,"
                + " IFNULL((SELECT pc.sort_no FROM pe_combo pc WHERE pc.combo_code = pe_dept_combo.combo_code),9999) AS sortNo,"
                + " " + DeptOrder.deptSortSelect("dept_name")
                + " FROM pe_dept_combo WHERE visit_no=? AND IFNULL(round_no,1)=?"
                + (queryDept.isBlank() ? "" : " AND dept_name=?")
                + " AND IFNULL(is_deleted,0)=0 ORDER BY " + DeptOrder.deptSort("dept_name") + ", " + DeptOrder.deptName("dept_name")
                + ", IFNULL((SELECT pc.sort_no FROM pe_combo pc WHERE pc.combo_code = pe_dept_combo.combo_code),9999)"
                + ", " + DeptOrder.comboName("combo_name") + ", id",
                queryDept.isBlank() ? new Object[]{no, rn} : new Object[]{no, rn, queryDept});
        for (Map<String, Object> c : combos) {
            c.put("statusText", statusText(s(c.get("examStatus"))));
            c.put("items", rows("SELECT id AS itemId, item_code AS code, item_name AS name, unit, ref_range AS ref,"
                    + " IFNULL(result_value,'') AS value, IFNULL(hint_level,'') AS hint,"
                    + " IFNULL(prev_value,'') AS last, IFNULL(prev2_value,'') AS last2,"
                    + " IFNULL(origin_value,'') AS originValue, IFNULL(origin_unit,'') AS originUnit,"
                    + " IFNULL(origin_ref,'') AS originRef, IFNULL(origin_hint,'') AS originHint,"
                    + " IFNULL(change_flag,'') AS changeFlag,"
                    + " sort_no AS sortNo"
                    + " FROM pe_dept_combo_item WHERE combo_id=? ORDER BY sort_no, id", c.get("comboId")));
        }
        // 结果模板只认「主数据 · 体检项目」里维护过的（dept_result_template），没维护就是空，前端不弹下拉
        Set<String> tplItemCodes = new LinkedHashSet<>();
        for (Map<String, Object> c : combos) {
            Object its = c.get("items");
            if (!(its instanceof List)) continue;
            for (Object o : (List<?>) its) {
                if (!(o instanceof Map)) continue;
                String code = s(((Map<?, ?>) o).get("code"));
                if (!code.isBlank()) tplItemCodes.add(code);
            }
        }
        Map<String, String> tplByCode = tplMap(tplItemCodes);
        for (Map<String, Object> c : combos) {
            Object its = c.get("items");
            if (!(its instanceof List)) continue;
            for (Object o : (List<?>) its) {
                if (!(o instanceof Map)) continue;
                @SuppressWarnings("unchecked")
                Map<String, Object> item = (Map<String, Object>) o;
                item.put("templates", tplByCode.getOrDefault(s(item.get("code")), ""));
            }
        }
        // 同一轮次内「同科室 + 同组合编码」只保留一条，避免脏数据把同一组合渲染成多张卡
        Map<String, Map<String, Object>> uniq = new LinkedHashMap<>();
        for (Map<String, Object> c : combos) {
            String key = s(c.get("dept")) + "|" + s(c.get("code")).trim();
            Map<String, Object> prev = uniq.get(key);
            if (prev == null) { uniq.put(key, c); continue; }
            if (i(c.get("doneCount"), 0) > i(prev.get("doneCount"), 0)) uniq.put(key, c);
        }
        combos = new ArrayList<>(uniq.values());
        person.put("combos", combos);
        person.put("round", rn);
        person.put("currentRound", currentRound);
        person.put("rounds", reexamSupport.rounds(no));

        List<Map<String, Object>> summary = rows("SELECT summary_text AS summaryText, advice_json AS adviceJson"
                + " FROM dept_result_summary WHERE visit_no=? AND (dept_name=? OR ?='') ORDER BY id DESC LIMIT 1",
                no, queryDept, queryDept);
        person.put("summary", summary.isEmpty() ? "" : s(summary.get(0).get("summaryText")));
        person.put("advice", summary.isEmpty() ? "" : s(summary.get(0).get("adviceJson")));

        List<Map<String, Object>> diag = rows("SELECT diag_code AS code, diag_result AS txt, IFNULL(dept_name,'') AS dept"
                + " FROM kb_diagnosis WHERE IFNULL(is_deleted,0)=0 AND (dept_name IS NULL OR dept_name='' OR dept_name LIKE ?)"
                + " ORDER BY sort_no, id LIMIT 50", "%" + dept + "%");
        person.put("diagLib", diag);
        return R.ok(person);
    }

    /**
     * 按诊断生成科室小结：把「医生建议」里的诊断交给后端，
     * 只按诊断名称拼出可直接写进报告「科室小结」章节的文本（不带诊断库的建议文，避免小结过长）。
     */
    @Operation(summary = "按诊断生成科室小结")
    @PostMapping("/summary/by-diagnosis")
    public R<Map<String, Object>> summaryByDiagnosis(@RequestBody Map<String, Object> body) {
        String no = s(body.get("no")).trim();
        String dept = s(body.get("dept")).trim();
        String label = dept.isEmpty() ? "本科室" : dept;
        List<?> raw = body.get("diags") instanceof List<?> l ? l : Collections.emptyList();

        List<String> names = new ArrayList<>();
        for (Object o : raw) {
            if (!(o instanceof Map<?, ?> m)) continue;
            String code = s(m.get("code")).trim();
            String txt = s(m.get("txt")).trim();
            if (code.isEmpty() && txt.isEmpty()) continue;
            // 「未见明显异常」这类占位诊断不参与生成，避免小结自相矛盾
            if (txt.contains("未见明显异常")) continue;
            if (!txt.isEmpty() && !names.contains(txt)) names.add(txt);
        }
        if (names.isEmpty()) {
            Map<String, Object> empty = new LinkedHashMap<>();
            empty.put("summary", label + "：本次检查未见明显异常。");
            empty.put("diagCount", 0);
            return R.ok(empty);
        }

        String summary = label + "：" + String.join("、", names) + "。";
        log.info("[DEPT-EXAM] summary-by-diag no={} dept={} diags={} len={}", no, dept, names.size(), summary.length());

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("summary", summary);
        out.put("diagCount", names.size());
        return R.ok(out);
    }

    private static String statusText(String st) {
        return switch (st) {
            case "1" -> "在检";
            case "2" -> "已检";
            case "3" -> "弃检";
            default -> "未检";
        };
    }

    /** 视图二：逐项保存（暂存，状态推进到「在检」）。 */
    @Operation(summary = "组合项目逐项保存（暂存）")
    @PostMapping("/entry/save")
    @Transactional(rollbackFor = Exception.class)
    public R<?> save(@RequestBody Map<String, Object> body) {
        String no = s(body.get("no")), dept = s(body.get("dept")), comboId = s(body.get("comboId"));
        if (no.isEmpty() || dept.isEmpty() || comboId.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "缺少体检号、科室或组合项目");
        List<Map<String, Object>> cs = rows("SELECT id FROM pe_dept_combo WHERE id=? AND visit_no=? AND dept_name=?", comboId, no, dept);
        if (cs.isEmpty()) return R.fail(BizCode.PARAM_NOT_FOUND, "组合项目不存在：" + comboId);

        List<?> values = body.get("values") instanceof List<?> l ? l : Collections.emptyList();
        // 初检不判定变化（没有「原值」概念），只有复查轮次才写 change_flag
        int comboRound = 1;
        try {
            Integer rr = jdbc.queryForObject("SELECT IFNULL(round_no,1) FROM pe_dept_combo WHERE id=?", Integer.class, comboId);
            if (rr != null) comboRound = rr;
        } catch (Exception ignore) { }
        int saved = 0;
        for (Object o : values) {
            if (!(o instanceof Map<?, ?> raw)) continue;
            @SuppressWarnings("unchecked") Map<String, Object> v = (Map<String, Object>) raw;
            String itemId = s(v.get("itemId"));
            // 复查轮次：保存时按登记时快照的原值判定「转阴/好转/无变化/加重/新增异常」
            String flag = comboRound > 1 ? changeFlagOf(comboId, itemId, s(v.get("name")), s(v.get("value")), s(v.get("hint"))) : null;
            if (itemId.isEmpty()) {
                String name = s(v.get("name"));
                if (name.isEmpty()) continue;
                jdbc.update("UPDATE pe_dept_combo_item SET result_value=?, hint_level=?, change_flag=? WHERE combo_id=? AND item_name=?",
                        s(v.get("value")), s(v.get("hint")), flag, comboId, name);
            } else {
                jdbc.update("UPDATE pe_dept_combo_item SET result_value=?, hint_level=?, change_flag=? WHERE id=? AND combo_id=?",
                        s(v.get("value")), s(v.get("hint")), flag, itemId, comboId);
            }
            saved++;
        }
        int done = recount(comboId);
        // 体检日期口径：第一个项目录入结果（保存有值）当天回填一次，已有日期不再改
        if (saved > 0) examDateService.ensureToday(no);
        jdbc.update("UPDATE pe_dept_combo SET done_count=?, exam_status=CASE WHEN exam_status='0' THEN '1' ELSE exam_status END,"
                + " doctor=? WHERE id=?", done, operator(), comboId);

        if (body.get("summary") != null || body.get("advice") != null) {
            upsertSummary(no, dept, s(body.get("summary")), s(body.get("advice")));
        }
        return R.ok(Map.of("comboId", comboId, "saved", saved, "doneCount", done));
    }

    /** 读该行的原值快照并判定变化（无原值时按「新增异常 / 无」处理）。 */
    private String changeFlagOf(String comboId, String itemId, String itemName, String value, String hint) {
        if (value == null || value.isBlank()) return null;
        try {
            List<Map<String, Object>> ls = itemId.isEmpty()
                    ? rows("SELECT IFNULL(origin_value,'') ov, IFNULL(origin_hint,'') oh, IFNULL(origin_ref,'') oref,"
                            + " IFNULL(ref_range,'') ref FROM pe_dept_combo_item WHERE combo_id=? AND item_name=? LIMIT 1",
                            comboId, itemName)
                    : rows("SELECT IFNULL(origin_value,'') ov, IFNULL(origin_hint,'') oh, IFNULL(origin_ref,'') oref,"
                            + " IFNULL(ref_range,'') ref FROM pe_dept_combo_item WHERE combo_id=? AND id=? LIMIT 1",
                            comboId, itemId);
            if (ls.isEmpty()) return null;
            Map<String, Object> r = ls.get(0);
            return reexamSupport.changeFlag(value, hint, s(r.get("ov")), s(r.get("oh")), s(r.get("oref")), s(r.get("ref")));
        } catch (Exception e) {
            log.warn("变化判定失败 {}: {}", comboId, e.getMessage());
            return null;
        }
    }

    private int recount(String comboId) {        try {
            Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM pe_dept_combo_item WHERE combo_id=? AND result_value IS NOT NULL"
                    + " AND TRIM(result_value)<>''", Integer.class, comboId);
            return n == null ? 0 : n;
        } catch (Exception e) { return 0; }
    }

    private void upsertSummary(String no, String dept, String summary, String advice) {
        List<Map<String, Object>> old = rows("SELECT id FROM dept_result_summary WHERE visit_no=? AND dept_name=?"
                + " AND IFNULL(combo_name,'')='' ORDER BY id DESC LIMIT 1", no, dept);
        if (old.isEmpty()) {
            jdbc.update("INSERT INTO dept_result_summary (visit_no, dept_name, combo_name, summary_text, advice_json, operator)"
                    + " VALUES (?,?,?,?,?,?)", no, dept, "", summary, advice, operator());
        } else {
            jdbc.update("UPDATE dept_result_summary SET summary_text=?, advice_json=?, operator=? WHERE id=?",
                    summary, advice, operator(), old.get(0).get("id"));
        }
    }

    /** 视图二：提交（组合项目置「已检」）。 */
    @Operation(summary = "提交组合项目（置已检）")
    @PostMapping("/entry/submit")
    @Transactional(rollbackFor = Exception.class)
    public R<?> submit(@RequestBody Map<String, Object> body) {
        String no = s(body.get("no")), dept = s(body.get("dept")), comboId = s(body.get("comboId"));
        if (comboId.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "缺少组合项目");
        List<Map<String, Object>> cs = rows("SELECT id, exam_status FROM pe_dept_combo WHERE id=? AND visit_no=?", comboId, no);
        if (cs.isEmpty()) return R.fail(BizCode.PARAM_NOT_FOUND, "组合项目不存在：" + comboId);
        if ("3".equals(s(cs.get(0).get("exam_status")))) return R.fail(BizCode.BIZ_ERROR, "已弃检的组合项目不能提交，请先撤销弃检");
        int done = recount(comboId);
        // 体检日期口径：科室提交（已录入结果）当天回填一次
        examDateService.ensureToday(no);
        jdbc.update("UPDATE pe_dept_combo SET exam_status='2', done_count=?, doctor=?, exam_time=? WHERE id=?",
                done, operator(), now(), comboId);
        if (body.get("summary") != null || body.get("advice") != null) {
            upsertSummary(no, dept, s(body.get("summary")), s(body.get("advice")));
        }
        return R.ok(Map.of("comboId", comboId, "examStatus", "2", "doneCount", done));
    }

    /** 视图二：弃检（必须填理由）。 */
    @Operation(summary = "弃检")
    @PostMapping("/entry/discard")
    @Transactional(rollbackFor = Exception.class)
    public R<?> discard(@RequestBody Map<String, Object> body) {
        String comboId = s(body.get("comboId"));
        String reason = s(body.get("reason")).trim();
        if (comboId.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "缺少组合项目");
        if (reason.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "弃检必须填写理由");
        int n = jdbc.update("UPDATE pe_dept_combo SET exam_status='3', discard_reason=?, doctor=?, exam_time=? WHERE id=?",
                reason, operator(), now(), comboId);
        if (n == 0) return R.fail(BizCode.PARAM_NOT_FOUND, "组合项目不存在：" + comboId);
        return R.ok(Map.of("comboId", comboId, "examStatus", "3", "reason", reason));
    }

    /** 视图二/三：撤销弃检。 */
    @Operation(summary = "撤销弃检")
    @PostMapping("/entry/undo-discard")
    @Transactional(rollbackFor = Exception.class)
    public R<?> undoDiscard(@RequestBody Map<String, Object> body) {
        String comboId = s(body.get("comboId"));
        if (comboId.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "缺少组合项目");
        int n = jdbc.update("UPDATE pe_dept_combo SET exam_status='0', discard_reason=NULL WHERE id=? AND exam_status='3'", comboId);
        if (n == 0) return R.fail(BizCode.BIZ_ERROR, "该组合项目不是弃检状态，无法撤销");
        return R.ok(Map.of("comboId", comboId, "examStatus", "0"));
    }

    /** 视图三：已检 / 弃检台账 + 逐项结果。 */
    @Operation(summary = "本科室已检 / 弃检台账")
    @GetMapping("/ledger")
    public R<?> ledger(@RequestParam String dept,
                       @RequestParam(defaultValue = "") String date,
                       @RequestParam(defaultValue = "") String status) {
        requireAllowedDept(dept);
        materialize(null, dept);
        StringBuilder where = new StringBuilder(" WHERE c.dept_name=? AND IFNULL(c.is_deleted,0)=0"
                + " AND c.exam_status IN ('2','3')");
        List<Object> args = new ArrayList<>();
        args.add(dept);
        if (!date.isBlank()) { where.append(" AND DATE(c.exam_time)=?"); args.add(date); }
        if ("已检".equals(status)) where.append(" AND c.exam_status='2'");
        if ("弃检".equals(status)) where.append(" AND c.exam_status='3'");

        List<Map<String, Object>> list = rows("SELECT c.id AS comboId, c.visit_no AS no, c.person_name AS name,"
                + " c.combo_name AS name2, c.dept_name AS dept, c.item_count AS itemCount, c.done_count AS doneCount,"
                + " c.exam_status AS examStatus, IFNULL(c.doctor,'') AS doctor,"
                + " IFNULL(DATE_FORMAT(c.exam_time,'%Y-%m-%d %H:%i'),'') AS examTime,"
                + " IFNULL(c.discard_reason,'') AS discardReason, c.synced_flag AS syncedFlag"
                + " FROM pe_dept_combo c" + where + " ORDER BY c.exam_time DESC, c.id DESC LIMIT 500", args.toArray());
        for (Map<String, Object> m : list) {
            m.put("statusText", statusText(s(m.get("examStatus"))));
            m.put("items", rows("SELECT item_code AS code, item_name AS name, unit, ref_range AS ref,"
                    + " IFNULL(result_value,'') AS value, IFNULL(hint_level,'') AS hint, IFNULL(prev_value,'') AS last"
                    + " FROM pe_dept_combo_item WHERE combo_id=? ORDER BY sort_no, id", m.get("comboId")));
        }
        Map<String, Object> kpi = new LinkedHashMap<>();
        kpi.put("done", list.stream().filter(m -> "2".equals(s(m.get("examStatus")))).count());
        kpi.put("discarded", list.stream().filter(m -> "3".equals(s(m.get("examStatus")))).count());
        kpi.put("abnormal", list.stream().filter(m -> s(m.get("items")).contains("H")).count());
        return R.ok(Map.of("records", list, "kpi", kpi, "dept", dept));
    }

    /** 视图三：删除记录（软删）。 */
    @Operation(summary = "删除台账记录")
    @PostMapping("/ledger/delete")
    @Transactional(rollbackFor = Exception.class)
    public R<?> deleteLedger(@RequestBody Map<String, Object> body) {
        String comboId = s(body.get("comboId"));
        if (comboId.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "缺少记录ID");
        int n = jdbc.update("UPDATE pe_dept_combo SET is_deleted=1 WHERE id=?", comboId);
        if (n == 0) return R.fail(BizCode.PARAM_NOT_FOUND, "记录不存在：" + comboId);
        return R.ok(Map.of("comboId", comboId, "deleted", n));
    }

    /** 视图三：同步总检。 */
    @Operation(summary = "同步总检")
    @PostMapping("/ledger/sync")
    @Transactional(rollbackFor = Exception.class)
    public R<?> sync(@RequestBody Map<String, Object> body) {
        String no = s(body.get("no")), dept = s(body.get("dept"));
        if (no.isEmpty() || dept.isBlank()) return R.fail(BizCode.PARAM_ERROR, "缺少体检号或科室");
        int n = jdbc.update("UPDATE pe_dept_combo SET synced_flag=1 WHERE visit_no=? AND dept_name=?"
                + " AND exam_status='2' AND IFNULL(is_deleted,0)=0", no, dept);
        return R.ok(Map.of("no", no, "dept", dept, "synced", n));
    }
}



