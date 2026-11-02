package com.yuanyuan.common.idempotency;

import java.time.Duration;
import java.util.List;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

/**
 * 基于 Redis 的幂等记录。值格式：{@code P|指纹}（处理中）或 {@code C|指纹|响应}（已完成），TTL 24 小时。
 */
public class RedisIdempotencyStore implements IdempotencyStore {

    private static final String IN_PROGRESS = "P";
    private static final String COMPLETED = "C";
    /** 处理中记录的租期：超时未完成（如进程崩溃）则允许重试。 */
    private static final Duration IN_PROGRESS_LEASE = Duration.ofMinutes(5);

    private static final DefaultRedisScript<Long> RELEASE_IN_PROGRESS = new DefaultRedisScript<>("""
            local v = redis.call('GET', KEYS[1])
            if v and string.sub(v, 1, string.len(ARGV[1])) == ARGV[1] then
              return redis.call('DEL', KEYS[1])
            end
            return 0""", Long.class);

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

    /**
     * 只删除“处理中”的记录：释放可能晚于租期到期，此时同一 Key 的另一次请求可能已接手并完成；无条件删除会抹掉已完成的首次结果，
     * 之后的重放会再次执行业务。GET 与 DEL 在一个 Lua 脚本里原子完成。
     */
    @Override
    public void release(IdempotencyKey key) {
        redis.execute(RELEASE_IN_PROGRESS, List.of(key.redisKey()), IN_PROGRESS + "|");
    }
}
