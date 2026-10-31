package com.yuanyuan.common.idempotency;

import java.time.Duration;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * 基于 Redis 的幂等记录。值格式：{@code P|指纹}（处理中）或 {@code C|指纹|响应}（已完成），TTL 24 小时。
 */
public class RedisIdempotencyStore implements IdempotencyStore {

    private static final String IN_PROGRESS = "P";
    private static final String COMPLETED = "C";
    /** 处理中记录的租期：超时未完成（如进程崩溃）则允许重试。 */
    private static final Duration IN_PROGRESS_LEASE = Duration.ofMinutes(5);

    private final StringRedisTemplate redis;
    private final Duration ttl;

    public RedisIdempotencyStore(StringRedisTemplate redis) {
        this(redis, DEFAULT_TTL);
    }

    public RedisIdempotencyStore(StringRedisTemplate redis, Duration ttl) {
        this.redis = redis;
        this.ttl = ttl;
    }

    @Override
    public Begin begin(IdempotencyKey key, String requestFingerprint) {
        String redisKey = key.redisKey();
        for (int attempt = 0; attempt < 2; attempt++) {
            Boolean acquired = redis.opsForValue()
                    .setIfAbsent(redisKey, IN_PROGRESS + "|" + requestFingerprint, IN_PROGRESS_LEASE);
            if (Boolean.TRUE.equals(acquired)) {
                return new Begin.Started();
            }
            String existing = redis.opsForValue().get(redisKey);
            if (existing == null) {
                continue; // 刚好过期或被释放，重试一次
            }
            return interpret(existing, requestFingerprint);
        }
        return new Begin.InProgress();
    }

    private static Begin interpret(String existing, String requestFingerprint) {
        String[] parts = existing.split("\\|", 3);
        String fingerprint = parts.length > 1 ? parts[1] : "";
        if (!fingerprint.equals(requestFingerprint)) {
            return new Begin.Mismatch();
        }
        if (COMPLETED.equals(parts[0])) {
            return new Begin.Completed(parts.length > 2 ? parts[2] : "");
        }
        return new Begin.InProgress();
    }

    @Override
    public void complete(IdempotencyKey key, String requestFingerprint, String response) {
        redis.opsForValue().set(key.redisKey(), COMPLETED + "|" + requestFingerprint + "|" + response, ttl);
    }

    @Override
    public void release(IdempotencyKey key) {
        redis.delete(key.redisKey());
    }
}
