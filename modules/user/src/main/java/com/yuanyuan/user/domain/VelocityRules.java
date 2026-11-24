package com.yuanyuan.user.domain;

import com.yuanyuan.user.api.RiskApi.RiskScene;
import com.yuanyuan.user.api.RiskApi.RiskVerdict;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 频率规则（risk_config 键 {@code velocity.{scene}}，设计变更 iteration-2 #71）：按场景与维度在固定窗口内计数，
 * 计数超过 challengeAt 返回 CHALLENGE、超过 blockAt 返回 BLOCK。计数键 {@code risk:v:{scene}:{dim}:{hash}:{window}:{桶号}}。
 */
public final class VelocityRules {

    /** 维度：与设计 Redis 键的 dim 一致。 */
    public static final Set<String> DIMS = Set.of("IP", "DEVICE", "ACCOUNT", "ADDRESS", "CARD");

    public static final Map<String, Duration> WINDOWS = Map.of(
            "1m", Duration.ofMinutes(1),
            "10m", Duration.ofMinutes(10),
            "1h", Duration.ofHours(1),
            "24h", Duration.ofHours(24));

    public record Rule(String dim, String window, Integer challengeAt, Integer blockAt) {

        public Duration duration() {
            return WINDOWS.get(window);
        }

        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("dim", dim);
            m.put("window", window);
            m.put("challengeAt", challengeAt);
            m.put("blockAt", blockAt);
            return m;
        }
    }

    /**
     * 代码默认值（表中无记录时使用）。SEND_OTP 的 IP 每小时 20 次与迭代 1 的 IP 限流一致；SIGN_UP 按 IP 每小时 30 次；
     * B2B_INQUIRY 按 IP 10 分钟 5 次、24 小时 20 次，按邮箱（未登录时 ACCOUNT 维度即邮箱）24 小时 10 次；
     * 其余场景默认只查黑名单，阈值由交易、营销切片上线时在后台配置。
     */
    public static final Map<RiskScene, List<Rule>> DEFAULTS;

    static {
        Map<RiskScene, List<Rule>> d = new EnumMap<>(RiskScene.class);
        for (RiskScene s : RiskScene.values()) {
            d.put(s, List.of());
        }
        d.put(
                RiskScene.SEND_OTP,
                List.of(
                        new Rule("IP", "1h", 20, null),
                        new Rule("DEVICE", "1h", 20, null),
                        new Rule("ACCOUNT", "24h", 30, null)));
        d.put(RiskScene.SIGN_UP, List.of(new Rule("IP", "1h", 30, null), new Rule("DEVICE", "24h", 10, null)));
        d.put(
                RiskScene.B2B_INQUIRY,
                List.of(
                        new Rule("IP", "10m", 5, null),
                        new Rule("IP", "24h", 20, null),
                        new Rule("ACCOUNT", "24h", 10, null)));
        DEFAULTS = Map.copyOf(d);
    }

    private VelocityRules() {}

    public static String configKey(RiskScene scene) {
        return "velocity." + scene.name();
    }

    /** {"rules":[...]} → 规则列表；格式不对抛 IllegalArgumentException。 */
    public static List<Rule> parse(Map<String, Object> value) {
        if (value == null || !(value.get("rules") instanceof List<?> list)) {
            throw new IllegalArgumentException("rules required");
        }
        if (list.size() > 20) {
            throw new IllegalArgumentException("too many rules");
        }
        List<Rule> rules = new ArrayList<>();
        for (Object o : list) {
            if (!(o instanceof Map<?, ?> m)) {
                throw new IllegalArgumentException("rule must be an object");
            }
            String dim = m.get("dim") instanceof String s ? s : null;
            String window = m.get("window") instanceof String s ? s : null;
            Integer challengeAt = positive(m.get("challengeAt"));
            Integer blockAt = positive(m.get("blockAt"));
            if (dim == null || !DIMS.contains(dim) || window == null || !WINDOWS.containsKey(window)) {
                throw new IllegalArgumentException("unknown dim or window");
            }
            if (challengeAt == null && blockAt == null) {
                throw new IllegalArgumentException("challengeAt or blockAt required");
            }
            if (challengeAt != null && blockAt != null && blockAt < challengeAt) {
                throw new IllegalArgumentException("blockAt must be >= challengeAt");
            }
            rules.add(new Rule(dim, window, challengeAt, blockAt));
        }
        return List.copyOf(rules);
    }

    public static Map<String, Object> toConfig(List<Rule> rules) {
        return Map.of("rules", rules.stream().map(Rule::toMap).toList());
    }

    private static Integer positive(Object v) {
        if (v == null) {
            return null;
        }
        if (v instanceof Number n
                && n.doubleValue() == Math.rint(n.doubleValue())
                && n.longValue() >= 1
                && n.longValue() <= 1_000_000) {
            return n.intValue();
        }
        throw new IllegalArgumentException("threshold must be a positive integer");
    }

    /** 单条规则在当前计数下的结论：null 表示未超限。 */
    public static RiskVerdict verdict(Rule rule, long count) {
        if (rule.blockAt() != null && count > rule.blockAt()) {
            return RiskVerdict.BLOCK;
        }
        if (rule.challengeAt() != null && count > rule.challengeAt()) {
            return RiskVerdict.CHALLENGE;
        }
        return null;
    }

    /** 固定窗口的桶号（与迭代 1 的 IP 限流同样按 epoch 对齐分桶）。 */
    public static long bucket(Rule rule, long epochMillis) {
        return epochMillis / rule.duration().toMillis();
    }

    /** 固定窗口还剩多少秒（向上取整，至少 1）：频率超限时告诉调用方真实的等待时间（UAT E22，变更 iteration-5 #754）。 */
    public static int secondsLeft(Rule rule, long epochMillis) {
        long window = rule.duration().toMillis();
        long left = (bucket(rule, epochMillis) + 1) * window - epochMillis;
        return (int) Math.max(1, (left + 999) / 1000);
    }

    /** 多个结论取最严。 */
    public static RiskVerdict max(RiskVerdict a, RiskVerdict b) {
        if (a == null) {
            return b;
        }
        if (b == null) {
            return a;
        }
        return a.ordinal() >= b.ordinal() ? a : b;
    }
}
