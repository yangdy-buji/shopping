package com.yuanyuan.web.admin.chat;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import java.time.Duration;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * 补译限频：同一会话（不论谁、从哪个页面）10 秒内只补一次，超过 COMMON_RATE_LIMITED（429 + Retry-After）。每次最多几十条模型调用，防连点。
 * Redis 不可用时放行并记日志（翻译自己有名额与熔断）。
 */
@Component
class ChatTranslateLimiter {

    static final Duration GAP = Duration.ofSeconds(10);

    private static final Logger log = LoggerFactory.getLogger(ChatTranslateLimiter.class);

    private final StringRedisTemplate redis;

    ChatTranslateLimiter(StringRedisTemplate redis) {
        this.redis = redis;
    }

    void check(long sessionId) {
        String key = "web:rl:chat-translate:" + sessionId;
        long retry;
        try {
            if (!Boolean.FALSE.equals(redis.opsForValue().setIfAbsent(key, "1", GAP))) {
                return;
            }
            Long left = redis.getExpire(key);
            retry = left == null ? GAP.toSeconds() : Math.clamp(left, 1, GAP.toSeconds());
        } catch (RuntimeException e) {
            log.warn(
                    "chat translate limiter unavailable: cause={}", e.getClass().getSimpleName());
            return;
        }
        throw new BizException(
                CommonError.COMMON_RATE_LIMITED,
                CommonError.COMMON_RATE_LIMITED.defaultMessage(),
                Map.of("retryAfterSeconds", retry));
    }
}
