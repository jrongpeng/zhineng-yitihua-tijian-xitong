package com.hms.security.filter;

import com.hms.common.Constants;
import com.hms.common.core.BizCode;
import com.hms.common.context.DataLevelContext;
import com.hms.common.enums.DataLevel;
import com.hms.common.enums.UserType;
import com.hms.common.util.TraceIdUtil;
import com.hms.security.context.LoginUser;
import com.hms.security.context.LoginUserContext;
import com.hms.security.jwt.JwtTokenService;
import io.jsonwebtoken.Claims;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Collections;

/**
 * JWT 认证过滤器：解析 Bearer Token，构建 LoginUser 上下文，注入 traceId 与数据级别。
 * Web 后台/企业端使用 Session，不走此过滤器。
 *
 * @author hms
 */
@Slf4j
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class JwtAuthFilter extends OncePerRequestFilter {

    private final JwtTokenService jwtTokenService;

    /**
     * 构造过滤器。
     *
     * @param jwtTokenService JWT 服务
     */
    public JwtAuthFilter(JwtTokenService jwtTokenService) {
        this.jwtTokenService = jwtTokenService;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String traceId = request.getHeader(Constants.TRACE_ID_HEADER);
        TraceIdUtil.set(traceId == null || traceId.isEmpty() ? TraceIdUtil.generate() : traceId);
        try {
            String auth = request.getHeader(Constants.AUTHORIZATION_HEADER);
            if (auth != null && auth.startsWith(Constants.BEARER_PREFIX)) {
                try {
                    String token = auth.substring(Constants.BEARER_PREFIX.length());
                    Claims claims = jwtTokenService.parse(token);
                    if (Constants.REFRESH_TOKEN_TYPE.equals(claims.get("tokenType", String.class))) {
                        throw new com.hms.common.exception.BizException(BizCode.NO_LOGIN, "refresh token 不能访问业务接口");
                    }
                    // 后台账号 token 携带 userType/permissions/dataLevel；小程序 token 无这些字段，按客户处理
                    Integer userType = claims.get("userType", Integer.class);
                    if (userType == null) {
                        userType = UserType.CUSTOMER.getCode();
                    }
                    String username = claims.get("username", String.class);
                    @SuppressWarnings("unchecked")
                    java.util.List<String> permissions = (java.util.List<String>) claims.get("permissions");
                    Integer dataLevel = claims.get("dataLevel", Integer.class);
                    if (dataLevel == null) {
                        dataLevel = DataLevel.FULL.getCode();
                    }
                    String campusRaw = claims.get("campusId", String.class);
                    String companyRaw = claims.get("companyId", String.class);
                    LoginUser user = LoginUser.builder()
                            .userId(Long.valueOf(claims.get("userId", String.class)))
                            .openid(claims.get("openid", String.class))
                            .institutionId(Long.valueOf(claims.get("institutionId", String.class)))
                            .campusId(isBlank(campusRaw) ? null : Long.valueOf(campusRaw))
                            .companyId(isBlank(companyRaw) ? null : Long.valueOf(companyRaw))
                            .username(username)
                            .userType(userType)
                            .dataLevel(dataLevel)
                            .permissions(permissions == null ? Collections.emptyList() : permissions)
                            .jti(claims.getId())
                            .build();
                    LoginUserContext.set(user);
                    DataLevelContext.set(DataLevel.of(dataLevel));
                } catch (Exception ex) {
                    // 过期 / 签名不符 / 已注销（Redis 黑名单）的旧 token：
                    // 本系统接口均为 permitAll，按匿名请求继续放行即可，不应抛 500 拖垮整站。
                    // 否则浏览器 localStorage 残留失效 token 时，所有 /admin/v2 请求都会失败，
                    // 知识库清单页因无兜底而显示「清单数据未加载 / 共 0 条」。
                    LoginUserContext.clear();
                    DataLevelContext.clear();
                    log.warn("忽略无效 JWT，按匿名请求继续: {}", ex.getMessage());
                }
            }
            filterChain.doFilter(request, response);
        } finally {
            LoginUserContext.clear();
            DataLevelContext.clear();
            TraceIdUtil.clear();
        }
    }

    /**
     * 判断字符串是否为空。
     */
    private static boolean isBlank(String value) {
        return value == null || value.isEmpty();
    }
}
