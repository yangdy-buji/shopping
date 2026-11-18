package com.yuanyuan.spi.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.bmf.plugin.BusinessPlugin;
import com.yuanyuan.spi.BizContext;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.CapabilityProvider;
import com.yuanyuan.spi.ProviderDescriptor;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.runtime.fixture.GreetExt;
import com.yuanyuan.spi.runtime.fixture.Greetings;
import com.yuanyuan.spi.runtime.fixture.PingProvider;
import com.yuanyuan.spi.runtime.fixture.TestPackages;
import com.yuanyuan.spi.runtime.observe.SpiPluginsHealthIndicator;
import com.yuanyuan.spi.runtime.plugin.PackageStatus;
import com.yuanyuan.spi.runtime.plugin.SpiPackages;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.health.contributor.Status;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class SpiInvokerTest {

    @TempDir
    Path tmp;

    private ApplicationContextRunner runner;

    @BeforeEach
    void packages() throws Exception {
        Path plugins = Files.createDirectories(tmp.resolve("plugins"));
        TestPackages.in(plugins)
                .code("pkg-a")
                .plainBusinessPlugin("p.a")
                .pingProvider("p.a", "a", "", """
                        try { Thread.sleep(Long.parseLong(text)); } catch (InterruptedException e) { return "interrupted"; }
                        return "charged";""")
                .build("pkg-a");
        TestPackages.in(plugins)
                .code("pkg-b")
                .plainBusinessPlugin("p.b")
                .pingProvider("p.b", "b", "", "return \"charged\";")
                .property("plugin.critical=true")
                .build("pkg-b");
        runner = new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(SpiRuntimeConfiguration.class))
                .withBean(MeterRegistry.class, SimpleMeterRegistry::new)
                .withBean("vsmallPlugin", BusinessPlugin.class, Greetings::vsmall)
                .withBean("platformDefaultPlugin", BusinessPlugin.class, Greetings::platformDefault)
                .withPropertyValues(
                        "shop.spi.plugins-dir=" + plugins,
                        "shop.spi.work-dir=" + tmp.resolve("work"),
                        "shop.spi.timeout-ms[com.yuanyuan.spi.runtime.fixture.PingProvider#ping]=1000",
                        "shop.biz.identities[vsmall.2c].capabilities.ping.providers[0]=a",
                        "shop.biz.identities[vsmall.2c].capabilities.ping.providers[1]=b",
                        "shop.biz.identities[vsmall.2c].capabilities.ping.settings.a.statementDescriptor=VSMALL",
                        "shop.biz.identities[s1024.vsmall.2c].capabilities.ping.settings.a.connection=a-s1024",
                        "shop.biz.connections.a-main.provider=a",
                        "shop.biz.connections.a-main.credential-ref=env:A_KEY|A_KEY_OLD",
                        "shop.biz.connections.a-main.settings.region=us",
                        "shop.biz.connections.a-s1024.provider=a",
                        "shop.biz.connections.a-s1024.environment=LIVE",
                        "shop.biz.default-connections.ping.a=a-main",
                        "A_KEY_OLD=secret-1",
                        "shop.channel.breaker.minimum-calls=2");
    }

    private static String text(String value) {
        return value;
    }

    private static BizContext biz(String code) {
        return BizContext.of(code);
    }

    @Test
    void childIdentityUsesTheProviderBoundOnItsAncestor() {
        runner.run(ctx -> {
            SpiInvoker spi = ctx.getBean(SpiInvoker.class);
            ProviderResult<String> r = spi.provider(PingProvider.class, biz("dropship.self.vsmall.2c"))
                    .execute((p, c) -> p.ping(c, "x"));
            // 实现调用期间线程上下文类加载器是包自己的（否则返回值带 !tccl）
            assertThat(r.value()).isEqualTo("a:x");
            assertThat(r.providerCode()).isEqualTo("a");
            assertThat(r.connectionId()).isEqualTo("a-main");

            assertThat(text(spi.provider(PingProvider.class, biz("vsmall.2c"))
                            .byCode("b")
                            .call((p, c) -> p.ping(c, "y"))))
                    .isEqualTo("b:y");
            assertThat(spi.provider(PingProvider.class, biz("vsmall.2c")).call(CapabilityProvider::descriptor))
                    .extracting(ProviderDescriptor::code)
                    .isEqualTo("a");
        });
    }

    @Test
    void callContextCarriesConnectionCredentialsAndMergedSettings() {
        runner.run(ctx -> {
            SpiInvoker spi = ctx.getBean(SpiInvoker.class);
            String seen = spi.provider(PingProvider.class, biz("self.vsmall.2c"))
                    .call((p, c) -> c.connection().connectionId() + "|"
                            + c.credentials().require("api-key") + "|"
                            + c.setting("region").orElse("-") + "|"
                            + c.setting("statementDescriptor").orElse("-")
                            + "|" + c.biz().identity().code());
            assertThat(seen).isEqualTo("a-main|secret-1|us|VSMALL|self.vsmall.2c");

            // 身份上配置了另一个连接：用它；单据定向的 .connection() 优先于身份配置
            CallContext s1024 =
                    spi.provider(PingProvider.class, biz("s1024.vsmall.2c")).call((p, c) -> c);
            assertThat(s1024.connection().connectionId()).isEqualTo("a-s1024");
            assertThat(s1024.connection().isLive()).isTrue();
            assertThat(s1024.credentials().get("api-key")).isEmpty();
            assertThat(text(spi.provider(PingProvider.class, biz("s1024.vsmall.2c"))
                            .connection("a-main")
                            .call((p, c) -> c.connection().connectionId())))
                    .isEqualTo("a-main");
            assertThatThrownBy(() -> spi.provider(PingProvider.class, biz("vsmall.2c"))
                            .connection("nope")
                            .call((p, c) -> p.ping(c, "x")))
                    .isInstanceOf(SpiException.class)
                    .satisfies(e -> assertThat(((SpiException) e).kind()).isEqualTo(SpiException.Kind.INVALID_REQUEST));
        });
    }

    @Test
    void unboundOrUnavailableProvidersAreUnsupported() {
        runner.run(ctx -> {
            SpiInvoker spi = ctx.getBean(SpiInvoker.class);
            assertThatThrownBy(() -> spi.provider(PingProvider.class, biz("2c")).call((p, c) -> p.ping(c, "x")))
                    .isInstanceOf(SpiException.class)
                    .hasMessageContaining("no provider bound for ping")
                    .satisfies(e -> assertThat(((SpiException) e).kind()).isEqualTo(SpiException.Kind.UNSUPPORTED));
            assertThatThrownBy(() -> spi.provider(PingProvider.class, biz("vsmall.2c"))
                            .byCode("zz")
                            .call((p, c) -> p.ping(c, "x")))
                    .hasMessageContaining("provider zz of ping is not available");
            assertThatThrownBy(() -> spi.provider(PingProvider.class, null)).isInstanceOf(NullPointerException.class);
            assertThatThrownBy(() -> spi.provider(UnannotatedProvider.class, biz("2c")))
                    .isInstanceOf(IllegalArgumentException.class);
        });
    }

    interface UnannotatedProvider extends CapabilityProvider {}

    @Test
    void slowCallsTimeOutAsUnknownOutcomeWithoutBlockingOtherPackages() {
        runner.run(ctx -> {
            SpiInvoker spi = ctx.getBean(SpiInvoker.class);
            CompletableFuture<String> other = new CompletableFuture<>();
            long start = System.nanoTime();
            Thread.ofVirtual().start(() -> {
                try {
                    Thread.sleep(50);
                    other.complete(spi.provider(PingProvider.class, biz("vsmall.2c"))
                            .byCode("b")
                            .call((p, c) -> p.ping(c, "fast")));
                } catch (Throwable e) {
                    other.completeExceptionally(e);
                }
            });
            // charge 声明 150 毫秒超时；实现睡 2 秒
            assertThatThrownBy(() ->
                            spi.provider(PingProvider.class, biz("vsmall.2c")).call((p, c) -> p.charge(c, "2000")))
                    .isInstanceOf(SpiException.class)
                    .satisfies(e -> {
                        assertThat(((SpiException) e).kind()).isEqualTo(SpiException.Kind.UNKNOWN_OUTCOME);
                        assertThat(((SpiException) e).notSent()).isFalse();
                    });
            assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofMillis(800));
            assertThat(other.get()).isEqualTo("b:fast");
            MeterRegistry meters = ctx.getBean(MeterRegistry.class);
            assertThat(meters.get("shop.spi.calls")
                            .tags("spi", "PingProvider", "plugin", "pkg-a", "biz", "vsmall.2c", "outcome", "timeout")
                            .counter()
                            .count())
                    .isEqualTo(1.0);
        });
    }

    @Test
    void breakerIsPerOperationAndRejectionsCarryTheNotSentMark() {
        runner.run(ctx -> {
            SpiInvoker spi = ctx.getBean(SpiInvoker.class);
            for (int i = 0; i < 2; i++) {
                assertThatThrownBy(() -> spi.provider(PingProvider.class, biz("vsmall.2c"))
                                .call((p, c) -> p.port().send(c, "fail")))
                        .isInstanceOf(SpiException.class)
                        .satisfies(e -> assertThat(((SpiException) e).kind()).isEqualTo(SpiException.Kind.RETRYABLE));
            }
            assertThat(spi.isAccepting(PingProvider.class, "a", null, "port")).isFalse();
            assertThatThrownBy(() -> spi.provider(PingProvider.class, biz("vsmall.2c"))
                            .call((p, c) -> p.port().send(c, "ok")))
                    .isInstanceOf(SpiException.class)
                    .satisfies(e -> {
                        assertThat(((SpiException) e).notSent()).isTrue();
                        assertThat(((SpiException) e).kind()).isEqualTo(SpiException.Kind.RETRYABLE);
                    })
                    .hasMessageContaining("circuit breaker a-port is open");
            // 同一个包的其他熔断、不经熔断的操作、别的连接不受影响
            assertThat(spi.isAccepting(PingProvider.class, "a", null)).isTrue();
            assertThat(spi.isAccepting(PingProvider.class, "a", "a-s1024", "port"))
                    .isTrue();
            assertThat(text(spi.provider(PingProvider.class, biz("vsmall.2c"))
                            .call((p, c) -> p.port().query("1"))))
                    .isEqualTo("q:1");
            assertThat(text(spi.provider(PingProvider.class, biz("vsmall.2c")).call((p, c) -> p.ping(c, "z"))))
                    .isEqualTo("a:z");
            assertThat(spi.isAccepting(PingProvider.class, "zz", null)).isFalse();
            MeterRegistry meters = ctx.getBean(MeterRegistry.class);
            assertThat(meters.get("shop.channel.breaker.state")
                            .tag("channel", "a-port")
                            .gauge()
                            .value())
                    .isEqualTo(2.0);
            assertThat(meters.get("shop.spi.calls")
                            .tags("plugin", "pkg-a", "outcome", "rejected")
                            .counter()
                            .count())
                    .isEqualTo(1.0);
        });
    }

    @Test
    void firstAcceptedMovesOnUntilAProviderAccepts() {
        runner.run(ctx -> {
            SpiInvoker spi = ctx.getBean(SpiInvoker.class);
            ProviderResult<String> r = spi.provider(PingProvider.class, biz("vsmall.2c"))
                    .firstAccepted((p, c) -> {
                        if (p.descriptor().code().equals("a")) {
                            throw SpiException.businessRejected("OUT_OF_STOCK", "sold out");
                        }
                        return p.ping(c, "x");
                    });
            assertThat(r.providerCode()).isEqualTo("b");
            assertThat(r.value()).isEqualTo("b:x");
            // 结果未知：不再换下一家
            assertThatThrownBy(() -> spi.provider(PingProvider.class, biz("vsmall.2c"))
                            .firstAccepted((p, c) -> p.charge(c, "2000")))
                    .isInstanceOf(SpiException.class)
                    .satisfies(e -> assertThat(((SpiException) e).kind()).isEqualTo(SpiException.Kind.UNKNOWN_OUTCOME));
        });
    }

    @Test
    void callbacksRunExactlyOnce() {
        runner.run(ctx -> {
            SpiInvoker spi = ctx.getBean(SpiInvoker.class);
            AtomicInteger runs = new AtomicInteger();
            for (int i = 0; i < 3; i++) {
                spi.provider(PingProvider.class, biz("vsmall.2c")).call((p, c) -> {
                    runs.incrementAndGet();
                    return p.ping(c, "x");
                });
            }
            assertThat(runs).hasValue(3);
        });
    }

    @Test
    void extensionsAreSelectedAlongTheIdentityChainWithSceneFallback() {
        runner.run(ctx -> {
            SpiInvoker spi = ctx.getBean(SpiInvoker.class);
            assertThat(spi.ext(GreetExt.class, biz("dropship.self.vsmall.2c")).first(e -> e.greet("ann")))
                    .contains("vsmall:ann");
            // 带场景：先取场景专属实现
            assertThat(spi.ext(GreetExt.class, biz("self.vsmall.2c").withScene("gift"))
                            .first(e -> e.greet("ann")))
                    .contains("gift:ann");
            // 带了没人专门处理的场景：回落到同一级的通用实现
            assertThat(spi.ext(GreetExt.class, biz("vsmall.2c").withScene("oversize"))
                            .first(e -> e.greet("ann")))
                    .contains("vsmall:ann");
            // 身份链上没有业务包：平台默认实现
            assertThat(spi.ext(GreetExt.class, biz("2c")).all(e -> e.greet("ann")))
                    .containsExactly("default:ann");

            assertThatThrownBy(() -> spi.ext(GreetExt.class, biz("vsmall.2c")).first(e -> e.greet("boom")))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("bad name");
            assertThatThrownBy(() -> spi.ext(GreetExt.class, biz("vsmall.2c")).first(e -> e.greet("slow")))
                    .isInstanceOf(SpiException.class)
                    .satisfies(e -> assertThat(((SpiException) e).kind()).isEqualTo(SpiException.Kind.UNKNOWN_OUTCOME));
            assertThatThrownBy(() -> spi.ext(String.class, biz("2c"))).isInstanceOf(IllegalArgumentException.class);

            MeterRegistry meters = ctx.getBean(MeterRegistry.class);
            assertThat(meters.get("shop.spi.calls")
                            .tags(
                                    "spi",
                                    "GreetExt",
                                    "plugin",
                                    "biz-vsmall",
                                    "biz",
                                    "dropship.self.vsmall.2c",
                                    "outcome",
                                    "success")
                            .counter()
                            .count())
                    .isEqualTo(1.0);
        });
    }

    @Test
    void healthShowsEveryPackageAndIsDownWhenACriticalPackageIsNotActive() {
        runner.run(ctx -> {
            SpiPluginsHealthIndicator health = ctx.getBean(SpiPluginsHealthIndicator.class);
            assertThat(health.health().getStatus()).isEqualTo(Status.UP);
            assertThat(health.health().getDetails()).containsKeys("pkg-a", "pkg-b");
            ctx.getBean(SpiPackages.class).disable("pkg-a");
            assertThat(health.health().getStatus()).isEqualTo(Status.UP);
            ctx.getBean(SpiPackages.class).disable("pkg-b");
            assertThat(health.health().getStatus()).isEqualTo(Status.DOWN);
            assertThat(ctx.getBean(SpiInvoker.class).packages()).hasSize(2);
        });
    }

    @Test
    void aCriticalPackageFailureStopsTheContextFromStarting() throws Exception {
        TestPackages.in(tmp.resolve("plugins"))
                .code("pkg-c")
                .pingProvider("p.c", "c", "", "return null;")
                .property("plugin.critical=true")
                .build("pkg-c");
        runner.run(ctx -> assertThat(ctx)
                .hasFailed()
                .getFailure()
                .hasStackTraceContaining("critical SPI package failed to load: pkg-c"));
    }

    @Test
    void rejectsZeroTimeoutsAndUnknownConnectionsInIdentityConfig() {
        runner.withPropertyValues("shop.spi.extension-timeout-ms=0")
                .run(ctx -> assertThat(ctx).hasFailed());
        runner.withPropertyValues("shop.biz.identities[vsmall.2c].capabilities.ping.settings.b.connection=missing")
                .run(ctx ->
                        assertThat(ctx).hasFailed().getFailure().hasStackTraceContaining("unknown connection missing"));
    }

    /**
     * 停用包后调用立即改走父身份的绑定，重新启用后回到子身份的绑定；单据定向的 byCode 仍报不可用（平台 SPI 计划 R6，变更 platform-spi #271、#272）。
     */
    @Test
    void disablingAPackageFallsBackToTheParentBindingUntilItIsEnabledAgain() {
        runner.withPropertyValues("shop.biz.identities[self.vsmall.2c].capabilities.ping.providers[0]=b")
                .run(ctx -> {
                    SpiInvoker spi = ctx.getBean(SpiInvoker.class);
                    SpiPackages packages = ctx.getBean(SpiPackages.class);
                    assertThat(spi.provider(PingProvider.class, biz("dropship.self.vsmall.2c"))
                                    .execute((p, c) -> p.ping(c, "x"))
                                    .providerCode())
                            .isEqualTo("b");

                    assertThat(packages.disable("pkg-b")).isTrue();
                    assertThat(spi.provider(PingProvider.class, biz("dropship.self.vsmall.2c"))
                                    .execute((p, c) -> p.ping(c, "x"))
                                    .providerCode())
                            .isEqualTo("a");
                    assertThatThrownBy(() -> spi.provider(PingProvider.class, biz("self.vsmall.2c"))
                                    .byCode("b")
                                    .call((p, c) -> p.ping(c, "x")))
                            .isInstanceOf(SpiException.class)
                            .satisfies(e ->
                                    assertThat(((SpiException) e).kind()).isEqualTo(SpiException.Kind.UNSUPPORTED));

                    assertThat(packages.enable("pkg-b")).isTrue();
                    assertThat(packages.status("pkg-b").orElseThrow().state()).isEqualTo(PackageStatus.State.ACTIVE);
                    assertThat(spi.provider(PingProvider.class, biz("dropship.self.vsmall.2c"))
                                    .execute((p, c) -> p.ping(c, "x")))
                            .satisfies(r -> {
                                assertThat(r.providerCode()).isEqualTo("b");
                                assertThat(r.value()).isEqualTo("b:x");
                            });

                    // 整条链上的绑定都不可用：按最近的绑定报「提供方不可用」
                    packages.disable("pkg-a");
                    packages.disable("pkg-b");
                    assertThatThrownBy(() -> spi.provider(PingProvider.class, biz("dropship.self.vsmall.2c"))
                                    .call((p, c) -> p.ping(c, "x")))
                            .hasMessageContaining("provider b of ping is not available");
                });
    }

    /** 合并后的配置逐项标出来源身份（管理后台只读展示，变更 platform-spi #274）。 */
    @Test
    void effectiveConfigTellsWhichIdentityEachEntryComesFrom() {
        runner.withPropertyValues(
                        "shop.biz.identities[2c].settings.locale=en-US",
                        "shop.biz.identities[2c].settings.currency=USD",
                        "shop.biz.identities[self.vsmall.2c].settings.locale=en-GB",
                        "shop.biz.identities[self.vsmall.2c].capabilities.ping.providers[0]=b")
                .run(ctx -> {
                    SpiInvoker spi = ctx.getBean(SpiInvoker.class);
                    assertThat(spi.effectiveConfig("dropship.self.vsmall.2c"))
                            .extracting(
                                    EffectiveConfig.Entry::path,
                                    EffectiveConfig.Entry::value,
                                    EffectiveConfig.Entry::from)
                            .contains(
                                    org.assertj.core.groups.Tuple.tuple("settings.locale", "en-GB", "self.vsmall.2c"),
                                    org.assertj.core.groups.Tuple.tuple("settings.currency", "USD", "2c"),
                                    org.assertj.core.groups.Tuple.tuple(
                                            "capabilities.ping.providers", "b", "self.vsmall.2c"),
                                    org.assertj.core.groups.Tuple.tuple(
                                            "capabilities.ping.settings.a.statementDescriptor", "VSMALL", "vsmall.2c"));
                    assertThat(spi.effectiveConfig("vsmall.2c"))
                            .filteredOn(e -> e.path().equals("capabilities.ping.providers"))
                            .singleElement()
                            .satisfies(e -> {
                                assertThat(e.value()).isEqualTo("a,b");
                                assertThat(e.from()).isEqualTo("vsmall.2c");
                            });
                    assertThat(spi.configuredIdentities()).contains("2c", "vsmall.2c", "self.vsmall.2c");
                });
    }

    /** 本实例近一小时的调用量与失败，最近一次失败带契约与结果分类（变更 platform-spi #273）。 */
    @Test
    void recentCallsCountCallsAndFailuresPerPackage() {
        runner.run(ctx -> {
            SpiInvoker spi = ctx.getBean(SpiInvoker.class);
            spi.provider(PingProvider.class, biz("vsmall.2c")).byCode("b").call((p, c) -> p.ping(c, "x"));
            assertThatThrownBy(() -> spi.provider(PingProvider.class, biz("vsmall.2c"))
                    .byCode("b")
                    .call((p, c) -> p.port().send(c, "fail")));
            var stats = spi.recentCalls("pkg-b");
            assertThat(stats.calls()).isEqualTo(2);
            assertThat(stats.failures()).isEqualTo(1);
            assertThat(stats.lastFailure().outcome()).isEqualTo("retryable");
            assertThat(spi.recentCalls("pkg-a").calls()).isZero();
        });
    }

    /** 启停状态按 sys_config 清单对齐：清单里有就停用，移出清单就重新启用，加载失败的包不受影响（变更 platform-spi #272）。 */
    @Test
    void packageStatesFollowTheDisabledListInSysConfig() {
        java.util.concurrent.atomic.AtomicReference<String> list = new java.util.concurrent.atomic.AtomicReference<>();
        runner.withBean(
                        com.yuanyuan.common.config.SysConfig.class,
                        () -> key -> java.util.Optional.ofNullable(
                                com.yuanyuan.spi.runtime.plugin.SpiPackageStates.CONFIG_KEY.equals(key)
                                        ? list.get()
                                        : null))
                .run(ctx -> {
                    var states = ctx.getBean(com.yuanyuan.spi.runtime.plugin.SpiPackageStates.class);
                    SpiPackages packages = ctx.getBean(SpiPackages.class);
                    assertThat(states.isRunning()).isTrue();
                    list.set("pkg-a, nope");
                    assertThat(states.reconcile()).containsExactly("pkg-a");
                    assertThat(packages.status("pkg-a").orElseThrow().state()).isEqualTo(PackageStatus.State.DISABLED);
                    assertThat(states.reconcile()).isEmpty();
                    list.set("");
                    assertThat(states.reconcile()).containsExactly("pkg-a");
                    assertThat(packages.status("pkg-a").orElseThrow().state()).isEqualTo(PackageStatus.State.ACTIVE);
                });
        // 重启（新上下文）时清单里的包在启动阶段就被停用
        list.set("pkg-a");
        runner.withBean(
                        com.yuanyuan.common.config.SysConfig.class,
                        () -> key -> java.util.Optional.ofNullable(list.get()))
                .run(ctx -> assertThat(ctx.getBean(SpiPackages.class)
                                .status("pkg-a")
                                .orElseThrow()
                                .state())
                        .isEqualTo(PackageStatus.State.DISABLED));
        assertThat(com.yuanyuan.spi.runtime.plugin.SpiPackageStates.parse(" b,a ,, a"))
                .containsExactly("a", "b");
        assertThat(com.yuanyuan.spi.runtime.plugin.SpiPackageStates.format(java.util.Set.of("b", "a")))
                .isEqualTo("a,b");
    }
}
