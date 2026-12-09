package com.yuanyuan.web.open.auth;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.site.SiteContext;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * 开放接口限流（固定窗口，Redis 计数；默认值见设计“提交规则 / 频率限制”，可在 sys_config 调整）：
 * <ul>
 *   <li>每个 API Key 每分钟 open.rate.per-key-per-minute（默认 120）</li>
 *   <li>公开接口（规范、类目搜索）每个来源 IP 每分钟 open.rate.public-per-ip-per-minute（默认 300）</li>
 *   <li>鉴权失败每个来源 IP 每分钟 open.rate.auth-fail-per-ip-per-minute（默认 30）：超过后本分钟内该 IP 不再校验 Key，直接 429（变更 iteration-5 #855）</li>
 *   <li>validate（dryRun）每个商家每分钟 listing.rate.validate-per-minute（默认 60）</li>
 *   <li>submit 每个商家每日 listing.rate.submit-per-day（默认 500）、同一 externalRef 每日 listing.rate.submit-per-ref-per-day（默认 20）；
 *       日窗口按业务日 America/Los_Angeles</li>
 * </ul>
 * 超限抛 OPEN_RATE_LIMITED（429 + Retry-After）。Redis 不可用时放行（记日志），不阻断发品。
 */
@Component
public class OpenRateLimiter {

    private static final Logger log = LoggerFactory.getLogger(OpenRateLimiter.class);
    private static final ZoneId BUSINESS_ZONE = SiteContext.businessZone();

    private final StringRedisTemplate redis;
    private final SysConfig config;
    private final Clock clock;

    public OpenRateLimiter(StringRedisTemplate redis, SysConfig config, Clock clock) {
        this.redis = redis;
        this.config = config;
        this.clock = clock;
    }

    public void perKey(String keyPrefix) {
        perMinute("key:" + keyPrefix, config.getInt("open.rate.per-key-per-minute", 120));
    }

    /** 公开接口按来源 IP（已由 TrustedProxyFilter 解析）。 */
    public void publicPerIp(String ip) {
        perMinute("pub:" + ip, config.getInt("open.rate.public-per-ip-per-minute", 300));
    }

    /** 本分钟该 IP 的鉴权失败已超限时抛 429；只读，不计数（在校验 Key 之前调用，被挡住的 IP 不再查 Key）。 */
    public void rejectIfAuthFailuresExceeded(String ip) {
        int limit = config.getInt("open.rate.auth-fail-per-ip-per-minute", 30);
        String key = minuteKey("authfail:" + ip);
        String v;
        try {
            v = redis.opsForValue().get(key);
        } catch (RuntimeException e) {
            log.warn("open rate limiter unavailable: {}", e.getClass().getSimpleName());
            return;
        }
        if (v != null && Long.parseLong(v) >= limit) {
            throw limited(limit, retryAfterThisMinute());
        }
    }

    /** 记一次鉴权失败（Key 缺失或无效）。超限的判定在下一次请求的 {@link #rejectIfAuthFailuresExceeded}。 */
    public void authFailed(String ip) {
        try {
            Long n = redis.opsForValue().increment(minuteKey("authfail:" + ip));
            if (n != null && n == 1L) {
                redis.expire(minuteKey("authfail:" + ip), Duration.ofSeconds(70));
            }
        } catch (RuntimeException e) {
            log.warn("open rate limiter unavailable: {}", e.getClass().getSimpleName());
        }
    }

    public void validate(long sellerId) {
        perMinute("validate:" + sellerId, config.getInt("listing.rate.validate-per-minute", 60));
    }

    public void submit(long sellerId, String externalRef) {
        perDay("submit:" + sellerId, config.getInt("listing.rate.submit-per-day", 500));
        if (externalRef != null) {
            perDay("submit:" + sellerId + ":" + externalRef, config.getInt("listing.rate.submit-per-ref-per-day", 20));
        }
    }

    private void perMinute(String key, int limit) {
        check(minuteKey(key), limit, Duration.ofSeconds(70), retryAfterThisMinute());
    }

    private String minuteKey(String key) {
        return "open:rl:" + key + ":m" + clock.instant().getEpochSecond() / 60;
    }

    private long retryAfterThisMinute() {
        return 60 - clock.instant().getEpochSecond() % 60;
    }

    private static BizException limited(int limit, long retryAfterSeconds) {
        return new BizException(
                OpenError.OPEN_RATE_LIMITED,
                OpenError.OPEN_RATE_LIMITED.defaultMessage(),
                Map.of("retryAfterSeconds", retryAfterSeconds, "limit", limit));
    }

    private void perDay(String key, int limit) {
        Instant now = clock.instant();
        LocalDate day = now.atZone(BUSINESS_ZONE).toLocalDate();
        long retry = Duration.between(
                        now, day.plusDays(1).atStartOfDay(BUSINESS_ZONE).toInstant())
                .toSeconds();
        check("open:rl:" + key + ":d" + day, limit, Duration.ofHours(25), Math.max(1, retry));
    }

    private void check(String key, int limit, Duration ttl, long retryAfterSeconds) {
        Long n;
        try {
            n = redis.opsForValue().increment(key);
            if (n != null && n == 1L) {
                redis.expire(key, ttl);
            }
        } catch (RuntimeException e) {
            log.warn("open rate limiter unavailable: {}", e.getClass().getSimpleName());
            return;
        }
        if (n != null && n > limit) {
            throw limited(limit, retryAfterSeconds);
        }
    }
}
