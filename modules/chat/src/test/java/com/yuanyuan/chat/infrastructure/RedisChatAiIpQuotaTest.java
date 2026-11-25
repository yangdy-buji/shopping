package com.yuanyuan.chat.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.crypto.SecurityKeys;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;

class RedisChatAiIpQuotaTest {

    static final String SESSION = "shop:chat:ai-ip:session:7";

    final StringRedisTemplate redis = mock(StringRedisTemplate.class);

    @SuppressWarnings("unchecked")
    final ValueOperations<String, String> values = mock(ValueOperations.class);

    @SuppressWarnings("unchecked")
    final ObjectProvider<StringRedisTemplate> provider = mock(ObjectProvider.class);

    @SuppressWarnings("unchecked")
    final ObjectProvider<SecurityKeys> keys = mock(ObjectProvider.class);

    /** 洛杉矶还是 24 日，UTC 已是 25 日。 */
    final RedisChatAiIpQuota quota =
            new RedisChatAiIpQuota(provider, keys, Clock.fixed(Instant.parse("2026-11-25T01:00:00Z"), ZoneOffset.UTC));

    @BeforeEach
    void setUp() {
        SecurityKeys k = mock(SecurityKeys.class);
        when(k.hmacKey()).thenReturn("k".repeat(32).getBytes());
        when(keys.getObject()).thenReturn(k);
        when(provider.getIfAvailable()).thenReturn(redis);
        when(redis.opsForValue()).thenReturn(values);
    }

    @Test
    @SuppressWarnings("unchecked")
    void theLimitIsInclusiveAndTheKeyIsTheUtcDay() {
        when(values.get(SESSION)).thenReturn("hash");
        when(redis.execute(any(RedisScript.class), eq(List.of("shop:chat:ai-ip:2026-11-25:hash")), eq("172800")))
                .thenReturn(1L, 2L, 3L);
        assertThat(quota.count(7, 2)).isTrue();
        assertThat(quota.count(7, 2)).isTrue();
        assertThat(quota.count(7, 2)).isFalse();
    }

    @Test
    @SuppressWarnings("unchecked")
    void unknownSourcesAreNotLimited() {
        assertThat(quota.count(7, 1)).isTrue();
        quota.seen(7, null);
        quota.seen(7, "not-an-ip");
        verify(values, org.mockito.Mockito.never()).set(anyString(), anyString(), any(Duration.class));
        verify(redis, org.mockito.Mockito.never()).execute(any(RedisScript.class), any(List.class), any());
    }

    @Test
    void whenRedisIsDownEverythingIsAllowed() {
        when(values.get(SESSION)).thenThrow(new RedisConnectionFailureException("down"));
        doThrow(new RedisConnectionFailureException("down"))
                .when(values)
                .set(anyString(), anyString(), any(Duration.class));
        try (var log = new Warnings()) {
            for (int i = 0; i < 5; i++) {
                quota.seen(7, "203.0.113.9");
                assertThat(quota.count(7, 1)).isTrue();
            }
            // 10 分钟一条，不刷屏
            assertThat(log.count()).isEqualTo(1);
        }
    }

    private static final class Warnings implements AutoCloseable {
        private final ch.qos.logback.classic.Logger logger =
                (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(RedisChatAiIpQuota.class);
        private final ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> events =
                new ch.qos.logback.core.read.ListAppender<>();

        Warnings() {
            events.start();
            logger.addAppender(events);
        }

        int count() {
            return events.list.size();
        }

        @Override
        public void close() {
            logger.detachAppender(events);
        }
    }

    @Test
    void withoutRedisNothingIsCounted() {
        when(provider.getIfAvailable()).thenReturn(null);
        quota.seen(7, "203.0.113.9");
        assertThat(quota.count(7, 1)).isTrue();
        verifyNoInteractions(values);
    }
}
