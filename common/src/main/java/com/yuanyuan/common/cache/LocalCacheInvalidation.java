package com.yuanyuan.common.cache;

import java.util.function.Consumer;

/**
 * 进程内缓存的跨实例失效广播（phase1-closeout 切片 T，iteration-4 #333）。
 *
 * <p>用法：缓存所有者在本实例先清自己的条目，再 {@link #broadcast} 一条失效消息；每个实例（含本实例）启动时 {@link #subscribe}
 * 同一主题，收到后再清一次（清除幂等，重复无副作用）。消息尽力送达：发布失败只记日志、不影响调用方业务，丢失时各实例的条目按缓存 TTL 自然过期。
 * 负载只放缓存键所需的标识（id、卖家号），不得含个人信息。
 *
 * <p>实现：有 Redis 时为 Redis pub/sub（频道 {@code shop:cache-evict:{topic}}）；没有 Redis（纯模块测试）时为只在本进程内回调的实现。
 */
public interface LocalCacheInvalidation {

    /** 向所有实例（含本实例）广播一条失效消息。 */
    void broadcast(String topic, String payload);

    /** 订阅主题；回调在消息线程执行，须快速且自行捕获异常。 */
    void subscribe(String topic, Consumer<String> handler);

    /** Redis 频道名。 */
    static String channel(String topic) {
        return "shop:cache-evict:" + topic;
    }
}
