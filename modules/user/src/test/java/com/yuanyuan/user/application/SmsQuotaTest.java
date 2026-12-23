package com.yuanyuan.user.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.ErrorCode;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.user.api.UserError;
import com.yuanyuan.user.infrastructure.RedisRateLimiter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

/** 短信条数上限（cn-#90）：同一手机号每小时、每天，全站每天；上限可在运行参数里改。 */
class SmsQuotaTest {

    final Map<String, Integer> counts = new HashMap<>();
    final Map<String, String> settings = new HashMap<>();
    final RedisRateLimiter limiter = mock(RedisRateLimiter.class);
    final SysConfig config = key -> Optional.ofNullable(settings.get(key));
    final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    SmsQuota quota;

    @BeforeEach
    void setUp() {
        when(limiter.withinLimit(anyString(), anyInt(), any()))
                .thenAnswer(i -> counts.merge(i.getArgument(0), 1, Integer::sum) <= i.<Integer>getArgument(1));
        quota = at("2026-12-23T02:00:00Z");
    }

    SmsQuota at(String instant) {
        @SuppressWarnings("unchecked")
        ObjectProvider<MeterRegistry> meters = mock(ObjectProvider.class);
        when(meters.getIfAvailable()).thenReturn(registry);
        return new SmsQuota(limiter, config, meters, Clock.fixed(Instant.parse(instant), ZoneOffset.UTC));
    }

    static void assertRejected(ErrorCode code, Runnable r) {
        assertThatThrownBy(r::run)
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo(code.code()));
    }

    @Test
    void theSixthCodeWithinAnHourIsRefusedForThatPhoneOnly() {
        for (int i = 0; i < SmsQuota.PHONE_HOURLY; i++) {
            quota.acquire("p1");
        }
        assertRejected(UserError.AUTH_SMS_LIMIT, () -> quota.acquire("p1"));
        assertThatCode(() -> quota.acquire("p2")).doesNotThrowAnyException();
    }

    @Test
    void theDailyPhoneLimitAppliesAcrossHours() {
        settings.put(SmsQuota.PHONE_HOURLY_KEY, "100");
        for (int i = 0; i < SmsQuota.PHONE_DAILY; i++) {
            quota.acquire("p1");
        }
        assertRejected(UserError.AUTH_SMS_LIMIT, () -> quota.acquire("p1"));
    }

    @Test
    void theSiteCapStopsEveryPhoneCountsAMetricAndResetsTheNextDay() {
        settings.put(SmsQuota.SITE_DAILY_KEY, "2");
        quota.acquire("p1");
        quota.acquire("p2");
        assertRejected(UserError.AUTH_SMS_UNAVAILABLE, () -> quota.acquire("p3"));
        assertThat(registry.counter("shop.sms.daily.cap.rejected").count()).isEqualTo(1.0);

        assertThatCode(() -> at("2026-12-25T02:00:00Z").acquire("p3")).doesNotThrowAnyException();
    }
}
