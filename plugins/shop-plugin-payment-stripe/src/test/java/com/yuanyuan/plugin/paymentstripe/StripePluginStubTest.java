package com.yuanyuan.plugin.paymentstripe;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import com.yuanyuan.common.Money;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.payment.ConfirmRequest;
import com.yuanyuan.spi.payment.CreatePaymentRequest;
import com.yuanyuan.spi.payment.PaymentStatus;
import com.yuanyuan.spi.payment.RefundRequest;
import com.yuanyuan.spi.payment.WebhookRequest;
import com.yuanyuan.spi.tck.payment.TckCallContexts;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * 由平台 channel-payment 的 {@code StripeChannelStubTest} 改写（平台 SPI 计划 M5，断言不变）：Stripe SDK 对真实 HTTP 响应的行为——空响应、非 JSON、
 * 超时后重试同一幂等键、卡被拒与状态不符是业务结果。「渠道不可用」在包里是 UNKNOWN_OUTCOME（平台翻译成 CHANNEL_PAYMENT_UNAVAILABLE）。
 * 熔断改由运行时按契约方法上的声明执行，熔断用例在 app 的 {@code PaymentCutoverIntegrationTest#circuitOpenCarriesNotSent} 与运行时的
 * {@code ShopInvocationGuardTest}。
 */
class StripePluginStubTest {

    static final String PI_SUCCEEDED = "{\"id\":\"pi_1\",\"object\":\"payment_intent\",\"status\":\"succeeded\","
            + "\"amount\":100,\"currency\":\"usd\",\"client_secret\":\"pi_1_secret\"}";
    static final String REFUND =
            "{\"id\":\"re_1\",\"object\":\"refund\",\"status\":\"succeeded\",\"amount\":100," + "\"currency\":\"usd\"}";

    record Reply(int status, String body) {}

    record Hit(String path, String idempotencyKey) {}

    HttpServer server;
    final AtomicReference<Reply> reply = new AtomicReference<>(new Reply(200, PI_SUCCEEDED));
    final List<Hit> hits = new CopyOnWriteArrayList<>();
    final Set<String> charged = ConcurrentHashMap.newKeySet();

    final StripePaymentProvider stripe = new StripePaymentProvider();
    CallContext ctx;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            ex.getRequestBody().readAllBytes();
            String key = ex.getRequestHeaders().getFirst("Idempotency-Key");
            hits.add(new Hit(ex.getRequestURI().getPath(), key));
            if (key != null) {
                charged.add(key);
            }
            Reply r = reply.get();
            if (r.status() < 0) {
                try {
                    Thread.sleep(1500);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                ex.close();
                return;
            }
            byte[] b = r.body().getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(r.status(), b.length == 0 ? -1 : b.length);
            if (b.length > 0) {
                ex.getResponseBody().write(b);
            }
            ex.close();
        });
        // handler 里会睡 1.5 秒模拟超时：多线程处理，免得排在后面的请求被单个分发线程挡住而读超时
        server.setExecutor(Executors.newCachedThreadPool());
        server.start();
        ctx = TckCallContexts.of(
                Map.of("apiKey", "sk_test_stub", "webhookSecret", "whsec"),
                Map.of(
                        "base-url", "http://127.0.0.1:" + server.getAddress().getPort(),
                        "connect-timeout-ms", "500",
                        "read-timeout-ms", "300",
                        "max-network-retries", "0"));
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    static ConfirmRequest confirm() {
        return new ConfirmRequest("TXN1", "pi_1", "ctoken_1");
    }

    static CreatePaymentRequest create() {
        return new CreatePaymentRequest(
                "TXN1", "PAY1", Money.usd("1.00"), null, null, null, null, null, null, null, null);
    }

    static RefundRequest refund() {
        return new RefundRequest("ATT1", "R1", "pi_1", null, Money.usd("1.00"), "reason", null);
    }

    /** 渠道不可用（结果未知）：平台翻译成 CHANNEL_PAYMENT_UNAVAILABLE。 */
    static void assertUnavailable(org.assertj.core.api.ThrowableAssert.ThrowingCallable c) {
        assertThatThrownBy(c)
                .isInstanceOf(SpiException.class)
                .extracting(e -> ((SpiException) e).kind())
                .isEqualTo(SpiException.Kind.UNKNOWN_OUTCOME);
    }

    @Test
    void emptyResponseIsChannelTemporaryErrorNotNpe() {
        for (String body : List.of("", "null", "   ")) {
            reply.set(new Reply(200, body));
            assertUnavailable(() -> stripe.payments().orElseThrow().create(ctx, create()));
            assertUnavailable(() -> stripe.payments().orElseThrow().confirm(ctx, confirm()));
            assertUnavailable(() -> stripe.payments().orElseThrow().query(ctx, "pi_1"));
            assertUnavailable(() -> stripe.refunds().orElseThrow().refund(ctx, refund()));
            assertUnavailable(() -> stripe.refunds().orElseThrow().query(ctx, "re_1"));
        }
    }

    @Test
    void nonJsonSuccessBodyIsChannelTemporaryError() {
        reply.set(new Reply(200, "<html>gateway</html>"));
        assertUnavailable(() -> stripe.payments().orElseThrow().create(ctx, create()));
        assertUnavailable(() -> stripe.payments().orElseThrow().confirm(ctx, confirm()));
    }

    @Test
    void emptyErrorResponseIsChannelTemporaryError() {
        reply.set(new Reply(503, ""));
        assertUnavailable(() -> stripe.payments().orElseThrow().confirm(ctx, confirm()));
    }

    @Test
    void compensationQueriesAndWebhooksWork() {
        reply.set(new Reply(200, PI_SUCCEEDED));
        assertThat(stripe.payments().orElseThrow().query(ctx, "pi_1").status()).isEqualTo(PaymentStatus.SUCCEEDED);
        reply.set(new Reply(200, REFUND));
        assertThat(stripe.refunds().orElseThrow().query(ctx, "re_1").channelRefundId())
                .isEqualTo("re_1");
        // webhook 入站：走到验签（没带签名被拒）
        assertThatThrownBy(() -> stripe.webhooks().parse(ctx, new WebhookRequest(Map.of(), new byte[0])))
                .isInstanceOf(SpiException.class)
                .extracting(e -> ((SpiException) e).reasonCode().orElse(null))
                .isEqualTo("WEBHOOK_SIGNATURE_INVALID");
    }

    /** 结果未知不重复扣款：超时照常抛结果未知；恢复后重试用同一幂等键，渠道侧只有一笔。 */
    @Test
    void unknownResultNeverChargesTwice() {
        reply.set(new Reply(-1, ""));
        for (int i = 0; i < 4; i++) {
            assertUnavailable(() -> stripe.payments().orElseThrow().confirm(ctx, confirm()));
        }
        reply.set(new Reply(200, PI_SUCCEEDED));
        assertThat(stripe.payments().orElseThrow().confirm(ctx, confirm()).status())
                .isEqualTo(PaymentStatus.SUCCEEDED);
        assertThat(hits.stream().map(Hit::idempotencyKey).distinct()).hasSize(1);
        assertThat(charged).as("所有尝试同一幂等键，渠道侧只算一笔").hasSize(1);
    }

    /** 卡被拒是结果，状态不符是请求非法（运行时都不计入熔断失败率）。 */
    @Test
    void declinesAndStateErrorsAreNotOutages() {
        reply.set(new Reply(402, "{\"error\":{\"type\":\"card_error\",\"code\":\"card_declined\"}}"));
        for (int i = 0; i < 8; i++) {
            assertThat(stripe.payments().orElseThrow().confirm(ctx, confirm()).status())
                    .isEqualTo(PaymentStatus.FAILED);
        }
        reply.set(new Reply(
                400, "{\"error\":{\"type\":\"invalid_request_error\",\"code\":\"payment_intent_unexpected_state\"}}"));
        for (int i = 0; i < 8; i++) {
            assertThatThrownBy(() -> stripe.payments().orElseThrow().confirm(ctx, confirm()))
                    .isInstanceOfSatisfying(
                            SpiException.class, e -> assertThat(e.kind()).isEqualTo(SpiException.Kind.INVALID_REQUEST));
        }
    }

    /** 未配置密钥：health 为 DOWN（平台据此不展示、调用前直接报不可用，不经熔断）。 */
    @Test
    void missingKeyIsNotReady() {
        CallContext noKey = TckCallContexts.of(Map.of(), Map.of("base-url", "http://127.0.0.1:1"));
        assertThat(stripe.health(noKey).isUp()).isFalse();
        assertThatThrownBy(() -> stripe.payments().orElseThrow().create(noKey, create()))
                .isInstanceOfSatisfying(
                        SpiException.class, e -> assertThat(e.kind()).isEqualTo(SpiException.Kind.AUTH_FAILED));
    }
}
