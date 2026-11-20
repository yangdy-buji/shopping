package com.yuanyuan.selection.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 六维权重与分数版本（选品页「综合分模型」可调：权重放 sys_config {@code selection.score.weights}；平台 SPI 计划 X2 步骤 6；设计变更 platform-spi #622）。
 * 权重须六项齐全、各 ≥ 0、和为 1（误差 0.001 内）；不合法时用缺省并标 {@code fallback}。{@code score_version} =
 * {@code sv-} + SHA-256(模型版本 + 按固定顺序的权重) 的前 12 位：权重或计分公式一变就是新版本，历史分数不重算。
 */
public record ScoreWeights(Map<String, BigDecimal> weights, boolean fallback) {

    /** 计分公式版本（公式改了就升，分数版本随之变化）。v2：供应维加供应商历史缺货率与纠纷率（平台 SPI X4，设计变更 platform-spi #660）。 */
    public static final String MODEL_VERSION = "v2";

    public static final String DEMAND = "demand";
    public static final String GROWTH = "growth";
    public static final String PROFIT = "profit";
    public static final String SUPPLY = "supply";
    public static final String COMPETITION = "competition";
    public static final String FIT = "fit";
    public static final List<String> DIMENSIONS = List.of(DEMAND, GROWTH, PROFIT, SUPPLY, COMPETITION, FIT);

    private static final BigDecimal TOLERANCE = new BigDecimal("0.001");

    public ScoreWeights {
        weights = Map.copyOf(weights);
    }

    public static ScoreWeights defaults() {
        Map<String, BigDecimal> m = new LinkedHashMap<>();
        m.put(DEMAND, new BigDecimal("0.20"));
        m.put(GROWTH, new BigDecimal("0.15"));
        m.put(PROFIT, new BigDecimal("0.25"));
        m.put(SUPPLY, new BigDecimal("0.15"));
        m.put(COMPETITION, new BigDecimal("0.15"));
        m.put(FIT, new BigDecimal("0.10"));
        return new ScoreWeights(m, false);
    }

    /** 由解析好的键值构造；不合法退回缺省（fallback = true）。 */
    public static ScoreWeights of(Map<String, BigDecimal> raw) {
        if (raw == null || !raw.keySet().containsAll(DIMENSIONS)) {
            return new ScoreWeights(defaults().weights(), true);
        }
        BigDecimal sum = BigDecimal.ZERO;
        Map<String, BigDecimal> m = new LinkedHashMap<>();
        for (String d : DIMENSIONS) {
            BigDecimal w = raw.get(d);
            if (w == null || w.signum() < 0) {
                return new ScoreWeights(defaults().weights(), true);
            }
            m.put(d, w);
            sum = sum.add(w);
        }
        if (sum.subtract(BigDecimal.ONE).abs().compareTo(TOLERANCE) > 0) {
            return new ScoreWeights(defaults().weights(), true);
        }
        return new ScoreWeights(m, false);
    }

    public BigDecimal weight(String dimension) {
        return Objects.requireNonNull(weights.get(dimension), dimension);
    }

    public BigDecimal sum() {
        return DIMENSIONS.stream().map(this::weight).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /** 分数版本（内容哈希）。 */
    public String version() {
        StringBuilder sb = new StringBuilder(MODEL_VERSION);
        for (String d : DIMENSIONS) {
            sb.append(';')
                    .append(d)
                    .append('=')
                    .append(weight(d).setScale(4, RoundingMode.HALF_UP).toPlainString());
        }
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest(sb.toString().getBytes(StandardCharsets.UTF_8));
            return "sv-" + HexFormat.of().formatHex(h).substring(0, 12);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
