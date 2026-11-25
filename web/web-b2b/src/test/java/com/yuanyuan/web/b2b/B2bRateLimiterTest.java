package com.yuanyuan.web.b2b;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.common.crypto.SecurityKeys;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

class B2bRateLimiterTest {

    static final B2bRateLimiter.Scene SCENE =
            new B2bRateLimiter.Scene("probe", Duration.ofMinutes(10), "t.per-ip", 2, "t.per-subject", 1);

    static final SecurityKeys KEYS =
            new SecurityKeys(new byte[32], "k".repeat(32).getBytes(StandardCharsets.UTF_8));

    final Map<String, Long> counts = new HashMap<>();
    final Map<String, Duration> ttls = new HashMap<>();
    final Map<String, String> params = new HashMap<>();
    final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    final SysConfig config = key -> Optional.ofNullable(params.get(key));
    final B2bRateLimiter limiter =
            new B2bRateLimiter(redis, config, Clock.fixed(Instant.ofEpochSecond(600 * 5 + 100), ZoneOffset.UTC), KEYS);

    @SuppressWarnings("unchecked")
    void counting() {
        ValueOperations<String, String> ops = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(ops);
        when(ops.increment(anyString())).thenAnswer(i -> counts.merge(i.getArgument(0), 1L, Long::sum));
        when(redis.expire(anyString(), any(Duration.class))).thenAnswer(i -> {
            ttls.put(i.getArgument(0), i.getArgument(1));
            return true;
        });
    }

    @Test
    void limitsByIpAndBySubjectSeparately() {
        counting();
        limiter.check(SCENE, "203.0.113.7", "a@example.test");
        assertThatThrownBy(() -> limiter.check(SCENE, "203.0.113.8", "a@example.test"))
                .isInstanceOfSatisfying(BizException.class, e -> {
                    assertThat(e.code()).isEqualTo("COMMON_RATE_LIMITED");
                    assertThat(e.details()).containsEntry("retryAfterSeconds", 500L);
                });
        limiter.check(SCENE, "203.0.113.7", "b@example.test");
        assertThatThrownBy(() -> limiter.check(SCENE, "203.0.113.7", null)).isInstanceOf(BizException.class);
        assertThatCode(() -> limiter.check(SCENE, " ", null)).doesNotThrowAnyException();
    }

    @Test
    void thresholdsAreConfigurableAndKeysCarryNoPlainValues() {
        counting();
        params.put("t.per-ip", "1");
        limiter.check(SCENE, "203.0.113.7", "a@example.test");
        assertThat(counts.keySet())
                .hasSize(2)
                .allMatch(k -> k.startsWith("b2b:rl:probe:") && k.endsWith(":5"))
                .noneMatch(k -> k.contains("203.0.113.7") || k.contains("example"))
                // 不是裸哈希：没有密钥不能枚举 IP 还原
                .noneMatch(k -> k.contains(Hashes.sha256Hex("203.0.113.7").substring(0, 32)));
        assertThat(ttls.values()).containsOnly(Duration.ofSeconds(660));
        assertThatThrownBy(() -> limiter.check(SCENE, "203.0.113.7", "b@example.test"))
                .isInstanceOf(BizException.class);
    }

    @Test
    void redisDownDoesNotBlock() {
        when(redis.opsForValue()).thenThrow(new IllegalStateException("down"));
        assertThatCode(() -> limiter.check(SCENE, "203.0.113.7", "a@example.test"))
                .doesNotThrowAnyException();
    }
}
