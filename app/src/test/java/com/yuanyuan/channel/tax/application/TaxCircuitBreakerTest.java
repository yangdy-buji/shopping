package com.yuanyuan.channel.tax.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.yuanyuan.channel.tax.api.TaxError;
import com.yuanyuan.channel.tax.api.TaxProvider.TaxAddress;
import com.yuanyuan.channel.tax.api.TaxProvider.TaxGroup;
import com.yuanyuan.channel.tax.api.TaxProvider.TaxLine;
import com.yuanyuan.channel.tax.api.TaxProvider.TaxQuote;
import com.yuanyuan.channel.tax.api.TaxProvider.TaxRequest;
import com.yuanyuan.channel.tax.infrastructure.TaxReversalMapper;
import com.yuanyuan.channel.tax.infrastructure.TaxTransactionMapper;
import com.yuanyuan.channel.tax.infrastructure.TaxTransactionRow;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.spi.runtime.SpiInvoker;
import com.yuanyuan.spi.runtime.SpiRuntimeConfiguration;
import com.yuanyuan.spi.tax.TaxEngineProvider;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import tools.jackson.databind.json.JsonMapper;

/**
 * Stripe Tax 熔断（变更 iteration-5 #450）与空响应（#452）：真实接入包 + 真实运行时 + 真实选择逻辑。打开后计价走备用税率、不再发请求；半开恢复；
 * 提交结果未知时事件重试带同一幂等键；空响应走降级。
 *
 * <p>平台 SPI 计划 M4：由 channel-tax 搬来，用例名与断言不变，只改构造方式——熔断从旧客户端 {@code StripeTaxClient.breaker} 换成运行时按
 * {@code @SpiOperation(breaker = true)} 建的 {@code stripe-tax}（配置 {@code shop.channel.breaker.stripe-tax.*}），引擎是经运行时调用的接入包
 * （{@code target/payment-plugins} 里由正式产物 zip 解压的 {@code tax-stripe}），渠道从 MockRestServiceServer 换成按顺序应答的 JDK HttpServer
 * （设了线程池）。所以放在 app：只有 app 同时有运行时与包目录。
 */
class TaxCircuitBreakerTest {

    static final String CALCULATIONS = "/v1/tax/calculations";
    static final String COMMIT = "/v1/tax/transactions/create_from_calculation";

    static final TaxAddress DENVER = new TaxAddress("1 Main St", null, "Denver", "CO", "80202", "US");
    static final TaxAddress CA_WAREHOUSE = new TaxAddress("10 Dock Rd", null, "Ontario", "CA", "91761", "US");

    @TempDir
    Path tmp;

    final Map<String, String> config = new HashMap<>();
    final SysConfig sysConfig = key -> Optional.ofNullable(config.get(key));
    final TaxTransactionMapper txns = mock(TaxTransactionMapper.class);
    final TaxReversalMapper reversals = mock(TaxReversalMapper.class);
    final AtomicLong ids = new AtomicLong(1);
    final JsonMapper json = JsonMapper.builder().build();
    Stub server;

    @BeforeEach
    void config() {
        config.put(TaxSettings.RATES, "{\"CO\":\"2.90\",\"OR\":\"0\"}");
        // 这里只验证熔断本身：关掉计价冷却（#751，见 TaxProviderServiceTest），否则第一次失败后就不再发请求
        config.put(TaxSettings.STRIPE_COOLDOWN, "0");
        server = new Stub();
    }

    @AfterEach
    void stop() {
        server.close();
    }

