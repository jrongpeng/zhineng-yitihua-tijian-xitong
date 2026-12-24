package com.hms.service.openapi;

import com.hms.common.core.BizCode;
import com.hms.common.exception.BizException;
import com.hms.dao.entity.AppKey;
import com.hms.dao.mapper.AppKeyMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.hms.common.util.TraceIdUtil;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.concurrent.TimeUnit;

/**
 * 对外接口鉴权：AppKey+签名（默认）+ IP白名单（附加）。
 * 签名算法 SHA-256(appKey + timestamp + nonce + body + appSecret)，小写十六进制。
 * 时间戳偏差>5分钟拒绝，nonce存Redis 5分钟防重放，密钥支持双密钥轮换24小时。
 *
 * @author hms
 */
@Slf4j
@Service
public class ApiAuthService {

    private static final long TOLERANCE_SECONDS = 300;
    private static final String NONCE_PREFIX = "hms:nonce:";

    private final AppKeyMapper appKeyMapper;
    private final StringRedisTemplate redisTemplate;

    /**
     * 构造鉴权服务。
     */
    public ApiAuthService(AppKeyMapper appKeyMapper, StringRedisTemplate redisTemplate) {
        this.appKeyMapper = appKeyMapper;
        this.redisTemplate = redisTemplate;
    }

    /**
     * 校验请求签名，失败抛业务异常。
     *
     * @param request 请求
     * @param body    请求体字符串
     * @return 机构ID
     */
    public AppKey authenticate(HttpServletRequest request, String body) {
        String appKey = request.getHeader("X-App-Key");
        String timestamp = request.getHeader("X-Timestamp");
        String nonce = request.getHeader("X-Nonce");
        String sign = request.getHeader("X-Sign");
        if (appKey == null || timestamp == null || nonce == null || sign == null) {
            throw new BizException(BizCode.SIGN_INVALID, "缺少签名请求头");
        }
        long ts;
        try {
            ts = Long.parseLong(timestamp);
        } catch (NumberFormatException e) {
            throw new BizException(BizCode.SIGN_INVALID, "时间戳格式错误");
        }
        if (Math.abs(System.currentTimeMillis() / 1000 - ts) > TOLERANCE_SECONDS) {
            throw new BizException(BizCode.SIGN_INVALID, "请求已过期");
        }
        // nonce 防重放
        String nonceKey = NONCE_PREFIX + appKey + ":" + nonce;
        if (Boolean.TRUE.equals(redisTemplate.hasKey(nonceKey))) {
            throw new BizException(BizCode.REPLAY_ATTACK, "重复请求");
        }
        AppKey keyEntity = appKeyMapper.selectOne(new LambdaQueryWrapper<AppKey>()
                .eq(AppKey::getAppKey, appKey).eq(AppKey::getStatus, 1));
        if (keyEntity == null) {
            throw new BizException(BizCode.SIGN_INVALID, "AppKey 无效");
        }
        String raw = appKey + timestamp + nonce + (body == null ? "" : body) + keyEntity.getAppSecret();
        String expected = sha256Hex(raw);
        boolean matched = expected.equalsIgnoreCase(sign);
        if (!matched && keyEntity.getAppSecretOld() != null) {
            String rawOld = appKey + timestamp + nonce + (body == null ? "" : body) + keyEntity.getAppSecretOld();
            matched = sha256Hex(rawOld).equalsIgnoreCase(sign);
        }
        if (!matched) {
            throw new BizException(BizCode.SIGN_INVALID, "签名校验失败");
        }
        // IP 白名单附加限制
        if (keyEntity.getIpWhitelist() != null && !keyEntity.getIpWhitelist().isEmpty()) {
            String ip = request.getRemoteAddr();
            if (!ipAllowed(ip, keyEntity.getIpWhitelist())) {
                throw new BizException(BizCode.SIGN_INVALID, "IP 不在白名单内");
            }
        }
        redisTemplate.opsForValue().set(nonceKey, "1", 5, TimeUnit.MINUTES);
        return keyEntity;
    }

    /**
     * SHA-256 十六进制小写。
     */
    private String sha256Hex(String input) {
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new BizException(BizCode.SYSTEM_ERROR, "签名计算失败");
        }
    }

    /**
     * IP 白名单校验，支持精确 IP 与 CIDR 网段。
     */
    private boolean ipAllowed(String ip, String whitelist) {
        for (String rule : whitelist.split(",")) {
            String r = rule.trim();
            if (r.isEmpty()) {
                continue;
            }
            if (r.contains("/")) {
                if (cidrMatch(ip, r)) {
                    return true;
                }
            } else if (r.equals(ip)) {
                return true;
            }
        }
        return false;
    }

    /**
     * CIDR 网段匹配。
     */
    private boolean cidrMatch(String ip, String cidr) {
        try {
            String[] parts = cidr.split("/");
            byte[] ipBytes = InetAddress.getByName(ip).getAddress();
            byte[] netBytes = InetAddress.getByName(parts[0]).getAddress();
            int prefix = Integer.parseInt(parts[1]);
            int bits = prefix;
            for (int i = 0; i < ipBytes.length && bits > 0; i++, bits -= 8) {
                int mask = bits >= 8 ? 0xFF : (0xFF << (8 - bits)) & 0xFF;
                if ((ipBytes[i] & mask) != (netBytes[i] & mask)) {
                    return false;
                }
            }
            return true;
        } catch (Exception e) {
            log.warn("CIDR 解析失败: {}", cidr);
            return false;
        }
    }
}
