package com.yuanyuan.spi.runtime.credential;

import com.yuanyuan.spi.TokenCache;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.function.Supplier;

/**
 * 进程内令牌缓存（平台 SPI 计划 W5-3：一期每个副本各换各的，如 PayPal token 约 9 小时有效，多副本各换一次可以接受）。
 *
 * <ul>
 *   <li>按「包 code / 连接 id / 键名」隔离：{@link #scoped(String, String)} 给每次调用一个只看本连接的视图；
 *   <li>过期前提前刷新：剩余有效期不足 {@code min(refreshAhead, 有效期的一半)} 时重新换；换新失败而旧令牌仍未过期时继续用旧的；
 *   <li>同一个键同时只有一个线程在换新。
 * </ul>
 */
public final class InMemoryTokenCache {

    private record Entry(TokenCache.Token token, Instant loadedAt) {}

    private final ConcurrentMap<String, Entry> entries = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, Object> locks = new ConcurrentHashMap<>();
    private final Clock clock;
    private final Duration refreshAhead;

    public InMemoryTokenCache(Clock clock, Duration refreshAhead) {
        this.clock = clock;
        this.refreshAhead = refreshAhead;
    }

    /** 某个连接的视图（业务包只给连接内的键名）。 */
    public TokenCache scoped(String providerCode, String connectionId) {
        String prefix = providerCode + "/" + connectionId + "/";
        return new TokenCache() {
            @Override
            public String get(String key, Supplier<Token> loader) {
                return InMemoryTokenCache.this.get(prefix + key, loader);
            }

            @Override
            public void invalidate(String key) {
                entries.remove(prefix + key);
            }

            @Override
            public String toString() {
                return "TokenCache[" + prefix + "]";
            }
        };
    }

    String get(String key, Supplier<TokenCache.Token> loader) {
        Entry current = entries.get(key);
        Instant now = clock.instant();
        if (current != null && fresh(current, now)) {
            return current.token().value();
        }
        synchronized (locks.computeIfAbsent(key, k -> new Object())) {
            Entry again = entries.get(key);
            now = clock.instant();
            if (again != null && fresh(again, now)) {
                return again.token().value();
            }
            try {
                TokenCache.Token loaded = Objects.requireNonNull(loader.get(), "token loader returned null");
                entries.put(key, new Entry(loaded, now));
                return loaded.value();
            } catch (RuntimeException e) {
                if (again != null && !again.token().isExpired(now)) {
                    return again.token().value();
                }
                throw e;
            }
        }
    }

    private boolean fresh(Entry entry, Instant now) {
        Duration lifetime = Duration.between(entry.loadedAt(), entry.token().expiresAt());
        Duration ahead = lifetime.isNegative() ? Duration.ZERO : min(refreshAhead, lifetime.dividedBy(2));
        return now.isBefore(entry.token().expiresAt().minus(ahead));
    }

    private static Duration min(Duration a, Duration b) {
        return a.compareTo(b) <= 0 ? a : b;
    }
}
