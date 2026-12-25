package com.yuanyuan.config.application;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 进程内缓存快照：超过 TTL 后由下一次读取同步刷新；刷新失败时继续使用旧快照（数据库短暂不可用不影响读取）。
 *
 * <p>加载途中被失效的快照不算新：加载可能在改动提交前就读了库，若当成新快照，改动要等 TTL 过后才生效（变更 iteration-5 #1055）。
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
    /** 失效次数；与 {@link #loadedVersion} 不同说明快照开始加载之后又失效过。 */
    private final AtomicLong version = new AtomicLong();

    private volatile long loadedVersion;

    RefreshingSnapshot(Supplier<T> loader, Duration ttl, Clock clock, T initial) {
        this.loader = loader;
        this.ttl = ttl;
        this.clock = clock;
        this.value = initial;
    }

    T get() {
        if (stale()) {
            synchronized (this) {
                if (stale()) {
                    refresh();
                }
            }
        }
        return value;
    }

    void invalidate() {
        version.incrementAndGet();
    }

    private boolean stale() {
        return loadedVersion != version.get() || clock.instant().isAfter(loadedAt.plus(ttl));
    }

    private void refresh() {
        long loading = version.get(); // 必须在读库之前取
        try {
            value = loader.get();
        } catch (RuntimeException e) {
            log.warn("config snapshot refresh failed, keep previous snapshot", e);
        } finally {
            loadedAt = clock.instant();
            loadedVersion = loading;
        }
    }
}
