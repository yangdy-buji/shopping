package com.yuanyuan.web.admin.fulfillment;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.config.SysConfig;
import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * 核销台查券限频（变更 iteration-5 #180，处理 #28）：备用码只有 10^8 空间，按员工每分钟 30 次（sys_config web.rate.voucher-lookup.per-operator）
 * 防枚举；查到与查不到都计数。Redis 固定窗口，超限 COMMON_RATE_LIMITED（429 + Retry-After）。Redis 不可用时放行并记日志（核销台不因限频组件故障停摆，
 * 查券仍要求登录员工的权限，且动态核销码有签名）。
 */
@Component
class VoucherLookupRateLimiter {

    static final String LIMIT_KEY = "web.rate.voucher-lookup.per-operator";
    static final int DEFAULT_LIMIT = 30;
    private static final Duration WINDOW = Duration.ofMinutes(1);
    private static final Logger log = LoggerFactory.getLogger(VoucherLookupRateLimiter.class);

    private final StringRedisTemplate redis;
    private final SysConfig config;
    private final Clock clock;

    VoucherLookupRateLimiter(StringRedisTemplate redis, SysConfig config, Clock clock) {
        this.redis = redis;
        this.config = config;
        this.clock = clock;
    }

    void check(long operatorId) {
        long windowSeconds = WINDOW.toSeconds();
        long nowSeconds = clock.instant().getEpochSecond();
        String key = "web:rl:voucher-lookup:" + operatorId + ":" + nowSeconds / windowSeconds;
        Long n;
        try {
            n = redis.opsForValue().increment(key);
            if (n != null && n == 1L) {
                redis.expire(key, WINDOW.plusSeconds(60));
            }
        } catch (RuntimeException e) {
            log.warn(
                    "voucher lookup rate limiter unavailable: cause={}",
                    e.getClass().getSimpleName());
            return;
        }
        if (n != null && n > config.getInt(LIMIT_KEY, DEFAULT_LIMIT)) {
            throw new BizException(
                    CommonError.COMMON_RATE_LIMITED,
                    CommonError.COMMON_RATE_LIMITED.defaultMessage(),
                    Map.of("retryAfterSeconds", Math.max(1, windowSeconds - nowSeconds % windowSeconds)));
        }
    }
}
