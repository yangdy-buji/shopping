package com.yuanyuan.channel.ai.application;

import com.yuanyuan.channel.ai.api.AiChannelApi;
import com.yuanyuan.channel.ai.infrastructure.OctopusCompletionClient;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.ai.BatchItem;
import com.yuanyuan.spi.ai.BatchItemResult;
import com.yuanyuan.spi.ai.BatchStatus;
import com.yuanyuan.spi.ai.CompletionRequest;
import com.yuanyuan.spi.ai.CompletionResult;
import com.yuanyuan.spi.runtime.EffectiveConfig;
import com.yuanyuan.spi.runtime.SpiInvoker;
import com.yuanyuan.spi.runtime.config.ConnectionSettings;
import com.yuanyuan.spi.runtime.config.SpiConnections;
import com.yuanyuan.spi.runtime.credential.CredentialRefs;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;

/**
 * 绑定判定与连接参数：身份链合并后的 {@code capabilities.ai.providers} 第一个为 {@code octopus} 才走 Octopus；连接取
 * {@code capabilities.ai.settings.octopus.connection}，没有则取 {@code shop.biz.default-connections.ai.octopus}。连接参数：凭证
 * {@code secret}（调用方共享密钥的引用，env: / secret:）、{@code app-name}（缺省 {@value #DEFAULT_APP}）、{@code timeout-ms}（缺省 240000，
 * 上限 290000，Octopus 侧同样封顶）。
 */
@Service
class OctopusAiChannel implements AiChannelApi {

    static final String BINDING = "capabilities.ai.providers";
    static final String CONNECTION = "capabilities.ai.settings." + PROVIDER + ".connection";
    static final String DEFAULT_APP = "shopping";
    static final long DEFAULT_TIMEOUT_MS = 240_000;
    static final long MAX_TIMEOUT_MS = 290_000;

    private final ObjectProvider<SpiInvoker> invoker;
    private final ObjectProvider<SpiConnections> connections;
    private final CredentialRefs credentials;
    private final OctopusCompletionClient client;

    @Autowired
    OctopusAiChannel(
            ObjectProvider<SpiInvoker> invoker,
            ObjectProvider<SpiConnections> connections,
            Environment env,
            OctopusCompletionClient client) {
        this(invoker, connections, new CredentialRefs(env::getProperty), client);
    }

    OctopusAiChannel(
            ObjectProvider<SpiInvoker> invoker,
            ObjectProvider<SpiConnections> connections,
            CredentialRefs credentials,
            OctopusCompletionClient client) {
        this.invoker = invoker;
        this.connections = connections;
        this.credentials = credentials;
        this.client = client;
    }

    @Override
    public Optional<String> boundConnection(String identity) {
        SpiInvoker spi = invoker.getIfAvailable();
        if (spi == null || identity == null) {
            return Optional.empty();
        }
        List<EffectiveConfig.Entry> config = spi.effectiveConfig(identity);
        String first = config.stream()
                .filter(e -> e.path().equals(BINDING))
                .map(EffectiveConfig.Entry::value)
                .flatMap(v -> Arrays.stream(v.split(",")))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .findFirst()
                .orElse("");
        if (!PROVIDER.equals(first)) {
            return Optional.empty();
        }
        Optional<String> explicit = config.stream()
                .filter(e -> e.path().equals(CONNECTION))
                .map(EffectiveConfig.Entry::value)
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .findFirst();
        if (explicit.isPresent()) {
            return explicit;
        }
        SpiConnections c = connections.getIfAvailable();
        return Optional.ofNullable(c == null ? null : c.defaultConnectionId("ai", PROVIDER));
    }

    @Override
    public CompletionResult complete(String connectionId, CompletionRequest request, CallMeta meta) {
        return client.complete(target(connectionId), request, meta);
    }

    @Override
    public String submitBatch(String connectionId, List<BatchItem> items, CallMeta meta) {
        return client.submitBatch(target(connectionId), items, meta);
    }

    @Override
    public BatchStatus pollBatch(String connectionId, String batchId) {
        return client.pollBatch(target(connectionId), batchId);
    }

    @Override
    public List<BatchItemResult> batchResults(String connectionId, String batchId) {
        return client.batchResults(target(connectionId), batchId);
    }

    OctopusCompletionClient.Target target(String connectionId) {
        SpiConnections c = connections.getIfAvailable();
        ConnectionSettings s = (c == null ? Optional.<ConnectionSettings>empty() : c.find(connectionId))
                .orElseThrow(() -> SpiException.invalidRequest("unknown connection " + connectionId));
        if (!PROVIDER.equals(s.provider())) {
            throw SpiException.invalidRequest(
                    "connection " + connectionId + " belongs to " + s.provider() + ", not " + PROVIDER);
        }
        String secretRef = s.credentials() == null ? null : s.credentials().get("secret");
        String secret = secretRef == null
                ? ""
                : credentials.resolve(secretRef).filter(v -> !v.isBlank()).orElse("");
        if (secret.isEmpty()) {
            throw SpiException.authFailed("octopus secret missing for connection " + connectionId);
        }
        String app = s.settings() == null
                ? ""
                : s.settings().getOrDefault("app-name", "").trim();
        long timeout = DEFAULT_TIMEOUT_MS;
        String t = s.settings() == null ? null : s.settings().get("timeout-ms");
        if (t != null && !t.isBlank()) {
            timeout = Math.min(MAX_TIMEOUT_MS, Long.parseLong(t.trim()));
        }
        long control = OctopusCompletionClient.DEFAULT_CONTROL_TIMEOUT.toMillis();
        String ct = s.settings() == null ? null : s.settings().get("control-timeout-ms");
        if (ct != null && !ct.isBlank()) {
            control = Math.min(MAX_TIMEOUT_MS, Long.parseLong(ct.trim()));
        }
        return new OctopusCompletionClient.Target(
                app.isEmpty() ? DEFAULT_APP : app, secret, Duration.ofMillis(timeout), Duration.ofMillis(control));
    }
}
