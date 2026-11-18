package com.yuanyuan.spi.runtime.guard;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.bmf.core.BmfOptions;
import com.yuanyuan.bmf.core.InvocationException;
import com.yuanyuan.bmf.core.InvocationTarget;
import com.yuanyuan.common.resilience.ChannelCircuitBreaker;
import com.yuanyuan.spi.BizContext;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.runtime.SpiBizInstance;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.net.URL;
import java.net.URLClassLoader;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

class ShopInvocationGuardTest {

    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final ClassLoader pluginLoader =
            new URLClassLoader("test-plugin", new URL[0], getClass().getClassLoader());
    private final ShopInvocationGuard guard = new ShopInvocationGuard(
            BmfOptions.of(Map.of(
                    "invocationTimeoutMillis", "1000",
                    "maxConcurrentPerPlugin", "2",
                    "wrapInvocationErrors", "true")),
            name -> new ChannelCircuitBreaker(
                    name,
                    new ChannelCircuitBreaker.Settings(true, Duration.ofSeconds(30), 50f, 2, Duration.ofSeconds(30), 1),
                    ShopInvocationGuard::outage,
                    ShopInvocationGuard.breakerOpen(),
                    meters));

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    private InvocationTarget target(String code, String breaker) {
        SpiBizInstance biz = breaker == null
                ? SpiBizInstance.of(BizContext.of("vsmall.2c"))
                : SpiBizInstance.forOperation(BizContext.of("dropship.self.vsmall.2c"), breaker);
        return new InvocationTarget("test-alpha@main", "AlphaProvider", code, biz, pluginLoader);
    }

    @Test
    void slowCallsTimeOutAndTheCallerGetsControlBackQuickly() {
        guard.timeout("com.x.EchoProvider#sleep", 100);
        long start = System.nanoTime();
        assertThatThrownBy(() -> guard.invoke(target("com.x.EchoProvider#sleep", null), () -> {
                    try {
                        Thread.sleep(2_000);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    return "late";
                }))
                .isInstanceOf(InvocationException.class)
                .satisfies(
                        e -> assertThat(((InvocationException) e).kind()).isEqualTo(InvocationException.Kind.TIMEOUT));
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofMillis(300));
        assertThat(guard.timeoutOf("com.x.EchoProvider#sleep")).isEqualTo(100);
        assertThat(guard.timeoutOf("com.x.EchoProvider#other")).isEqualTo(1000);
        assertThatThrownBy(() -> guard.timeout("com.x.EchoProvider#sleep", 0))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void switchesTheContextClassLoaderAndCarriesMdcIntoTheCall() {
        MDC.put("trace_id", "t-1");
        String seen = guard.invoke(target("com.x.EchoProvider#probe", null), () -> {
            boolean own = Thread.currentThread().getContextClassLoader() == pluginLoader;
            return own + "|" + MDC.get("trace_id") + "|" + MDC.get("bizCode") + "|" + MDC.get("spiPlugin");
        });
        assertThat(seen).isEqualTo("true|t-1|vsmall.2c|test-alpha@main");
        // 调用线程上的 MDC 与类加载器原样保留
        assertThat(MDC.get("bizCode")).isNull();
        assertThat(MDC.get("trace_id")).isEqualTo("t-1");
        assertThat(Thread.currentThread().getContextClassLoader()).isNotSameAs(pluginLoader);
    }

    @Test
    void anyErrorBecomesAFrameworkException() {
        assertThatThrownBy(() -> guard.invoke(target("com.x.EchoProvider#echo", null), () -> {
                    throw new NoClassDefFoundError("com/partner/Sdk");
                }))
                .isInstanceOf(InvocationException.class)
                .satisfies(e -> {
                    assertThat(((InvocationException) e).kind()).isEqualTo(InvocationException.Kind.FAILED);
                    assertThat(e.getCause()).isInstanceOf(NoClassDefFoundError.class);
                });
    }

    @Test
    void breakerOpensOnOutagesAndRejectsWithoutCallingTheImplementation() {
        AtomicInteger calls = new AtomicInteger();
        for (int i = 0; i < 2; i++) {
            assertThatThrownBy(() -> guard.invoke(target("com.x.EchoProvider#echo", "alpha"), () -> {
                        calls.incrementAndGet();
                        throw SpiException.retryable("503");
                    }))
                    .isInstanceOf(InvocationException.class);
        }
        assertThat(guard.accepting("alpha")).isFalse();
        assertThatThrownBy(() -> guard.invoke(target("com.x.EchoProvider#echo", "alpha"), () -> {
                    calls.incrementAndGet();
                    return "x";
                }))
                .isInstanceOf(InvocationException.class)
                .satisfies(
                        e -> assertThat(((InvocationException) e).kind()).isEqualTo(InvocationException.Kind.REJECTED))
                .hasMessageContaining("circuit breaker alpha is open");
        assertThat(calls).hasValue(2);
        assertThat(meters.get("shop.channel.breaker.state")
                        .tag("channel", "alpha")
                        .gauge()
                        .value())
                .isEqualTo(2.0);
        assertThat(meters.get("shop.channel.breaker.rejected")
                        .tag("channel", "alpha")
                        .counter()
                        .count())
                .isEqualTo(1.0);
        // 不经熔断的操作不受影响；没用过的熔断视为放行
        assertThat(guard.invoke(target("com.x.EchoProvider#query", null), () -> "ok"))
                .isEqualTo("ok");
        assertThat(guard.accepting("alpha@other")).isTrue();
        assertThat(guard.breaker("alpha")).isPresent();
    }

    @Test
    void businessRejectionsAndBulkheadRejectionsDoNotOpenTheBreaker() throws Exception {
        for (int i = 0; i < 4; i++) {
            assertThatThrownBy(() -> guard.invoke(target("com.x.EchoProvider#echo", "beta"), () -> {
                        throw SpiException.businessRejected("OUT_OF_STOCK", "sold out");
                    }))
                    .isInstanceOf(InvocationException.class);
        }
        assertThat(guard.accepting("beta")).isTrue();

        // 并发上限 2：第 3 个立即被拒（未发出），不计入失败率
        CountDownLatch hold = new CountDownLatch(1);
        CountDownLatch entered = new CountDownLatch(2);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<?> a = pool.submit(
                    () -> guard.invoke(target("com.x.EchoProvider#echo", "beta"), () -> block(entered, hold)));
            Future<?> b = pool.submit(
                    () -> guard.invoke(target("com.x.EchoProvider#echo", "beta"), () -> block(entered, hold)));
            entered.await();
            for (int i = 0; i < 3; i++) {
                assertThatThrownBy(() -> guard.invoke(target("com.x.EchoProvider#echo", "beta"), () -> "x"))
                        .isInstanceOf(InvocationException.class)
                        .satisfies(e -> assertThat(((InvocationException) e).kind())
                                .isEqualTo(InvocationException.Kind.REJECTED));
            }
            hold.countDown();
            a.get();
            b.get();
        }
        assertThat(guard.accepting("beta")).isTrue();
    }

