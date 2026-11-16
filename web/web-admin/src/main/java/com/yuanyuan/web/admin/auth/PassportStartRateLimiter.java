package com.yuanyuan.web.admin.auth;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.crypto.Hashes;
import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * 发起 Passport 登录（{@code /auth/passport/start}）的限频：按来源 IP 固定窗口，每分钟 {@value #PER_IP_PER_MINUTE} 次，超限抛
 * COMMON_RATE_LIMITED（控制器转成 302 到 {@code /login?error=rate_limited}）。每次发起都会在 Redis 写一条授权状态，限频防止被刷满。
 *
 * <p>写法同买家端 {@code PublicRateLimiter}（user 模块的 {@code RedisRateLimiter} 在 infrastructure 包，接口模块不能用）：键里的 IP
 * 取哈希，不落明文；Redis 不可用时放行（记 WARN），不因限频组件故障阻断员工登录。
 */
@Component
class PassportStartRateLimiter {

    static final int PER_IP_PER_MINUTE = 30;
    static final Duration WINDOW = Duration.ofMinutes(1);

    private static final Logger log = LoggerFactory.getLogger(PassportStartRateLimiter.class);

    private final StringRedisTemplate redis;
    private final Clock clock;

    PassportStartRateLimiter(StringRedisTemplate redis, Clock clock) {
        this.redis = redis;
        this.clock = clock;
    }

    void check(String ip) {
        if (ip == null || ip.isBlank()) {
            return;
        }
        long windowSeconds = WINDOW.toSeconds();
        long nowSeconds = clock.instant().getEpochSecond();
        long bucket = nowSeconds / windowSeconds;
        long retry = Math.max(1, windowSeconds - nowSeconds % windowSeconds);
        String key = "admin:rl:passport-start:ip:" + Hashes.sha256Hex(ip).substring(0, 32) + ":" + bucket;
        Long n;
        try {
            n = redis.opsForValue().increment(key);
            if (n != null && n == 1L) {
                redis.expire(key, WINDOW.plusSeconds(60));
            }
        } catch (RuntimeException e) {
            log.warn(
                    "passport start rate limiter unavailable: cause={}",
                    e.getClass().getSimpleName());
            return;
        }
        if (n != null && n > PER_IP_PER_MINUTE) {
            throw new BizException(
                    CommonError.COMMON_RATE_LIMITED,
                    CommonError.COMMON_RATE_LIMITED.defaultMessage(),
                    Map.of("retryAfterSeconds", retry));
        }
    }
}
