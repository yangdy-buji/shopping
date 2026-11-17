package com.yuanyuan.spi.runtime.credential;

import com.yuanyuan.spi.CredentialAccessor;
import java.util.Map;
import java.util.Optional;

/**
 * 一个连接的凭证：{@code credentials.<名称>} 按名称取；没有单独配置的名称取连接的 {@code credentialRef}（单一密钥的连接，如 Stripe 的 API key）。
 * 每次取值都读引用，密钥轮换后无需重启；{@code toString} 只列名称，不出明文。
 */
public final class RefCredentialAccessor implements CredentialAccessor {

    private final String connectionId;
    private final String defaultRef;
    private final Map<String, String> refs;
    private final CredentialRefs resolver;

    public RefCredentialAccessor(
            String connectionId, String defaultRef, Map<String, String> refs, CredentialRefs resolver) {
        this.connectionId = connectionId;
        this.defaultRef = defaultRef;
        this.refs = refs == null ? Map.of() : Map.copyOf(refs);
        this.resolver = resolver;
    }

    @Override
    public Optional<String> get(String name) {
        String ref = refs.getOrDefault(name, defaultRef);
        return resolver.resolve(ref);
    }

    @Override
    public String toString() {
        return "Credentials[connection=" + connectionId + ", names=" + refs.keySet()
                + (defaultRef == null || defaultRef.isBlank() ? "" : ", default=***") + "]";
    }
}