    /** 与迁移前同一组熔断参数：1 分钟窗口、50%、至少 4 次、打开 {@code openWait}、半开试探 2 次；包内不重试。 */
    ApplicationContextRunner runtime(Duration openWait) {
        return new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(SpiRuntimeConfiguration.class))
                .withBean(MeterRegistry.class, SimpleMeterRegistry::new)
                .withPropertyValues(
                        "shop.spi.plugins-dir="
                                + Path.of("target/payment-plugins").toAbsolutePath(),
                        "shop.spi.work-dir=" + tmp.resolve("work"),
                        "shop.biz.identities[vsmall.2c].capabilities.tax.providers[0]=stripe-tax",
                        "shop.biz.identities[vsmall.2c].capabilities.tax.settings.stripe-tax.connection=stripe-tax-main",
                        "shop.biz.connections.stripe-tax-main.provider=stripe-tax",
                        "shop.biz.connections.stripe-tax-main.credentials.apiKey=env:TAX_TEST_KEY",
                        "shop.biz.connections.stripe-tax-main.settings.base-url=" + server.baseUrl(),
                        "shop.biz.connections.stripe-tax-main.settings.retries=0",
                        "shop.biz.connections.stripe-tax-main.settings.timeout=PT2S",
                        "shop.biz.default-connections.tax.stripe-tax=stripe-tax-main",
                        "TAX_TEST_KEY=sk_test_123",
                        "shop.channel.breaker.stripe-tax.window=PT1M",
                        "shop.channel.breaker.stripe-tax.failure-rate=50",
                        "shop.channel.breaker.stripe-tax.minimum-calls=4",
                        "shop.channel.breaker.stripe-tax.open-wait=" + openWait,
                        "shop.channel.breaker.stripe-tax.half-open-calls=2");
    }

    TaxProviderService service(TaxEngine client) {
        return new TaxProviderService(
                Optional.of(client),
                new TaxSettings(sysConfig, json),
                (k, c) -> true,
                txns,
                reversals,
                ids::getAndIncrement,
                json,
                Clock.fixed(Instant.parse("2026-11-20T18:00:00Z"), ZoneOffset.UTC));
    }

    static SpiTaxEngine client(SpiInvoker invoker) {
        return new SpiTaxEngine(invoker, "vsmall.2c");
    }

    static TaxGroup caGroup() {
        return new TaxGroup(
                "1-CA",
                CA_WAREHOUSE,
                List.of(
                        new TaxLine("A", Quantity.of(1), Money.usd("74.28"), null, "txcd_99999999"),
                        new TaxLine("B", Quantity.of(2), Money.usd("30.00"), Money.usd("2.14"), "txcd_99999999")),
                Money.usd("6.50"));
    }

    static TaxRequest request(TaxAddress shipTo, TaxGroup... groups) {
        return new TaxRequest("CONFIRM", "USD", shipTo, List.of(groups));
    }

    @Test
    void openBreakerFallsBackToBackupRatesWithoutCallingStripe() {
        runtime(Duration.ofMinutes(5)).run(ctx -> {
            TaxProviderService service = service(client(ctx.getBean(SpiInvoker.class)));
            server.expect(4, CALCULATIONS, Stub.status(500));
            for (int i = 0; i < 4; i++) {
                assertThat(service.quote(request(DENVER, caGroup())).estimated())
                        .isTrue();
            }
            // 第 5、6 次：没有安排应答，发出请求就会记成意外请求；打开后不发
            TaxQuote q = service.quote(request(DENVER, caGroup()));
            assertThat(q.estimated()).isTrue();
            assertThat(q.provider()).isEqualTo("FALLBACK");
            assertThat(q.groups().getFirst().calculationId()).isNull();
            assertThat(service.quote(request(DENVER, caGroup())).estimated()).isTrue();
            server.verify();
        });
    }

    @Test
    void recoversThroughHalfOpen() {
        runtime(Duration.ofMillis(100)).run(ctx -> {
            TaxProviderService service = service(client(ctx.getBean(SpiInvoker.class)));
            server.expect(4, CALCULATIONS, Stub.status(500));
            server.expect(2, CALCULATIONS, Stub.ok(resource("calculation-group-ca.json")));
            for (int i = 0; i < 4; i++) {
                service.quote(request(DENVER, caGroup()));
            }
            Thread.sleep(300);
            assertThat(service.quote(request(DENVER, caGroup())).estimated()).isFalse();
            assertThat(service.quote(request(DENVER, caGroup())).estimated()).isFalse();
            server.verify();
        });
    }

    /** 提交结果未知：事件重试时打开就抛 CHANNEL_TAX_UNAVAILABLE（事件保持未完成），恢复后带同一幂等键，Stripe 只有一笔。 */
    @Test
    void unknownCommitKeepsIdempotencyKeyAndOpenBreakerDefersRetry() {
        runtime(Duration.ofSeconds(1)).run(ctx -> {
            TaxProviderService service = service(client(ctx.getBean(SpiInvoker.class)));
            TaxTransactionRow pending = new TaxTransactionRow();
            pending.id = 7L;
            pending.status = "PENDING";
            pending.version = 0;
            pending.orderNo = "O1";
            when(txns.insertPending(anyLong(), anyString(), anyString(), anyString(), anyString(), any()))
                    .thenReturn(1);
            when(txns.selectOne(any())).thenReturn(pending);
            server.expect(4, COMMIT, Stub.status(500));
            server.expect(
                    1,
                    COMMIT,
                    Stub.ok("{\"id\":\"tax_1\",\"line_items\":{\"data\":[],\"has_more\":false},"
                            + "\"shipping_cost\":{\"amount\":0,\"amount_tax\":0}}"));
            for (int i = 0; i < 4; i++) {
                assertThatThrownBy(() -> service.commit("calc_1", "O1"))
                        .extracting(e -> ((BizException) e).code())
                        .isEqualTo(TaxError.CHANNEL_TAX_UNAVAILABLE.code());
            }
            assertThatThrownBy(() -> service.commit("calc_1", "O1"))
                    .extracting(e -> ((BizException) e).code())
                    .isEqualTo(TaxError.CHANNEL_TAX_UNAVAILABLE.code());
            Thread.sleep(1500);
            service.commit("calc_1", "O1");
            server.verify();
            assertThat(server.requests())
                    .hasSize(5)
                    .allSatisfy(r -> assertThat(r.idempotencyKey()).isEqualTo("commit-calc_1"));
        });
    }

    @Test
    void emptyOrNonJsonResponseFallsBackAndDoesNotEscape() {
        runtime(Duration.ofMinutes(5)).run(ctx -> {
            TaxProviderService service = service(client(ctx.getBean(SpiInvoker.class)));
            server.expect(1, CALCULATIONS, Stub.ok(""));
            server.expect(1, CALCULATIONS, new Stub.Reply(200, "text/html", "<html>"));
            server.expect(1, CALCULATIONS, Stub.ok("null"));
            for (int i = 0; i < 3; i++) {
                assertThat(service.quote(request(DENVER, caGroup())).estimated())
                        .isTrue();
            }
            server.verify();
        });
    }

    /** 响应对不上不是渠道不可用：不打开，下一次仍然发请求。 */
    @Test
    void inconsistentResponsesDoNotOpen() {
        runtime(Duration.ofMinutes(5)).run(ctx -> {
            SpiInvoker invoker = ctx.getBean(SpiInvoker.class);
            SpiTaxEngine b = client(invoker);
            String mismatch =
                    resource("calculation-group-ca.json").replace("\"reference\": \"B\"", "\"reference\": \"Pizza\"");
            server.expect(8, CALCULATIONS, Stub.ok(mismatch));
            for (int i = 0; i < 8; i++) {
                assertThatThrownBy(() -> b.calculate(request(DENVER, caGroup()), caGroup()))
                        .isInstanceOf(TaxEngineException.class);
            }
            assertThat(accepting(invoker)).isTrue();
            server.expect(
                    8,
                    CALCULATIONS,
                    new Stub.Reply(400, "application/json", "{\"error\":{\"type\":\"invalid_request_error\"}}"));
            for (int i = 0; i < 8; i++) {
                assertThatThrownBy(() -> b.calculate(request(DENVER, caGroup()), caGroup()))
                        .isInstanceOf(TaxEngineException.class);
            }
            assertThat(accepting(invoker)).isTrue();
            server.expect(4, CALCULATIONS, Stub.status(500));
            for (int i = 0; i < 4; i++) {
                assertThatThrownBy(() -> b.calculate(request(DENVER, caGroup()), caGroup()))
                        .isInstanceOf(TaxEngineException.class);
            }
            // 窗口按失败率算：20 次里 4 次失败仍不到 50%，继续失败到 50% 才打开
            assertThat(accepting(invoker)).isTrue();
            server.expect(12, CALCULATIONS, Stub.status(500));
            for (int i = 0; i < 12; i++) {
                try {
                    b.calculate(request(DENVER, caGroup()), caGroup());
                } catch (TaxEngineException e) {
                    assertThat(e.unavailable()).isTrue();
                }
            }
            assertThat(accepting(invoker)).isFalse();
            assertThatThrownBy(() -> b.calculate(request(DENVER, caGroup()), caGroup()))
                    .isInstanceOfSatisfying(
                            TaxEngineException.class,
                            e -> assertThat(e.reason()).isEqualTo("circuit_open"));
            server.verify();
        });
    }

    static boolean accepting(SpiInvoker invoker) {
        return invoker.isAccepting(TaxEngineProvider.class, "stripe-tax", null);
    }

    static String resource(String name) {
        try (InputStream in = TaxCircuitBreakerTest.class.getResourceAsStream("/stripe-tax/" + name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** 按顺序应答的渠道（JDK HttpServer，设了线程池）：每个安排好的应答只用一次，安排之外的请求记成意外请求并回 500。 */
    static final class Stub implements AutoCloseable {

        record Reply(int status, String contentType, String body) {}

        record Seen(String path, String idempotencyKey) {}

        private record Expectation(String path, Reply reply) {}

        static Reply status(int status) {
            return new Reply(status, "application/json", "{\"error\":{\"type\":\"api_error\"}}");
        }

        static Reply ok(String body) {
            return new Reply(200, "application/json", body);
        }

        private final HttpServer http;
        private final ExecutorService executor = Executors.newCachedThreadPool();
        private final Deque<Expectation> script = new ArrayDeque<>();
        private final List<Seen> seen = new CopyOnWriteArrayList<>();
        private final List<String> unexpected = new CopyOnWriteArrayList<>();

        Stub() {
            try {
                http = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            http.setExecutor(executor);
            http.createContext("/", this::handle);
            http.start();
        }

        String baseUrl() {
            return "http://127.0.0.1:" + http.getAddress().getPort();
        }

        synchronized void expect(int times, String path, Reply reply) {
            for (int i = 0; i < times; i++) {
                script.add(new Expectation(path, reply));
            }
        }

        List<Seen> requests() {
            return List.copyOf(seen);
        }

        synchronized void verify() {
            assertThat(unexpected).as("unexpected requests").isEmpty();
            assertThat(script).as("expected requests not received").isEmpty();
        }

        private void handle(HttpExchange ex) throws IOException {
            ex.getRequestBody().readAllBytes();
            String path = ex.getRequestURI().getPath();
            seen.add(new Seen(path, ex.getRequestHeaders().getFirst("Idempotency-Key")));
            Expectation next;
            synchronized (this) {
                next = script.peek() != null && script.peek().path().equals(path) ? script.poll() : null;
            }
            Reply reply;
            if (next == null) {
                unexpected.add(ex.getRequestMethod() + " " + ex.getRequestURI());
                reply = status(500);
            } else {
                reply = next.reply();
            }
            byte[] out = reply.body().getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", reply.contentType());
            ex.sendResponseHeaders(reply.status(), out.length == 0 ? -1 : out.length);
            if (out.length > 0) {
                ex.getResponseBody().write(out);
            }
            ex.close();
        }

        @Override
        public void close() {
            http.stop(0);
            executor.shutdownNow();
        }
    }
}
