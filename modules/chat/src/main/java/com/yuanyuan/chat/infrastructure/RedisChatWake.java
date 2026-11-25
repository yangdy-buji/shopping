package com.yuanyuan.chat.infrastructure;

import com.yuanyuan.chat.application.ChatStreamHub;
import com.yuanyuan.chat.application.ChatWake;
import jakarta.annotation.PreDestroy;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.stereotype.Component;

/**
 * 频道 {@code shop:chat:wake} 只带会话号。Redis 只是唤醒，慢或不可用都不能影响下行连接（没有唤醒也每 3 秒读库）：
 * 发布放到虚拟线程里；订阅也放到后台，失败只记 WARN（限频）并按间隔重试到成功，不在构造或请求线程里等 Redis 命令超时。
 * 订阅复用缓存失效的监听容器（启动不依赖 Redis，断线由容器自己重连）。
 */
@Component
class RedisChatWake implements ChatWake {

    static final String CHANNEL = "shop:chat:wake";

    private static final Logger log = LoggerFactory.getLogger(RedisChatWake.class);

    /** 同类 WARN 的最短间隔。 */
    private static final long WARN_EVERY_NANOS = Duration.ofMinutes(1).toNanos();

    private final ObjectProvider<StringRedisTemplate> redis;
    private final RedisMessageListenerContainer container;
    private final MessageListener listener;
    private final Duration retryInterval;
    private final AtomicLong lastWarn = new AtomicLong(System.nanoTime() - WARN_EVERY_NANOS);
    private volatile boolean closed;
    private volatile boolean subscribed;

    @Autowired
    RedisChatWake(
            ObjectProvider<StringRedisTemplate> redis,
            @Qualifier("cacheInvalidationListenerContainer") ObjectProvider<RedisMessageListenerContainer> container,
            ChatStreamHub streams,
            @Value("${shop.chat.stream.wake-subscribe-retry:PT5S}") Duration retryInterval) {
        this.redis = redis;
        this.container = container.getIfAvailable();
        this.retryInterval = retryInterval;
        this.listener = (message, pattern) -> {
            try {
                streams.wake(Long.parseLong(new String(message.getBody(), StandardCharsets.UTF_8)));
            } catch (NumberFormatException e) {
                log.warn("chat wake ignored: not a session id");
            }
        };
        if (this.container != null) {
            Thread.ofVirtual().name("chat-wake-subscribe").start(this::subscribeUntilDone);
        }
    }

    private void subscribeUntilDone() {
        while (!closed && !subscribed) {
            try {
                // 上一次失败可能已把监听器登记进容器；先摘掉再加，避免重复登记
                try {
                    container.removeMessageListener(listener);
                } catch (RuntimeException ignored) {
                    // 摘不掉也不影响重加
                }
                container.addMessageListener(listener, new ChannelTopic(CHANNEL));
                subscribed = true;
                return;
            } catch (RuntimeException e) {
                warnLimited("chat wake subscribe failed, retrying in " + retryInterval + ": "
                        + e.getClass().getSimpleName());
            }
            try {
                Thread.sleep(retryInterval);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    @PreDestroy
    void close() {
        closed = true;
    }

    boolean subscribed() {
        return subscribed;
    }

    private void warnLimited(String text) {
        long now = System.nanoTime();
        long last = lastWarn.get();
        if (now - last >= WARN_EVERY_NANOS && lastWarn.compareAndSet(last, now)) {
            log.warn(text);
        }
    }

    @Override
    public void broadcast(long sessionId) {
        StringRedisTemplate t = redis.getIfAvailable();
        if (t == null) {
            return;
        }
        Thread.ofVirtual().name("chat-wake").start(() -> {
            try {
                t.convertAndSend(CHANNEL, Long.toString(sessionId));
            } catch (RuntimeException e) {
                warnLimited("chat wake broadcast failed: " + e.getClass().getSimpleName());
            }
        });
    }
}
