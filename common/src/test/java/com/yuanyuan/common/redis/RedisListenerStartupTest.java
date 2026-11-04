package com.yuanyuan.common.redis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

class RedisListenerStartupTest {

    @SuppressWarnings("unchecked")
    RedisListenerStartup startup(RedisMessageListenerContainer... containers) {
        ObjectProvider<RedisMessageListenerContainer> p = mock(ObjectProvider.class);
        when(p.orderedStream()).thenAnswer(i -> Stream.of(containers));
        return new RedisListenerStartup(p, Duration.ofMillis(10));
    }

    @Test
    void postProcessorTurnsOffAutoStartupOnlyForListenerContainers() {
        RedisMessageListenerContainer c = new RedisMessageListenerContainer();
        Object other = new Object();
        var bpp = RedisListenerStartup.disableAutoStartup();
        assertThat(bpp.postProcessBeforeInitialization(c, "c")).isSameAs(c);
        assertThat(bpp.postProcessBeforeInitialization(other, "o")).isSameAs(other);
        assertThat(c.isAutoStartup()).isFalse();
    }

    @Test
    void startsContainersSynchronouslyWhenRedisIsUp() {
        RedisMessageListenerContainer c = mock(RedisMessageListenerContainer.class);
        RedisListenerStartup s = startup(c);
        s.start();
        verify(c).start();
        assertThat(s.isRunning()).isTrue();
        s.stop();
        assertThat(s.isRunning()).isFalse();
    }

    @Test
    void failureDoesNotPropagateAndIsRetriedUntilItWorks() {
        RedisMessageListenerContainer c = mock(RedisMessageListenerContainer.class);
        doThrow(new RedisConnectionFailureException("down"))
                .doThrow(new RedisConnectionFailureException("down"))
                .doNothing()
                .when(c)
                .start();
        RedisListenerStartup s = startup(c);
        s.start();
        await().atMost(Duration.ofSeconds(5))
                .untilAsserted(() -> verify(c, times(3)).start());
        verify(c, times(2)).stop();
        s.stop();
    }

    @Test
    void stopEndsTheRetryLoop() throws Exception {
        RedisMessageListenerContainer c = mock(RedisMessageListenerContainer.class);
        doThrow(new RedisConnectionFailureException("down")).when(c).start();
        doThrow(new IllegalStateException("not running")).when(c).stop();
        RedisListenerStartup s = startup(c);
        s.start();
        await().atMost(Duration.ofSeconds(5))
                .untilAsserted(() -> verify(c, org.mockito.Mockito.atLeast(2)).start());
        s.stop();
        Thread.sleep(50);
        org.mockito.Mockito.clearInvocations(c);
        Thread.sleep(100);
        org.mockito.Mockito.verifyNoInteractions(c);
        doNothing().when(c).start();
    }
}
