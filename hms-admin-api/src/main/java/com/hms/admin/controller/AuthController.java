package com.hms.admin.controller;

import com.hms.common.Constants;
import com.hms.common.core.BizCode;
import com.hms.common.core.R;
import com.hms.common.exception.BizException;
import com.hms.security.auth.LoginService;
import com.hms.security.context.LoginUser;
import com.hms.security.jwt.JwtTokenService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.*;

import java.util.HashMap;
import java.util.Map;

/**
 * 院内后台认证接口：账号密码登录、当前用户信息、退出登录。
 *
 * @author hms
 */
@Tag(name = "后台认证", description = "登录、当前用户、退出")
@RestController
@RequestMapping("/admin/auth")
public class AuthController {

    private final LoginService loginService;
    private final JwtTokenService jwtTokenService;
    private final JdbcTemplate jdbc;
    private final PasswordEncoder passwordEncoder;

    public AuthController(LoginService loginService, JwtTokenService jwtTokenService,
                          JdbcTemplate jdbc, PasswordEncoder passwordEncoder) {
        this.loginService = loginService;
        this.jwtTokenService = jwtTokenService;
        this.jdbc = jdbc;
        this.passwordEncoder = passwordEncoder;
    }

    /**
     * 账号密码登录。
     *
     * @param body 登录参数 institutionId/username/password/userType
     * @return accessToken、refreshToken、用户信息
     */
    @PostMapping("/login")
    @Operation(summary = "后台登录", description = "账号密码登录，返回 JWT 双令牌与用户权限")
    public R<Map<String, Object>> login(@RequestBody Map<String, Object> body) {
        long institutionId = toLong(body.get("institutionId"), 1000000000000000001L);
        String username = String.valueOf(body.getOrDefault("username", ""));
        String password = String.valueOf(body.getOrDefault("password", ""));
        int userType = toInt(body.get("userType"), 1);
        LoginUser user = loginService.loginPassword(institutionId, username, password, userType);
        String access = jwtTokenService.issueAdminAccessToken(
                user.getUserId(), user.getUsername(), user.getInstitutionId(),
                user.getUserType(), user.getPermissions(), user.getDataLevel(),
                user.getCampusId(), user.getCompanyId());
        String refresh = jwtTokenService.issueAdminRefreshToken(user.getUserId(), user.getInstitutionId());
        Map<String, Object> data = new HashMap<>();
        data.put("accessToken", access);
        data.put("refreshToken", refresh);
        data.put("tokenType", "Bearer");
        data.put("expiresIn", 43200);
        data.put("userInfo", user);
        return R.ok(data);
    }

    /**
     * 用 refresh token 换新的 access token（前端 access token 过期后自动续期，避免打断操作）。
     *
     * @param body 参数 refreshToken
     * @return 新 accessToken、refreshToken、用户信息
     */
    @PostMapping("/refresh")
    @Operation(summary = "刷新令牌", description = "refresh token 有效期内换取新的 access token，权限重新加载")
    public R<Map<String, Object>> refresh(@RequestBody Map<String, Object> body) {
        String refresh = String.valueOf(body.getOrDefault("refreshToken", ""));
        if (refresh.isEmpty()) {
            throw new BizException(BizCode.NO_LOGIN, "缺少 refreshToken，请重新登录");
        }
        var claims = jwtTokenService.parse(refresh);
        if (!Constants.REFRESH_TOKEN_TYPE.equals(claims.get("tokenType", String.class))) {
            throw new BizException(BizCode.NO_LOGIN, "令牌类型不正确，请重新登录");
        }
        long userId = Long.parseLong(claims.get("userId", String.class));
        int userType = claims.get("userType", Integer.class) == null ? 1 : claims.get("userType", Integer.class);
        LoginUser user = loginService.reload(userId, userType);
        String access = jwtTokenService.issueAdminAccessToken(
                user.getUserId(), user.getUsername(), user.getInstitutionId(),
                user.getUserType(), user.getPermissions(), user.getDataLevel(),
                user.getCampusId(), user.getCompanyId());
        Map<String, Object> data = new HashMap<>();
        data.put("accessToken", access);
        data.put("refreshToken", jwtTokenService.issueAdminRefreshToken(user.getUserId(), user.getInstitutionId()));
        data.put("tokenType", "Bearer");
        data.put("expiresIn", 43200);
        data.put("userInfo", user);
        return R.ok(data);
    }

