package com.yuanyuan.plugin.supplycj;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 按连接的进程内令牌桶（待定 W4-3 的兜底：运行时的 Redis 预算由统一计量卡 R7 接入，之后这里只是第二道闸）。容量 = qps（至少 1），
 * 每秒回补 qps 个。不睡眠、不建线程：{@link #tryAcquire} 拿不到令牌时返回还要等的纳秒数，由调用方决定抛 RATE_LIMITED 还是等待。
 */
final class CjRateLimiter {

    private final Map<String, Bucket> buckets = new ConcurrentHashMap<>();

    /** @return 0 = 已取得；否则为还需等待的纳秒数（未取得） */
    long tryAcquire(String key, double qps, long nowNanos) {
        double rate = qps <= 0 ? 1 : qps;
        return buckets.computeIfAbsent(key, k -> new Bucket(rate, nowNanos)).take(rate, nowNanos);
    }

    private static final class Bucket {
        private double tokens;
        private long last;

        Bucket(double rate, long now) {
            this.tokens = Math.max(1, rate);
            this.last = now;
        }

        synchronized long take(double rate, long now) {
            double capacity = Math.max(1, rate);
            tokens = Math.min(capacity, tokens + (now - last) / 1e9 * rate);
            last = now;
            if (tokens >= 1) {
                tokens -= 1;
                return 0;
            }
            return (long) Math.ceil((1 - tokens) / rate * 1e9);
        }
    }
}
