package com.hms.admin.controller;

import com.hms.common.core.BizCode;
import com.hms.common.core.R;
import com.hms.common.exception.BizException;
import com.hms.common.util.SnowflakeIdWorker;
import com.hms.security.context.LoginUser;
import com.hms.security.context.LoginUserContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.PostConstruct;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

/**
 * 用户 / 角色 / 功能权限 / 数据权限管理（P1-5）。
 *
 * <p>权限链路：{@code sys_user → sys_user_role → sys_role_menu → sys_menu.menu_code}，
 * 登录时 LoginService 汇总 menu_code 写入 JWT 的 permissions，前端按 meta.perms 校验；
 * 数据权限链路：{@code sys_user_data_scope}（data_level 1完整/2仅项目结果/3不可查看，
 * scope_type 1全院/2指定院区/3指定科室，scope_ids 逗号分隔，支持临时授权时间窗）。</p>
 *
 * @author hms
 */
@Slf4j
@Tag(name = "用户与权限", description = "用户、角色、功能权限、数据权限")
@RestController
@RequestMapping("/admin/v2/system")
public class SystemUserController {

    private static final long DEFAULT_INSTITUTION = 1000000000000000001L;
    private static final String DEFAULT_PASSWORD = "123456";
    /** 内置角色编码：允许改名称/授权，不允许改编码与删除 */
    private static final Set<String> BUILT_IN_ROLES = Set.of(
            "ADMIN", "FRONT_DESK", "DOCTOR", "HEALTH_MANAGER", "SERVICE", "ENT_ADMIN");

    private final JdbcTemplate jdbc;
    private final PasswordEncoder passwordEncoder;
    private final SnowflakeIdWorker idWorker = new SnowflakeIdWorker();

    public SystemUserController(JdbcTemplate jdbc, PasswordEncoder passwordEncoder) {
        this.jdbc = jdbc;
        this.passwordEncoder = passwordEncoder;
    }

    /**
     * 启动自举：补齐内置角色与管理员全量授权（幂等）。
     */
    @PostConstruct
    public void bootstrap() {
        try {
            org.springframework.core.io.Resource res = new ClassPathResource("system-auth-upgrade.sql");
            if (!res.exists()) {
                log.info("[AUTH-DDL] 未找到 system-auth-upgrade.sql，跳过");
                return;
            }
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(res.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                boolean first = true;
                while ((line = br.readLine()) != null) {
                    if (first && line.startsWith("\uFEFF")) {
                        line = line.substring(1);
                    }
                    first = false;
                    sb.append(line).append('\n');
                }
            }
            int ok = 0;
            int total = 0;
            for (String stmt : sb.toString().split(";")) {
                String s = stmt.trim();
                if (s.isEmpty()) {
                    continue;
                }
                StringBuilder buf = new StringBuilder();
                for (String sline : s.split("\n")) {
                    if (sline.trim().startsWith("--")) {
                        continue;
                    }
                    buf.append(sline).append('\n');
                }
                String sql = buf.toString().trim();
                if (sql.isEmpty()) {
                    continue;
                }
                total++;
                try {
                    jdbc.execute(sql);
                    ok++;
                } catch (Exception e) {
                    log.warn("[AUTH-DDL] 语句执行失败: {} | {}", e.getMessage(), sql);
                }
            }
            log.info("[AUTH-DDL] 权限初始数据就绪，执行 {}/{} 条语句", ok, total);
        } catch (Exception e) {
            log.warn("[AUTH-DDL] 自举异常: {}", e.getMessage());
        }
    }

    // ==================== 看板 ====================

