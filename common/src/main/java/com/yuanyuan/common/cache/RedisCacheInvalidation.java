package com.yuanyuan.common.cache;

import java.nio.charset.StandardCharsets;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

/**
 * Redis pub/sub 实现：broadcast 经 {@code PUBLISH shop:cache-evict:{topic}}，所有实例（含本实例）的订阅者收到后执行回调。
 * 发布失败（Redis 不可用）只记日志：调用方已清本实例，其他实例按缓存 TTL 过期。
 */
public class RedisCacheInvalidation implements LocalCacheInvalidation {

    private static final Logger log = LoggerFactory.getLogger(RedisCacheInvalidation.class);

    private final StringRedisTemplate redis;
    private final RedisMessageListenerContainer container;

    public RedisCacheInvalidation(StringRedisTemplate redis, RedisMessageListenerContainer container) {
        this.redis = redis;
        this.container = container;
    }

    @Override
    public void broadcast(String topic, String payload) {
        try {
            redis.convertAndSend(LocalCacheInvalidation.channel(topic), payload);
        } catch (RuntimeException e) {
            log.warn("cache invalidation broadcast failed, topic={}: {}", topic, e.toString());
        }
    }

    @Override
    public void subscribe(String topic, Consumer<String> handler) {
        container.addMessageListener(
                (message, pattern) -> {
                    try {
                        handler.accept(new String(message.getBody(), StandardCharsets.UTF_8));
                    } catch (RuntimeException e) {
                        log.warn("cache invalidation handler failed, topic={}", topic, e);
                    }
                },
                new ChannelTopic(LocalCacheInvalidation.channel(topic)));
    }
}
