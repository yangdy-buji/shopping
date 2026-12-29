package com.yuanyuan.user.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.user.infrastructure.RedisRateLimiter;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 人机验证前先查手机号能不能用（cn-#155）：只在限次内提前查，超过后回到先验证再查。 */
class PhonePrecheckTest {

    final Map<String, Integer> counts = new HashMap<>();
    final Map<String, String> settings = new HashMap<>();
    final RedisRateLimiter limiter = mock(RedisRateLimiter.class);
    final RiskGate risk = mock(RiskGate.class);
    final SysConfig config = key -> Optional.ofNullable(settings.get(key));
    final PhonePrecheck precheck = new PhonePrecheck(risk, limiter, config);
    final AtomicInteger checked = new AtomicInteger();

    @BeforeEach
    void setUp() {
        when(risk.humanCheckEnabled()).thenReturn(true);
        when(limiter.withinLimit(anyString(), anyInt(), any()))
                .thenAnswer(i -> counts.merge(i.getArgument(0), 1, Integer::sum) <= i.<Integer>getArgument(1));
    }

    void ask(String token, String ip, int times) {
        for (int i = 0; i < times; i++) {
            precheck.run(token, ip, checked::incrementAndGet);
        }
    }

    @Test
    void eachIpGetsTenAnswersAnHourThenHasToPassTheHumanCheckFirst() {
        ask(null, "1.1.1.1", 15);
        assertThat(checked).hasValue(10);
        ask(null, "2.2.2.2", 1);
        assertThat(checked).hasValue(11);
    }

    @Test
    void manyIpsTogetherAreCappedForTheWholeSite() {
        settings.put(PhonePrecheck.SITE_HOURLY_KEY, "5");
        for (int i = 0; i < 20; i++) {
            ask(null, "10.0.0." + i, 1);
        }
        assertThat(checked).hasValue(5);
    }

    @Test
    void nothingIsAnsweredEarlyWithATokenWithoutAnIpOrWhenTheHumanCheckIsOff() {
        ask("token", "1.1.1.1", 1);
        ask(null, null, 1);
        when(risk.humanCheckEnabled()).thenReturn(false);
        ask(null, "1.1.1.1", 1);
        assertThat(checked).hasValue(0);
        assertThat(counts).isEmpty();
    }
}
