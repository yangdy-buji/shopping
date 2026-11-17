package com.yuanyuan.spi;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.spi.runtime.ProviderResult;
import com.yuanyuan.spi.runtime.SpiInvoker;
import com.yuanyuan.spi.runtime.plugin.PackageStatus;
import com.yuanyuan.spi.testkit.EchoProvider;
import com.yuanyuan.spi.testkit.GreetingExt;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.health.contributor.Status;
import org.springframework.boot.health.registry.HealthContributorRegistry;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mysql.MySQLContainer;

/**
 * SPI 运行时隔离（平台 SPI 计划 R1 验收）：应用带着 {@code spi/test-plugins} 打出的四个包与 {@code plugins/_template} 启动。
 *
 * <ul>
 *   <li>test-alpha、test-beta 各带 java-semver 的不同版本，各自返回自己的版本（依赖隔离）；
 *   <li>test-slow 的慢调用超时得到「结果未知」，其他包同时的调用不受影响；
 *   <li>test-broken 初始化失败（非关键）不阻止启动，健康检查 spiPlugins 显示 FAILED；
 *   <li>请求 dropship.self.vsmall.2c 而只有 vsmall.2c 绑定了提供方时取到它；
 *   <li>模板包（R2）以正式产物加载为 ACTIVE；
 *   <li>指标 shop.spi.calls 带 plugin、biz 标签；另覆盖熔断与「未发出」、调用期间的类加载器与 MDC、按身份链选包里的业务扩展。
 * </ul>
 */
@SpringBootTest(
        properties = {
            "spring.flyway.enabled=true",
            "management.server.port=0",
            "shop.biz.identities[vsmall.2c].capabilities.test-echo.providers[0]=beta",
            "shop.biz.identities[vsmall.2c].capabilities.test-echo.settings.beta.connection=beta-main",
            "shop.biz.connections.beta-main.provider=beta",
            "shop.biz.connections.beta-main.credential-ref=env:SHOP_TEST_ECHO_KEY",
            "SHOP_TEST_ECHO_KEY=test-only-key",
            "shop.channel.breaker.slow.minimum-calls=2",
        })
@ActiveProfiles({"web", "test"})
@Import(SpiRuntimeIsolationIntegrationTest.Infra.class)
class SpiRuntimeIsolationIntegrationTest {

    @TestConfiguration(proxyBeanMethods = false)
    static class Infra {
        @Bean
        @ServiceConnection
        MySQLContainer mysql() {
            return new MySQLContainer("mysql:8.4").withDatabaseName("shop");
        }

        @Bean
        @ServiceConnection(name = "redis")
        GenericContainer<?> redis() {
            return new GenericContainer<>("redis:7.4-alpine")
                    .withCommand("redis-server", "--notify-keyspace-events", "Egx")
                    .withExposedPorts(6379);
        }
    }

    /**
     * 包以正式产物接入（平台 SPI 计划 R2，W5-4）：app 以 test 范围、type=zip 依赖各包（排除全部传递依赖），Maven 在
     * process-test-resources 把 zip 解压到 target/test-plugins（每个包一个 {@code <code>/} 目录），这里把它设为 SHOP_PLUGINS_DIR。
     */
    @DynamicPropertySource
    static void plugins(DynamicPropertyRegistry registry) {
        registry.add("shop.spi.plugins-dir", SpiRuntimeIsolationIntegrationTest::pluginsDir);
    }

    static final List<String> PACKAGES = List.of("test-alpha", "test-beta", "test-slow", "test-broken", "template");

    static String pluginsDir() {
        Path dir = Path.of("target", "test-plugins").toAbsolutePath();
        for (String code : PACKAGES) {
            if (!Files.isRegularFile(dir.resolve(code).resolve("plugin-manifest.json"))) {
                throw new IllegalStateException(
                        "package " + code + " not unpacked into " + dir + " (run Maven up to the package phase)");
            }
        }
        return dir.toString();
    }