    @Test
    void classifiesOutages() {
        InvocationTarget t = target("c", null);
        assertThat(ShopInvocationGuard.outage(new InvocationException(InvocationException.Kind.TIMEOUT, t, "x", null)))
                .isTrue();
        assertThat(ShopInvocationGuard.outage(new InvocationException(InvocationException.Kind.REJECTED, t, "x", null)))
                .isFalse();
        assertThat(ShopInvocationGuard.outage(
                        new InvocationException(InvocationException.Kind.FAILED, t, "x", new IllegalStateException())))
                .isTrue();
        assertThat(ShopInvocationGuard.outage(SpiException.authFailed("401"))).isTrue();
        assertThat(ShopInvocationGuard.outage(SpiException.invalidRequest("400")))
                .isFalse();
        assertThat(ShopInvocationGuard.outage(new IllegalStateException())).isTrue();
    }

    private static String block(CountDownLatch entered, CountDownLatch hold) {
        entered.countDown();
        try {
            hold.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return "done";
    }

    @Test
    void registerCreatesTheBreakerAndItsMetricsUpFront() {
        assertThat(guard.breaker("stripe")).isEmpty();
        assertThat(meters.find("shop.channel.breaker.state")
                        .tag("channel", "stripe")
                        .gauge())
                .isNull();
        guard.register("stripe");
        guard.register("stripe");
        assertThat(guard.breaker("stripe")).isPresent();
        assertThat(guard.accepting("stripe")).isTrue();
        assertThat(meters.get("shop.channel.breaker.state")
                        .tag("channel", "stripe")
                        .gauge()
                        .value())
                .isZero();
    }
}
