package com.yuanyuan.common.cache;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** 无 Redis 时的实现：广播只回调本进程的订阅者（单实例与模块测试）。 */
public class InProcessCacheInvalidation implements LocalCacheInvalidation {

    private static final Logger log = LoggerFactory.getLogger(InProcessCacheInvalidation.class);

    private final Map<String, List<Consumer<String>>> handlers = new ConcurrentHashMap<>();

    @Override
    public void broadcast(String topic, String payload) {
        for (Consumer<String> h : handlers.getOrDefault(topic, List.of())) {
            try {
                h.accept(payload);
            } catch (RuntimeException e) {
                log.warn("cache invalidation handler failed, topic={}", topic, e);
            }
        }
    }

    @Override
    public void subscribe(String topic, Consumer<String> handler) {
        handlers.computeIfAbsent(topic, k -> new CopyOnWriteArrayList<>()).add(handler);
    }
}