    @Autowired
    SpiInvoker spi;

    @Autowired
    MeterRegistry meters;

    @Autowired
    HealthContributorRegistry health;

    private static BizContext biz(String code) {
        return BizContext.of(code);
    }

    private String echo(
            String code, String bizCode, java.util.function.BiFunction<EchoProvider, CallContext, String> call) {
        return spi.provider(EchoProvider.class, biz(bizCode)).byCode(code).call(call);
    }

    @Test
    void packagesDependingOnDifferentVersionsOfTheSameLibraryEachSeeTheirOwn() {
        assertThat(echo("alpha", "vsmall.2c", EchoProvider::libraryVersion)).isEqualTo("java-semver-0.9.0.jar");
        assertThat(echo("beta", "vsmall.2c", EchoProvider::libraryVersion)).isEqualTo("java-semver-0.10.2.jar");
        // 库不在平台 classpath 上
        assertThatThrownBy(() -> Class.forName("com.github.zafarkhaja.semver.Version"))
                .isInstanceOf(ClassNotFoundException.class);
    }

    @Test
    void aSlowPackageTimesOutAsUnknownOutcomeWhileOtherPackagesKeepWorking() throws Exception {
        CompletableFuture<String> other = CompletableFuture.supplyAsync(() -> {
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            long start = System.nanoTime();
            String r = echo("alpha", "vsmall.2c", (p, c) -> p.echo(c, "hi"));
            return r + "|" + Duration.ofNanos(System.nanoTime() - start).toMillis();
        });
        long start = System.nanoTime();
        // sleep 声明 200 毫秒超时，实现睡 2 秒
        assertThatThrownBy(() -> echo("slow", "vsmall.2c", (p, c) -> p.sleep(c, 2_000)))
                .isInstanceOf(SpiException.class)
                .satisfies(e -> {
                    assertThat(((SpiException) e).kind()).isEqualTo(SpiException.Kind.UNKNOWN_OUTCOME);
                    assertThat(((SpiException) e).notSent()).isFalse();
                });
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofMillis(800));
        String[] r = other.get().split("\\|");
        assertThat(r[0]).isEqualTo("alpha:hi");
        assertThat(Long.parseLong(r[1])).isLessThan(500);
        // 同一个包里没超时的调用照常
        assertThat(echo("slow", "vsmall.2c", (p, c) -> p.sleep(c, 1))).isEqualTo("slept:1");
    }

    @Test
    void aNonCriticalPackageThatFailsToInitializeDoesNotStopTheAppAndShowsFailedInHealth() {
        HealthIndicator indicator = (HealthIndicator) health.getContributor("spiPlugins");
        Health h = indicator.health();
        assertThat(h.getStatus()).isEqualTo(Status.UP);
        @SuppressWarnings("unchecked")
        Map<String, Object> broken = (Map<String, Object>) h.getDetails().get("test-broken");
        assertThat(broken).containsEntry("state", "FAILED").containsEntry("critical", false);
        assertThat(broken.get("error").toString()).contains("broken plugin cannot initialize");
        @SuppressWarnings("unchecked")
        Map<String, Object> alpha = (Map<String, Object>) h.getDetails().get("test-alpha");
        assertThat(alpha).containsEntry("state", "ACTIVE").containsEntry("type", "connector");
        assertThatThrownBy(() -> echo("broken", "vsmall.2c", (p, c) -> p.echo(c, "x")))
                .isInstanceOf(SpiException.class)
                .satisfies(e -> assertThat(((SpiException) e).kind()).isEqualTo(SpiException.Kind.UNSUPPORTED));
    }

    @Test
    void theTemplatePackageLoadsFromItsReleaseArtifact() {
        assertThat(spi.packages())
                .filteredOn(s -> s.code().equals("template"))
                .singleElement()
                .satisfies(s -> {
                    assertThat(s.state()).isEqualTo(PackageStatus.State.ACTIVE);
                    assertThat(s.type()).isEqualTo("connector");
                    assertThat(s.critical()).isFalse();
                    assertThat(s.providers()).containsExactly("TemplateProvider:template");
                });
    }

    @Test
    void aChildIdentityGetsTheProviderBoundOnlyOnItsAncestorAndCallsAreMeteredByPluginAndBiz() {
        ProviderResult<String> r = spi.provider(EchoProvider.class, biz("dropship.self.vsmall.2c"))
                .execute((p, c) -> p.echo(c, "order-1"));
        assertThat(r.providerCode()).isEqualTo("beta");
        assertThat(r.connectionId()).isEqualTo("beta-main");
        assertThat(r.value()).isEqualTo("beta:order-1");

        assertThat(meters.get("shop.spi.calls")
                        .tags(
                                "spi",
                                "EchoProvider",
                                "plugin",
                                "test-beta",
                                "biz",
                                "dropship.self.vsmall.2c",
                                "outcome",
                                "success")
                        .counter()
                        .count())
                .isGreaterThanOrEqualTo(1.0);
        assertThat(meters.get("shop.spi.duration")
                        .tags("plugin", "test-beta")
                        .timer()
                        .count())
                .isGreaterThanOrEqualTo(1);
        // 根身份没有绑定：不默认成任何提供方
        assertThatThrownBy(() -> spi.provider(EchoProvider.class, biz("2c")).call((p, c) -> p.echo(c, "x")))
                .isInstanceOf(SpiException.class)
                .satisfies(e -> assertThat(((SpiException) e).kind()).isEqualTo(SpiException.Kind.UNSUPPORTED));
    }

    @Test
    void callsRunWithThePackageClassLoaderTheCallerMdcAndTheConnectionCredentials() {
        org.slf4j.MDC.put("trace_id", "it-trace");
        try {
            String probe = spi.provider(EchoProvider.class, biz("dropship.self.vsmall.2c"))
                    .call(EchoProvider::probe);
            assertThat(probe)
                    .isEqualTo(
                            "tccl=own;bizCode=dropship.self.vsmall.2c;biz=dropship.self.vsmall.2c;connection=beta-main;"
                                    + "credential=present;setting=-");
        } finally {
            org.slf4j.MDC.clear();
        }
    }

    @Test
    void theBreakerOfAnOperationOpensAndRejectionsAreMarkedNotSent() {
        for (int i = 0; i < 2; i++) {
            assertThatThrownBy(() -> echo("slow", "vsmall.2c", (p, c) -> p.echo(c, "fail")))
                    .isInstanceOf(SpiException.class);
        }
        assertThat(spi.isAccepting(EchoProvider.class, "slow", null)).isFalse();
        assertThatThrownBy(() -> echo("slow", "vsmall.2c", (p, c) -> p.echo(c, "ok")))
                .isInstanceOf(SpiException.class)
                .satisfies(e -> assertThat(((SpiException) e).notSent()).isTrue());
        assertThat(spi.isAccepting(EchoProvider.class, "alpha", null)).isTrue();
        assertThat(meters.get("shop.channel.breaker.state")
                        .tag("channel", "slow")
                        .gauge()
                        .value())
                .isEqualTo(2.0);
    }

    @Test
    void businessExtensionsInAPackageAreFoundAlongTheIdentityChain() {
        assertThat(spi.ext(GreetingExt.class, biz("dropship.self.vsmall.2c")).first(e -> e.greet("ann")))
                .contains("alpha greets ann");
        assertThat(spi.ext(GreetingExt.class, biz("2c")).first(e -> e.greet("ann")))
                .isEmpty();
        assertThat(meters.get("shop.spi.calls")
                        .tags("spi", "GreetingExt", "plugin", "test-alpha", "biz", "dropship.self.vsmall.2c")
                        .counter()
                        .count())
                .isGreaterThanOrEqualTo(1.0);
    }
}