    /**
     * 权限总览：用户数、启用数、锁定数、角色数、功能点数、数据权限覆盖人数、临时授权有效数。
     */
    @GetMapping("/overview")
    @Operation(summary = "权限总览")
    public R<Map<String, Object>> overview() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("users", count("SELECT COUNT(*) FROM sys_user WHERE is_deleted = 0"));
        m.put("activeUsers", count("SELECT COUNT(*) FROM sys_user WHERE is_deleted = 0 AND status = 1"));
        m.put("lockedUsers", count("SELECT COUNT(*) FROM sys_user WHERE is_deleted = 0 AND lock_until > NOW()"));
        m.put("inHouseUsers", count("SELECT COUNT(*) FROM sys_user WHERE is_deleted = 0 AND user_type = 1"));
        m.put("entUsers", count("SELECT COUNT(*) FROM sys_user WHERE is_deleted = 0 AND user_type = 2"));
        m.put("roles", count("SELECT COUNT(*) FROM sys_role WHERE is_deleted = 0"));
        m.put("menus", count("SELECT COUNT(*) FROM sys_menu"));
        m.put("scopeUsers", count("SELECT COUNT(DISTINCT user_id) FROM sys_user_data_scope"));
        m.put("tempScopes", count("SELECT COUNT(*) FROM sys_user_data_scope WHERE end_time IS NOT NULL AND end_time > NOW()"));
        m.put("expiredScopes", count("SELECT COUNT(*) FROM sys_user_data_scope WHERE end_time IS NOT NULL AND end_time <= NOW()"));
        m.put("noRoleUsers", count("SELECT COUNT(*) FROM sys_user u WHERE u.is_deleted = 0 "
                + "AND NOT EXISTS (SELECT 1 FROM sys_user_role ur WHERE ur.user_id = u.id)"));
        m.put("noScopeUsers", count("SELECT COUNT(*) FROM sys_user u WHERE u.is_deleted = 0 AND u.user_type = 1 "
                + "AND NOT EXISTS (SELECT 1 FROM sys_user_data_scope s WHERE s.user_id = u.id)"));
        return R.ok(m);
    }

    // ==================== 功能权限（菜单树） ====================

    /**
     * 功能权限树：sys_menu 的 parent_id 分组，供角色授权勾选（叶子为 menu_code 即前端 perms）。
     */
    @GetMapping("/menu/tree")
    @Operation(summary = "功能权限树")
    public R<List<Map<String, Object>>> menuTree() {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, parent_id AS parentId, menu_code AS menuCode, menu_name AS menuName, "
                        + "menu_type AS menuType, sort_no AS sortNo FROM sys_menu ORDER BY sort_no, id");
        Map<Long, Map<String, Object>> index = new LinkedHashMap<>();
        for (Map<String, Object> r : rows) {
            r.put("children", new ArrayList<Map<String, Object>>());
            index.put(num(r.get("id")).longValue(), r);
        }
        List<Map<String, Object>> roots = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            long pid = num(r.get("parentId")).longValue();
            Map<String, Object> parent = pid == 0 ? null : index.get(pid);
            if (parent == null) {
                roots.add(r);
            } else {
                @SuppressWarnings("unchecked")
                List<Map<String, Object>> kids = (List<Map<String, Object>>) parent.get("children");
                kids.add(r);
            }
        }
        return R.ok(roots);
    }

    // ==================== 角色 ====================

    /**
     * 角色列表：含用户数与已授权功能点数。
     */
    @GetMapping("/role/list")
    @Operation(summary = "角色列表")
    public R<List<Map<String, Object>>> roleList(@RequestParam(required = false) String keyword,
                                                 @RequestParam(required = false) Integer status) {
        StringBuilder sql = new StringBuilder(
                "SELECT r.id, r.role_code AS roleCode, r.role_name AS roleName, r.role_type AS roleType, "
                        + "r.status, r.created_at AS createdAt, "
                        + "(SELECT COUNT(*) FROM sys_user_role ur JOIN sys_user u ON u.id = ur.user_id "
                        + "   WHERE ur.role_id = r.id AND u.is_deleted = 0) AS userCount, "
                        + "(SELECT COUNT(*) FROM sys_role_menu rm WHERE rm.role_id = r.id) AS menuCount "
                        + "FROM sys_role r WHERE r.is_deleted = 0");
        List<Object> args = new ArrayList<>();
        if (keyword != null && !keyword.isBlank()) {
            sql.append(" AND (r.role_code LIKE ? OR r.role_name LIKE ?)");
            args.add("%" + keyword.trim() + "%");
            args.add("%" + keyword.trim() + "%");
        }
        if (status != null) {
            sql.append(" AND r.status = ?");
            args.add(status);
        }
        sql.append(" ORDER BY r.role_type, r.id");
        List<Map<String, Object>> rows = jdbc.queryForList(sql.toString(), args.toArray());
        for (Map<String, Object> r : rows) {
            r.put("builtIn", BUILT_IN_ROLES.contains(String.valueOf(r.get("roleCode"))));
            r.put("roleTypeName", num(r.get("roleType")).intValue() == 2 ? "企业" : "院内");
        }
        return R.ok(rows);
    }

    /**
     * 角色详情：返回已授权的菜单ID集合。
     */
    @GetMapping("/role/{id}")
    @Operation(summary = "角色详情")
    public R<Map<String, Object>> roleDetail(@PathVariable Long id) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, role_code AS roleCode, role_name AS roleName, role_type AS roleType, status "
                        + "FROM sys_role WHERE id = ? AND is_deleted = 0", id);
        if (rows.isEmpty()) {
            throw new BizException(BizCode.PARAM_NOT_FOUND, "角色不存在");
        }
        Map<String, Object> role = new LinkedHashMap<>(rows.get(0));
        role.put("builtIn", BUILT_IN_ROLES.contains(String.valueOf(role.get("roleCode"))));
        role.put("menuIds", jdbc.queryForList("SELECT menu_id FROM sys_role_menu WHERE role_id = ?", Long.class, id));
        return R.ok(role);
    }

    /**
     * 新增角色。
     */
    @PostMapping("/role")
    @Operation(summary = "新增角色")
    @Transactional(rollbackFor = Exception.class)
    public R<Long> createRole(@RequestBody Map<String, Object> body, HttpServletRequest request) {
        LoginUser cur = cur();
        String code = str(body.get("roleCode"));
        String name = str(body.get("roleName"));
        if (code.isEmpty() || name.isEmpty()) {
            return R.fail(BizCode.PARAM_ERROR, "角色编码与名称不能为空");
        }
        if (!code.matches("[A-Za-z0-9_]{2,32}")) {
            return R.fail(BizCode.PARAM_ERROR, "角色编码只能为 2-32 位字母、数字或下划线");
        }
        Long exists = jdbc.queryForObject(
                "SELECT COUNT(*) FROM sys_role WHERE institution_id = ? AND role_code = ? AND is_deleted = 0",
                Long.class, cur.getInstitutionId(), code);
        if (exists != null && exists > 0) {
            return R.fail(BizCode.PARAM_ERROR, "角色编码已存在：" + code);
        }
        long id = idWorker.nextId();
        int roleType = body.get("roleType") == null ? 1 : num(body.get("roleType")).intValue();
        jdbc.update("INSERT INTO sys_role (id, institution_id, role_code, role_name, role_type, status, created_by) "
                        + "VALUES (?,?,?,?,?,?,?)",
                id, cur.getInstitutionId(), code, name, roleType,
                body.get("status") == null ? 1 : num(body.get("status")).intValue(), cur.getUserId());
        saveRoleMenus(id, parseIds(body.get("menuIds")));
        logOper(cur, request, "新增角色 " + name);
        return R.ok(id);
    }

    /**
     * 编辑角色：内置角色不允许改编码。
     */
    @PutMapping("/role/{id}")
    @Operation(summary = "编辑角色")
    @Transactional(rollbackFor = Exception.class)
    public R<Boolean> updateRole(@PathVariable Long id, @RequestBody Map<String, Object> body,
                                HttpServletRequest request) {
        LoginUser cur = cur();
        Map<String, Object> role = roleRow(id);
        String oldCode = String.valueOf(role.get("roleCode"));
        String code = str(body.get("roleCode"));
        String name = str(body.get("roleName"));
        if (name.isEmpty()) {
            return R.fail(BizCode.PARAM_ERROR, "角色名称不能为空");
        }
        if (BUILT_IN_ROLES.contains(oldCode)) {
            if (!code.isEmpty() && !code.equals(oldCode)) {
                return R.fail(BizCode.PARAM_ERROR, "内置角色不允许修改编码");
            }
            code = oldCode;
        } else if (code.isEmpty()) {
            code = oldCode;
        }
        Long dup = jdbc.queryForObject(
                "SELECT COUNT(*) FROM sys_role WHERE institution_id = ? AND role_code = ? AND id <> ? AND is_deleted = 0",
                Long.class, cur.getInstitutionId(), code, id);
        if (dup != null && dup > 0) {
            return R.fail(BizCode.PARAM_ERROR, "角色编码已存在：" + code);
        }
        jdbc.update("UPDATE sys_role SET role_code = ?, role_name = ?, status = ?, updated_by = ?, updated_at = NOW() "
                        + "WHERE id = ?",
                code, name, body.get("status") == null ? num(role.get("status")).intValue()
                        : num(body.get("status")).intValue(), cur.getUserId(), id);
        if (body.containsKey("menuIds")) {
            saveRoleMenus(id, parseIds(body.get("menuIds")));
        }
        logOper(cur, request, "编辑角色 " + name);
        return R.ok(true);
    }

    /**
     * 删除角色：内置角色、仍有用户的角色不允许删除。
     */
    @DeleteMapping("/role/{id}")
    @Operation(summary = "删除角色")
    @Transactional(rollbackFor = Exception.class)
    public R<Boolean> deleteRole(@PathVariable Long id, HttpServletRequest request) {
        LoginUser cur = cur();
        Map<String, Object> role = roleRow(id);
        String code = String.valueOf(role.get("roleCode"));
        if (BUILT_IN_ROLES.contains(code)) {
            return R.fail(BizCode.PARAM_ERROR, "内置角色不允许删除");
        }
        Long users = jdbc.queryForObject(
                "SELECT COUNT(*) FROM sys_user_role ur JOIN sys_user u ON u.id = ur.user_id "
                        + "WHERE ur.role_id = ? AND u.is_deleted = 0", Long.class, id);
        if (users != null && users > 0) {
            return R.fail(BizCode.PARAM_ERROR, "该角色下还有 " + users + " 个用户，请先调整用户角色");
        }
        jdbc.update("UPDATE sys_role SET is_deleted = 1, updated_by = ?, updated_at = NOW() WHERE id = ?",
                cur.getUserId(), id);
        jdbc.update("DELETE FROM sys_role_menu WHERE role_id = ?", id);
        logOper(cur, request, "删除角色 " + code);
        return R.ok(true);
    }

    /**
     * 单独保存角色功能权限（勾选树提交）。
     */
    @PostMapping("/role/{id}/menus")
    @Operation(summary = "保存角色功能权限")
    @Transactional(rollbackFor = Exception.class)
    public R<Integer> saveRoleMenus(@PathVariable Long id, @RequestBody Map<String, Object> body,
                                    HttpServletRequest request) {
        LoginUser cur = cur();
        roleRow(id);
        List<Long> menuIds = parseIds(body.get("menuIds"));
        saveRoleMenus(id, menuIds);
        logOper(cur, request, "授权角色#" + id + " 功能点 " + menuIds.size() + " 个");
        return R.ok(menuIds.size());
    }

    // ==================== 用户 ====================

    /**
     * 用户分页：关键字（账号/姓名/手机/工号）、状态、角色、类型筛选。
     */
    @GetMapping("/user/page")
    @Operation(summary = "用户分页")
    public R<Map<String, Object>> userPage(@RequestParam(required = false) String keyword,
                                           @RequestParam(required = false) Integer status,
                                           @RequestParam(required = false) Long roleId,
                                           @RequestParam(required = false) Integer userType,
                                           @RequestParam(defaultValue = "1") int page,
                                           @RequestParam(defaultValue = "20") int size) {
        StringBuilder where = new StringBuilder(" WHERE u.is_deleted = 0");
        List<Object> args = new ArrayList<>();
        if (keyword != null && !keyword.isBlank()) {
            where.append(" AND (u.username LIKE ? OR u.real_name LIKE ? OR u.phone LIKE ? OR u.job_no LIKE ?)");
            String kw = "%" + keyword.trim() + "%";
            args.add(kw);
            args.add(kw);
            args.add(kw);
            args.add(kw);
        }
        if (status != null) {
            where.append(" AND u.status = ?");
            args.add(status);
        }
        if (userType != null) {
            where.append(" AND u.user_type = ?");
            args.add(userType);
        }
        if (roleId != null) {
            where.append(" AND EXISTS (SELECT 1 FROM sys_user_role ur WHERE ur.user_id = u.id AND ur.role_id = ?)");
            args.add(roleId);
        }
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM sys_user u" + where, Long.class, args.toArray());
        int p = Math.max(page, 1);
        int s = Math.min(Math.max(size, 1), 200);
        List<Object> listArgs = new ArrayList<>(args);
        listArgs.add((p - 1) * s);
        listArgs.add(s);
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT u.id, u.username, u.real_name AS realName, u.phone, u.user_type AS userType, u.status, "
                        + "u.campus_id AS campusId, c.campus_name AS campusName, u.dept_id AS deptId, "
                        + "d.dept_name AS deptName, u.job_no AS jobNo, u.max_discount_rate AS maxDiscountRate, "
                        + "u.lock_until AS lockUntil, u.created_at AS createdAt, "
                        + "(SELECT GROUP_CONCAT(r.role_name ORDER BY r.id) FROM sys_user_role ur "
                        + "   JOIN sys_role r ON r.id = ur.role_id WHERE ur.user_id = u.id) AS roleNames, "
                        + "(SELECT GROUP_CONCAT(r.id ORDER BY r.id) FROM sys_user_role ur "
                        + "   JOIN sys_role r ON r.id = ur.role_id WHERE ur.user_id = u.id) AS roleIds, "
                        + "(SELECT COUNT(*) FROM sys_user_data_scope sc WHERE sc.user_id = u.id) AS scopeCount "
                        + "FROM sys_user u "
                        + "LEFT JOIN org_campus c ON c.id = u.campus_id "
                        + "LEFT JOIN pe_exam_dept d ON d.id = u.dept_id"
                        + where + " ORDER BY u.id LIMIT ?, ?", listArgs.toArray());
        for (Map<String, Object> r : rows) {
            r.put("userTypeName", num(r.get("userType")).intValue() == 2 ? "企业"
                    : (num(r.get("userType")).intValue() == 3 ? "客户" : "院内"));
            Object lock = r.get("lockUntil");
            r.put("locked", lock != null);
            r.put("department", r.get("deptName") == null ? "—" : r.get("deptName"));
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("total", total == null ? 0 : total);
        data.put("list", rows);
        data.put("page", p);
        data.put("size", s);
        return R.ok(data);
    }

    /**
     * 用户详情：基础信息 + 角色 + 数据权限明细。
     */
    @GetMapping("/user/{id}")
    @Operation(summary = "用户详情")
    public R<Map<String, Object>> userDetail(@PathVariable Long id) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT u.id, u.username, u.real_name AS realName, u.phone, u.user_type AS userType, u.status, "
                        + "u.campus_id AS campusId, c.campus_name AS campusName, u.dept_id AS deptId, "
                        + "d.dept_name AS deptName, u.job_no AS jobNo, u.max_discount_rate AS maxDiscountRate, "
                        + "u.max_discount_approve_level AS maxDiscountApproveLevel, u.lock_until AS lockUntil, "
                        + "u.login_fail_count AS loginFailCount, u.created_at AS createdAt "
                        + "FROM sys_user u LEFT JOIN org_campus c ON c.id = u.campus_id "
                        + "LEFT JOIN pe_exam_dept d ON d.id = u.dept_id WHERE u.id = ? AND u.is_deleted = 0", id);
        if (rows.isEmpty()) {
            throw new BizException(BizCode.PARAM_NOT_FOUND, "用户不存在");
        }
        Map<String, Object> user = new LinkedHashMap<>(rows.get(0));
        user.put("roleIds", jdbc.queryForList(
                "SELECT role_id FROM sys_user_role WHERE user_id = ? ORDER BY role_id", Long.class, id));
        user.put("dataScopes", scopeRows(id));
        return R.ok(user);
    }

    /**
     * 新增用户：账号唯一，初始密码 123456（BCrypt），可同时指定角色与数据权限。
     */
    @PostMapping("/user")
    @Operation(summary = "新增用户")
    @Transactional(rollbackFor = Exception.class)
    public R<Long> createUser(@RequestBody Map<String, Object> body, HttpServletRequest request) {
        LoginUser cur = cur();
        String username = str(body.get("username")).trim();
        String realName = str(body.get("realName")).trim();
        if (username.isEmpty() || realName.isEmpty()) {
            return R.fail(BizCode.PARAM_ERROR, "账号与姓名不能为空");
        }
        if (!username.matches("[A-Za-z0-9_.@-]{3,32}")) {
            return R.fail(BizCode.PARAM_ERROR, "账号只能为 3-32 位字母、数字或 _ . @ -");
        }
        Long dup = jdbc.queryForObject(
                "SELECT COUNT(*) FROM sys_user WHERE institution_id = ? AND username = ?",
                Long.class, cur.getInstitutionId(), username);
        if (dup != null && dup > 0) {
            return R.fail(BizCode.PARAM_ERROR, "账号已存在：" + username);
        }
        String pwd = str(body.get("password"));
        if (pwd.isEmpty()) {
            pwd = DEFAULT_PASSWORD;
        }
        if (pwd.length() < 6 || pwd.length() > 32) {
            return R.fail(BizCode.PARAM_ERROR, "密码长度应为 6-32 位");
        }
        long id = idWorker.nextId();
        try {
            jdbc.update("INSERT INTO sys_user (id, institution_id, campus_id, username, password, real_name, phone, "
                            + "dept_id, user_type, status, max_discount_rate, job_no, created_by) "
                            + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    id, cur.getInstitutionId(), body.get("campusId"), username,
                    passwordEncoder.encode(pwd), realName,
                    blankToNull(body.get("phone")), body.get("deptId"),
                    body.get("userType") == null ? 1 : num(body.get("userType")).intValue(),
                    body.get("status") == null ? 1 : num(body.get("status")).intValue(),
                    body.get("maxDiscountRate") == null ? 100.0 : num(body.get("maxDiscountRate")).doubleValue(),
                    blankToNull(body.get("jobNo")), cur.getUserId());
        } catch (DuplicateKeyException e) {
            return R.fail(BizCode.PARAM_ERROR, "账号已存在：" + username);
        }
        saveUserRoles(id, parseIds(body.get("roleIds")));
        if (body.get("dataScopes") != null) {
            saveUserScopes(id, castRows(body.get("dataScopes")), cur.getUserId());
        }
        logOper(cur, request, "新增用户 " + username);
        return R.ok(id);
    }

    /**
     * 编辑用户：账号不可改，可改姓名、手机、院区、科室、工号、折扣上限、角色、数据权限。
     */
    @PutMapping("/user/{id}")
    @Operation(summary = "编辑用户")
    @Transactional(rollbackFor = Exception.class)
    public R<Boolean> updateUser(@PathVariable Long id, @RequestBody Map<String, Object> body,
                                 HttpServletRequest request) {
        LoginUser cur = cur();
        userRow(id);
        String realName = str(body.get("realName")).trim();
        if (realName.isEmpty()) {
            return R.fail(BizCode.PARAM_ERROR, "姓名不能为空");
        }
        jdbc.update("UPDATE sys_user SET real_name = ?, phone = ?, campus_id = ?, dept_id = ?, job_no = ?, "
                        + "max_discount_rate = ?, max_discount_approve_level = ?, status = ?, updated_by = ?, "
                        + "updated_at = NOW() WHERE id = ?",
                realName, blankToNull(body.get("phone")), body.get("campusId"), body.get("deptId"),
                blankToNull(body.get("jobNo")),
                body.get("maxDiscountRate") == null ? 100.0 : num(body.get("maxDiscountRate")).doubleValue(),
                body.get("maxDiscountApproveLevel") == null ? 1 : num(body.get("maxDiscountApproveLevel")).intValue(),
                body.get("status") == null ? 1 : num(body.get("status")).intValue(),
                cur.getUserId(), id);
        if (body.containsKey("roleIds")) {
            protectAdminRole(id, parseIds(body.get("roleIds")));
            saveUserRoles(id, parseIds(body.get("roleIds")));
        }
        if (body.containsKey("dataScopes")) {
            saveUserScopes(id, castRows(body.get("dataScopes")), cur.getUserId());
        }
        logOper(cur, request, "编辑用户#" + id);
        return R.ok(true);
    }

    /**
     * 重置密码（管理员操作），默认重置为 123456 并清零失败次数、解锁。
     */
    @PostMapping("/user/{id}/reset-password")
    @Operation(summary = "重置密码")
    public R<Boolean> resetPassword(@PathVariable Long id, @RequestBody(required = false) Map<String, Object> body,
                                    HttpServletRequest request) {
        LoginUser cur = cur();
        userRow(id);
        String pwd = body == null ? "" : str(body.get("password"));
        if (pwd.isEmpty()) {
            pwd = DEFAULT_PASSWORD;
        }
        if (pwd.length() < 6 || pwd.length() > 32) {
            return R.fail(BizCode.PARAM_ERROR, "密码长度应为 6-32 位");
        }
        jdbc.update("UPDATE sys_user SET password = ?, login_fail_count = 0, lock_until = NULL, "
                        + "updated_by = ?, updated_at = NOW() WHERE id = ?",
                passwordEncoder.encode(pwd), cur.getUserId(), id);
        logOper(cur, request, "重置密码 用户#" + id);
        return R.ok(true);
    }

    /**
     * 启用 / 停用账号（不能停用自己）。
     */
    @PostMapping("/user/{id}/status")
    @Operation(summary = "启用停用账号")
    public R<Boolean> changeStatus(@PathVariable Long id, @RequestBody Map<String, Object> body,
                                   HttpServletRequest request) {
        LoginUser cur = cur();
        Map<String, Object> user = userRow(id);
        int status = body.get("status") == null ? 1 : num(body.get("status")).intValue();
        if (status == 0 && id.equals(cur.getUserId())) {
            return R.fail(BizCode.PARAM_ERROR, "不能停用自己的账号");
        }
        if (status == 0 && hasAdminRole(id)) {
            Long others = jdbc.queryForObject(
                    "SELECT COUNT(DISTINCT u.id) FROM sys_user u JOIN sys_user_role ur ON ur.user_id = u.id "
                            + "JOIN sys_role r ON r.id = ur.role_id WHERE r.role_code = 'ADMIN' AND u.is_deleted = 0 "
                            + "AND u.status = 1 AND u.id <> ?", Long.class, id);
            if (others == null || others == 0) {
                return R.fail(BizCode.PARAM_ERROR, "至少保留一个启用状态的管理员账号");
            }
        }
        jdbc.update("UPDATE sys_user SET status = ?, updated_by = ?, updated_at = NOW() WHERE id = ?",
                status, cur.getUserId(), id);
        logOper(cur, request, (status == 1 ? "启用" : "停用") + "账号 " + user.get("username"));
        return R.ok(true);
    }

    /**
     * 解锁账号（清空失败次数与锁定时间）。
     */
    @PostMapping("/user/{id}/unlock")
    @Operation(summary = "解锁账号")
    public R<Boolean> unlock(@PathVariable Long id, HttpServletRequest request) {
        LoginUser cur = cur();
        userRow(id);
        jdbc.update("UPDATE sys_user SET login_fail_count = 0, lock_until = NULL, updated_by = ?, "
                + "updated_at = NOW() WHERE id = ?", cur.getUserId(), id);
        logOper(cur, request, "解锁账号 用户#" + id);
        return R.ok(true);
    }

    /**
     * 删除用户（软删，不能删自己与最后一个管理员）。
     */
    @DeleteMapping("/user/{id}")
    @Operation(summary = "删除用户")
    @Transactional(rollbackFor = Exception.class)
    public R<Boolean> deleteUser(@PathVariable Long id, HttpServletRequest request) {
        LoginUser cur = cur();
        Map<String, Object> user = userRow(id);
        if (id.equals(cur.getUserId())) {
            return R.fail(BizCode.PARAM_ERROR, "不能删除自己的账号");
        }
        if (hasAdminRole(id)) {
            Long others = jdbc.queryForObject(
                    "SELECT COUNT(DISTINCT u.id) FROM sys_user u JOIN sys_user_role ur ON ur.user_id = u.id "
                            + "JOIN sys_role r ON r.id = ur.role_id WHERE r.role_code = 'ADMIN' AND u.is_deleted = 0 "
                            + "AND u.id <> ?", Long.class, id);
            if (others == null || others == 0) {
                return R.fail(BizCode.PARAM_ERROR, "至少保留一个管理员账号");
            }
        }
        jdbc.update("UPDATE sys_user SET is_deleted = 1, updated_by = ?, updated_at = NOW() WHERE id = ?",
                cur.getUserId(), id);
        jdbc.update("DELETE FROM sys_user_role WHERE user_id = ?", id);
        logOper(cur, request, "删除用户 " + user.get("username"));
        return R.ok(true);
    }

    // ==================== 数据权限 ====================

    /**
     * 数据权限分页：仅列出已配置数据权限的用户，按 userId 聚合。
     */
    @GetMapping("/data-scope/page")
    @Operation(summary = "数据权限分页")
    public R<Map<String, Object>> dataScopePage(@RequestParam(required = false) String keyword,
                                                @RequestParam(required = false) Integer scopeType,
                                                @RequestParam(required = false) Integer dataLevel,
                                                @RequestParam(required = false) Integer expireState,
                                                @RequestParam(defaultValue = "1") int page,
                                                @RequestParam(defaultValue = "20") int size) {
        StringBuilder where = new StringBuilder();
        List<Object> args = new ArrayList<>();
        if (keyword != null && !keyword.isBlank()) {
            where.append(" AND (u.username LIKE ? OR u.real_name LIKE ?)");
            args.add("%" + keyword.trim() + "%");
            args.add("%" + keyword.trim() + "%");
        }
        if (scopeType != null) {
            where.append(" AND EXISTS (SELECT 1 FROM sys_user_data_scope s2 WHERE s2.user_id = u.id AND s2.scope_type = ?)");
            args.add(scopeType);
        }
        if (dataLevel != null) {
            where.append(" AND EXISTS (SELECT 1 FROM sys_user_data_scope s3 WHERE s3.user_id = u.id AND s3.data_level = ?)");
            args.add(dataLevel);
        }
        if (expireState != null) {
            if (expireState == 1) {
                where.append(" AND EXISTS (SELECT 1 FROM sys_user_data_scope s4 WHERE s4.user_id = u.id "
                        + "AND s4.end_time IS NOT NULL AND s4.end_time <= NOW())");
            } else if (expireState == 2) {
                where.append(" AND EXISTS (SELECT 1 FROM sys_user_data_scope s5 WHERE s5.user_id = u.id "
                        + "AND (s5.end_time IS NULL OR s5.end_time > NOW()))");
            }
        }
        String base = " FROM sys_user u WHERE u.is_deleted = 0 "
                + "AND EXISTS (SELECT 1 FROM sys_user_data_scope s WHERE s.user_id = u.id)";
        Long total = jdbc.queryForObject("SELECT COUNT(*) " + base + where, Long.class, args.toArray());
        int p = Math.max(page, 1);
        int s = Math.min(Math.max(size, 1), 200);
        List<Object> listArgs = new ArrayList<>(args);
        listArgs.add((p - 1) * s);
        listArgs.add(s);
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT u.id AS userId, u.username, u.real_name AS realName, u.status, "
                        + "(SELECT GROUP_CONCAT(r.role_name ORDER BY r.id) FROM sys_user_role ur "
                        + "   JOIN sys_role r ON r.id = ur.role_id WHERE ur.user_id = u.id) AS roleNames, "
                        + "(SELECT COUNT(*) FROM sys_user_data_scope sc WHERE sc.user_id = u.id) AS scopeCount, "
                        + "(SELECT MIN(sc.data_level) FROM sys_user_data_scope sc WHERE sc.user_id = u.id) AS dataLevel, "
                        + "(SELECT GROUP_CONCAT(DISTINCT sc.scope_type) FROM sys_user_data_scope sc "
                        + "   WHERE sc.user_id = u.id) AS scopeTypes, "
                        + "(SELECT MAX(sc.end_time) FROM sys_user_data_scope sc WHERE sc.user_id = u.id) AS endTime, "
                        + "(SELECT CASE WHEN MAX(sc.end_time) IS NOT NULL AND MAX(sc.end_time) <= NOW() "
                        + "   THEN 1 ELSE 0 END FROM sys_user_data_scope sc WHERE sc.user_id = u.id) AS expiredFlag "
                        + base + where + " ORDER BY u.id LIMIT ?, ?", listArgs.toArray());
        for (Map<String, Object> r : rows) {
            r.put("dataLevelName", dataLevelName(num(r.get("dataLevel")).intValue()));
            r.put("scopeTypeName", scopeTypesName(String.valueOf(r.get("scopeTypes"))));
            r.put("expired", num(r.get("expiredFlag")).intValue() != 0);
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("total", total == null ? 0 : total);
        data.put("list", rows);
        data.put("page", p);
        data.put("size", s);
        return R.ok(data);
    }

    /**
     * 某用户的数据权限明细。
     */
    @GetMapping("/data-scope/user/{userId}")
    @Operation(summary = "用户数据权限明细")
    public R<List<Map<String, Object>>> dataScopeOfUser(@PathVariable Long userId) {
        userRow(userId);
        return R.ok(scopeRows(userId));
    }

    /**
     * 覆盖保存某用户的数据权限（整体替换）。
     */
    @PostMapping("/data-scope/user/{userId}")
    @Operation(summary = "保存用户数据权限")
    @Transactional(rollbackFor = Exception.class)
    public R<Integer> saveDataScope(@PathVariable Long userId, @RequestBody Map<String, Object> body,
                                    HttpServletRequest request) {
        LoginUser cur = cur();
        userRow(userId);
        List<Map<String, Object>> rows = castRows(body.get("rows"));
        saveUserScopes(userId, rows, cur.getUserId());
        logOper(cur, request, "保存数据权限 用户#" + userId + " 共 " + rows.size() + " 行");
        return R.ok(rows.size());
    }

    /**
     * 删除单条数据权限。
     */
    @DeleteMapping("/data-scope/{id}")
    @Operation(summary = "删除数据权限")
    public R<Boolean> deleteDataScope(@PathVariable Long id, HttpServletRequest request) {
        LoginUser cur = cur();
        jdbc.update("DELETE FROM sys_user_data_scope WHERE id = ?", id);
        logOper(cur, request, "删除数据权限#" + id);
        return R.ok(true);
    }

    // ==================== 参考数据 ====================

    /**
     * 院区下拉。
     */
    @GetMapping("/ref/campus")
    @Operation(summary = "院区列表")
    public R<List<Map<String, Object>>> campusList() {
        return R.ok(jdbc.queryForList(
                "SELECT id, campus_name AS campusName, campus_code AS campusCode, is_main AS isMain "
                        + "FROM org_campus WHERE is_deleted = 0 ORDER BY campus_code"));
    }

    /**
     * 体检科室下拉（数据权限按科室维度授权用）。
     */
    @GetMapping("/ref/dept")
    @Operation(summary = "科室列表")
    public R<List<Map<String, Object>>> deptList() {
        return R.ok(jdbc.queryForList(
                "SELECT id, dept_code AS deptCode, dept_name AS deptName FROM pe_exam_dept "
                        + "WHERE status_flag = 1 ORDER BY sort_no, id"));
    }

    /**
     * 数据权限字典：数据级别、范围类型、角色下拉（前端表单用）。
     */
    @GetMapping("/ref/dict")
    @Operation(summary = "权限字典")
    public R<Map<String, Object>> dict() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("dataLevels", List.of(
                Map.of("value", 1, "label", "完整查看"),
                Map.of("value", 2, "label", "仅项目结果"),
                Map.of("value", 3, "label", "不可查看")));
        m.put("scopeTypes", List.of(
                Map.of("value", 1, "label", "全院"),
                Map.of("value", 2, "label", "指定院区"),
                Map.of("value", 3, "label", "指定科室")));
        m.put("roles", jdbc.queryForList(
                "SELECT id, role_code AS roleCode, role_name AS roleName, role_type AS roleType "
                        + "FROM sys_role WHERE is_deleted = 0 AND status = 1 ORDER BY role_type, id"));
        return R.ok(m);
    }

    // ==================== 内部方法 ====================

    private LoginUser cur() {
        LoginUser u = LoginUserContext.get();
        if (u == null) {
            throw new BizException(BizCode.NO_LOGIN, "请先登录");
        }
        return u;
    }

    private long count(String sql) {
        Long v = jdbc.queryForObject(sql, Long.class);
        return v == null ? 0L : v;
    }

    private Map<String, Object> roleRow(Long id) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, role_code AS roleCode, role_name AS roleName, role_type AS roleType, status "
                        + "FROM sys_role WHERE id = ? AND is_deleted = 0", id);
        if (rows.isEmpty()) {
            throw new BizException(BizCode.PARAM_NOT_FOUND, "角色不存在");
        }
        return rows.get(0);
    }

    private Map<String, Object> userRow(Long id) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, username, real_name AS realName, status FROM sys_user "
                        + "WHERE id = ? AND is_deleted = 0", id);
        if (rows.isEmpty()) {
            throw new BizException(BizCode.PARAM_NOT_FOUND, "用户不存在");
        }
        return rows.get(0);
    }

    private void saveRoleMenus(Long roleId, List<Long> menuIds) {
        jdbc.update("DELETE FROM sys_role_menu WHERE role_id = ?", roleId);
        for (Long mid : menuIds) {
            jdbc.update("INSERT IGNORE INTO sys_role_menu (role_id, menu_id) VALUES (?,?)", roleId, mid);
        }
    }

    private void saveUserRoles(Long userId, List<Long> roleIds) {
        jdbc.update("DELETE FROM sys_user_role WHERE user_id = ?", userId);
        for (Long rid : roleIds) {
            jdbc.update("INSERT IGNORE INTO sys_user_role (user_id, role_id) VALUES (?,?)", userId, rid);
        }
    }

    /**
     * 保护性校验：不允许把最后一个管理员的管理员角色摘掉。
     */
    private void protectAdminRole(Long userId, List<Long> roleIds) {
        if (!hasAdminRole(userId)) {
            return;
        }
        Long adminRoleId = jdbc.queryForObject(
                "SELECT id FROM sys_role WHERE role_code = 'ADMIN' AND is_deleted = 0 LIMIT 1", Long.class);
        if (adminRoleId == null || roleIds.contains(adminRoleId)) {
            return;
        }
        Long others = jdbc.queryForObject(
                "SELECT COUNT(DISTINCT u.id) FROM sys_user u JOIN sys_user_role ur ON ur.user_id = u.id "
                        + "WHERE ur.role_id = ? AND u.is_deleted = 0 AND u.id <> ?", Long.class, adminRoleId, userId);
        if (others == null || others == 0) {
            throw new BizException(BizCode.PARAM_ERROR, "至少保留一个管理员账号，不能移除其管理员角色");
        }
    }

    private boolean hasAdminRole(Long userId) {
        Long c = jdbc.queryForObject(
                "SELECT COUNT(*) FROM sys_user_role ur JOIN sys_role r ON r.id = ur.role_id "
                        + "WHERE ur.user_id = ? AND r.role_code = 'ADMIN'", Long.class, userId);
        return c != null && c > 0;
    }

    private List<Map<String, Object>> scopeRows(Long userId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, user_id AS userId, data_level AS dataLevel, scope_type AS scopeType, "
                        + "scope_ids AS scopeIds, start_time AS startTime, end_time AS endTime, grant_by AS grantBy, "
                        + "CASE WHEN end_time IS NOT NULL AND end_time <= NOW() THEN 1 ELSE 0 END AS expiredFlag "
                        + "FROM sys_user_data_scope WHERE user_id = ? ORDER BY scope_type, id", userId);
        for (Map<String, Object> r : rows) {
            r.put("dataLevelName", dataLevelName(num(r.get("dataLevel")).intValue()));
            r.put("scopeTypeName", scopeTypeName(num(r.get("scopeType")).intValue()));
            String ids = r.get("scopeIds") == null ? "" : String.valueOf(r.get("scopeIds"));
            r.put("scopeNames", scopeNames(num(r.get("scopeType")).intValue(), ids));
            r.put("expired", num(r.get("expiredFlag")).intValue() != 0);
        }
        return rows;
    }

    private String scopeNames(int scopeType, String ids) {
        if (ids == null || ids.isBlank()) {
            return scopeType == 1 ? "全院" : "—";
        }
        List<Long> list = new ArrayList<>();
        for (String s : ids.split(",")) {
            if (!s.isBlank()) {
                try {
                    list.add(Long.parseLong(s.trim()));
                } catch (NumberFormatException ignore) {
                    // 忽略脏数据
                }
            }
        }
        if (list.isEmpty()) {
            return scopeType == 1 ? "全院" : "—";
        }
        String in = list.stream().map(String::valueOf).collect(Collectors.joining(","));
        List<String> names = scopeType == 2
                ? jdbc.queryForList("SELECT campus_name FROM org_campus WHERE id IN (" + in + ")", String.class)
                : jdbc.queryForList("SELECT dept_name FROM pe_exam_dept WHERE id IN (" + in + ")", String.class);
        return names.isEmpty() ? "—" : String.join("、", names);
    }

    private void saveUserScopes(Long userId, List<Map<String, Object>> rows, Long grantBy) {
        jdbc.update("DELETE FROM sys_user_data_scope WHERE user_id = ?", userId);
        for (Map<String, Object> r : rows) {
            int dataLevel = r.get("dataLevel") == null ? 1 : num(r.get("dataLevel")).intValue();
            int scopeType = r.get("scopeType") == null ? 1 : num(r.get("scopeType")).intValue();
            Object ids = r.get("scopeIds");
            String scopeIds = ids instanceof List
                    ? ((List<?>) ids).stream().map(String::valueOf).collect(Collectors.joining(","))
                    : str(ids);
            jdbc.update("INSERT INTO sys_user_data_scope (user_id, data_level, scope_type, scope_ids, "
                            + "start_time, end_time, grant_by) VALUES (?,?,?,?,?,?,?)",
                    userId, dataLevel, scopeType, scopeIds.isEmpty() && scopeType == 1 ? null : blankToNull(scopeIds),
                    toDateTime(r.get("startTime")), toDateTime(r.get("endTime")), grantBy);
        }
    }

    private static String dataLevelName(int level) {
        return switch (level) {
            case 1 -> "完整查看";
            case 2 -> "仅项目结果";
            case 3 -> "不可查看";
            default -> "未知";
        };
    }

    private static String scopeTypeName(int type) {
        return switch (type) {
            case 1 -> "全院";
            case 2 -> "指定院区";
            case 3 -> "指定科室";
            default -> "未知";
        };
    }

    private static String scopeTypesName(String raw) {
        if (raw == null || raw.isBlank() || "null".equals(raw)) {
            return "—";
        }
        List<String> out = new ArrayList<>();
        for (String s : raw.split(",")) {
            if (s.isBlank()) {
                continue;
            }
            try {
                out.add(scopeTypeName(Integer.parseInt(s.trim())));
            } catch (NumberFormatException ignore) {
                // 忽略脏数据
            }
        }
        return out.isEmpty() ? "—" : String.join("、", out);
    }

    private void logOper(LoginUser cur, HttpServletRequest request, String action) {
        try {
            jdbc.update("INSERT INTO sys_oper_log (id, institution_id, user_id, user_name, module, action, "
                            + "request_uri, ip, result_code, created_at) VALUES (?,?,?,?,?,?,?,?,?,NOW())",
                    idWorker.nextId(), cur.getInstitutionId(), cur.getUserId(), cur.getUsername(),
                    "USER_ROLE", action, request == null ? null : request.getRequestURI(),
                    request == null ? null : request.getRemoteAddr(), "0");
        } catch (Exception e) {
            log.warn("[AUTH] 操作日志写入失败: {}", e.getMessage());
        }
    }

    private static List<Long> parseIds(Object raw) {
        List<Long> out = new ArrayList<>();
        if (raw == null) {
            return out;
        }
        if (raw instanceof List<?> list) {
            for (Object o : list) {
                try {
                    out.add(Long.parseLong(String.valueOf(o)));
                } catch (NumberFormatException ignore) {
                    // 跳过非法项
                }
            }
            return out;
        }
        String s = String.valueOf(raw).trim();
        if (s.isEmpty() || "null".equals(s)) {
            return out;
        }
        for (String part : s.split(",")) {
            if (part.isBlank()) {
                continue;
            }
            try {
                out.add(Long.parseLong(part.trim()));
            } catch (NumberFormatException ignore) {
                // 跳过非法项
            }
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> castRows(Object raw) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (raw instanceof List<?> list) {
            for (Object o : list) {
                if (o instanceof Map<?, ?> m) {
                    out.add((Map<String, Object>) m);
                }
            }
        }
        return out;
    }

    private static LocalDateTime toDateTime(Object raw) {
        if (raw == null) {
            return null;
        }
        String s = String.valueOf(raw).trim();
        if (s.isEmpty() || "null".equals(s)) {
            return null;
        }
        if (s.length() == 10) {
            return LocalDate.parse(s).atStartOfDay();
        }
        try {
            return LocalDateTime.parse(s.replace(' ', 'T'));
        } catch (Exception e) {
            return null;
        }
    }

    private static Number num(Object v) {
        if (v instanceof Number n) {
            return n;
        }
        if (v == null) {
            return 0;
        }
        try {
            return Long.parseLong(String.valueOf(v).trim());
        } catch (NumberFormatException e) {
            try {
                return Double.parseDouble(String.valueOf(v).trim());
            } catch (NumberFormatException ignore) {
                return 0;
            }
        }
    }

    private static String str(Object v) {
        return v == null ? "" : String.valueOf(v).trim();
    }

    private static Object blankToNull(Object v) {
        String s = str(v);
        return s.isEmpty() || "null".equals(s) ? null : s;
    }
}
