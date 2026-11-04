package com.yuanyuan.web.admin.fulfillment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.config.SysConfig;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

/** 核销台查券限频（变更 iteration-5 #180）：默认每名员工每分钟 30 次，超限 429 带 Retry-After 秒数；Redis 故障放行。 */
class VoucherLookupRateLimiterTest {

    StringRedisTemplate redis = mock(StringRedisTemplate.class);

    @SuppressWarnings("unchecked")
    ValueOperations<String, String> ops = mock(ValueOperations.class);

    SysConfig config = mock(SysConfig.class);
    // 窗口内第 20 秒：Retry-After = 40
    VoucherLookupRateLimiter limiter = new VoucherLookupRateLimiter(
            redis, config, Clock.fixed(Instant.ofEpochSecond(60_000 + 20), ZoneOffset.UTC));

    @BeforeEach
    void setUp() {
        when(redis.opsForValue()).thenReturn(ops);
        when(config.getInt(VoucherLookupRateLimiter.LIMIT_KEY, VoucherLookupRateLimiter.DEFAULT_LIMIT))
                .thenReturn(VoucherLookupRateLimiter.DEFAULT_LIMIT);
    }

    @Test
    void thirtyLookupsPassAndTheNextIsRateLimitedPerOperator() {
        when(ops.increment("web:rl:voucher-lookup:7:1000")).thenReturn(30L);
        assertThatCode(() -> limiter.check(7)).doesNotThrowAnyException();
        when(ops.increment("web:rl:voucher-lookup:7:1000")).thenReturn(31L);
        assertThatThrownBy(() -> limiter.check(7)).isInstanceOfSatisfying(BizException.class, e -> {
            assertThat(e.code()).isEqualTo(CommonError.COMMON_RATE_LIMITED.name());
            assertThat(e.details()).containsEntry("retryAfterSeconds", 40L);
        });
    }

    @Test
    void redisFailureDoesNotStopTheDesk() {
        when(ops.increment(anyString())).thenThrow(new QueryTimeoutException("down"));
        assertThatCode(() -> limiter.check(7)).doesNotThrowAnyException();
    }
}
