package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.spi.BizContext;
import com.yuanyuan.spi.HealthStatus;
import com.yuanyuan.spi.ai.AiModelProvider;
import com.yuanyuan.spi.ai.BatchItem;
import com.yuanyuan.spi.ai.BatchItemResult;
import com.yuanyuan.spi.ai.BatchStatus;
import com.yuanyuan.spi.ai.CompletionRequest;
import com.yuanyuan.spi.ai.CompletionResult;
import com.yuanyuan.spi.ai.ModelTier;
import com.yuanyuan.spi.runtime.ProviderResult;
import com.yuanyuan.spi.runtime.SpiInvoker;
import com.yuanyuan.spi.runtime.SpiRuntimeConfiguration;
import com.yuanyuan.spi.runtime.plugin.PackageStatus;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/**
 * Claude 接入包（平台 SPI 计划 N1，platform-spi #502、#503）：ai-claude 从正式产物 zip（{@code target/payment-plugins}）加载，经运行时用包里的
 * 官方 SDK 对进程内本地桩发出同步补全（结构化输出 + 缓存标记）与批量（提交、查询、取结果）；平台类加载器上没有 Claude SDK。
 */
class AiPackageIntegrationTest {

    static final BizContext BIZ = BizContext.of("self.vsmall.2c");

    @TempDir
    Path tmp;

    ClaudeApiStub stub;

    @BeforeEach
    void start() {
        stub = new ClaudeApiStub();
    }

    @AfterEach
    void stop() {
        stub.close();
    }

    ApplicationContextRunner runtime(String... extra) {
        List<String> props = new ArrayList<>(List.of(
                "shop.spi.plugins-dir=" + Path.of("target/payment-plugins").toAbsolutePath(),
                "shop.spi.work-dir=" + tmp.resolve("work"),
                "shop.biz.identities[vsmall.2c].capabilities.ai.providers[0]=claude",
                "shop.biz.identities[vsmall.2c].capabilities.ai.settings.claude.connection=anthropic-main",
                "shop.biz.connections.anthropic-main.provider=claude",
                "shop.biz.connections.anthropic-main.credentials.apiKey=env:N1_ZIP_TEST_KEY",
                "shop.biz.connections.anthropic-main.settings.base-url=" + stub.baseUrl(),
                "shop.biz.connections.anthropic-main.settings.timeout-ms=5000",
                "shop.biz.default-connections.ai.claude=anthropic-main",
                "N1_ZIP_TEST_KEY=sk-ant-zip-test-not-a-real-key"));
        props.addAll(List.of(extra));
        return new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(SpiRuntimeConfiguration.class))
                .withBean(MeterRegistry.class, SimpleMeterRegistry::new)
                .withPropertyValues(props.toArray(String[]::new));
    }

    @Test
    void packageIsLoadedFromItsZipAndTheSdkIsNotOnThePlatform() {
        runtime().run(ctx -> {
            assertThat(ctx.getBean(SpiInvoker.class).packages())
                    .filteredOn(p -> p.code().equals("ai-claude"))
                    .singleElement()
                    .satisfies(p -> {
                        assertThat(p.state()).isEqualTo(PackageStatus.State.ACTIVE);
                        assertThat(p.critical()).isFalse();
                        assertThat(p.providers()).anyMatch(s -> s.endsWith("claude"));
                    });
            HealthStatus health = ctx.getBean(SpiInvoker.class)
                    .provider(AiModelProvider.class, BIZ)
                    .call((p, c) -> p.health(c));
            assertThat(health.state()).isEqualTo(HealthStatus.State.UP);
        });
        for (String name : List.of("com.anthropic.client.okhttp.AnthropicOkHttpClient", "okhttp3.OkHttpClient")) {
            assertThatThrownBy(() -> Class.forName(name, false, getClass().getClassLoader()))
                    .as(name)
                    .isInstanceOf(ClassNotFoundException.class);
        }
    }

    @Test
    void structuredCompletionGoesThroughThePackagedSdk() {
        runtime().run(ctx -> {
            CompletionRequest req = CompletionRequest.of(
                    ModelTier.STANDARD,
                    "claude-opus-5-5",
                    "You classify tickets.",
                    true,
                    "Ticket 77",
                    AiModelGatewayIntegrationTest.SCHEMA,
                    256,
                    "low");
            ProviderResult<CompletionResult> r = ctx.getBean(SpiInvoker.class)
                    .provider(AiModelProvider.class, BIZ)
                    .execute((p, c) -> p.complete(c, req));
            assertThat(r.providerCode()).isEqualTo("claude");
            assertThat(r.connectionId()).isEqualTo("anthropic-main");
            assertThat(r.value().model()).isEqualTo("claude-opus-5-5");
            assertThat(r.value().text()).isEqualTo(ClaudeApiStub.OK_TEXT);
            assertThat(r.value().usage().inputTokens()).isEqualTo(1200);
            ClaudeApiStub.Request sent = stub.messageRequests().getFirst();
            assertThat(sent.headers().get("authorization")).isEqualTo("Bearer sk-ant-zip-test-not-a-real-key");
            assertThat(sent.headers().get("anthropic-beta")).contains("server-side-fallback-2026-07-01");
            assertThat(sent.body())
                    .contains("\"cache_control\":{\"type\":\"ephemeral\"}")
                    .contains("\"effort\":\"low\"")
                    .contains("\"json_schema\"")
                    .doesNotContain("\"temperature\"");
        });
    }

    @Test
    void batchesAreSubmittedPolledAndMatchedByCustomId() {
        runtime().run(ctx -> {
            SpiInvoker spi = ctx.getBean(SpiInvoker.class);
            CompletionRequest req =
                    CompletionRequest.of(ModelTier.LIGHT, "claude-haiku-5-5", "", false, "x", null, 64, null);
            String id = spi.provider(AiModelProvider.class, BIZ)
                    .call((p, c) -> p.batches()
                            .orElseThrow()
                            .submit(c, List.of(new BatchItem("a", req), new BatchItem("b", req))));
            BatchStatus first = spi.provider(AiModelProvider.class, BIZ)
                    .call((p, c) -> p.batches().orElseThrow().poll(c, id));
            assertThat(first.ended()).isFalse();
            BatchStatus second = spi.provider(AiModelProvider.class, BIZ)
                    .call((p, c) -> p.batches().orElseThrow().poll(c, id));
            assertThat(second.ended()).isTrue();
            assertThat(second.succeeded()).isEqualTo(2);
            List<BatchItemResult> results = spi.provider(AiModelProvider.class, BIZ)
                    .call((p, c) -> p.batches().orElseThrow().results(c, id));
            assertThat(results).extracting(BatchItemResult::customId).containsExactly("b", "a");
            assertThat(results)
                    .allSatisfy(
                            r -> assertThat(r.result().orElseThrow().model()).isEqualTo("claude-haiku-5-5"));
        });
    }
}
