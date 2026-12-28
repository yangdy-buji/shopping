package com.yuanyuan.trade.application.checkout;

import com.yuanyuan.trade.api.CheckoutApi;
import com.yuanyuan.trade.domain.CheckoutSession;
import com.yuanyuan.trade.domain.CheckoutSnapshot;
import com.yuanyuan.trade.infrastructure.TradeJson;
import java.time.Duration;
import java.util.List;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

/**
 * 结算会话的 Redis 存储（交易“Redis 键”）：会话 trade:checkout:session:{sid}（30 分钟，每次读写续期，Lua 比较 version 后写回）、
 * 最近一次计算结果 trade:checkout:result:{sid}（同有效期）、计价快照 trade:submit_token:{token}（10 分钟）、
 * 已下单标记 trade:checkout:placed:{sid}（1 天，值为 用户:父单号，刷新已提交的结算页时据此转到支付结果页，cn-#140）、
 * 提交处理中标记 trade:submit_token:{token}:processing（防并发重复提交，带 TTL，失败时删除恢复可用）。
 */
@Component
public class CheckoutStore {

    static final Duration SESSION_TTL = Duration.ofMinutes(30);
    static final Duration TOKEN_TTL = Duration.ofMinutes(10);
    static final Duration PROCESSING_TTL = Duration.ofMinutes(2);
    static final Duration PLACED_TTL = Duration.ofDays(1);

    /** KEYS[1] 会话键；ARGV[1] 期望 version（-1 表示新建）；ARGV[2] 新值；ARGV[3] TTL 秒。 */
    private static final DefaultRedisScript<Long> CAS = new DefaultRedisScript<>("""
            local cur = redis.call('GET', KEYS[1])
            if ARGV[1] == '-1' then
              if cur then return 0 end
            else
              if not cur then return 0 end
              if tostring(cjson.decode(cur)['version']) ~= ARGV[1] then return 0 end
            end
            redis.call('SET', KEYS[1], ARGV[2], 'EX', tonumber(ARGV[3]))
            return 1""", Long.class);

    private final StringRedisTemplate redis;

    CheckoutStore(StringRedisTemplate redis) {
        this.redis = redis;
    }

    static String sessionKey(String sid) {
        return "trade:checkout:session:" + sid;
    }

    static String resultKey(String sid) {
        return "trade:checkout:result:" + sid;
    }

    static String tokenKey(String token) {
        return "trade:submit_token:" + token;
    }

    public CheckoutSession load(String sid) {
        return TradeJson.read(redis.opsForValue().get(sessionKey(sid)), CheckoutSession.class);
    }

    /** expectedVersion = -1 新建；否则比较 version 后写回。返回是否成功。 */
    public boolean save(CheckoutSession s, long expectedVersion) {
        Long ok = redis.execute(
                CAS,
                List.of(sessionKey(s.sid())),
                String.valueOf(expectedVersion),
                TradeJson.write(s),
                String.valueOf(SESSION_TTL.toSeconds()));
        return ok != null && ok == 1L;
    }

    public void touch(String sid) {
        redis.expire(sessionKey(sid), SESSION_TTL);
        redis.expire(resultKey(sid), SESSION_TTL);
    }

    public CheckoutApi.CheckoutResult lastResult(String sid) {
        return TradeJson.read(redis.opsForValue().get(resultKey(sid)), CheckoutApi.CheckoutResult.class);
    }

    public void saveResult(String sid, CheckoutApi.CheckoutResult r) {
        redis.opsForValue().set(resultKey(sid), TradeJson.write(r), SESSION_TTL);
    }

    public CheckoutSnapshot snapshot(String token) {
        return TradeJson.read(redis.opsForValue().get(tokenKey(token)), CheckoutSnapshot.class);
    }

    public void saveSnapshot(String token, CheckoutSnapshot s) {
        redis.opsForValue().set(tokenKey(token), TradeJson.write(s), TOKEN_TTL);
    }

    public void deleteSnapshot(String token) {
        if (token != null) {
            redis.delete(tokenKey(token));
        }
    }

    /** 原子置为“处理中”；已在处理返回 false。 */
    public boolean markProcessing(String token) {
        return Boolean.TRUE.equals(
                redis.opsForValue().setIfAbsent(tokenKey(token) + ":processing", "1", PROCESSING_TTL));
    }

    public boolean processing(String token) {
        return Boolean.TRUE.equals(redis.hasKey(tokenKey(token) + ":processing"));
    }

    public void clearProcessing(String token) {
        redis.delete(tokenKey(token) + ":processing");
    }

    static String placedKey(String sid) {
        return "trade:checkout:placed:" + sid;
    }

    /** 本人这次结算已生成的父单号；没有下单、已过 1 天或不是本人时返回 null。 */
    public String placedParent(String sid, long userId) {
        String v = redis.opsForValue().get(placedKey(sid));
        String prefix = userId + ":";
        return v != null && v.startsWith(prefix) ? v.substring(prefix.length()) : null;
    }

    /** 提交成功：记下父单号，再删除会话、结果缓存与快照。 */
    public void complete(String sid, String token, long userId, String parentOrderNo) {
        redis.opsForValue().set(placedKey(sid), userId + ":" + parentOrderNo, PLACED_TTL);
        redis.delete(List.of(sessionKey(sid), resultKey(sid), tokenKey(token)));
    }
}
