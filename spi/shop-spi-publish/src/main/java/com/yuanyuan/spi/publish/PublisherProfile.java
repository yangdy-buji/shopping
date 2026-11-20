package com.yuanyuan.spi.publish;

import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 发布提供方特有的声明（code、名称、契约版本在 {@code ProviderDescriptor}）：覆盖的平台与能力。
 *
 * @param platforms 各平台的能力与约束（每个平台至多一项）
 * @param capabilities 能力
 */
public record PublisherProfile(List<PlatformProfile> platforms, Set<PublishCapability> capabilities) {

    public PublisherProfile {
        platforms = platforms == null ? List.of() : List.copyOf(platforms);
        capabilities =
                capabilities == null || capabilities.isEmpty() ? Set.of() : Set.copyOf(EnumSet.copyOf(capabilities));
    }

    public Optional<PlatformProfile> platform(Platform p) {
        return platforms.stream().filter(x -> x.platform() == p).findFirst();
    }

    public boolean covers(Platform p) {
        return platform(p).isPresent();
    }

    public boolean has(PublishCapability c) {
        return capabilities.contains(c);
    }

    /** 能力名称（与 {@code descriptor().capabilities()} 比对）。 */
    public Set<String> capabilityNames() {
        return capabilities.stream().map(Enum::name).collect(Collectors.toUnmodifiableSet());
    }
}
