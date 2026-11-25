package com.yuanyuan.chat.infrastructure;

import com.yuanyuan.chat.application.ChatAiIpQuota;
import com.yuanyuan.chat.domain.ChatClientNet;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.common.crypto.SecurityKeys;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

/**
 * {@code shop:chat:ai-ip:session:{会话号}} = 来源的 HMAC；{@code shop:chat:ai-ip:{UTC 日}:{HMAC}} = 当日轮数。
 * 不在数据库事务里调用。
 */
@Component
class RedisChatAiIpQuota implements ChatAiIpQuota {

    static final String PREFIX = "shop:chat:ai-ip:";

    private static final Logger log = LoggerFactory.getLogger(RedisChatAiIpQuota.class);
    private static final Duration TTL = Duration.ofDays(2);
    private static final Duration WARN_EVERY = Duration.ofMinutes(10);

    /** 计数与过期一次做完：中间断开也不会留下不过期的键。 */
    private static final DefaultRedisScript<Long> COUNT = new DefaultRedisScript<>("""
            local n = redis.call('INCR', KEYS[1])
            if n == 1 then
              redis.call('EXPIRE', KEYS[1], ARGV[1])
            end
            return n
            """, Long.class);

    private final ObjectProvider<StringRedisTemplate> redis;
    private final ObjectProvider<SecurityKeys> keys;
    private final Clock clock;
    private final AtomicLong warnedAt = new AtomicLong();

    RedisChatAiIpQuota(ObjectProvider<StringRedisTemplate> redis, ObjectProvider<SecurityKeys> keys, Clock clock) {
        this.redis = redis;
        this.keys = keys;
        this.clock = clock;
    }

    @Override
    public void seen(long sessionId, String clientIp) {
        String net = ChatClientNet.of(clientIp).orElse(null);
        StringRedisTemplate t = redis.getIfAvailable();
        if (net == null || t == null) {
            return;
        }
        try {
            String hash = Hashes.hmacSha256Hex(keys.getObject().hmacKey(), "chat:ai-ip:" + net);
            t.opsForValue().set(PREFIX + "session:" + sessionId, hash, TTL);
        } catch (RuntimeException e) {
            unavailable(e);
        }
    }

    @Override
    public boolean count(long sessionId, int max) {
        StringRedisTemplate t = redis.getIfAvailable();
        if (t == null) {
            return true;
        }
        try {
            String hash = t.opsForValue().get(PREFIX + "session:" + sessionId);
            if (hash == null) {
                return true;
            }
            String key = PREFIX + LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC) + ":" + hash;
            Long n = t.execute(COUNT, List.of(key), Long.toString(TTL.toSeconds()));
            return n == null || n <= max;
        } catch (RuntimeException e) {
            unavailable(e);
            return true;
        }
    }

    private void unavailable(RuntimeException e) {
        long now = System.nanoTime();
        long last = warnedAt.get();
        if ((last != 0 && now - last < WARN_EVERY.toNanos()) || !warnedAt.compareAndSet(last, now)) {
            return;
        }
        log.warn("chat ai ip quota unavailable, allowed: cause={}", e.getClass().getSimpleName());
    }
}
