package com.yuanyuan.selection.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 信号强度归一（纯函数；平台 SPI 计划 X2 步骤 2；设计变更 platform-spi #619）：每条信号的原始值按「同一来源、同一指标近 30 天（含当天）的全部观测」
 * 的分位数映射到 0–1，写回 {@code sel_signal.strength}。
 *
 * <p>分位数用中位秩：strength = (小于它的个数 + 0.5 × 等于它的个数) ÷ 观测总数，四位小数 HALF_UP。来源只有 1 条观测（就是它自己）时为 0.5（中性）；
 * 排名类指标（RANK，数值越小越热）取 1 − 分位数。不同来源、不同指标尺度各异，因此不跨来源比较原始值。
 */
public final class SignalNormalizer {

    private SignalNormalizer() {}

    /** 一条待归一的观测。 */
    public record Observation(long signalId, String sourceCode, String metricType, BigDecimal rawValue) {}

    /**
     * @param today 当天要回填强度的信号
     * @param history 同来源同指标近 30 天的原始值，键为 {@link #key(String, String)}（应包含当天的值；缺省时按只有当天计）
     * @return 信号 id → 强度
     */
    public static Map<Long, BigDecimal> normalize(List<Observation> today, Map<String, List<BigDecimal>> history) {
        Map<Long, BigDecimal> out = new LinkedHashMap<>();
        Map<String, double[]> sorted = new LinkedHashMap<>();
        for (Observation o : today) {
            String k = key(o.sourceCode(), o.metricType());
            double[] values = sorted.computeIfAbsent(k, kk -> {
                List<BigDecimal> h = history.getOrDefault(kk, List.of());
                List<BigDecimal> base = h.isEmpty()
                        ? today.stream()
                                .filter(t -> key(t.sourceCode(), t.metricType()).equals(kk))
                                .map(Observation::rawValue)
                                .toList()
                        : h;
                double[] arr =
                        base.stream().mapToDouble(BigDecimal::doubleValue).toArray();
                Arrays.sort(arr);
                return arr;
            });
            out.put(o.signalId(), strength(o.rawValue().doubleValue(), values, "RANK".equals(o.metricType())));
        }
        return out;
    }

    public static String key(String sourceCode, String metricType) {
        return sourceCode + "|" + metricType;
    }

    static BigDecimal strength(double v, double[] sortedValues, boolean lowerIsBetter) {
        int n = sortedValues.length;
        if (n == 0) {
            return new BigDecimal("0.5000");
        }
        int below = 0;
        int equal = 0;
        for (double x : sortedValues) {
            if (x < v) {
                below++;
            } else if (x == v) {
                equal++;
            }
        }
        double q = (below + 0.5 * equal) / n;
        if (equal == 0) {
            // 历史里没有这个值（调用方没把当天放进历史）：按插入后的位置
            q = (below + 0.5) / (n + 1);
        }
        if (lowerIsBetter) {
            q = 1 - q;
        }
        return BigDecimal.valueOf(q).setScale(4, RoundingMode.HALF_UP);
    }
}
