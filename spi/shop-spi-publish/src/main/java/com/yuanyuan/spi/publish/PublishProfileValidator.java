package com.yuanyuan.spi.publish;

import com.yuanyuan.spi.ProviderDescriptor;
import com.yuanyuan.spi.SpiException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Supplier;

/**
 * 发布提供方的声明自洽校验（纯 JDK，TCK 与平台共用）。规则：
 *
 * <ul>
 *   <li>{@code descriptor().capabilities()} 等于 {@code profile().capabilityNames()}；
 *   <li>METRICS ↔ 指标端口、DELETE ↔ 删帖端口、ACCOUNT_LINK ↔ 授权端口（双向）；
 *   <li>至少覆盖一个平台、每个平台只出现一次、各平台至少一种形态；覆盖两个以上平台须声明 MULTI_PLATFORM；
 *   <li>某平台 {@code draftToInbox} 为真须声明 DRAFT_TO_INBOX，{@code nativeScheduling} 为真须声明 NATIVE_SCHEDULING。
 * </ul>
 */
public final class PublishProfileValidator {

    private PublishProfileValidator() {}

    public static void validate(PublisherProvider provider) {
        List<String> v = violations(provider);
        if (!v.isEmpty()) {
            throw SpiException.invalidRequest(PublishReasons.PROFILE_INCONSISTENT, String.join("; ", v));
        }
    }

    public static List<String> violations(PublisherProvider provider) {
        List<String> out = new ArrayList<>();
        PublisherProfile p = provider.profile();
        if (p == null) {
            out.add("profile() must not be null");
            return out;
        }
        ProviderDescriptor d = provider.descriptor();
        if (d != null && !d.capabilities().equals(p.capabilityNames())) {
            out.add("descriptor capabilities " + new TreeSet<>(d.capabilities()) + " differ from profile capabilities "
                    + new TreeSet<>(p.capabilityNames()));
        }
        port(out, p, PublishCapability.METRICS, "metrics", provider::metrics);
        port(out, p, PublishCapability.DELETE, "delete", provider::delete);
        port(out, p, PublishCapability.ACCOUNT_LINK, "accountLink", provider::accountLink);
        if (p.platforms().isEmpty()) {
            out.add("at least one platform is required");
        }
        Set<Platform> seen = new HashSet<>();
        for (PlatformProfile pp : p.platforms()) {
            if (!seen.add(pp.platform())) {
                out.add("platform " + pp.platform() + " is declared twice");
            }
            if (pp.formats().isEmpty()) {
                out.add("platform " + pp.platform() + " declares no format");
            }
            if (pp.draftToInbox() && !p.has(PublishCapability.DRAFT_TO_INBOX)) {
                out.add("platform " + pp.platform() + " allows draftToInbox but DRAFT_TO_INBOX is not declared");
            }
            if (pp.nativeScheduling() && !p.has(PublishCapability.NATIVE_SCHEDULING)) {
                out.add("platform " + pp.platform() + " allows nativeScheduling but NATIVE_SCHEDULING is not declared");
            }
        }
        if (seen.size() > 1 && !p.has(PublishCapability.MULTI_PLATFORM)) {
            out.add("more than one platform requires MULTI_PLATFORM");
        }
        return out;
    }

    private static void port(
            List<String> out,
            PublisherProfile p,
            PublishCapability c,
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
