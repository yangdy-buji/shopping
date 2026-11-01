package com.yuanyuan.trade.application.limit;

import com.yuanyuan.trade.api.CountDimension;
import com.yuanyuan.trade.infrastructure.TradeJson;
import com.yuanyuan.trade.infrastructure.TradeSqlMapper;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;

/**
 * Redis 计数校正（专题“废单与资源补偿”§10 对账与监控；交易“定时任务”）。计数存 Redis、不随数据库事务回滚，进程中断会留下残留，以库为准修正：
 *
 * <ul>
 *   <li>待付款配额 trade:unpaid:{ACCOUNT|ADDRESS|DEVICE}:{值} = 各维度下待付款（pay_status = UNPAID）父单数
 *   <li>限购计数 trade:limit:{limitId}:{窗口}:{维度}:{值} = purchase_record 中 COUNTED 记录数量合计
 * </ul>
 *
 * <p>防误改：提交事务内先改 Redis 再提交数据库，任一时刻都可能有“Redis 已加、库还没提交”的在途提交。所以只修正连续两轮观察到的同一差异
 * （本轮的 Redis 值与库值都与上一轮相同；上一轮的观察存在 trade:reconcile:{类型}，保留 3 个周期），并用比较后设置（Lua，Redis 值仍是观察值才写）
 * 避免覆盖两轮之间的新变化（变更 #100）。
 */
@Component
public class CounterReconciler {

    private static final Logger log = LoggerFactory.getLogger(CounterReconciler.class);
    static final String UNPAID_PREFIX = UnpaidQuota.PREFIX;
    static final String LIMIT_PREFIX = PurchaseLimitService.KEY_PREFIX;
    static final String OBSERVED_PREFIX = "trade:reconcile:";
    /** 待付款配额键的兜底过期（与 UnpaidQuota 一致）。 */
    private static final Duration UNPAID_TTL = Duration.ofDays(1);
    /** 限购计数键的过期（与 PurchaseLimitService 一致）。 */
    private static final Duration LIMIT_TTL = Duration.ofDays(400);

    /** KEYS[1] = 计数键；ARGV[1] = 观察到的值（不存在为空串），ARGV[2] = 目标值（空串 = 删除），ARGV[3] = 键不存在时的过期秒数。 */
    private static final DefaultRedisScript<Long> COMPARE_AND_SET = new DefaultRedisScript<>(
            "local cur = redis.call('GET', KEYS[1]) or ''\n"
                    + "if cur ~= ARGV[1] then return 0 end\n"
                    + "if ARGV[2] == '' then redis.call('DEL', KEYS[1]) return 1 end\n"
                    + "if cur == '' then redis.call('SET', KEYS[1], ARGV[2], 'EX', tonumber(ARGV[3]))\n"
                    + "else redis.call('SET', KEYS[1], ARGV[2], 'KEEPTTL') end\n"
                    + "return 1",
            Long.class);

    private final StringRedisTemplate redis;
    private final TradeSqlMapper sql;

    CounterReconciler(StringRedisTemplate redis, TradeSqlMapper sql) {
        this.redis = redis;
        this.sql = sql;
    }

    /** 一轮校正的结果：差异键数（含首次观察）与本轮修正的键数。 */
    public record Result(int mismatched, int corrected) {}

    /** 待付款配额校正（每小时）。 */
    public Result reconcileUnpaid() {
        Map<String, BigDecimal> expected = new HashMap<>();
        for (Map<String, Object> row : sql.unpaidIdentities()) {
            Object userId = row.containsKey("userId") ? row.get("userId") : row.get("USERID");
            Object identity = row.containsKey("riskIdentity") ? row.get("riskIdentity") : row.get("RISKIDENTITY");
            Map<String, String> ids = identity == null
                    ? Map.of()
                    : TradeJson.read(identity.toString(), new TypeReference<Map<String, String>>() {});
            for (String key : UnpaidQuota.keys(
                    ((Number) userId).longValue(),
                    ids == null ? null : ids.get("addressHash"),
                    ids == null ? null : ids.get("deviceHash"))) {
                expected.merge(key, BigDecimal.ONE, BigDecimal::add);
            }
        }
        Set<String> keys = new HashSet<>(scan(UNPAID_PREFIX + "*"));
        keys.addAll(expected.keySet());
        Map<String, Target> targets = new HashMap<>();
        for (String key : keys) {
            BigDecimal want = expected.getOrDefault(key, BigDecimal.ZERO);
            // 0 用删除表示（键不存在即 0）
            targets.put(key, new Target(want, want.signum() == 0 ? "" : want.toPlainString()));
        }
        return apply("unpaid", targets, Duration.ofHours(3), UNPAID_TTL);
    }