    /**
     * 获取当前登录用户（前端刷新页面时还原登录态）。
     *
     * @param request 请求
     * @return 当前用户
     */
    @GetMapping("/me")
    @Operation(summary = "当前用户", description = "从 JWT 解析当前登录用户与权限")
    public R<LoginUser> me(HttpServletRequest request) {
        String auth = request.getHeader(Constants.AUTHORIZATION_HEADER);
        if (auth == null || !auth.startsWith(Constants.BEARER_PREFIX)) {
            throw new com.hms.common.exception.BizException(com.hms.common.core.BizCode.NO_LOGIN, "请先登录");
        }
        String token = auth.substring(Constants.BEARER_PREFIX.length());
        var claims = jwtTokenService.parse(token);
        @SuppressWarnings("unchecked")
        java.util.List<String> permissions = (java.util.List<String>) claims.get("permissions");
        String campus = claims.get("campusId", String.class);
        String company = claims.get("companyId", String.class);
        LoginUser user = LoginUser.builder()
                .userId(Long.valueOf(claims.get("userId", String.class)))
                .username(claims.get("username", String.class))
                .institutionId(Long.valueOf(claims.get("institutionId", String.class)))
                .userType(claims.get("userType", Integer.class) == null ? 1 : claims.get("userType", Integer.class))
                .dataLevel(claims.get("dataLevel", Integer.class) == null ? 1 : claims.get("dataLevel", Integer.class))
                .campusId(campus == null || campus.isEmpty() ? null : Long.valueOf(campus))
                .companyId(company == null || company.isEmpty() ? null : Long.valueOf(company))
                .permissions(permissions == null ? java.util.Collections.emptyList() : permissions)
                .build();
        return R.ok(user);
    }

    /**
     * 修改当前登录用户密码：校验原密码，BCrypt 加密后更新。
     * 新密码 6-32 位；初始密码 123456 的用户首次登录后应自行修改。
     */
    @PostMapping("/change-password")
    @Operation(summary = "修改密码", description = "校验原密码后更新当前用户密码")
    public R<Boolean> changePassword(HttpServletRequest request, @RequestBody Map<String, Object> body) {
        String auth = request.getHeader(Constants.AUTHORIZATION_HEADER);
        if (auth == null || !auth.startsWith(Constants.BEARER_PREFIX)) {
            throw new BizException(BizCode.NO_LOGIN, "请先登录");
        }
        var claims = jwtTokenService.parse(auth.substring(Constants.BEARER_PREFIX.length()));
        long userId = Long.parseLong(claims.get("userId", String.class));
        String oldPwd = String.valueOf(body.getOrDefault("oldPassword", ""));
        String newPwd = String.valueOf(body.getOrDefault("newPassword", ""));
        String confirmPwd = String.valueOf(body.getOrDefault("confirmPassword", newPwd));
        if (oldPwd.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "请输入原密码");
        if (newPwd.length() < 6 || newPwd.length() > 32) return R.fail(BizCode.PARAM_ERROR, "新密码长度应为 6-32 位");
        if (!newPwd.equals(confirmPwd)) return R.fail(BizCode.PARAM_ERROR, "两次输入的新密码不一致");

        var users = jdbc.queryForList("SELECT id, password FROM sys_user WHERE id=? AND is_deleted=0", userId);
        if (users.isEmpty()) throw new BizException(BizCode.NO_LOGIN, "用户不存在");
        String hash = String.valueOf(users.get(0).get("password"));
        if (!passwordEncoder.matches(oldPwd, hash)) return R.fail(BizCode.PARAM_ERROR, "原密码不正确");
        jdbc.update("UPDATE sys_user SET password=?, updated_at=NOW() WHERE id=?", passwordEncoder.encode(newPwd), userId);
        return R.ok(true);
    }

    /**
     * 退出登录：把 access token 加入黑名单。
     *
     * @param request 请求
     * @return 成功
     */
    @PostMapping("/logout")
    @Operation(summary = "退出登录")
    public R<Boolean> logout(HttpServletRequest request) {
        String auth = request.getHeader(Constants.AUTHORIZATION_HEADER);
        if (auth != null && auth.startsWith(Constants.BEARER_PREFIX)) {
            jwtTokenService.revoke(auth.substring(Constants.BEARER_PREFIX.length()));
        }
        return R.ok(true);
    }

    private static long toLong(Object value, long defaultValue) {
        if (value == null) {
            return defaultValue;
        }
        try {
            return Long.parseLong(String.valueOf(value));
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    private static int toInt(Object value, int defaultValue) {
        if (value == null) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(String.valueOf(value));
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }
}
