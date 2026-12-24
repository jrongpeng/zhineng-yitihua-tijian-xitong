package com.hms.admin.controller;

import com.hms.common.core.BizCode;
import com.hms.common.core.R;
import com.hms.security.context.LoginUser;
import com.hms.security.context.LoginUserContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.stream.Collectors;

/**
 * 操作人员主数据（主数据管理 → 操作人员）。
 *
 * <p>字段：工号、姓名、角色、权限、体检科室、可检科室、签名、折扣权限。
 * 表 md_operator 由启动自举 {@code operator-upgrade.sql} 幂等创建。</p>
 *
 * @author hms
 */
@RestController
@RequestMapping("/admin/v2/md/operator")
@Tag(name = "操作人员主数据", description = "操作人员分页/详情/保存/删除/启停/下拉选项")
public class OperatorController {

    private static final Logger log = LoggerFactory.getLogger(OperatorController.class);

    private final JdbcTemplate jdbc;
    private final PasswordEncoder passwordEncoder;

    public OperatorController(JdbcTemplate jdbc, PasswordEncoder passwordEncoder) {
        this.jdbc = jdbc;
        this.passwordEncoder = passwordEncoder;
    }

    /** 启动时幂等建表并灌入演示数据。 */
    @PostConstruct
    public void bootstrap() {
        try {
            ClassPathResource res = new ClassPathResource("operator-upgrade.sql");
            String text = new String(res.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            List<String> statements = Arrays.stream(text.split(";"))
                    .map(x -> x.replaceAll("(?m)^\\s*--.*$", "").trim())
                    .filter(x -> !x.isEmpty()).collect(Collectors.toList());
            int ok = 0;
            for (String stmt : statements) {
                try { jdbc.execute(stmt); ok++; }
                catch (Exception e) { log.warn("[OPERATOR-DDL] 跳过: {}", e.getMessage()); }
            }
            log.info("[OPERATOR-DDL] 操作人员表就绪，执行 {}/{} 条语句", ok, statements.size());
        } catch (Exception e) {
            log.warn("[OPERATOR-DDL] 自举失败（可手动执行 sql/operator-upgrade.sql）: {}", e.getMessage());
        }
    }

    // ------------------------------------------------------------------ 下拉选项

    @Operation(summary = "操作人员表单下拉选项：角色/权限/体检科室/角色默认权限")
    @GetMapping("/options")
    public R<?> options() {
        List<Map<String, Object>> roles = jdbc.queryForList(
                "SELECT id AS roleId, role_code AS roleCode, role_name AS roleName FROM sys_role "
                        + "WHERE IFNULL(status,1)=1 AND IFNULL(is_deleted,0)=0 ORDER BY id");
        List<Map<String, Object>> permissions = jdbc.queryForList(
                "SELECT menu_code AS code, menu_name AS name FROM sys_menu "
                        + "WHERE menu_code IS NOT NULL AND menu_code LIKE '%:%' ORDER BY id");
        Map<String, List<String>> rolePermissions = new LinkedHashMap<>();
        for (Map<String, Object> r : roles) {
            String roleCode = str(r.get("roleCode"));
            List<String> codes = jdbc.queryForList(
                    "SELECT m.menu_code FROM sys_role_menu rm JOIN sys_menu m ON m.id = rm.menu_id "
                            + "WHERE rm.role_id = ? AND m.menu_code LIKE '%:%' ORDER BY m.id",
                    String.class, r.get("roleId"));
            rolePermissions.put(roleCode, codes);
        }
        List<Map<String, Object>> examDepts = jdbc.queryForList(
                "SELECT dept_code AS code, dept_name AS name FROM pe_exam_dept "
                        + "WHERE IFNULL(status_flag,1)=1 ORDER BY sort_no, id");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("roles", roles);
        out.put("permissions", permissions);
        out.put("rolePermissions", rolePermissions);
        out.put("examDepts", examDepts);
        return R.ok(out);
    }

    // ------------------------------------------------------------------ 分页 / 详情

    @Operation(summary = "操作人员分页查询")
    @GetMapping("/page")
    public R<?> page(@RequestParam(required = false, defaultValue = "1") int current,
                     @RequestParam(required = false, defaultValue = "20") int size,
                     @RequestParam(required = false) String keyword,
                     @RequestParam(required = false) String roleCode,
                     @RequestParam(required = false) String examDeptCode,
                     @RequestParam(required = false) String statusFlag) {
        StringBuilder where = new StringBuilder(" WHERE 1=1 ");
        List<Object> args = new ArrayList<>();
        String kw = trim(keyword);
        if (!kw.isEmpty()) {
            where.append(" AND (operator_code LIKE ? OR operator_name LIKE ? OR IFNULL(phone,'') LIKE ? OR IFNULL(remark,'') LIKE ?) ");
            args.add("%" + kw + "%"); args.add("%" + kw + "%"); args.add("%" + kw + "%"); args.add("%" + kw + "%");
        }
        if (!trim(roleCode).isEmpty()) { where.append(" AND role_code=? "); args.add(roleCode.trim()); }
        if (!trim(examDeptCode).isEmpty()) { where.append(" AND exam_dept_code=? "); args.add(examDeptCode.trim()); }
        if (!trim(statusFlag).isEmpty()) { where.append(" AND status_flag=? "); args.add(Integer.parseInt(statusFlag.trim())); }

        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM md_operator" + where, Long.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(Math.max(0, (current - 1) * Math.min(100, Math.max(1, size))));
        pageArgs.add(Math.min(100, Math.max(1, size)));
        List<Map<String, Object>> records = jdbc.queryForList(
                "SELECT operator_id AS operatorId, operator_code AS operatorCode, operator_name AS operatorName, "
                        + "phone, (CASE WHEN password IS NOT NULL AND password<>'' THEN 1 ELSE 0 END) AS passwordSet, "
                        + "role_id AS roleId, role_code AS roleCode, role_name AS roleName, "
                        + "permission_codes AS permissionCodes, "
                        + "exam_dept_code AS examDeptCode, exam_dept_name AS examDeptName, "
                        + "inspect_dept_codes AS inspectDeptCodes, inspect_dept_names AS inspectDeptNames, "
                        + "signature, discount_flag AS discountFlag, discount_rate AS discountRate, "
                        + "status_flag AS statusFlag, sort_no AS sortNo, remark, "
                        + "create_time AS createTime, update_time AS updateTime "
                        + "FROM md_operator" + where
                        + " ORDER BY sort_no ASC, operator_id DESC LIMIT ?,?", pageArgs.toArray());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("records", records);
        out.put("total", total == null ? 0 : total);
        out.put("current", current);
        out.put("size", size);
        return R.ok(out);
    }

    @Operation(summary = "操作人员详情")
    @GetMapping("/detail")
    public R<?> detail(@RequestParam String operatorId) {
        Long id = parseId(operatorId);
        if (id == null) return R.fail(BizCode.PARAM_ERROR, "操作人员ID不合法");
        List<Map<String, Object>> rs = jdbc.queryForList(
                "SELECT operator_id AS operatorId, operator_code AS operatorCode, operator_name AS operatorName, "
                        + "phone, (CASE WHEN password IS NOT NULL AND password<>'' THEN 1 ELSE 0 END) AS passwordSet, "
                        + "role_id AS roleId, role_code AS roleCode, role_name AS roleName, "
                        + "permission_codes AS permissionCodes, "
                        + "exam_dept_code AS examDeptCode, exam_dept_name AS examDeptName, "
                        + "inspect_dept_codes AS inspectDeptCodes, inspect_dept_names AS inspectDeptNames, "
                        + "signature, discount_flag AS discountFlag, discount_rate AS discountRate, "
                        + "status_flag AS statusFlag, sort_no AS sortNo, remark "
                        + "FROM md_operator WHERE operator_id=?", id);
        if (rs.isEmpty()) return R.fail(BizCode.PARAM_NOT_FOUND, "操作人员不存在");
        return R.ok(rs.get(0));
    }

    // ------------------------------------------------------------------ 保存 / 删除 / 启停

    @Operation(summary = "新增/修改操作人员")
    @PostMapping("/save")
    @Transactional(rollbackFor = Exception.class)
    public R<?> save(@RequestBody Map<String, Object> body) {
        Long id = parseId(str(body.get("operatorId")));
        String code = trim(str(body.get("operatorCode")));
        String name = trim(str(body.get("operatorName")));
        if (code.isEmpty()) return fieldError("operatorCode", "工号不能为空");
        if (code.length() > 32) return fieldError("operatorCode", "工号不能超过 32 位");
        if (name.isEmpty()) return fieldError("operatorName", "姓名不能为空");
        if (name.length() > 64) return fieldError("operatorName", "姓名不能超过 64 字");

        // 手机号（选填，填写时校验 11 位手机号格式）
        String phone = trim(str(body.get("phone")));
        if (!phone.isEmpty() && !phone.matches("^1[3-9]\\d{9}$")) return fieldError("phone", "手机号格式不正确（11 位手机号）");
        // 密码（选填；新增为空表示不设置，编辑为空表示保持原密码不变；提供时 6-32 位并 BCrypt 加密）
        String rawPassword = trim(str(body.get("password")));
        if (!rawPassword.isEmpty() && (rawPassword.length() < 6 || rawPassword.length() > 32)) {
            return fieldError("password", "密码长度应为 6-32 位");
        }
        String passwordHash = rawPassword.isEmpty() ? null : passwordEncoder.encode(rawPassword);

        String roleCode = trim(str(body.get("roleCode")));
        if (roleCode.isEmpty()) return fieldError("roleCode", "请选择角色");
        List<Map<String, Object>> roleRows = jdbc.queryForList(
                "SELECT id, role_code, role_name FROM sys_role WHERE role_code=? AND IFNULL(is_deleted,0)=0", roleCode);
        if (roleRows.isEmpty()) return fieldError("roleCode", "角色不存在或已停用");
        Map<String, Object> role = roleRows.get(0);

        // 工号唯一（排除自身）
        List<Object> dupArgs = new ArrayList<>();
        dupArgs.add(code);
        String dupSql = "SELECT COUNT(*) FROM md_operator WHERE operator_code=?";
        if (id != null) { dupSql += " AND operator_id<>?"; dupArgs.add(id); }
        Long dup = jdbc.queryForObject(dupSql, Long.class, dupArgs.toArray());
        if (dup != null && dup > 0) return fieldError("operatorCode", "工号已存在");

        if (id != null) {
            Long exists = jdbc.queryForObject("SELECT COUNT(*) FROM md_operator WHERE operator_id=?", Long.class, id);
            if (exists == null || exists == 0) return R.fail(BizCode.PARAM_NOT_FOUND, "操作人员不存在");
        }

        // 体检科室
        String examDeptCode = trim(str(body.get("examDeptCode")));
        String examDeptName = "";
        if (!examDeptCode.isEmpty()) {
            List<Map<String, Object>> d = jdbc.queryForList(
                    "SELECT dept_code, dept_name FROM pe_exam_dept WHERE dept_code=?", examDeptCode);
            if (d.isEmpty()) return fieldError("examDeptCode", "体检科室不存在");
            examDeptName = str(d.get(0).get("dept_name"));
        }

        // 可检科室（多选）
        List<String> inspectCodes = toList(body.get("inspectDeptCodes"));
        List<String> inspectNames = new ArrayList<>();
        for (String c : inspectCodes) {
            List<Map<String, Object>> d = jdbc.queryForList(
                    "SELECT dept_name FROM pe_exam_dept WHERE dept_code=?", c);
            if (d.isEmpty()) return fieldError("inspectDeptCodes", "可检科室不存在：" + c);
            inspectNames.add(str(d.get(0).get("dept_name")));
        }

        // 权限（多选，校验必须是 sys_menu 中存在的 menu_code）
        List<String> perms = toList(body.get("permissionCodes"));
        if (!perms.isEmpty()) {
            String in = String.join(",", Collections.nCopies(perms.size(), "?"));
            List<String> valid = jdbc.queryForList(
                    "SELECT menu_code FROM sys_menu WHERE menu_code IN (" + in + ")", String.class, perms.toArray());
            if (valid.size() != new HashSet<>(perms).size()) {
                return fieldError("permissionCodes", "存在无效的权限标识");
            }
        }

        // 折扣权限
        int discountFlag = toInt(body.get("discountFlag"), 0);
        if (discountFlag != 0 && discountFlag != 1) return fieldError("discountFlag", "折扣权限取值不合法");
        double discountRate = toDouble(body.get("discountRate"), 100.0);
        if (discountRate < 0 || discountRate > 100) return fieldError("discountRate", "最高折扣率范围为 0-100");
        int statusFlag = toInt(body.get("statusFlag"), 1);
        if (statusFlag != 0 && statusFlag != 1) return fieldError("statusFlag", "状态取值不合法");
        int sortNo = toInt(body.get("sortNo"), 10);
        String remark = trim(str(body.get("remark")));
        if (remark.length() > 255) return fieldError("remark", "备注不能超过 255 字");
        String signature = str(body.get("signature"));
        if (signature.length() > 1_000_000) return fieldError("signature", "签名内容过大，请压缩后重试");
        String operator = currentUsername();

        if (id == null) {
            jdbc.update("INSERT INTO md_operator (operator_code, operator_name, phone, password, role_id, role_code, role_name, "
                            + "permission_codes, exam_dept_code, exam_dept_name, inspect_dept_codes, inspect_dept_names, "
                            + "signature, discount_flag, discount_rate, status_flag, sort_no, remark, create_by, update_by) "
                            + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    code, name, phone.isEmpty() ? null : phone, passwordHash, role.get("id"), roleCode, str(role.get("role_name")),
                    String.join(",", new ArrayList<>(new LinkedHashSet<>(perms))),
                    examDeptCode.isEmpty() ? null : examDeptCode, examDeptName.isEmpty() ? null : examDeptName,
                    String.join(",", inspectCodes), String.join(",", inspectNames),
                    signature.isEmpty() ? null : signature, discountFlag, discountRate, statusFlag, sortNo,
                    remark.isEmpty() ? null : remark, operator, operator);
            Long newId = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("operatorId", newId);
            out.put("operatorCode", code);
            return R.ok(out);
        }
        jdbc.update("UPDATE md_operator SET operator_code=?, operator_name=?, phone=?, password=COALESCE(?, password), "
                        + "role_id=?, role_code=?, role_name=?, "
                        + "permission_codes=?, exam_dept_code=?, exam_dept_name=?, inspect_dept_codes=?, inspect_dept_names=?, "
                        + "signature=?, discount_flag=?, discount_rate=?, status_flag=?, sort_no=?, remark=?, update_by=? "
                        + "WHERE operator_id=?",
                code, name, phone.isEmpty() ? null : phone, passwordHash, role.get("id"), roleCode, str(role.get("role_name")),
                String.join(",", new ArrayList<>(new LinkedHashSet<>(perms))),
                examDeptCode.isEmpty() ? null : examDeptCode, examDeptName.isEmpty() ? null : examDeptName,
                String.join(",", inspectCodes), String.join(",", inspectNames),
                signature.isEmpty() ? null : signature, discountFlag, discountRate, statusFlag, sortNo,
                remark.isEmpty() ? null : remark, operator, id);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("operatorId", id);
        out.put("operatorCode", code);
        return R.ok(out);
    }

    @Operation(summary = "删除操作人员")
    @PostMapping("/delete")
    @Transactional(rollbackFor = Exception.class)
    public R<?> delete(@RequestBody Map<String, Object> body) {
        Long id = parseId(str(body.get("operatorId")));
        if (id == null) return R.fail(BizCode.PARAM_ERROR, "操作人员ID不合法");
        Long exists = jdbc.queryForObject("SELECT COUNT(*) FROM md_operator WHERE operator_id=?", Long.class, id);
        if (exists == null || exists == 0) return R.fail(BizCode.PARAM_NOT_FOUND, "操作人员不存在");
        jdbc.update("DELETE FROM md_operator WHERE operator_id=?", id);
        return R.ok(true);
    }

    @Operation(summary = "操作人员启停")
    @PostMapping("/status")
    @Transactional(rollbackFor = Exception.class)
    public R<?> status(@RequestBody Map<String, Object> body) {
        Long id = parseId(str(body.get("operatorId")));
        if (id == null) return R.fail(BizCode.PARAM_ERROR, "操作人员ID不合法");
        int flag = toInt(body.get("statusFlag"), 1);
        if (flag != 0 && flag != 1) return R.fail(BizCode.PARAM_ERROR, "状态取值不合法");
        int n = jdbc.update("UPDATE md_operator SET status_flag=?, update_by=? WHERE operator_id=?",
                flag, currentUsername(), id);
        if (n == 0) return R.fail(BizCode.PARAM_NOT_FOUND, "操作人员不存在");
        return R.ok(true);
    }

    // ------------------------------------------------------------------ 工具方法

    private static R<?> fieldError(String field, String message) {
        Map<String, Object> errs = new LinkedHashMap<>();
        errs.put(field, message);
        R<Map<String, Object>> r = R.fail(BizCode.PARAM_ERROR, message);
        r.setData(errs);
        return r;
    }

    private static String str(Object o) { return o == null ? "" : String.valueOf(o); }

    private static String trim(String s) { return s == null ? "" : s.trim(); }

    private static Long parseId(String s) {
        try {
            String t = trim(s);
            if (t.isEmpty()) return null;
            return Long.valueOf(t);
        } catch (Exception e) { return null; }
    }

    private static int toInt(Object o, int def) {
        try {
            if (o == null || str(o).trim().isEmpty()) return def;
            if (o instanceof Number) return ((Number) o).intValue();
            return Integer.parseInt(str(o).trim());
        } catch (Exception e) { return def; }
    }

    private static double toDouble(Object o, double def) {
        try {
            if (o == null || str(o).trim().isEmpty()) return def;
            if (o instanceof Number) return ((Number) o).doubleValue();
            return Double.parseDouble(str(o).trim());
        } catch (Exception e) { return def; }
    }

    /** 兼容前端传数组（List）或逗号分隔字符串。 */
    private static List<String> toList(Object o) {
        List<String> out = new ArrayList<>();
        if (o == null) return out;
        if (o instanceof Collection) {
            for (Object x : (Collection<?>) o) {
                String v = trim(str(x));
                if (!v.isEmpty()) out.add(v);
            }
        } else {
            for (String part : str(o).split(",")) {
                String v = part.trim();
                if (!v.isEmpty()) out.add(v);
            }
        }
        return out;
    }

    private static String currentUsername() {
        try {
            LoginUser u = LoginUserContext.get();
            if (u != null && u.getUsername() != null && !u.getUsername().isEmpty()) return u.getUsername();
        } catch (Exception ignored) { }
        return "system";
    }
}
