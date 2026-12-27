package com.hms.security.jwt;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * JWT 配置属性。
 *
 * @author hms
 */
@Component
@ConfigurationProperties(prefix = "hms.jwt")
public class JwtProperties {

    /** 签名密钥，生产环境必须替换 */
    private String secret = "hms-local-dev-secret-must-be-overridden-in-prod-0123456789";
    /** access token 有效期（秒），默认12小时：院内工作站一天开着，别再让页面中途掉登录 */
    private long accessExpireSeconds = 43200L;
    /** refresh token 有效期（天），默认7天 */
    private long refreshExpireDays = 7L;

    public String getSecret() {
        return secret;
    }

    public void setSecret(String secret) {
        this.secret = secret;
    }

    public long getAccessExpireSeconds() {
        return accessExpireSeconds;
    }

    public void setAccessExpireSeconds(long accessExpireSeconds) {
        this.accessExpireSeconds = accessExpireSeconds;
    }

    public long getRefreshExpireDays() {
        return refreshExpireDays;
    }

    public void setRefreshExpireDays(long refreshExpireDays) {
        this.refreshExpireDays = refreshExpireDays;
    }
}
