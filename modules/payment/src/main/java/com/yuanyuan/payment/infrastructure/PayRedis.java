package com.yuanyuan.payment.infrastructure;

import com.yuanyuan.common.crypto.Hashes;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

/**
 * 支付的 Redis 用途：
 *
 * <ul>
 *   <li>pay_no 级分布式锁（支付“二次支付”规则 5：防多端同时点击产生多笔尝试）
 *   <li>付款尝试失败计数（防恶意占库存与盗卡测试）：pay:fail:{维度}:{值哈希}，1 小时窗口；5 次要求人机验证，10 次暂停 24 小时
 *       （pay:block:…）。维度为 SESSION / USER / IP / FINGERPRINT，值取哈希，不在键里留明文 IP。设计的 pay_attempt_block 表随后续迭代建（变更 #64）
 * </ul>
 */
@Component
public class PayRedis {

    public static final int CHALLENGE_AT = 5;
    public static final int BLOCK_AT = 10;

    private static final DefaultRedisScript<Long> UNLOCK = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end",
            Long.class);

    private final StringRedisTemplate redis;

    public PayRedis(StringRedisTemplate redis) {
        this.redis = redis;
    }

    /** @return 锁令牌；未拿到返回 null */
    public String tryLock(String payNo, Duration ttl) {
        String token = UUID.randomUUID().toString();
        Boolean ok = redis.opsForValue().setIfAbsent("pay:lock:" + payNo, token, ttl);
        return Boolean.TRUE.equals(ok) ? token : null;
    }

    public void unlock(String payNo, String token) {
        if (token != null) {
            redis.execute(UNLOCK, List.of("pay:lock:" + payNo), token);
        }
    }

    public enum Level {
        NONE,
        CHALLENGE,
        BLOCK
    }

    public record Dim(String name, String value) {}

    public Level level(List<Dim> dims) {
        Level level = Level.NONE;
        for (Dim d : dims) {
            if (d.value() == null || d.value().isBlank()) {
                continue;
            }
            String k = key(d);
            if (Boolean.TRUE.equals(redis.hasKey("pay:block:" + k))) {
                return Level.BLOCK;
            }
            String v = redis.opsForValue().get("pay:fail:" + k);
            if (v != null && Long.parseLong(v) >= CHALLENGE_AT) {
                level = Level.CHALLENGE;
            }
        }
        return level;
    }

    public void recordFailure(List<Dim> dims) {
        for (Dim d : dims) {
            if (d.value() == null || d.value().isBlank()) {
                continue;
            }
            String k = key(d);
            Long n = redis.opsForValue().increment("pay:fail:" + k);
            if (n != null && n == 1L) {
                redis.expire("pay:fail:" + k, Duration.ofHours(1));
            }
            if (n != null && n >= BLOCK_AT) {
                redis.opsForValue().set("pay:block:" + k, "1", Duration.ofHours(24));
            }
        }
    }

    private static String key(Dim d) {
        return d.name() + ":" + Hashes.sha256Hex(d.value()).substring(0, 32);
    }
}
