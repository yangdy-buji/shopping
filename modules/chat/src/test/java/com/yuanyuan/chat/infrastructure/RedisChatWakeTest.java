package com.yuanyuan.chat.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.mock;

import com.yuanyuan.chat.application.ChatStreamHub;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.data.redis.listener.Topic;

/** Redis 只是唤醒：订阅慢或抛错不拖住构造（即不拖住请求与启动），后台重试到成功；发布失败不外抛。 */
class RedisChatWakeTest {

    /** 前 failures 次订阅抛 QueryTimeoutException（Redis 命令超时的测试替身），之后成功。 */
    static final class SlowContainer extends RedisMessageListenerContainer {
        final AtomicInteger calls = new AtomicInteger();
        final CountDownLatch subscribed = new CountDownLatch(1);
        final int failures;

        SlowContainer(int failures) {
            this.failures = failures;
        }

        @Override
        public void addMessageListener(MessageListener listener, Topic topic) {
            if (calls.incrementAndGet() <= failures) {
                throw new QueryTimeoutException("Redis command timed out");
            }
            subscribed.countDown();
        }

        @Override
        public void removeMessageListener(MessageListener listener) {
            // 容器未启动，无事可做
        }
    }

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> provider(T value) {
        ObjectProvider<T> p = mock(ObjectProvider.class);
        org.mockito.Mockito.when(p.getIfAvailable()).thenReturn(value);
        return p;
    }

    @Test
    void failedSubscribeNeitherBlocksNorThrowsAndIsRetriedUntilItWorks() throws Exception {
        SlowContainer container = new SlowContainer(2);
        RedisChatWake wake = new RedisChatWake(
                provider(null), provider(container), mock(ChatStreamHub.class), Duration.ofMillis(20));
        // 构造已返回，且前几次订阅在后台失败
        assertThat(container.subscribed.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(container.calls.get()).isEqualTo(3);
        // 替身在 addMessageListener 里先放行闩，RedisChatWake 随后才置 subscribed，这里要等它，不能立即断言
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!wake.subscribed() && System.nanoTime() < deadline) {
            Thread.sleep(5);
        }
        assertThat(wake.subscribed()).isTrue();
        wake.close();
    }

    @Test
    void broadcastFailureIsSwallowed() throws Exception {
        StringRedisTemplate template = mock(StringRedisTemplate.class);
        CountDownLatch sent = new CountDownLatch(1);
        org.mockito.Mockito.doAnswer(i -> {
                    sent.countDown();
                    throw new QueryTimeoutException("Redis command timed out");
                })
                .when(template)
                .convertAndSend(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString());
        RedisChatWake wake =
                new RedisChatWake(provider(template), provider(null), mock(ChatStreamHub.class), Duration.ofMillis(20));
        assertThatCode(() -> wake.broadcast(7L)).doesNotThrowAnyException();
        assertThat(sent.await(5, TimeUnit.SECONDS)).isTrue();
    }
}
