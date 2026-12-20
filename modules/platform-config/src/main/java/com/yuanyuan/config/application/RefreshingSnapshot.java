package com.yuanyuan.config.application;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 进程内缓存快照：超过 TTL 后由下一次读取同步刷新；刷新失败时继续使用旧快照（数据库短暂不可用不影响读取）。
 */
final class RefreshingSnapshot<T> {

    private static final Logger log = LoggerFactory.getLogger(RefreshingSnapshot.class);

    /** 跨实例失效广播的负载：不带内容，只表示“整份快照失效”，各实例自己从库里重载。 */
    static final String INVALIDATE_ALL = "all";

    private final Supplier<T> loader;
    private final Duration ttl;
    private final Clock clock;
    private volatile T value;
    private volatile Instant loadedAt = Instant.EPOCH;

    RefreshingSnapshot(Supplier<T> loader, Duration ttl, Clock clock, T initial) {
        this.loader = loader;
        this.ttl = ttl;
        this.clock = clock;
        this.value = initial;
    }

    T get() {
        if (clock.instant().isAfter(loadedAt.plus(ttl))) {
            synchronized (this) {
                if (clock.instant().isAfter(loadedAt.plus(ttl))) {
                    refresh();
                }
            }
        }
        return value;
    }

    void invalidate() {
        loadedAt = Instant.EPOCH;
    }

    private void refresh() {
        try {
            value = loader.get();
        } catch (RuntimeException e) {
            log.warn("config snapshot refresh failed, keep previous snapshot", e);
        } finally {
            loadedAt = clock.instant();
        }
    }
}
