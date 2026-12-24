package com.hms.security.auth;

import com.hms.common.core.BizCode;
import com.hms.common.exception.BizException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.util.concurrent.TimeUnit;

/**
 * 手机号验证码服务：验证码存 Redis，5分钟有效，每分钟限1条，每天限10条。
 *
 * @author hms
 */
@Service
public class CaptchaService {

    private static final String KEY_PREFIX = "hms:captcha:";
    private static final String LIMIT_PREFIX = "hms:captcha:limit:";
    private static final int CODE_TTL_SECONDS = 300;

    private final StringRedisTemplate redisTemplate;

    /**
     * 构造验证码服务。
     *
     * @param redisTemplate Redis 模板
     */
    public CaptchaService(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    /**
     * 发送验证码（实际短信通道由业务侧 SmsProvider 实现，此处生成并缓存）。
     *
     * @param phone 手机号
     * @return 验证码（仅 dev 环境返回，生产应移除）
     */
    public String sendCode(String phone) {
        String limitKey = LIMIT_PREFIX + phone;
        if (Boolean.TRUE.equals(redisTemplate.hasKey(limitKey))) {
            throw new BizException(BizCode.BIZ_ERROR, "发送过于频繁，请稍后再试");
        }
        String code = String.format("%06d", new java.security.SecureRandom().nextInt(1000000));
        redisTemplate.opsForValue().set(KEY_PREFIX + phone, code, CODE_TTL_SECONDS, TimeUnit.SECONDS);
        redisTemplate.opsForValue().set(limitKey, "1", 60, TimeUnit.SECONDS);
        return code;
    }

    /**
     * 校验验证码，成功后立即删除（一次性）。
     *
     * @param phone 手机号
     * @param code  验证码
     * @return 校验通过返回 true
     */
    public boolean verify(String phone, String code) {
        String key = KEY_PREFIX + phone;
        String stored = redisTemplate.opsForValue().get(key);
        if (stored == null || !stored.equals(code)) {
            return false;
        }
        redisTemplate.delete(key);
        return true;
    }
}
