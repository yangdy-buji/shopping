package com.yuanyuan.spi.trend;

import com.yuanyuan.spi.ProviderDescriptor;
import com.yuanyuan.spi.SpiException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.TreeSet;
import java.util.function.Supplier;

/**
 * 热度来源的声明自洽校验（纯 JDK，TCK 与平台共用；同 {@code SupplyProfileValidator}）。规则：
 *
 * <ul>
 *   <li>{@code descriptor().capabilities()} 等于 {@code profile().capabilityNames()}；
 *   <li>DISCOVER ↔ 发现端口、VERIFY ↔ 验证端口、TIME_SERIES ↔ 时间序列端口、INBOUND ↔ 导入端口（双向）；
 *   <li>{@code OPERATOR_IMPORT} 只能声明 INBOUND（与 PRODUCT_HINTS），不能有拉取端口；能力至少一项；
 *   <li>信号类别、口径、地区各至少一项；保留期与建议间隔为正。
 * </ul>
 */
public final class TrendProfileValidator {

    private TrendProfileValidator() {}

    /** 不一致时抛 {@link SpiException}（请求非法，原因码 {@link TrendReasons#PROFILE_INCONSISTENT}）。 */
    public static void validate(TrendSourceProvider provider) {
        List<String> v = violations(provider);
        if (!v.isEmpty()) {
            throw SpiException.invalidRequest(TrendReasons.PROFILE_INCONSISTENT, String.join("; ", v));
        }
    }

    /** 全部违规说明（空表示自洽）。 */
    public static List<String> violations(TrendSourceProvider provider) {
        List<String> out = new ArrayList<>();
        TrendSourceProfile p = provider.profile();
        if (p == null) {
            out.add("profile() must not be null");
            return out;
        }
        ProviderDescriptor d = provider.descriptor();
        if (d != null && !d.capabilities().equals(p.capabilityNames())) {
            out.add("descriptor capabilities " + new TreeSet<>(d.capabilities()) + " differ from profile capabilities "
                    + new TreeSet<>(p.capabilityNames()));
        }
        if (p.capabilities().isEmpty()) {
            out.add("at least one capability is required");
        }
        port(out, p, SourceCapability.DISCOVER, "discover", provider::discover);
        port(out, p, SourceCapability.VERIFY, "verify", provider::verify);
        port(out, p, SourceCapability.TIME_SERIES, "series", provider::series);
        port(out, p, SourceCapability.INBOUND, "inbound", provider::inbound);
        if (p.compliance() == ComplianceClass.OPERATOR_IMPORT
                && (p.has(SourceCapability.DISCOVER)
                        || p.has(SourceCapability.VERIFY)
                        || p.has(SourceCapability.TIME_SERIES))) {
            out.add("OPERATOR_IMPORT sources may only declare INBOUND (and PRODUCT_HINTS)");
        }
        if (p.signalKinds().isEmpty()) {
            out.add("at least one signal kind is required");
        }
        if (p.metricTypes().isEmpty()) {
            out.add("at least one metric type is required");
        }
        if (p.regions().isEmpty()) {
            out.add("at least one region is required");
        }
        if (p.dataRetention().isNegative() || p.dataRetention().isZero()) {
            out.add("dataRetention must be positive");
        }
        if (p.suggestedCadence().isNegative() || p.suggestedCadence().isZero()) {
            out.add("suggestedCadence must be positive");
        }
        return out;
    }

    private static void port(
            List<String> out,
            TrendSourceProfile p,
            SourceCapability c,
            String name,
            Supplier<? extends Optional<?>> accessor) {
        Optional<?> port = accessor.get();
        boolean present = port != null && port.isPresent();
        if (p.has(c) && !present) {
            out.add(c + " is declared but " + name + "() is empty");
        }
        if (!p.has(c) && present) {
            out.add(name + "() is provided but " + c + " is not declared");
        }
    }
}
