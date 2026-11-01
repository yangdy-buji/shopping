package com.yuanyuan.user.infrastructure;

import java.time.Duration;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/** 认证限流（验证码冷却、按 IP / 邮箱计数）。Redis 不可用时放行并由上层风控兜底，不阻断登录。 */
@Component
public class RedisRateLimiter {

    private final StringRedisTemplate redis;

    public RedisRateLimiter(StringRedisTemplate redis) {
        this.redis = redis;
    }

    /** 冷却：键不存在时占位并返回 true；存在返回 false。 */
    public boolean tryAcquireCooldown(String key, Duration ttl) {
        Boolean ok = redis.opsForValue().setIfAbsent(key, "1", ttl);
        return !Boolean.FALSE.equals(ok);
    }

    /** 固定窗口计数：本次计数后是否仍在上限内。 */
    public boolean withinLimit(String key, int limit, Duration window) {
        Long n = redis.opsForValue().increment(key);
        if (n != null && n == 1L) {
            redis.expire(key, window);
        }
        return n == null || n <= limit;
    }

    public void reset(String key) {
        redis.delete(key);
    }

    public StringRedisTemplate redis() {
        return redis;
    }
}
