package com.yuanyuan.chat.infrastructure;

import com.yuanyuan.chat.application.ChatAiIpQuota;
import com.yuanyuan.chat.domain.ChatClientNet;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.common.crypto.SecurityKeys;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;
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

    private final ObjectProvider<StringRedisTemplate> redis;
    private final ObjectProvider<SecurityKeys> keys;
    private final Clock clock;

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
            Long n = t.opsForValue().increment(key);
            if (n != null && n == 1L) {
                t.expire(key, TTL);
            }
            return n == null || n <= max;
        } catch (RuntimeException e) {
            unavailable(e);
            return true;
        }
    }

    private static void unavailable(RuntimeException e) {
        log.warn("chat ai ip quota unavailable, allowed: cause={}", e.getClass().getSimpleName());
    }
}
