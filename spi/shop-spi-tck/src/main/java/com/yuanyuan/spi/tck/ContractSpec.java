package com.yuanyuan.spi.tck;

import com.yuanyuan.spi.CapabilityProvider;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

/**
 * 一个契约的能力全集与「能力 → 端口」对应（SPI 规范页「能力声明与端口一致」，变更 platform-spi #234）。由该契约的 TCK 声明（覆盖
 * {@link PackageTck#contractSpecs()}），契约本身不带这份对应：契约只放接口、模型、能力枚举与异常分类。
 *
 * <pre>{@code
 * ContractSpec.of(SupplierProvider.class)
 *         .port("catalog", SupplierProvider::catalog, "CATALOG_SYNC", "PRODUCT_DETAIL")
 *         .port("orders", SupplierProvider::orders, "PLACE_ORDER", "CHANGE_ADDRESS")
 *         .capability("WEBHOOK_EVENTS")       // 不对应端口的能力
 *         .build();
 * }</pre>
 *
 * <p>校验（{@link PackageChecks#capabilities}）：声明了对应某端口的能力，该端口必须提供（{@code Optional} 非空，或非 null）；提供了端口，
 * 必须至少声明一项对应它的能力；声明了全集之外的能力名即失败。没有规格的契约，提供方不能声明任何能力。
 */
public final class ContractSpec<P extends CapabilityProvider> {

    /** 一个端口：名称、取值方法、对应的能力。 */
    public record Port<P>(String name, Function<P, ?> accessor, Set<String> capabilities) {

        /** 提供方是否提供了这个端口。 */
        public boolean presentOn(P provider) {
            Object value = accessor.apply(provider);
            return value instanceof Optional<?> optional ? optional.isPresent() : value != null;
        }
    }

    private final Class<P> contract;
    private final List<Port<P>> ports;
    private final Set<String> capabilities;

    private ContractSpec(Class<P> contract, List<Port<P>> ports, Set<String> capabilities) {
        this.contract = contract;
        this.ports = List.copyOf(ports);
        this.capabilities = Collections.unmodifiableSet(new LinkedHashSet<>(capabilities));
    }

    public static <P extends CapabilityProvider> Builder<P> of(Class<P> contract) {
        return new Builder<>(contract);
    }

    public Class<P> contract() {
        return contract;
    }

    public List<Port<P>> ports() {
        return ports;
    }

    /** 能力全集（含端口对应的与不对应端口的）。 */
    public Set<String> capabilities() {
        return capabilities;
    }

    public static final class Builder<P extends CapabilityProvider> {

        private final Class<P> contract;
        private final Map<String, Port<P>> ports = new LinkedHashMap<>();
        private final Set<String> capabilities = new LinkedHashSet<>();

        private Builder(Class<P> contract) {
            this.contract = Objects.requireNonNull(contract, "contract");
        }

        /** 端口取值方法与它对应的能力（至少一项；同一能力只能对应一个端口）。 */
        public Builder<P> port(String name, Function<P, ?> accessor, String... capabilityNames) {
            Objects.requireNonNull(accessor, "accessor");
            if (capabilityNames.length == 0) {
                throw new IllegalArgumentException("port " + name + " must map at least one capability");
            }
            if (ports.containsKey(name)) {
                throw new IllegalArgumentException("duplicate port " + name);
            }
            Set<String> names = new LinkedHashSet<>(List.of(capabilityNames));
            for (String c : names) {
                if (!capabilities.add(c)) {
                    throw new IllegalArgumentException("capability " + c + " is mapped twice");
                }
            }
            ports.put(name, new Port<>(name, accessor, Set.copyOf(names)));
            return this;
        }

        /** 不对应端口的能力（入口接口本身就支持的可选行为）。 */
        public Builder<P> capability(String... capabilityNames) {
            for (String c : capabilityNames) {
                if (!capabilities.add(c)) {
                    throw new IllegalArgumentException("capability " + c + " is mapped twice");
                }
            }
            return this;
        }

        public ContractSpec<P> build() {
            return new ContractSpec<>(contract, List.copyOf(ports.values()), capabilities);
        }
    }
}
