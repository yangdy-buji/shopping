package com.yuanyuan.channel.payment.infrastructure.legacy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelConfirmCommand;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelCreatePaymentCommand;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelRefundCommand;
import com.yuanyuan.channel.payment.api.ChannelPaymentError;
import com.yuanyuan.channel.payment.api.ChannelStatus;
import com.yuanyuan.channel.payment.domain.PaymentProvider;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.resilience.ChannelCircuitBreaker;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Stripe SDK 对真实 HTTP 响应的行为（JDK HttpServer 桩，stripe-mock 做不出这些响应）：空响应、非 JSON、超时后重试不重复扣款、熔断打开与恢复。
 */
class StripeChannelStubTest {

    static final String PI_SUCCEEDED = "{\"id\":\"pi_1\",\"object\":\"payment_intent\",\"status\":\"succeeded\","
            + "\"amount\":100,\"currency\":\"usd\",\"client_secret\":\"pi_1_secret\"}";
    static final String REFUND =
            "{\"id\":\"re_1\",\"object\":\"refund\",\"status\":\"succeeded\",\"amount\":100," + "\"currency\":\"usd\"}";

    /** 桩的应答：status < 0 表示不应答（挂起到读超时）。 */
    record Reply(int status, String body) {}

    record Hit(String path, String idempotencyKey) {}

    HttpServer server;
    final AtomicReference<Reply> reply = new AtomicReference<>(new Reply(200, PI_SUCCEEDED));
    final List<Hit> hits = new CopyOnWriteArrayList<>();
    /** 模拟渠道的幂等：同一幂等键只执行一次扣款。 */
    final Set<String> charged = ConcurrentHashMap.newKeySet();

    StripePaymentProvider stripe;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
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
        server.start();
        stripe = new StripePaymentProvider(new StripeProperties(
                "sk_test_stub", "http://127.0.0.1:" + server.getAddress().getPort(), "whsec", 500, 300, 0, 300, null));
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    static ChannelConfirmCommand confirm() {
        return new ChannelConfirmCommand("stripe", "TXN1", "pi_1", "ctoken_1");
    }

    static ChannelCreatePaymentCommand create() {
        return new ChannelCreatePaymentCommand(
                "stripe", "TXN1", "PAY1", Money.usd("1.00"), null, null, null, null, null, null, null, null);
    }

    static ChannelRefundCommand refund() {
        return new ChannelRefundCommand("stripe", "ATT1", "R1", "pi_1", Money.usd("1.00"), "reason", null, null);
    }

