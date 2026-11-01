package com.yuanyuan.user.infrastructure;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

/**
 * 风控频率计数（Redis 固定窗口，INCR + EXPIRE；设计 {@code risk:v:{scene}:{dim}:{hash}:{window}}）。
 * 一次 Lua 调用完成本次判定的全部计数，减少往返（assess 耗时目标 &lt; 30ms）。故障时抛异常，由上层按 ALLOW 降级。
 */
@Component
public class RiskCounters {

    @SuppressWarnings("rawtypes")
    private static final DefaultRedisScript<List> INCR_ALL = new DefaultRedisScript<>(
            "local r = {} for i, k in ipairs(KEYS) do local n = redis.call('INCR', k) "
                    + "if n == 1 then redis.call('EXPIRE', k, ARGV[i]) end r[i] = n end return r",
            List.class);

    private final StringRedisTemplate redis;

    public RiskCounters(StringRedisTemplate redis) {
        this.redis = redis;
    }

    /** 各键加 1 并返回加后的值（与 keys 同序）；ttls 为各键的过期时间。 */
    public List<Long> incrementAll(List<String> keys, List<Duration> ttls) {
        if (keys.isEmpty()) {
            return List.of();
        }
        Object[] args = ttls.stream().map(d -> String.valueOf(d.toSeconds())).toArray();
        List<?> raw = redis.execute(INCR_ALL, keys, args);
        List<Long> out = new ArrayList<>(keys.size());
        for (Object o : raw) {
            out.add(((Number) o).longValue());
        }
        return out;
    }
}
