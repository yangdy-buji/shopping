package com.yuanyuan.chat.infrastructure;

import com.yuanyuan.chat.application.ChatStreamHub;
import com.yuanyuan.chat.application.ChatWake;
import java.nio.charset.StandardCharsets;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.stereotype.Component;

/**
 * 频道 {@code shop:chat:wake} 只带会话号。发布放到虚拟线程里：Redis 不可用时每次要等满命令超时，不能拖住发消息的请求。
 * 订阅复用缓存失效的监听容器（启动不依赖 Redis，断线由容器自己重连）。
 */
@Component
class RedisChatWake implements ChatWake {

    static final String CHANNEL = "shop:chat:wake";

    private static final Logger log = LoggerFactory.getLogger(RedisChatWake.class);

    private final ObjectProvider<StringRedisTemplate> redis;

    RedisChatWake(
            ObjectProvider<StringRedisTemplate> redis,
            @Qualifier("cacheInvalidationListenerContainer") ObjectProvider<RedisMessageListenerContainer> container,
            ChatStreamHub streams) {
        this.redis = redis;
        container.ifAvailable(c -> c.addMessageListener(
                (message, pattern) -> {
                    try {
                        streams.wake(Long.parseLong(new String(message.getBody(), StandardCharsets.UTF_8)));
                    } catch (NumberFormatException e) {
                        log.warn("chat wake ignored: not a session id");
                    }
                },
                new ChannelTopic(CHANNEL)));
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
                log.warn("chat wake broadcast failed: {}", e.getClass().getSimpleName());
            }
        });
    }
}
