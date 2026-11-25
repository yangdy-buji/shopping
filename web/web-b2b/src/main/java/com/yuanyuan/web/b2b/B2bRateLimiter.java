package com.yuanyuan.web.b2b;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.common.crypto.SecurityKeys;
import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * B2B 公开接口的限频（做法同 web-buyer 的 PublicRateLimiter）：Redis 固定窗口，按 IP 与主体（邮箱、会话、联系人）两个维度分别计数，
 * 超限抛 COMMON_RATE_LIMITED（429 + Retry-After）。Redis 不可用时放行（记日志），防刷另有 RiskApi 与人机验证。键里只有 HMAC（{@code shop.security.hmac-key}），不落明文 IP / 邮箱，也不能枚举还原。
 * 各接口的 {@link Scene} 常量由所在控制器定义；IP 用 {@link EdgeClient#ip}。
 */
@Component
public class B2bRateLimiter {

    private static final Logger log = LoggerFactory.getLogger(B2bRateLimiter.class);

    private final StringRedisTemplate redis;
    private final SysConfig config;
    private final Clock clock;
    private final SecurityKeys keys;

    public B2bRateLimiter(StringRedisTemplate redis, SysConfig config, Clock clock, SecurityKeys keys) {
        this.redis = redis;
        this.config = config;
        this.clock = clock;
        this.keys = keys;
    }

    /**
     * 计一次并校验；ip 与 subject 为空的维度跳过。
     *
     * @param subject 规范化邮箱、会话或联系人 id（取 HMAC 后入键）
     */
    public void check(Scene scene, String ip, String subject) {
        long windowSeconds = scene.window().toSeconds();
        long nowSeconds = clock.instant().getEpochSecond();
        long bucket = nowSeconds / windowSeconds;
        long retry = Math.max(1, windowSeconds - nowSeconds % windowSeconds);
        if (ip != null && !ip.isBlank()) {
            count(scene, "ip", ip, bucket, config.getInt(scene.ipLimitKey(), scene.ipLimit()), retry);
        }
        if (subject != null && !subject.isBlank()) {
            count(scene, "s", subject, bucket, config.getInt(scene.subjectLimitKey(), scene.subjectLimit()), retry);
        }
    }

    private void count(Scene scene, String dim, String value, long bucket, int limit, long retry) {
        String key = "b2b:rl:" + scene.name() + ":" + dim + ":"
                + Hashes.hmacSha256Hex(keys.hmacKey(), "b2b-rl:" + dim + ":" + value)
                        .substring(0, 32) + ":" + bucket;
        Long n;
        try {
            n = redis.opsForValue().increment(key);
            if (n != null && n == 1L) {
                redis.expire(key, scene.window().plusSeconds(60));
            }
        } catch (RuntimeException e) {
            log.warn(
                    "b2b rate limiter unavailable: scene={} cause={}",
                    scene.name(),
                    e.getClass().getSimpleName());
            return;
        }
        if (n != null && n > limit) {
            throw new BizException(
                    CommonError.COMMON_RATE_LIMITED,
                    CommonError.COMMON_RATE_LIMITED.defaultMessage(),
                    Map.of("retryAfterSeconds", retry));
        }
    }

    /** 一个接口的限频口径；阈值可由 sys_config 的两个键覆盖。 */
    public record Scene(
            String name, Duration window, String ipLimitKey, int ipLimit, String subjectLimitKey, int subjectLimit) {}
}
