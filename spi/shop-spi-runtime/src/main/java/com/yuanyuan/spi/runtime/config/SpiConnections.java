package com.yuanyuan.spi.runtime.config;

import com.yuanyuan.spi.ConnectionRef;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.runtime.credential.CredentialRefs;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.ResolvableType;
import org.springframework.core.env.Environment;

/**
 * 连接登记（{@code shop.biz.connections}）与提供方的默认连接（{@code shop.biz.default-connections.<能力>.<code>}）。
 *
 * <p>一次调用用哪个连接（SPI 规范页「调用规范」：选中的连接落到单据上，之后按单据定向）：
 * <ol>
 *   <li>调用方指定的 {@code .connection(id)}（已有单据）；
 *   <li>业务身份上 {@code capabilities.<能力>.settings.<code>.connection}（沿身份树继承）；
 *   <li>该提供方的默认连接：{@code default-connections.<能力>.<code>}，或只登记了一个该提供方的连接时就是它；
 *   <li>都没有：隐式连接（id 为提供方 code，沙箱，无凭证），给不需要外部账号的提供方用。
 * </ol>
 * 第 3、4 步得到的是「默认连接」，熔断名只用包 code；其余连接的熔断名是 {@code <code>@<连接 id>}（平台 SPI 计划波次 5「熔断与指标连续」）。
 */
public final class SpiConnections {

    /** 解析结果。 */
    public record Resolved(ConnectionRef ref, boolean isDefault, ConnectionSettings settings) {}

    private final Map<String, ConnectionSettings> connections;
    private final Map<String, Map<String, String>> defaults;

    public SpiConnections(Map<String, ConnectionSettings> connections, Map<String, Map<String, String>> defaults) {
        this.connections = connections == null ? Map.of() : Map.copyOf(connections);
        this.defaults = defaults == null ? Map.of() : Map.copyOf(defaults);
        this.connections.forEach((id, c) -> {
            if (c.provider() == null || c.provider().isBlank()) {
                throw new IllegalArgumentException("shop.biz.connections." + id + ".provider is required");
            }
            CredentialRefs.validate(c.credentialRef());
            c.credentials().values().forEach(CredentialRefs::validate);
        });
        this.defaults.forEach((capability, byCode) -> byCode.forEach((code, id) -> {
            ConnectionSettings c = this.connections.get(id);
            if (c == null || !c.provider().equals(code)) {
                throw new IllegalArgumentException("shop.biz.default-connections." + capability + "." + code
                        + " refers to unknown connection " + id + " of provider " + code);
            }
        }));
    }

    public static SpiConnections from(Environment environment) {
        Binder binder = Binder.get(environment);
        Map<String, ConnectionSettings> connections = binder.bind(
                        "shop.biz.connections", Bindable.mapOf(String.class, ConnectionSettings.class))
                .orElse(Map.of());
        Bindable<Map<String, Map<String, String>>> nested = Bindable.of(ResolvableType.forClassWithGenerics(
                Map.class,
                ResolvableType.forClass(String.class),
                ResolvableType.forClassWithGenerics(Map.class, String.class, String.class)));
        Map<String, Map<String, String>> defaults =
                binder.bind("shop.biz.default-connections", nested).orElse(Map.of());
        return new SpiConnections(connections, defaults);
    }

    public Optional<ConnectionSettings> find(String connectionId) {
        return Optional.ofNullable(connections.get(connectionId));
    }

    public boolean exists(String connectionId) {
        return connections.containsKey(connectionId);
    }

    /** 某提供方的默认连接 id（第 3、4 步）。 */
    public String defaultConnectionId(String capability, String providerCode) {
        String configured = defaults.getOrDefault(capability, Map.of()).get(providerCode);
        if (configured != null) {
            return configured;
        }
        List<String> ofProvider = ofProvider(providerCode);
        return ofProvider.size() == 1 ? ofProvider.getFirst() : providerCode;
    }

    /**
     * @param explicitId 调用方指定的连接，没有为 {@code null}
     * @param identityConnectionId 业务身份配置里的连接，没有为 {@code null}
     */
    public Resolved resolve(String capability, String providerCode, String explicitId, String identityConnectionId) {
        String defaultId = defaultConnectionId(capability, providerCode);
        String id = explicitId != null ? explicitId : identityConnectionId != null ? identityConnectionId : defaultId;
        ConnectionSettings settings = connections.get(id);
        if (settings == null) {
            if (id.equals(providerCode) && id.equals(defaultId)) {
                return new Resolved(
                        new ConnectionRef(id, "", ConnectionRef.Environment.SANDBOX),
                        true,
                        new ConnectionSettings(providerCode, null, null, null, null, null));
            }
            throw new SpiException(
                    SpiException.Kind.INVALID_REQUEST, "unknown connection " + id + " for " + providerCode);
        }
        if (!Objects.equals(settings.provider(), providerCode)) {
            throw new SpiException(
                    SpiException.Kind.INVALID_REQUEST,
                    "connection " + id + " belongs to " + settings.provider() + ", not " + providerCode);
        }
        return new Resolved(
                new ConnectionRef(id, settings.accountRef(), settings.environment()), id.equals(defaultId), settings);
    }

    /** 连接 id 列表（某提供方）。 */
    public List<String> ofProvider(String providerCode) {
        return connections.entrySet().stream()
                .filter(e -> e.getValue().provider().equals(providerCode))
                .map(Map.Entry::getKey)
                .sorted()
                .toList();
    }
}
