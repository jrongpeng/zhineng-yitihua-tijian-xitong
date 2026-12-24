package com.hms.security.jwt;

import com.hms.common.Constants;
import com.hms.common.core.BizCode;
import com.hms.common.exception.BizException;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.io.Decoders;
import io.jsonwebtoken.security.Keys;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * JWT 令牌服务：签发 access/refresh token、解析、校验、注销黑名单。
 * 小程序使用 JWT；Web 后台/企业端使用 Session，不走此类。
 *
 * @author hms
 */
@Slf4j
@Service
public class JwtTokenService {

    private final JwtProperties properties;
    private final StringRedisTemplate redisTemplate;

    /**
     * 构造 JWT 服务。
     *
     * @param properties  配置
     * @param redisTemplate Redis 模板
     */
    public JwtTokenService(JwtProperties properties, StringRedisTemplate redisTemplate) {
        this.properties = properties;
        this.redisTemplate = redisTemplate;
    }

    /**
     * 生成签名密钥（HMAC-SHA256）。
     *
     * @return 密钥
     */
    private SecretKey secretKey() {
        return Keys.hmacShaKeyFor(properties.getSecret().getBytes(StandardCharsets.UTF_8));
    }

    /**
     * 签发 access token。
     *
     * @param userId        用户ID
     * @param openid        微信openid
     * @param institutionId 机构ID
     * @return token 字符串
     */
    public String issueAccessToken(Long userId, String openid, Long institutionId) {
        return issue(userId, openid, institutionId, Constants.ACCESS_TOKEN_TYPE,
                properties.getAccessExpireSeconds());
    }

    /**
     * 签发 refresh token。
     *
     * @param userId        用户ID
     * @param openid        微信openid
     * @param institutionId 机构ID
     * @return token 字符串
     */
    public String issueRefreshToken(Long userId, String openid, Long institutionId) {
        return issue(userId, openid, institutionId, Constants.REFRESH_TOKEN_TYPE,
                properties.getRefreshExpireDays() * 24 * 3600);
    }

    /**
     * 后台账号签发 access token，额外携带 userType/permissions/dataLevel 等上下文。
     *
     * @param userId        用户ID
     * @param username      登录名
     * @param institutionId 机构ID
     * @param userType      用户类型
     * @param permissions   权限标识集合
     * @param dataLevel     数据权限级别
     * @param campusId      院区ID
     * @param companyId     企业ID
     * @return token 字符串
     */
    public String issueAdminAccessToken(Long userId, String username, Long institutionId,
                                        int userType, java.util.List<String> permissions,
                                        int dataLevel, Long campusId, Long companyId) {
        Map<String, Object> extra = new HashMap<>();
        extra.put("username", username == null ? "" : username);
        extra.put("userType", userType);
        extra.put("permissions", permissions == null ? java.util.Collections.emptyList() : permissions);
        extra.put("dataLevel", dataLevel);
        extra.put("campusId", campusId == null ? "" : String.valueOf(campusId));
        extra.put("companyId", companyId == null ? "" : String.valueOf(companyId));
        return issue(userId, "", institutionId, Constants.ACCESS_TOKEN_TYPE,
                properties.getAccessExpireSeconds(), extra);
    }

    /**
     * 后台账号签发 refresh token（载荷只需身份信息，权限每次登录重新加载）。
     *
     * @param userId        用户ID
     * @param institutionId 机构ID
     * @return token 字符串
     */
    public String issueAdminRefreshToken(Long userId, Long institutionId) {
        return issue(userId, "", institutionId, Constants.REFRESH_TOKEN_TYPE,
                properties.getRefreshExpireDays() * 24 * 3600, null);
    }

    /**
     * 签发 JWT。
     *
     * @param userId        用户ID
     * @param openid        openid
     * @param institutionId 机构ID
     * @param tokenType     token类型
     * @param expireSeconds 有效期秒数
     * @return token 字符串
     */
    private String issue(Long userId, String openid, Long institutionId, String tokenType, long expireSeconds) {
        return issue(userId, openid, institutionId, tokenType, expireSeconds, null);
    }

    /**
     * 签发 JWT，可附带额外 claims。
     */
    private String issue(Long userId, String openid, Long institutionId, String tokenType,
                         long expireSeconds, Map<String, Object> extra) {
        Instant now = Instant.now();
        Map<String, Object> claims = new HashMap<>();
        claims.put("userId", String.valueOf(userId));
        claims.put("openid", openid == null ? "" : openid);
        claims.put("institutionId", String.valueOf(institutionId));
        claims.put("tokenType", tokenType);
        if (extra != null) {
            claims.putAll(extra);
        }
        String jti = UUID.randomUUID().toString().replace("-", "");
        return Jwts.builder()
                .claims(claims)
                .id(jti)
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plusSeconds(expireSeconds)))
                .signWith(secretKey())
                .compact();
    }

    /**
     * 解析并校验 token，已注销或过期抛 30000。
     *
     * @param token JWT 字符串
     * @return Claims
     */
    public Claims parse(String token) {
        Claims claims;
        try {
            claims = Jwts.parser().verifyWith(secretKey()).build()
                    .parseSignedClaims(token).getPayload();
        } catch (Exception e) {
            log.debug("JWT 解析失败: {}", e.getMessage());
            throw new BizException(BizCode.NO_LOGIN, "登录已失效，请重新登录");
        }
        // 黑名单校验依赖 Redis；Redis 不可用时降级放行（签名与过期已校验），
        // 否则一次 Redis 抖动会让全站请求丢失登录身份，表现为「管理员看不到可检科室」等问题
        try {
            if (redisTemplate.hasKey(Constants.JWT_BLACKLIST_PREFIX + claims.getId())) {
                throw new BizException(BizCode.NO_LOGIN, "登录已失效，请重新登录");
            }
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            log.warn("Redis 不可用，跳过 token 黑名单校验: {}", e.getMessage());
        }
        return claims;
    }

    /**
     * 注销 token：把 jti 写入 Redis 黑名单，TTL 等于剩余有效期。
     *
     * @param token JWT 字符串
     */
    public void revoke(String token) {
        Claims claims = parse(token);
        long remainMillis = claims.getExpiration().getTime() - System.currentTimeMillis();
        if (remainMillis > 0) {
            redisTemplate.opsForValue().set(Constants.JWT_BLACKLIST_PREFIX + claims.getId(),
                    "1", remainMillis, TimeUnit.MILLISECONDS);
        }
    }
}
