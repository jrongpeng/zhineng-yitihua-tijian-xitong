package com.hms.miniapp.controller;

import com.hms.common.core.R;
import com.hms.security.auth.CaptchaService;
import com.hms.security.auth.LoginService;
import com.hms.security.context.LoginUser;
import com.hms.security.jwt.JwtTokenService;
import io.swagger.v3.oas.annotations.Operation;
import org.springframework.web.bind.annotation.*;

import java.util.HashMap;
import java.util.Map;

/**
 * 小程序登录与预约接口。
 *
 * @author hms
 */
@RestController
@RequestMapping("/miniapp")
public class MiniAppController {

    private final LoginService loginService;
    private final CaptchaService captchaService;
    private final JwtTokenService jwtTokenService;

    /**
     * 构造控制器。
     */
    public MiniAppController(LoginService loginService, CaptchaService captchaService,
                             JwtTokenService jwtTokenService) {
        this.loginService = loginService;
        this.captchaService = captchaService;
        this.jwtTokenService = jwtTokenService;
    }

    /**
     * 发送验证码。
     */
    @PostMapping("/captcha/send")
    @Operation(summary = "发送手机号验证码")
    public R<Boolean> sendCaptcha(@RequestParam String phone) {
        captchaService.sendCode(phone);
        return R.ok(true);
    }

    /**
     * 微信 code 换 openid 登录（首次自动创建待完善档案）。
     */
    @PostMapping("/login")
    @Operation(summary = "小程序登录", description = "code换openid，签发access+refresh双令牌")
    public R<Map<String, Object>> login(@RequestParam Long institutionId,
                                        @RequestParam String openid) {
        LoginUser user = loginService.loginMiniApp(institutionId, openid);
        String[] tokens = loginService.issueTokens(user);
        Map<String, Object> data = new HashMap<>();
        data.put("accessToken", tokens[0]);
        data.put("refreshToken", tokens[1]);
        data.put("archiveId", String.valueOf(user.getUserId()));
        return R.ok(data);
    }

    /**
     * 刷新令牌：校验 refresh token 有效期7天。
     */
    @PostMapping("/token/refresh")
    @Operation(summary = "刷新令牌")
    public R<Map<String, Object>> refresh(@RequestParam String refreshToken) {
        var claims = jwtTokenService.parse(refreshToken);
        Long userId = Long.valueOf(claims.get("userId", String.class));
        String openid = claims.get("openid", String.class);
        Long institutionId = Long.valueOf(claims.get("institutionId", String.class));
        Map<String, Object> data = new HashMap<>();
        data.put("accessToken", jwtTokenService.issueAccessToken(userId, openid, institutionId));
        data.put("refreshToken", jwtTokenService.issueRefreshToken(userId, openid, institutionId));
        return R.ok(data);
    }

    /**
     * 注销：把 jti 写入 Redis 黑名单。
     */
    @PostMapping("/logout")
    @Operation(summary = "注销登录")
    public R<Boolean> logout(@RequestHeader("Authorization") String authorization) {
        if (authorization != null && authorization.startsWith("Bearer ")) {
            jwtTokenService.revoke(authorization.substring(7));
        }
        return R.ok(true);
    }

    /**
     * 手机号验证通过后回填档案 phone_hash。
     */
    @PostMapping("/bind-phone")
    @Operation(summary = "绑定手机号")
    public R<Boolean> bindPhone(@RequestParam String phone, @RequestParam String code,
                                @RequestHeader("Authorization") String authorization) {
        if (!captchaService.verify(phone, code)) {
            return R.fail("10001", "验证码错误或已过期");
        }
        String token = authorization.startsWith("Bearer ") ? authorization.substring(7) : authorization;
        Long archiveId = Long.valueOf(jwtTokenService.parse(token).get("userId", String.class));
        loginService.bindPhoneHash(archiveId, com.hms.common.util.HashUtil.sha256(phone));
        return R.ok(true);
    }
}
