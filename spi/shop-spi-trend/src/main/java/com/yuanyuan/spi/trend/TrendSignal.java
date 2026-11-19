package com.yuanyuan.spi.trend;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * 一条原始信号（选品页「热度来源 SPI」）。{@code toString} 不输出证据摘录。
 *
 * @param sourceItemId 来源里的条目 id（视频 id、文章链接、搜索词），可为空串
 * @param dedupKey 同一来源内稳定的去重键（同一输入两次得到同一键；≤ {@value #MAX_KEY} 字符）
 * @param kind 信号类别
 * @param subject 关键词或商品名（≤ {@value #MAX_SUBJECT} 字符）
 * @param product 商品提示
 * @param categoryHint 品类提示
 * @param metricType 原始值口径（须在来源声明的范围内）
 * @param rawValue 原始值（有限数）
 * @param growth 来源自带的增长率
 * @param evidence 证据（链接、标题、发布方、短摘录）
 * @param region 地区（如 US）
 * @param observedAt 观察时间
 * @param window 统计窗口
 */
public record TrendSignal(
        String sourceItemId,
        String dedupKey,
        SignalKind kind,
        String subject,
        Optional<ProductHint> product,
        Optional<String> categoryHint,
        MetricType metricType,
        double rawValue,
        Optional<Double> growth,
        List<Evidence> evidence,
        String region,
        Instant observedAt,
        Window window) {

    public static final int MAX_KEY = 128;
    public static final int MAX_SUBJECT = 255;

    public TrendSignal {
        sourceItemId = sourceItemId == null ? "" : sourceItemId;
        if (dedupKey == null || dedupKey.isBlank() || dedupKey.length() > MAX_KEY) {
            throw new IllegalArgumentException("dedupKey is required and at most " + MAX_KEY + " chars");
        }
        Objects.requireNonNull(kind, "kind");
        if (subject == null || subject.isBlank()) {
            throw new IllegalArgumentException("subject is required");
        }
        subject = subject.strip();
        if (subject.length() > MAX_SUBJECT) {
            subject = subject.substring(0, MAX_SUBJECT);
        }
        product = product == null ? Optional.empty() : product;
        categoryHint = categoryHint == null ? Optional.empty() : categoryHint.filter(s -> !s.isBlank());
        Objects.requireNonNull(metricType, "metricType");
        if (!Double.isFinite(rawValue)) {
            throw new IllegalArgumentException("rawValue must be finite");
        }
        growth = growth == null ? Optional.empty() : growth.filter(Double::isFinite);
        evidence = evidence == null ? List.of() : List.copyOf(evidence);
        if (region == null || region.isBlank()) {
            throw new IllegalArgumentException("region is required");
        }
        Objects.requireNonNull(observedAt, "observedAt");
        Objects.requireNonNull(window, "window");
    }

    @Override
    public String toString() {
        return "TrendSignal[dedupKey=" + dedupKey + ", kind=" + kind + ", subject=" + subject + ", metric=" + metricType
                + ", rawValue=" + rawValue + ", evidence=" + evidence.size() + ", region=" + region + "]";
    }
}
