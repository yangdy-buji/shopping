package com.yuanyuan.channel.ai.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuanyuan.channel.ai.infrastructure.OctopusCompletionClient;
import com.yuanyuan.spi.ConnectionRef;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.runtime.EffectiveConfig;
import com.yuanyuan.spi.runtime.SpiInvoker;
import com.yuanyuan.spi.runtime.config.ConnectionSettings;
import com.yuanyuan.spi.runtime.config.SpiConnections;
import com.yuanyuan.spi.runtime.credential.CredentialRefs;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

/** 绑定判定（第一个提供方为 octopus 才走）、连接取法（身份上的 / 缺省连接）、连接参数与凭证（变更 ao-#1）。 */
class OctopusAiChannelTest {

    SpiInvoker spi = mock(SpiInvoker.class);

    static ConnectionSettings octopus(Map<String, String> credentials, Map<String, String> settings) {
        return new ConnectionSettings("octopus", ConnectionRef.Environment.SANDBOX, null, credentials, null, settings);
    }

    SpiConnections connections = new SpiConnections(
            Map.of(
                    "octopus-main",
                            octopus(
                                    Map.of("secret", "env:OCTOPUS_SECRET"),
                                    Map.of("app-name", "shopping-b2b", "timeout-ms", "999999")),
                    "octopus-nokey", octopus(Map.of(), Map.of()),
                    "anthropic-main",
                            new ConnectionSettings(
                                    "claude", ConnectionRef.Environment.SANDBOX, null, Map.of(), null, Map.of())),
            Map.of("ai", Map.of("octopus", "octopus-main")));

    OctopusAiChannel channel = new OctopusAiChannel(
            provider(spi),
            provider(connections),
            new CredentialRefs(k -> "OCTOPUS_SECRET".equals(k) ? "s3cret" : null),
            new OctopusCompletionClient());

    @SuppressWarnings("unchecked")
    static <T> ObjectProvider<T> provider(T value) {
        ObjectProvider<T> p = mock(ObjectProvider.class);
        when(p.getIfAvailable()).thenReturn(value);
        return p;
    }

    void bind(String identity, String providers, String connection) {
        List<EffectiveConfig.Entry> entries = new java.util.ArrayList<>();
        entries.add(new EffectiveConfig.Entry("capabilities.ai.providers", providers, "2c"));
        if (connection != null) {
            entries.add(new EffectiveConfig.Entry("capabilities.ai.settings.octopus.connection", connection, identity));
        }
        when(spi.effectiveConfig(identity)).thenReturn(entries);
    }

    @Test
    void onlyFirstProviderOctopusRoutesToOctopus() {
        bind("self.voyageseek.2b", "octopus", "octopus-main");
        bind("self.vsmall.2c", "claude", null);
        bind("x.2c", "claude,octopus", null);
        assertThat(channel.boundConnection("self.voyageseek.2b")).contains("octopus-main");
        assertThat(channel.boundConnection("self.vsmall.2c")).isEmpty();
        assertThat(channel.boundConnection("x.2c")).isEmpty();
        assertThat(channel.boundConnection("unbound.2c")).isEmpty();
    }

    @Test
    void withoutIdentityConnectionTheDefaultConnectionIsUsed() {
        bind("self.voyageseek.2b", "octopus", null);
        assertThat(channel.boundConnection("self.voyageseek.2b")).contains("octopus-main");
    }

    @Test
    void targetReadsSecretAppNameAndCapsTimeout() {
        OctopusCompletionClient.Target t = channel.target("octopus-main");
        assertThat(t.appName()).isEqualTo("shopping-b2b");
        assertThat(t.secret()).isEqualTo("s3cret");
        assertThat(t.timeout()).isEqualTo(Duration.ofMillis(OctopusAiChannel.MAX_TIMEOUT_MS));
    }

    @Test
    void missingSecretUnknownOrForeignConnectionAreRejected() {
        assertThat(catchThrowableOfType(SpiException.class, () -> channel.target("octopus-nokey"))
                        .kind())
                .isEqualTo(SpiException.Kind.AUTH_FAILED);
        assertThat(catchThrowableOfType(SpiException.class, () -> channel.target("nope"))
                        .kind())
                .isEqualTo(SpiException.Kind.INVALID_REQUEST);
        assertThat(catchThrowableOfType(SpiException.class, () -> channel.target("anthropic-main"))
                        .kind())
                .isEqualTo(SpiException.Kind.INVALID_REQUEST);
    }
}