    static void assertUnavailable(org.assertj.core.api.ThrowableAssert.ThrowingCallable c) {
        assertThatThrownBy(c)
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).code())
                .isEqualTo(ChannelPaymentError.CHANNEL_PAYMENT_UNAVAILABLE.code());
    }

    // ---------- 空响应（#452） ----------

    @Test
    void emptyResponseIsChannelTemporaryErrorNotNpe() {
        for (String body : List.of("", "null", "   ")) {
            reply.set(new Reply(200, body));
            assertUnavailable(() -> stripe.createPayment(create()));
            assertUnavailable(() -> stripe.confirm(confirm()));
            assertUnavailable(() -> stripe.queryPayment("pi_1"));
            assertUnavailable(() -> stripe.refund(refund()));
            assertUnavailable(() -> stripe.queryRefund("re_1"));
        }
    }

    @Test
    void nonJsonSuccessBodyIsChannelTemporaryError() {
        reply.set(new Reply(200, "<html>gateway</html>"));
        assertUnavailable(() -> stripe.createPayment(create()));
        assertUnavailable(() -> stripe.confirm(confirm()));
    }

    @Test
    void emptyErrorResponseIsChannelTemporaryError() {
        reply.set(new Reply(503, ""));
        assertUnavailable(() -> stripe.confirm(confirm()));
    }

    // ---------- 熔断（#450） ----------

    ChannelCircuitBreakingPaymentProvider guarded(Duration openWait) {
        ChannelCircuitBreaker breaker = PaymentChannelConfiguration.breaker(
                "stripe", new ChannelCircuitBreaker.Settings(true, Duration.ofMinutes(1), 50f, 4, openWait, 2), null);
        return new ChannelCircuitBreakingPaymentProvider(stripe, breaker);
    }

    @Test
    void opensAfterOutageAndStopsSendingNewRequests() {
        PaymentProvider p = guarded(Duration.ofMinutes(5));
        reply.set(new Reply(503, "{}"));
        for (int i = 0; i < 4; i++) {
            assertUnavailable(() -> p.createPayment(create()));
        }
        assertThat(p.accepting()).isFalse();
        int before = hits.size();
        assertUnavailable(() -> p.createPayment(create()));
        assertUnavailable(() -> p.confirm(confirm()));
        assertUnavailable(() -> p.refund(refund()));
        assertUnavailable(() -> p.inspect("ctoken_1"));
        assertThat(hits).as("打开时不发请求").hasSize(before);
    }

    /** 挡下的异常带“没发出”标记，超时的不带：提交确认靠它决定撤回还是保持处理中。 */
    @Test
    void rejectionIsMarkedNotSentButTimeoutIsNot() {
        PaymentProvider p = guarded(Duration.ofMinutes(5));
        reply.set(new Reply(503, "{}"));
        for (int i = 0; i < 3; i++) {
            assertUnavailable(() -> p.createPayment(create()));
        }
        BizException unknown =
                org.junit.jupiter.api.Assertions.assertThrows(BizException.class, () -> p.confirm(confirm()));
        assertThat(ChannelPaymentError.notSent(unknown)).isFalse();
        BizException rejected =
                org.junit.jupiter.api.Assertions.assertThrows(BizException.class, () -> p.confirm(confirm()));
        assertThat(rejected.code()).isEqualTo(ChannelPaymentError.CHANNEL_PAYMENT_UNAVAILABLE.code());
        assertThat(ChannelPaymentError.notSent(rejected)).isTrue();
    }

    @Test
    void compensationQueriesAndWebhooksPassWhileOpen() {
        PaymentProvider p = guarded(Duration.ofMinutes(5));
        reply.set(new Reply(503, "{}"));
        for (int i = 0; i < 4; i++) {
            assertUnavailable(() -> p.createPayment(create()));
        }
        assertThat(p.accepting()).isFalse();
        // 渠道恢复后第一时间能查到结果：补偿查询不被熔断挡住，也不计入失败率
        reply.set(new Reply(200, PI_SUCCEEDED));
        assertThat(p.queryPayment("pi_1").status()).isEqualTo(ChannelStatus.SUCCEEDED);
        reply.set(new Reply(200, REFUND));
        assertThat(p.queryRefund("re_1").channelRefundId()).isEqualTo("re_1");
        // webhook 入站：走到验签（没带签名被拒），不是熔断
        assertThatThrownBy(() -> p.parseWebhook(java.util.Map.of(), new byte[0]))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).code())
                .isEqualTo(ChannelPaymentError.CHANNEL_PAYMENT_WEBHOOK_SIGNATURE_INVALID.code());
        assertThat(p.accepting()).isFalse();
    }

    @Test
    void recoversThroughHalfOpen() throws Exception {
        PaymentProvider p = guarded(Duration.ofMillis(100));
        reply.set(new Reply(503, "{}"));
        for (int i = 0; i < 4; i++) {
            assertUnavailable(() -> p.createPayment(create()));
        }
        reply.set(new Reply(200, PI_SUCCEEDED));
        Thread.sleep(300);
        assertThat(p.accepting()).isTrue();
        assertThat(p.createPayment(create()).channelPaymentId()).isEqualTo("pi_1");
        assertThat(p.createPayment(create()).channelPaymentId()).isEqualTo("pi_1");
        assertThat(p.accepting()).isTrue();
        for (int i = 0; i < 6; i++) {
            assertThat(p.createPayment(create()).channelPaymentId()).isEqualTo("pi_1");
        }
    }

    /** 结果未知不重复扣款：超时计入失败、照常抛可重试错误；打开期间不再发；恢复后重试用同一幂等键，渠道侧只有一笔。 */
    @Test
    void unknownResultNeverChargesTwice() throws Exception {
        PaymentProvider p = guarded(Duration.ofSeconds(1));
        reply.set(new Reply(-1, ""));
        for (int i = 0; i < 4; i++) {
            assertUnavailable(() -> p.confirm(confirm()));
        }
        assertThat(p.accepting()).isFalse();
        int sent = hits.size();
        assertUnavailable(() -> p.confirm(confirm()));
        assertThat(hits).hasSize(sent);
        reply.set(new Reply(200, PI_SUCCEEDED));
        Thread.sleep(1500);
        assertThat(p.confirm(confirm()).status()).isEqualTo(ChannelStatus.SUCCEEDED);
        assertThat(hits.stream().map(Hit::idempotencyKey).distinct()).hasSize(1);
        assertThat(charged).as("所有尝试同一幂等键，渠道侧只算一笔").hasSize(1);
    }

    /** 卡被拒、状态不符是业务结果，不让熔断打开。 */
    @Test
    void declinesAndStateErrorsDoNotOpen() {
        PaymentProvider p = guarded(Duration.ofMinutes(5));
        reply.set(new Reply(402, "{\"error\":{\"type\":\"card_error\",\"code\":\"card_declined\"}}"));
        for (int i = 0; i < 8; i++) {
            assertThat(p.confirm(confirm()).status()).isEqualTo(ChannelStatus.FAILED);
        }
        reply.set(new Reply(
                400, "{\"error\":{\"type\":\"invalid_request_error\",\"code\":\"payment_intent_unexpected_state\"}}"));
        for (int i = 0; i < 8; i++) {
            assertThatThrownBy(() -> p.confirm(confirm())).isInstanceOf(BizException.class);
        }
        assertThat(p.accepting()).isTrue();
    }

    /** 未配置密钥不算渠道故障（否则没配 Stripe 的环境调几次就打开，且指标误导）。 */
    @Test
    void missingKeyIsNotAnOutage() {
        StripePaymentProvider noKey =
                new StripePaymentProvider(new StripeProperties("", "http://127.0.0.1:1", "", 100, 100, 0, 300, null));
        ChannelCircuitBreaker b = PaymentChannelConfiguration.breaker(
                "stripe",
                new ChannelCircuitBreaker.Settings(true, Duration.ofMinutes(1), 50f, 4, Duration.ofMinutes(5), 2),
                null);
        PaymentProvider p = new ChannelCircuitBreakingPaymentProvider(noKey, b);
        for (int i = 0; i < 8; i++) {
            assertUnavailable(() -> p.createPayment(create()));
        }
        assertThat(p.accepting()).isTrue();
        assertThat(p.ready()).isFalse();
    }
}
