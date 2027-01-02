package com.hms.admin.service.cend;

import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * C 端报告查询令牌池：三种形态（独立 H5 手机号校验、公众号 H5 网页授权、小程序 code2Session）
 * 签发的令牌统一放这里，/c/report/data 与 /c/report/pdf 只认这里的令牌。
 *
 * <p>令牌 30 分钟有效，绑定体检号；进程内存态，重启即失效（C 端只需重新验证，可接受）。</p>
 */
@Component
public class CReportTokenStore {

    /** 令牌有效期：30 分钟。 */
    public static final long TTL_MS = 30 * 60 * 1000L;

    private record Token(String no, long expireAt) {
    }

    private static final Map<String, Token> TOKENS = new ConcurrentHashMap<>();

    /** 签发令牌；同一体检号可并存多个令牌（多端同时查看）。 */
    public String issue(String no) {
        if (no == null || no.isEmpty()) return "";
        long now = System.currentTimeMillis();
        String token = UUID.randomUUID().toString().replace("-", "");
        TOKENS.put(token, new Token(no, now + TTL_MS));
        cleanup(now);
        return token;
    }

    /** 令牌 → 体检号；过期或不存在返回 null。 */
    public String noOf(String token) {
        if (token == null || token.isEmpty()) return null;
        Token t = TOKENS.get(token);
        if (t == null) return null;
        if (t.expireAt() < System.currentTimeMillis()) {
            TOKENS.remove(token);
            return null;
        }
        return t.no();
    }

    /** 主动失效（重新查询、退出登录）。 */
    public void revoke(String token) {
        if (token != null && !token.isEmpty()) TOKENS.remove(token);
    }

    public int size() {
        return TOKENS.size();
    }

    private void cleanup(long now) {
        if (TOKENS.size() < 5000) return;
        TOKENS.entrySet().removeIf(e -> e.getValue().expireAt() < now);
    }
}
