package com.yuanyuan.spi.trend;

import java.time.Duration;
import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 热度来源特有的声明（code、名称、契约版本在 {@code ProviderDescriptor}）。
 *
 * @param capabilities 能力
 * @param signalKinds 会产出的信号类别
 * @param metricTypes 会产出的原始值口径（信号的 metricType 必须在此范围）
 * @param regions 支持的地区（如 US）
 * @param compliance 合规等级
 * @param suggestedCadence 建议采集间隔（实际间隔由后台配置）
 * @param quota 配额模型
 * @param dataRetention 条款要求的最长保留期（平台到期清理）
 * @param attributionRequired 展示时须标注来源
 */
public record TrendSourceProfile(
        Set<SourceCapability> capabilities,
        Set<SignalKind> signalKinds,
        Set<MetricType> metricTypes,
        Set<String> regions,
        ComplianceClass compliance,
        Duration suggestedCadence,
        QuotaModel quota,
        Duration dataRetention,
        boolean attributionRequired) {

    public TrendSourceProfile {
        capabilities =
                capabilities == null || capabilities.isEmpty() ? Set.of() : Set.copyOf(EnumSet.copyOf(capabilities));
        signalKinds = signalKinds == null ? Set.of() : Set.copyOf(signalKinds);
        metricTypes = metricTypes == null ? Set.of() : Set.copyOf(metricTypes);
        regions = regions == null ? Set.of() : Set.copyOf(regions);
        Objects.requireNonNull(compliance, "compliance");
        Objects.requireNonNull(suggestedCadence, "suggestedCadence");
        Objects.requireNonNull(quota, "quota");
        Objects.requireNonNull(dataRetention, "dataRetention");
    }

    /** 能力名称（与 {@code descriptor().capabilities()} 比对）。 */
    public Set<String> capabilityNames() {
        return capabilities.stream().map(Enum::name).collect(Collectors.toUnmodifiableSet());
    }

    public boolean has(SourceCapability c) {
        return capabilities.contains(c);
    }
}
