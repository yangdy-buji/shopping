package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.spi.BizContext;
import com.yuanyuan.spi.HealthStatus;
import com.yuanyuan.spi.analytics.AnalyticsEvent;
import com.yuanyuan.spi.analytics.AnalyticsSinkProvider;
import com.yuanyuan.spi.analytics.CaptureOutcome;
import com.yuanyuan.spi.analytics.FunnelQuery;
import com.yuanyuan.spi.analytics.FunnelResult;
import com.yuanyuan.spi.runtime.ProviderResult;
import com.yuanyuan.spi.runtime.SpiInvoker;
import com.yuanyuan.spi.runtime.SpiRuntimeConfiguration;
import com.yuanyuan.spi.runtime.plugin.PackageStatus;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/**
 * PostHog 接入包（平台 SPI 计划 K2，platform-spi #432）：analytics-posthog 从正式产物 zip（{@code target/payment-plugins}）加载，经运行时对进程内本地桩
 * 发出批量采集与漏斗查询；包的类不在平台类加载器上。
 */
class AnalyticsPackageIntegrationTest {

    static final BizContext BIZ = BizContext.of("self.vsmall.2c");

    @TempDir
    Path tmp;

    PosthogApiStub stub;

    @BeforeEach
    void start() {
        stub = new PosthogApiStub();
    }

    @AfterEach
    void stop() {
        stub.close();
    }

    ApplicationContextRunner runtime() {
        return new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(SpiRuntimeConfiguration.class))
                .withBean(MeterRegistry.class, SimpleMeterRegistry::new)
                .withPropertyValues(
                        "shop.spi.plugins-dir="
                                + Path.of("target/payment-plugins").toAbsolutePath(),
                        "shop.spi.work-dir=" + tmp.resolve("work"),
                        "shop.biz.identities[vsmall.2c].capabilities.analytics.providers[0]=posthog",
                        "shop.biz.identities[vsmall.2c].capabilities.analytics.settings.posthog.connection=posthog-main",
                        "shop.biz.connections.posthog-main.provider=posthog",
                        "shop.biz.connections.posthog-main.credentials.projectKey=env:K2_ZIP_PROJECT_KEY",
                        "shop.biz.connections.posthog-main.credentials.personalApiKey=env:K2_ZIP_PERSONAL_KEY",
                        "shop.biz.connections.posthog-main.settings.host=" + stub.baseUrl(),
                        "shop.biz.connections.posthog-main.settings.project-id=1",
                        "shop.biz.connections.posthog-main.settings.timeout-ms=5000",
                        "shop.biz.default-connections.analytics.posthog=posthog-main",
                        "K2_ZIP_PROJECT_KEY=phc_k2_test_key",
                        "K2_ZIP_PERSONAL_KEY=phx_k2_test_key");
    }

    @Test
    void packageIsLoadedFromItsZipAndItsClassesAreNotOnThePlatform() {
        runtime().run(ctx -> {
            assertThat(ctx.getBean(SpiInvoker.class).packages())
                    .filteredOn(p -> p.code().equals("analytics-posthog"))
                    .singleElement()
                    .satisfies(p -> {
                        assertThat(p.state()).isEqualTo(PackageStatus.State.ACTIVE);
                        assertThat(p.critical()).isFalse();
                        assertThat(p.providers()).anyMatch(s -> s.endsWith("posthog"));
                    });
            HealthStatus health = ctx.getBean(SpiInvoker.class)
                    .provider(AnalyticsSinkProvider.class, BIZ)
                    .call((p, c) -> p.health(c));
            assertThat(health.state()).isEqualTo(HealthStatus.State.UP);
        });
        assertThatThrownBy(() -> Class.forName(
                        "com.yuanyuan.plugin.analyticsposthog.PosthogSinkProvider",
                        false,
                        getClass().getClassLoader()))
                .isInstanceOf(ClassNotFoundException.class);
    }

    @Test
    void captureAndFunnelGoThroughThePackage() {
        runtime().run(ctx -> {
            SpiInvoker spi = ctx.getBean(SpiInvoker.class);
            String id = UUID.randomUUID().toString();
            ProviderResult<CaptureOutcome> r = spi.provider(AnalyticsSinkProvider.class, BIZ)
                    .execute((p, c) -> p.capture(
                            c,
                            List.of(new AnalyticsEvent(
                                    id,
                                    "order_paid",
                                    "u_7",
                                    Instant.now(),
                                    Map.of("order_no", "S1001", "pay_amount", 40)))));
            assertThat(r.providerCode()).isEqualTo("posthog");
            assertThat(r.connectionId()).isEqualTo("posthog-main");
            assertThat(r.value()).isEqualTo(new CaptureOutcome.Accepted(1));
            assertThat(stub.events("order_paid")).singleElement().satisfies(e -> {
                assertThat(e.path("uuid").asString()).isEqualTo(id);
                assertThat(e.path("distinct_id").asString()).isEqualTo("u_7");
                assertThat(e.path("properties").path("pay_amount").asInt()).isEqualTo(40);
            });
            FunnelResult f = spi.provider(AnalyticsSinkProvider.class, BIZ)
                    .call((p, c) -> p.funnels()
                            .orElseThrow()
                            .funnel(
                                    c,
                                    new FunnelQuery(
                                            List.of("cart_item_added", "order_paid"),
                                            LocalDate.now().minusDays(1),
                                            LocalDate.now(),
                                            "America/Los_Angeles")));
            assertThat(f.steps())
                    .containsExactly(
                            new FunnelResult.Step("cart_item_added", 0), new FunnelResult.Step("order_paid", 1));
        });
    }
}
