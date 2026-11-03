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

    /**
     * 先以 SET NX 占用请求号（KEYS[1]，ARGV[1] 为占位秒数），占到才对其余键 INCR；没占到（同一 requestId 的并发 / 重复判定）只读当前值。
     * 返回 {占到 ? 1 : 0, 各键计数...}。占位与计数在同一脚本内原子完成（review 跟进 C，变更 iteration-4 #197）。
     */
    @SuppressWarnings("rawtypes")
    private static final DefaultRedisScript<List> CLAIM_AND_INCR = new DefaultRedisScript<>("""
            local claimed = redis.call('SET', KEYS[1], '1', 'NX', 'EX', ARGV[1])
            local r = {claimed and 1 or 0}
            for i = 2, #KEYS do
              local n
              if claimed then
                n = redis.call('INCR', KEYS[i])
                if n == 1 then redis.call('EXPIRE', KEYS[i], ARGV[i]) end
              else
                n = tonumber(redis.call('GET', KEYS[i]) or '0')
              end
              r[i] = n
            end
            return r
            """, List.class);

    /** 一次判定的计数结果：claimed = 本次占到请求号并计了数；counts 与传入的键同序。 */
    public record Counts(boolean claimed, List<Long> counts) {}

    private final StringRedisTemplate redis;

    public RiskCounters(StringRedisTemplate redis) {
        this.redis = redis;
    }

    /**
     * 同一请求号只计一次：占用 claimKey（过期 claimTtl）成功才各键加 1；占用失败（并发或重复的同一 requestId）返回各键当前值、不加。
     */
    public Counts incrementOnce(String claimKey, Duration claimTtl, List<String> keys, List<Duration> ttls) {
        List<String> allKeys = new ArrayList<>(keys.size() + 1);
        allKeys.add(claimKey);
        allKeys.addAll(keys);
        Object[] args = new Object[keys.size() + 1];
        args[0] = String.valueOf(claimTtl.toSeconds());
        for (int i = 0; i < ttls.size(); i++) {
            args[i + 1] = String.valueOf(ttls.get(i).toSeconds());
        }
        List<?> raw = redis.execute(CLAIM_AND_INCR, allKeys, args);
        List<Long> out = new ArrayList<>(keys.size());
        for (int i = 1; i < raw.size(); i++) {
            out.add(((Number) raw.get(i)).longValue());
        }
        return new Counts(((Number) raw.getFirst()).longValue() == 1, out);
    }
}