    /** 限购计数校正（每日）：只校正 Redis 里已有的计数键（缺失的键在下次提交时按 purchase_record 重建）。 */
    public Result reconcileLimits() {
        Map<String, Target> targets = new HashMap<>();
        for (String key : scan(LIMIT_PREFIX + "*")) {
            String[] p = key.split(":");
            if (p.length != 6) {
                continue;
            }
            String column;
            try {
                column = switch (CountDimension.valueOf(p[4])) {
                    case ACCOUNT -> "user_id";
                    case ADDRESS -> "address_hash";
                    case DEVICE -> "device_hash";
                    case CARD -> "card_fingerprint";
                };
                Long.parseLong(p[2]);
            } catch (IllegalArgumentException e) {
                continue;
            }
            BigDecimal counted = sql.countedQuantity(Long.parseLong(p[2]), p[3], column, p[5], null);
            BigDecimal want = counted == null ? BigDecimal.ZERO : counted.stripTrailingZeros();
            targets.put(key, new Target(want, want.toPlainString()));
        }
        return apply("limit", targets, Duration.ofDays(3), LIMIT_TTL);
    }

    private record Target(BigDecimal value, String write) {}

    private Result apply(String kind, Map<String, Target> targets, Duration observationTtl, Duration missingTtl) {
        String observedKey = OBSERVED_PREFIX + kind;
        Map<Object, Object> previous = redis.opsForHash().entries(observedKey);
        Map<String, String> observedNow = new HashMap<>();
        int mismatched = 0;
        int corrected = 0;
        for (Map.Entry<String, Target> e : targets.entrySet()) {
            String key = e.getKey();
            String current = redis.opsForValue().get(key);
            BigDecimal have = parse(current);
            if (have.compareTo(e.getValue().value()) == 0) {
                continue;
            }
            mismatched++;
            String observation =
                    (current == null ? "" : current) + "|" + e.getValue().write();
            if (!observation.equals(previous.get(key))) {
                observedNow.put(key, observation);
                continue;
            }
            Long ok = redis.execute(
                    COMPARE_AND_SET,
                    List.of(key),
                    current == null ? "" : current,
                    e.getValue().write(),
                    String.valueOf(missingTtl.toSeconds()));
            if (ok != null && ok == 1L) {
                corrected++;
                log.warn(
                        "trade counter corrected: kind={}, key={}, from={}, to={}",
                        kind,
                        mask(key),
                        current,
                        e.getValue().value());
            } else {
                observedNow.put(key, observation);
            }
        }
        redis.delete(observedKey);
        if (!observedNow.isEmpty()) {
            redis.opsForHash().putAll(observedKey, observedNow);
            redis.expire(observedKey, observationTtl);
        }
        return new Result(mismatched, corrected);
    }

    private List<String> scan(String pattern) {
        List<String> out = new java.util.ArrayList<>();
        try (Cursor<String> c =
                redis.scan(ScanOptions.scanOptions().match(pattern).count(500).build())) {
            c.forEachRemaining(out::add);
        }
        return out;
    }

    private static BigDecimal parse(String v) {
        if (v == null || v.isBlank()) {
            return BigDecimal.ZERO;
        }
        try {
            return new BigDecimal(v);
        } catch (NumberFormatException e) {
            return BigDecimal.valueOf(-1);
        }
    }

    /** 日志只留维度与哈希前缀（键里的值是买家 id 或身份哈希，不是明文个人信息，仍截短）。 */
    private static String mask(String key) {
        int i = key.lastIndexOf(':');
        String value = key.substring(i + 1);
        return key.substring(0, i + 1) + (value.length() > 8 ? value.substring(0, 8) + "…" : value);
    }
}
