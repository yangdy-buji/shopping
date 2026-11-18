package com.yuanyuan.plugin.aiclaude;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.ai.CompletionRequest;
import com.yuanyuan.spi.ai.CompletionResult;
import com.yuanyuan.spi.ai.ModelTier;
import com.yuanyuan.spi.tck.ai.AiModelProviderTck;
import com.yuanyuan.spi.tck.ai.AiModelProviderTck.Scenario;
import com.yuanyuan.spi.tck.tax.TaxStubServer;
import com.yuanyuan.spi.tck.tax.TaxStubServer.Request;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 请求形态：模型与档位、回落、推理力度、结构化输出、缓存标记、不发 thinking / temperature、凭证（平台 SPI 计划 N1，platform-spi #502）。 */
class ClaudeAiModelProviderTest {

    static final String KEY = "sk-ant-unit-not-a-real-key";

    TaxStubServer server;
    ClaudeStub stub;
    final ClaudeAiModelProvider provider = new ClaudeAiModelProvider();

    @BeforeEach
    void start() {
        server = new TaxStubServer();
        stub = new ClaudeStub(server.baseUrl());
        server.respondWith(r -> stub.respond(r, Scenario.OK));
    }

    @AfterEach
    void stop() {
        server.close();
    }

    com.yuanyuan.spi.CallContext ctx(Map<String, String> extra) {
        Map<String, String> settings = new HashMap<>(Map.of("base-url", server.baseUrl(), "timeout-ms", "5000"));
        settings.putAll(extra);
        return AiModelProviderTck.callContext(Map.of("apiKey", KEY), settings);
    }

    Request only() {
        List<Request> sent = server.requests();
        assertThat(sent).hasSize(1);
        return sent.getFirst();
    }

    @Test
    void standardTierUsesOpusWithServerSideFallbackAndNoSamplingOrThinking() {
        CompletionResult r = provider.complete(
                ctx(Map.of()),
                CompletionRequest.of(ModelTier.STANDARD, null, "sys", true, "hello", null, 1000, "high"));
        assertThat(r.model()).isEqualTo("claude-opus-5-5");
        assertThat(r.usage().inputTokens()).isEqualTo(1200);
        Request req = only();
        assertThat(req.pathOnly()).isEqualTo("/v1/messages");
        assertThat(req.header("authorization"))
                .as("SDK 3.x sends the key as a bearer token")
                .isEqualTo("Bearer " + KEY);
        assertThat(req.header("anthropic-beta")).contains("server-side-fallback-2026-07-01");
        assertThat(req.body())
                .contains("\"model\":\"claude-opus-5-5\"")
                .contains("\"fallbacks\":\"default\"")
                .contains("\"effort\":\"high\"")
                .contains("\"cache_control\":{\"type\":\"ephemeral\"}")
                .contains("\"max_tokens\":1000")
                .doesNotContain("\"thinking\"")
                .doesNotContain("\"temperature\"");
    }

    @Test
    void lightTierUsesHaikuWithoutFallbacks() {
        provider.complete(
                ctx(Map.of()),
                CompletionRequest.of(ModelTier.LIGHT, null, "", false, "hello", AiModelProviderTck.SCHEMA, 200, null));
        Request req = only();
        assertThat(req.body())
                .contains("\"model\":\"claude-haiku-5-5\"")
                .contains("\"output_config\"")
                .contains("\"json_schema\"")
                .contains(AiModelProviderTck.SCHEMA_MARKER)
                .contains("\"additionalProperties\":false")
                .doesNotContain("\"fallbacks\"")
                .doesNotContain("\"system\"")
                .doesNotContain("\"cache_control\"");
        assertThat(String.valueOf(req.header("anthropic-beta"))).doesNotContain("server-side-fallback");
    }

    @Test
    void platformModelNameWinsOverTheConnectionDefaultsAndFallbacksCanBeTurnedOff() {
        provider.complete(
                ctx(Map.of("model.standard", "claude-opus-5", "fallbacks", "false")),
                CompletionRequest.of(ModelTier.STANDARD, null, "", false, "a", null, 10, null));
        provider.complete(
                ctx(Map.of("model.standard", "claude-opus-5")),
                CompletionRequest.of(ModelTier.STANDARD, "claude-sonnet-5-5", "", false, "a", null, 10, null));
        List<Request> sent = server.requests();
        assertThat(sent.get(0).body()).contains("\"model\":\"claude-opus-5\"").doesNotContain("\"fallbacks\"");
        assertThat(sent.get(1).body())
                .contains("\"model\":\"claude-sonnet-5-5\"")
                .contains("\"fallbacks\"");
    }

    @Test
    void missingKeyIsAnAuthFailureWithoutARequest() {
        SpiException e = catchThrowableOfType(
                SpiException.class,
                () -> provider.complete(
                        AiModelProviderTck.callContext(Map.of(), Map.of("base-url", server.baseUrl())),
                        CompletionRequest.of(ModelTier.LIGHT, null, "", false, "a", null, 10, null)));
        assertThat(e.kind()).isEqualTo(SpiException.Kind.AUTH_FAILED);
        assertThat(server.requests()).isEmpty();
    }

    @Test
    void schemaThatIsNotAJsonObjectIsAnInvalidRequest() {
        SpiException e = catchThrowableOfType(
                SpiException.class,
                () -> provider.complete(
                        ctx(Map.of()), CompletionRequest.of(ModelTier.LIGHT, null, "", false, "a", "[1,2]", 10, null)));
        assertThat(e.kind()).isEqualTo(SpiException.Kind.INVALID_REQUEST);
        assertThat(server.requests()).isEmpty();
    }

    @Test
    void billingErrorIsQuotaExhausted() {
        server.respondWith(r -> ClaudeStub.error(402, "billing_error"));
        SpiException e = catchThrowableOfType(
                SpiException.class,
                () -> provider.complete(
                        ctx(Map.of()), CompletionRequest.of(ModelTier.LIGHT, null, "", false, "a", null, 10, null)));
        assertThat(e.kind()).isEqualTo(SpiException.Kind.QUOTA_EXHAUSTED);
        assertThat(e.getMessage()).contains("status=402").contains("req_mock");
    }
}
