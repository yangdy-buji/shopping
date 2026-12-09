package com.yuanyuan.web.open.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.config.SysConfig;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

/** 开放接口限流：超限抛 OPEN_RATE_LIMITED 并带 Retry-After 秒数；Redis 不可用时放行。 */
class OpenRateLimiterTest {

    @SuppressWarnings("unchecked")
    final ValueOperations<String, String> ops = mock(ValueOperations.class);

    final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    final SysConfig config = key -> Optional.empty();
    // 2026-11-13T07:59:30Z = 洛杉矶 2026-11-12 23:59:30（业务日还剩 30 秒）
    final Clock clock = Clock.fixed(Instant.parse("2026-11-13T07:59:30Z"), ZoneOffset.UTC);
    final OpenRateLimiter limiter = new OpenRateLimiter(redis, config, clock);

    OpenRateLimiterTest() {
        when(redis.opsForValue()).thenReturn(ops);
    }

    @Test
    void perMinuteLimitCarriesRetryAfter() {
        when(ops.increment(startsWith("open:rl:validate:1:m"))).thenReturn(61L);
        BizException e = catchThrowableOfType(BizException.class, () -> limiter.validate(1));
        assertThat(e.code()).isEqualTo("OPEN_RATE_LIMITED");
        assertThat(e.details()).containsEntry("retryAfterSeconds", 30L).containsEntry("limit", 60);
    }

    @Test
    void dailySubmitWindowUsesLosAngelesBusinessDay() {
        when(ops.increment(startsWith("open:rl:submit:1:d2026-11-12"))).thenReturn(1L);
        when(ops.increment("open:rl:submit:1:ACME-K1:d2026-11-12")).thenReturn(21L);
        BizException e = catchThrowableOfType(BizException.class, () -> limiter.submit(1, "ACME-K1"));
        assertThat(e.details()).containsEntry("retryAfterSeconds", 30L).containsEntry("limit", 20);
    }

    @Test
    void withinLimitAndRedisDownAreAllowed() {
        when(ops.increment(anyString())).thenReturn(1L);
        assertThatCode(() -> limiter.perKey("yy_live_abcd1234")).doesNotThrowAnyException();
        when(ops.increment(anyString())).thenThrow(new IllegalStateException("redis down"));
        assertThatCode(() -> limiter.submit(1, null)).doesNotThrowAnyException();
    }

    @Test
    void publicEndpointsAreLimitedPerClientIp() {
        when(ops.increment("open:rl:pub:203.0.113.9:m" + 1_794_556_770L / 60)).thenReturn(301L);
        BizException e = catchThrowableOfType(BizException.class, () -> limiter.publicPerIp("203.0.113.9"));
        assertThat(e.code()).isEqualTo("OPEN_RATE_LIMITED");
        assertThat(e.details()).containsEntry("limit", 300);
    }

    @Test
    void authFailuresBlockTheIpOnlyAfterTheLimitWithoutCountingTheCheck() {
        String key = "open:rl:authfail:203.0.113.9:m" + 1_794_556_770L / 60;
        when(ops.get(key)).thenReturn("29");
        assertThatCode(() -> limiter.rejectIfAuthFailuresExceeded("203.0.113.9"))
                .doesNotThrowAnyException();
        when(ops.get(key)).thenReturn("30");
        BizException e =
                catchThrowableOfType(BizException.class, () -> limiter.rejectIfAuthFailuresExceeded("203.0.113.9"));
        assertThat(e.details()).containsEntry("retryAfterSeconds", 30L).containsEntry("limit", 30);
        verify(ops, never()).increment(anyString());

        when(ops.increment(key)).thenReturn(1L);
        limiter.authFailed("203.0.113.9");
        verify(ops).increment(key);
        verify(redis).expire(key, java.time.Duration.ofSeconds(70));
    }

    @Test
    void authFailureCountingTreatsRedisOutageAsAllowed() {
        when(ops.get(anyString())).thenThrow(new IllegalStateException("redis down"));
        when(ops.increment(anyString())).thenThrow(new IllegalStateException("redis down"));
        assertThatCode(() -> limiter.rejectIfAuthFailuresExceeded("203.0.113.9"))
                .doesNotThrowAnyException();
        assertThatCode(() -> limiter.authFailed("203.0.113.9")).doesNotThrowAnyException();
    }
}
