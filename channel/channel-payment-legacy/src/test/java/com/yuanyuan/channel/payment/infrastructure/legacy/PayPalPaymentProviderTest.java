package com.yuanyuan.channel.payment.infrastructure.legacy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelConfirmCommand;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelPaymentResult;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelRefundCommand;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelRefundResult;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.WalletOrderCommand;
import com.yuanyuan.channel.payment.api.ChannelPaymentError;
import com.yuanyuan.channel.payment.api.ChannelStatus;
import com.yuanyuan.channel.payment.api.FailReason;
import com.yuanyuan.channel.payment.api.RefundChannelStatus;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import java.io.File;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.cert.X509Certificate;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.web.client.RestClient;

/**
 * PayPal 适配器（迭代 5 切片 5E）：用 JDK HttpServer 桩应答 PayPal 接口，验证鉴权与 token 刷新、请求形态（PayPal-Request-Id、金额字符串、
 * custom_id、原始事件拼入验签请求）、错误翻译（被拒为失败结果、超期退款为永久失败、已全额退款、401 / 429 / 404 / 5xx）。
 * paypal-mock 端到端在 app 的 PayPalFlowIntegrationTest。
 */
class PayPalPaymentProviderTest {

    HttpServer server;
    final Map<String, Function<HttpExchange, Reply>> routes = new ConcurrentHashMap<>();
    final List<Recorded> requests = new ArrayList<>();
    final AtomicInteger tokens = new AtomicInteger();
    PayPalPaymentProvider provider;

    record Reply(int status, String body) {}

    record Recorded(String method, String path, Map<String, String> headers, String body) {}

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            Map<String, String> h = new HashMap<>();
            ex.getRequestHeaders().forEach((k, v) -> h.put(k.toLowerCase(), v.getFirst()));
            synchronized (requests) {
                requests.add(
                        new Recorded(ex.getRequestMethod(), ex.getRequestURI().toString(), h, body));
            }
            String key = ex.getRequestMethod() + " " + ex.getRequestURI().getPath();
            Reply r;
            if (key.equals("POST /v1/oauth2/token")) {
                r = new Reply(200, "{\"access_token\":\"T" + tokens.incrementAndGet() + "\",\"expires_in\":32400}");
            } else {
                Function<HttpExchange, Reply> f = routes.get(key);
                r = f == null ? new Reply(404, "{\"name\":\"RESOURCE_NOT_FOUND\"}") : f.apply(ex);
            }
            byte[] out = r.body().getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(r.status(), out.length == 0 ? -1 : out.length);
            if (out.length > 0) {
                ex.getResponseBody().write(out);
            }
            ex.close();
        });
        server.start();
        provider = provider("api", null);
    }

    PayPalPaymentProvider provider(String mode, PayPalWebhookVerifier verifier) {
        PayPalProperties props = new PayPalProperties(
                "http://127.0.0.1:" + server.getAddress().getPort(),
                "cid",
                "secret",
                "WH-1",
                mode,
                PayPalProperties.DEFAULT_CERT_HOSTS,
                null,
                null,
                "Yuanyuan",
                2000,
                5000);
        return new PayPalPaymentProvider(props, RestClient.create(), verifier, null, Clock.systemUTC());
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    Recorded last(String pathPrefix) {
        synchronized (requests) {
            return requests.reversed().stream()
                    .filter(r -> r.path().startsWith(pathPrefix))
                    .findFirst()
                    .orElseThrow();
        }
    }

    // ---------- 熔断（变更 iteration-5 #450） ----------

    com.yuanyuan.channel.payment.domain.PaymentProvider guarded(java.time.Duration openWait) {
        return new ChannelCircuitBreakingPaymentProvider(
                provider,
                PaymentChannelConfiguration.breaker(
                        "paypal",
                        new com.yuanyuan.common.resilience.ChannelCircuitBreaker.Settings(
                                true, java.time.Duration.ofMinutes(1), 50f, 4, openWait, 2),
                        null));
    }

    static ChannelConfirmCommand capture() {
        return new ChannelConfirmCommand("paypal", "TXN1", "ABC", "ABC");
    }

    long captureCalls() {
        synchronized (requests) {
            return requests.stream()
                    .filter(r -> r.path().equals("/v2/checkout/orders/ABC/capture"))
                    .count();
        }
    }

    @Test
    void breakerOpensStopsNewRequestsAndKeepsCompensationAndWebhookVerification() {
        var p = guarded(java.time.Duration.ofMinutes(5));
        routes.put("POST /v2/checkout/orders/ABC/capture", ex -> new Reply(503, "{\"name\":\"INTERNAL\"}"));
        for (int i = 0; i < 4; i++) {
            assertThatThrownBy(() -> p.confirm(capture()))
                    .extracting(e -> ((BizException) e).code())
                    .isEqualTo(ChannelPaymentError.CHANNEL_PAYMENT_UNAVAILABLE.code());
        }
        assertThat(p.accepting()).isFalse();
        long before = captureCalls();
        assertThatThrownBy(() -> p.confirm(capture()))
                .extracting(e -> ((BizException) e).code())
                .isEqualTo(ChannelPaymentError.CHANNEL_PAYMENT_UNAVAILABLE.code());
        assertThat(captureCalls()).isEqualTo(before);
        // 补偿查询不被挡
        routes.put("GET /v2/checkout/orders/ABC", ex -> new Reply(200, PayPalJsonTest.COMPLETED));
        assertThat(p.queryPayment("ABC").status()).isEqualTo(ChannelStatus.SUCCEEDED);
        // webhook 入站（api 模式会调 PayPal 验签）不被挡
        routes.put(
                "POST /v1/notifications/verify-webhook-signature",
                ex -> new Reply(200, "{\"verification_status\":\"SUCCESS\"}"));
        var parsed = p.parseWebhook(
                Map.of(
                        "paypal-transmission-id", "t",
                        "paypal-transmission-time", "2026-01-01T00:00:00Z",
                        "paypal-transmission-sig", "s",
                        "paypal-cert-url", "https://api.paypal.com/c",
                        "paypal-auth-algo", "SHA256withRSA"),
                "{\"id\":\"WH1\",\"event_type\":\"OTHER\"}".getBytes(StandardCharsets.UTF_8));
        assertThat(parsed.channelEventId()).isEqualTo("WH1");
    }

    @Test
    void breakerRecoversThroughHalfOpenAndUnknownCaptureUsesOneRequestId() throws Exception {
        var p = guarded(java.time.Duration.ofMillis(100));
        routes.put("POST /v2/checkout/orders/ABC/capture", ex -> new Reply(503, "{}"));
        for (int i = 0; i < 4; i++) {
            assertThatThrownBy(() -> p.confirm(capture())).isInstanceOf(BizException.class);
        }
        routes.put("POST /v2/checkout/orders/ABC/capture", ex -> new Reply(201, PayPalJsonTest.COMPLETED));
        Thread.sleep(300);
        assertThat(p.confirm(capture()).status()).isEqualTo(ChannelStatus.SUCCEEDED);
        assertThat(p.confirm(capture()).status()).isEqualTo(ChannelStatus.SUCCEEDED);
        assertThat(p.accepting()).isTrue();
        // 结果未知后的每次重试都带同一个 PayPal-Request-Id：渠道按它去重，不会扣两次
        synchronized (requests) {
            assertThat(requests.stream()
                            .filter(r -> r.path().equals("/v2/checkout/orders/ABC/capture"))
                            .map(r -> r.headers().get("paypal-request-id"))
                            .distinct())
                    .containsExactly("TXN1");
        }
    }

    @Test
    void declinedCaptureDoesNotOpenBreakerAndEmptyCaptureBodyStaysPending() {
        var p = guarded(java.time.Duration.ofMinutes(5));
        routes.put(
                "POST /v2/checkout/orders/ABC/capture",
                ex -> new Reply(
                        422, "{\"name\":\"UNPROCESSABLE_ENTITY\",\"details\":[{\"issue\":\"INSTRUMENT_DECLINED\"}]}"));
        for (int i = 0; i < 8; i++) {
            assertThat(p.confirm(capture()).status()).isEqualTo(ChannelStatus.FAILED);
        }
        assertThat(p.accepting()).isTrue();
        // 空响应：结果未知，按处理中（不是失败），由查询推进
        routes.put("POST /v2/checkout/orders/ABC/capture", ex -> new Reply(200, ""));
        assertThat(p.confirm(capture()).status()).isEqualTo(ChannelStatus.PROCESSING);
    }

    @Test
    void createsWalletOrderWithIdempotencyKeyAmountStringAndBinding() {
        routes.put("POST /v2/checkout/orders", ex -> new Reply(201, PayPalJsonTest.CREATED));
        var v = provider.createWalletOrder(
                new WalletOrderCommand("paypal", "ppo:sid:tok", Money.usd("100"), "bind-1", "Order", null, null));
        assertThat(v.channelOrderId()).isEqualTo("5O190127TN364715T");
        assertThat(v.approveUrl()).contains("checkoutnow");
        Recorded r = last("/v2/checkout/orders");
        assertThat(r.headers())
                .containsEntry("paypal-request-id", "ppo:sid:tok")
                .containsEntry("authorization", "Bearer T1");
        assertThat(r.body())
                .contains("\"intent\":\"CAPTURE\"")
                .contains("\"value\":\"100.00\"")
                .contains("\"custom_id\":\"bind-1\"")
                .contains("\"shipping_preference\":\"NO_SHIPPING\"");
        // token 已缓存：第二次调用不再取 token
        provider.createWalletOrder(new WalletOrderCommand("paypal", "k2", Money.usd("1"), null, null, null, null));
        assertThat(tokens.get()).isEqualTo(1);
    }

    @Test
    void refreshesTokenOnceOn401() {
        AtomicInteger calls = new AtomicInteger();
        routes.put(
                "GET /v2/checkout/orders/ABC",
                ex -> calls.incrementAndGet() == 1
                        ? new Reply(401, "{\"error\":\"invalid_token\"}")
                        : new Reply(200, PayPalJsonTest.APPROVED));
        assertThat(provider.queryWalletOrder("ABC").approved()).isTrue();
        assertThat(tokens.get()).isEqualTo(2);
    }

    @Test
    void captureUsesTxnNoAndMapsDeclineAndAlreadyCaptured() {
        routes.put("POST /v2/checkout/orders/ABC/capture", ex -> new Reply(201, PayPalJsonTest.COMPLETED));
        ChannelPaymentResult ok = provider.confirm(new ChannelConfirmCommand("paypal", "TXN1", "ABC", "ABC"));
        assertThat(ok.status()).isEqualTo(ChannelStatus.SUCCEEDED);
        assertThat(last("/v2/checkout/orders/ABC/capture").headers()).containsEntry("paypal-request-id", "TXN1");

        routes.put(
                "POST /v2/checkout/orders/ABC/capture",
                ex -> new Reply(
                        422, "{\"name\":\"UNPROCESSABLE_ENTITY\",\"details\":[{\"issue\":\"INSTRUMENT_DECLINED\"}]}"));
        ChannelPaymentResult declined = provider.confirm(new ChannelConfirmCommand("paypal", "TXN2", "ABC", "ABC"));
        assertThat(declined.status()).isEqualTo(ChannelStatus.FAILED);
        assertThat(declined.failReason()).isEqualTo(FailReason.CARD_DECLINED);
        assertThat(declined.channelFailCode()).isEqualTo("INSTRUMENT_DECLINED");

        routes.put(
                "POST /v2/checkout/orders/ABC/capture",
                ex -> new Reply(422, "{\"details\":[{\"issue\":\"ORDER_ALREADY_CAPTURED\"}]}"));
        routes.put("GET /v2/checkout/orders/ABC", ex -> new Reply(200, PayPalJsonTest.COMPLETED));
        assertThat(provider.confirm(new ChannelConfirmCommand("paypal", "TXN3", "ABC", "ABC"))
                        .status())
                .isEqualTo(ChannelStatus.SUCCEEDED);

        routes.put(
                "POST /v2/checkout/orders/ABC/capture",
                ex -> new Reply(422, "{\"details\":[{\"issue\":\"ORDER_NOT_APPROVED\"}]}"));
        assertThatThrownBy(() -> provider.confirm(new ChannelConfirmCommand("paypal", "TXN4", "ABC", "ABC")))
                .isInstanceOf(BizException.class)
                .extracting("code")
                .isEqualTo(ChannelPaymentError.CHANNEL_PAYMENT_STATE.code());
    }

    @Test
    void cancelIsANoOpUnlessCaptured() {
        routes.put("GET /v2/checkout/orders/ABC", ex -> new Reply(200, PayPalJsonTest.APPROVED));
        provider.cancelPayment("ABC");
        routes.put("GET /v2/checkout/orders/ABC", ex -> new Reply(200, PayPalJsonTest.COMPLETED));
        assertThatThrownBy(() -> provider.cancelPayment("ABC"))
                .extracting("code")
                .isEqualTo(ChannelPaymentError.CHANNEL_PAYMENT_STATE.code());
    }

    @Test
    void refundsByCaptureAndMapsRejections() {
        routes.put(
                "POST /v2/payments/captures/CAP1/refund",
                ex -> new Reply(
                        201,
                        "{\"id\":\"R1\",\"status\":\"COMPLETED\",\"amount\":{\"currency_code\":\"USD\",\"value\":\"20.00\"}}"));
        ChannelRefundResult ok = provider.refund(
                new ChannelRefundCommand("paypal", "RA1", "RF1", "ORDER1", Money.usd("20"), null, Map.of(), "CAP1"));
        assertThat(ok.status()).isEqualTo(RefundChannelStatus.SUCCEEDED);
        assertThat(ok.channelRefundId()).isEqualTo("R1");
        Recorded r = last("/v2/payments/captures/CAP1/refund");
        assertThat(r.headers()).containsEntry("paypal-request-id", "RA1");
        assertThat(r.body()).contains("\"value\":\"20.00\"").contains("\"invoice_id\":\"RF1\"");

        routes.put(
                "POST /v2/payments/captures/CAP1/refund",
                ex -> new Reply(422, "{\"details\":[{\"issue\":\"REFUND_TIME_LIMIT_EXCEEDED\"}]}"));
        ChannelRefundResult late = provider.refund(
                new ChannelRefundCommand("paypal", "RA2", "RF2", "ORDER1", Money.usd("20"), null, Map.of(), "CAP1"));
        assertThat(late.status()).isEqualTo(RefundChannelStatus.FAILED);
        assertThat(late.channelFailCode()).isEqualTo("REFUND_TIME_LIMIT_EXCEEDED");

        routes.put(
                "POST /v2/payments/captures/CAP1/refund",
                ex -> new Reply(422, "{\"details\":[{\"issue\":\"CAPTURE_FULLY_REFUNDED\"}]}"));
        assertThatThrownBy(() -> provider.refund(new ChannelRefundCommand(
                        "paypal", "RA3", "RF3", "ORDER1", Money.usd("20"), null, Map.of(), "CAP1")))
                .extracting("code")
                .isEqualTo(ChannelPaymentError.CHANNEL_PAYMENT_ALREADY_REFUNDED.code());

        // 没有扣款号时按订单查 capture
        routes.put("GET /v2/checkout/orders/ORDER9", ex -> new Reply(200, PayPalJsonTest.COMPLETED));
        routes.put(
                "POST /v2/payments/captures/3C679366HH908993F/refund",
                ex -> new Reply(201, "{\"id\":\"R9\",\"status\":\"PENDING\"}"));
        assertThat(provider.refund(new ChannelRefundCommand(
                                "paypal", "RA9", "RF9", "ORDER9", Money.usd("1"), null, Map.of()))
                        .status())
                .isEqualTo(RefundChannelStatus.PENDING);
    }

    @Test
    void translatesHttpErrors() {
        assertThat(PayPalPaymentProvider.translate(401, null))
                .isEqualTo(ChannelPaymentError.CHANNEL_PAYMENT_AUTH_FAILED);
        assertThat(PayPalPaymentProvider.translate(403, "PERMISSION_DENIED"))
                .isEqualTo(ChannelPaymentError.CHANNEL_PAYMENT_AUTH_FAILED);
        assertThat(PayPalPaymentProvider.translate(429, "RATE_LIMIT_REACHED"))
                .isEqualTo(ChannelPaymentError.CHANNEL_PAYMENT_RATE_LIMITED);
        assertThat(PayPalPaymentProvider.translate(404, "INVALID_RESOURCE_ID"))
                .isEqualTo(ChannelPaymentError.CHANNEL_PAYMENT_TOKEN_INVALID);
        assertThat(PayPalPaymentProvider.translate(422, "ORDER_NOT_APPROVED"))
                .isEqualTo(ChannelPaymentError.CHANNEL_PAYMENT_STATE);
        assertThat(PayPalPaymentProvider.translate(503, null))
                .isEqualTo(ChannelPaymentError.CHANNEL_PAYMENT_UNAVAILABLE);
        routes.put("GET /v2/checkout/orders/ABC", ex -> new Reply(503, "{}"));
        assertThatThrownBy(() -> provider.queryPayment("ABC"))
                .extracting("code")
                .isEqualTo(ChannelPaymentError.CHANNEL_PAYMENT_UNAVAILABLE.code());
        assertThatThrownBy(() -> provider.queryPayment("../evil"))
                .extracting("code")
                .isEqualTo(ChannelPaymentError.CHANNEL_PAYMENT_TOKEN_INVALID.code());
    }

    @Test
    void notConfiguredIsNotReadyAndFailsClosed() {
        PayPalPaymentProvider p = new PayPalPaymentProvider(
                new PayPalProperties("http://127.0.0.1:1", "", "", "", "api", null, null, null, null, 1000, 1000),
                RestClient.create(),
                null,
                null,
                Clock.systemUTC());
        assertThat(p.ready()).isFalse();
        assertThat(p.clientConfig()).containsEntry("environment", "mock");
        assertThatThrownBy(() -> p.queryPayment("ABC"))
                .extracting("code")
                .isEqualTo(ChannelPaymentError.CHANNEL_PAYMENT_UNAVAILABLE.code());
        assertThatThrownBy(() -> p.parseWebhook(Map.of("paypal-transmission-sig", "x"), "{}".getBytes()))
                .extracting("code")
                .isEqualTo(ChannelPaymentError.CHANNEL_PAYMENT_WEBHOOK_SIGNATURE_INVALID.code());
    }

    static final String EVENT =
            "{\"id\":\"WH-9\",  \"event_type\":\"PAYMENT.CAPTURE.COMPLETED\",\"resource\":{\"id\":\"CAP1\","
                    + "\"status\":\"COMPLETED\",\"amount\":{\"currency_code\":\"USD\",\"value\":\"10.0\"},"
                    + "\"supplementary_data\":{\"related_ids\":{\"order_id\":\"ABC\"}}}}";

    Map<String, String> headers() {
        return Map.of(
                "paypal-transmission-id", "t-1",
                "paypal-transmission-time", "2026-11-20T10:00:00Z",
                "paypal-transmission-sig", "c2ln",
                "paypal-cert-url", "https://api.paypal.com/v1/notifications/certs/CERT-1",
                "paypal-auth-algo", "SHA256withRSA");
    }

    @Test
    void apiVerificationSplicesTheRawEventAndHonoursTheVerdict() {
        routes.put(
                "POST /v1/notifications/verify-webhook-signature",
                ex -> new Reply(200, "{\"verification_status\":\"SUCCESS\"}"));
        var parsed = provider.parseWebhook(headers(), EVENT.getBytes(StandardCharsets.UTF_8));
        assertThat(parsed.event().channelPaymentId()).isEqualTo("ABC");
        String sent = last("/v1/notifications/verify-webhook-signature").body();
        // 原文逐字节拼入（含原有的两个空格与 "10.0"），不经重新序列化
        assertThat(sent).contains("\"webhook_event\":" + EVENT).contains("\"webhook_id\":\"WH-1\"");

        routes.put(
                "POST /v1/notifications/verify-webhook-signature",
                ex -> new Reply(200, "{\"verification_status\":\"FAILURE\"}"));
        assertThatThrownBy(() -> provider.parseWebhook(headers(), EVENT.getBytes(StandardCharsets.UTF_8)))
                .extracting("code")
                .isEqualTo(ChannelPaymentError.CHANNEL_PAYMENT_WEBHOOK_SIGNATURE_INVALID.code());

        routes.put("POST /v1/notifications/verify-webhook-signature", ex -> new Reply(503, "{}"));
        assertThatThrownBy(() -> provider.parseWebhook(headers(), EVENT.getBytes(StandardCharsets.UTF_8)))
                .extracting("code")
                .isEqualTo(ChannelPaymentError.CHANNEL_PAYMENT_UNAVAILABLE.code());
    }

    @Test
    void listEventsFollowsNextLinksOnTheConfiguredHostOnly() {
        routes.put(
                "GET /v1/notifications/webhooks-events",
                ex -> ex.getRequestURI().getQuery().contains("page=2")
                        ? new Reply(200, "{\"events\":[" + EVENT + "],\"links\":[]}")
                        : new Reply(
                                200,
                                "{\"events\":[" + EVENT.replace("WH-9", "WH-8") + "],\"links\":[{\"rel\":\"next\","
                                        + "\"href\":\"https://evil.example.com/v1/notifications/webhooks-events?page=2\"}]}"));
        assertThat(provider.listEvents(java.time.Instant.now().minusSeconds(7200)))
                .extracting(e -> e.eventId())
                .containsExactly("WH-8", "WH-9");
    }

    @Test
    void settlementPagesThroughTransactionSearch() {
        routes.put("GET /v1/reporting/transactions", ex -> {
            boolean second = ex.getRequestURI().getQuery().contains("page=2&");
            String line = "{\"transaction_info\":{\"transaction_id\":\"%s\",\"transaction_event_code\":\"T0006\","
                    + "\"transaction_initiation_date\":\"2026-11-20T10:00:00+0000\",\"transaction_amount\":{\"currency_code\":\"USD\","
                    + "\"value\":\"10.00\"},\"fee_amount\":{\"currency_code\":\"USD\",\"value\":\"-0.84\"},\"transaction_status\":\"S\"}}";
            return new Reply(
                    200,
                    "{\"transaction_details\":[" + line.formatted(second ? "B" : "A") + "],\"page\":" + (second ? 2 : 1)
                            + ",\"total_pages\":2}");
        });
        var batch = provider.fetchSettlement(java.time.LocalDate.of(2026, 11, 20));
        assertThat(batch.lines()).extracting(l -> l.channelRef()).containsExactly("A", "B");
        assertThat(last("/v1/reporting/transactions").path())
                .contains("start_date=2026-11-20T00%3A00%3A00%2B0000")
                .contains("end_date=2026-11-21T00%3A00%3A00%2B0000");
    }

    @Test
    void webhookBodyMustBeExactlyOneJsonObjectBeforeItIsSplicedIntoTheVerifyRequest() {
        routes.put(
                "POST /v1/notifications/verify-webhook-signature",
                ex -> new Reply(200, "{\"verification_status\":\"SUCCESS\"}"));
        for (String bad : List.of(EVENT + ",\"webhook_id\":\"WH-EVIL\"", "[" + EVENT + "]", "\"x\"")) {
            assertThatThrownBy(() -> provider.parseWebhook(headers(), bad.getBytes(StandardCharsets.UTF_8)))
                    .extracting("code")
                    .isEqualTo(ChannelPaymentError.CHANNEL_PAYMENT_WEBHOOK_SIGNATURE_INVALID.code());
        }
        synchronized (requests) {
            assertThat(requests).noneMatch(r -> r.path().startsWith("/v1/notifications/verify-webhook-signature"));
        }
    }

    static final String DISPUTE = """
            {"dispute_id":"PP-D-1","disputed_transactions":[{"seller_transaction_id":"CAP1"}],"reason":"UNAUTHORISED",
             "status":"UNDER_REVIEW","dispute_amount":{"currency_code":"USD","value":"40.00"},"dispute_life_cycle_stage":"CHARGEBACK",
             "seller_response_due_date":"2026-12-01T00:00:00Z"}
            """;

    @Test
    void disputeQueryAcceptAndEvidence() {
        routes.put("GET /v1/customer/disputes/PP-D-1", ex -> new Reply(200, DISPUTE));
        routes.put("POST /v1/customer/disputes/PP-D-1/accept-claim", ex -> new Reply(200, "{\"links\":[]}"));
        routes.put("POST /v1/customer/disputes/PP-D-1/provide-evidence", ex -> new Reply(200, "{\"links\":[]}"));

        var q = provider.queryDispute("PP-D-1");
        assertThat(q.status()).isEqualTo("under_review");
        assertThat(q.channelChargeId()).isEqualTo("CAP1");
        assertThat(q.amount()).isEqualTo(Money.usd("40.00"));
        assertThat(q.evidenceDueBy()).isNotNull();

        provider.acceptDispute("PP-D-1");
        assertThat(last("/v1/customer/disputes/PP-D-1/accept-claim").headers())
                .containsEntry("paypal-request-id", "accept:PP-D-1");

        provider.submitDisputeEvidence(new com.yuanyuan.channel.payment.api.ChannelPaymentApi.DisputeEvidenceCommand(
                "paypal",
                "PP-D-1",
                "EV1",
                new java.util.LinkedHashMap<>(Map.of(
                        "shipping_carrier", "USPS",
                        "shipping_tracking_number", "9400111",
                        "product_description", "Kettle")),
                true));
        Recorded ev = last("/v1/customer/disputes/PP-D-1/provide-evidence");
        assertThat(ev.headers()).containsEntry("paypal-request-id", "EV1");
        assertThat(ev.headers().get("content-type"))
                .startsWith("multipart/form-data")
                .contains("boundary=----yy");
        assertThat(ev.body())
                .contains("name=\"input\"")
                .contains("\"evidence_type\":\"PROOF_OF_FULFILLMENT\"")
                .contains("\"tracking_number\":\"9400111\"")
                .contains("\"carrier_name_other\":\"USPS\"")
                .contains("\"evidence_type\":\"OTHER\"")
                .contains("product_description: Kettle")
                .doesNotContain("shipping_tracking_number:");

        routes.put(
                "POST /v1/customer/disputes/PP-D-1/provide-evidence",
                ex -> new Reply(422, "{\"details\":[{\"issue\":\"DISPUTE_ALREADY_RESOLVED\"}]}"));
        assertThatThrownBy(() -> provider.submitDisputeEvidence(
                        new com.yuanyuan.channel.payment.api.ChannelPaymentApi.DisputeEvidenceCommand(
                                "paypal", "PP-D-1", "EV2", Map.of("uncategorized_text", "x"), true)))
                .extracting("code")
                .isEqualTo(ChannelPaymentError.CHANNEL_PAYMENT_STATE.code());
        assertThat(provider.ready()).isTrue();
        assertThat(provider.clientConfig()).containsEntry("clientId", "cid");
        assertThatThrownBy(() -> provider.ensureCustomer("BUYER:1"))
                .extracting("code")
                .isEqualTo(ChannelPaymentError.CHANNEL_PAYMENT_PROVIDER_UNKNOWN.code());
        assertThatThrownBy(() -> provider.createPayment(null))
                .extracting("code")
                .isEqualTo(ChannelPaymentError.CHANNEL_PAYMENT_STATE.code());
    }

    @Test
    void inspectNeedsAnApprovedOrderAndRefundQueryMapsStatus() {
        routes.put("GET /v2/checkout/orders/ABC", ex -> new Reply(200, PayPalJsonTest.CREATED));
        assertThatThrownBy(() -> provider.inspect("ABC"))
                .extracting("code")
                .isEqualTo(ChannelPaymentError.CHANNEL_PAYMENT_TOKEN_INVALID.code());
        routes.put("GET /v2/checkout/orders/ABC", ex -> new Reply(200, PayPalJsonTest.APPROVED));
        assertThat(provider.inspect("ABC").fingerprint()).isEqualTo("paypal:QYR5Z8XDVJNXQ");
        routes.put(
                "GET /v2/payments/refunds/R1",
                ex -> new Reply(
                        200, "{\"id\":\"R1\",\"status\":\"FAILED\",\"status_details\":{\"reason\":\"ECHECK\"}}"));
        ChannelRefundResult r = provider.queryRefund("R1");
        assertThat(r.status()).isEqualTo(RefundChannelStatus.FAILED);
        assertThat(r.channelFailCode()).isEqualTo("ECHECK");
    }

    // ---------- cert 模式 ----------

    @Test
    void certModeVerifiesSignatureChainHostAndSubject(@TempDir Path dir) throws Exception {
        TestCert good = TestCert.generate(dir, "good", "CN=messageverificationcerts.paypal.com");
        TestCert other = TestCert.generate(dir, "other", "CN=attacker.example.com");
        Map<URI, byte[]> certs = Map.of(
                URI.create("https://api.paypal.com/certs/good"), good.pem(),
                URI.create("https://api.paypal.com/certs/other"), other.pem());
        PayPalWebhookVerifier verifier = new PayPalWebhookVerifier(
                PayPalProperties.DEFAULT_CERT_HOSTS,
                new String(good.pem(), StandardCharsets.US_ASCII) + new String(other.pem(), StandardCharsets.US_ASCII),
                certs::get,
                "paypal.com");
        byte[] body = EVENT.getBytes(StandardCharsets.UTF_8);
        Map<String, String> h = new HashMap<>(headers());
        h.put("paypal-cert-url", "https://api.paypal.com/certs/good");
        h.put(
                "paypal-transmission-sig",
                good.sign(PayPalWebhookVerifier.signatureBase("t-1", "2026-11-20T10:00:00Z", "WH-1", body)));
        assertThat(verifier.verify(h, body, "WH-1")).isTrue();
        assertThat(provider("cert", verifier).parseWebhook(h, body).event()).isNotNull();

        // 篡改请求体、换 webhook id、证书主机不在白名单、http、主题不属于 paypal.com：一律拒绝
        assertThat(verifier.verify(h, (EVENT + " ").getBytes(StandardCharsets.UTF_8), "WH-1"))
                .isFalse();
        assertThat(verifier.verify(h, body, "WH-2")).isFalse();
        Map<String, String> evilHost = new HashMap<>(h);
        evilHost.put("paypal-cert-url", "https://evil.example.com/certs/good");
        assertThat(verifier.verify(evilHost, body, "WH-1")).isFalse();
        Map<String, String> plain = new HashMap<>(h);
        plain.put("paypal-cert-url", "http://api.paypal.com/certs/good");
        assertThat(verifier.verify(plain, body, "WH-1")).isFalse();
        Map<String, String> wrongSubject = new HashMap<>(h);
        wrongSubject.put("paypal-cert-url", "https://api.paypal.com/certs/other");
        wrongSubject.put(
                "paypal-transmission-sig",
                other.sign(PayPalWebhookVerifier.signatureBase("t-1", "2026-11-20T10:00:00Z", "WH-1", body)));
        assertThat(verifier.verify(wrongSubject, body, "WH-1")).isFalse();

        // 不受信任的自签证书（未配置为信任锚）
        PayPalWebhookVerifier strict =
                new PayPalWebhookVerifier(PayPalProperties.DEFAULT_CERT_HOSTS, null, certs::get, "paypal.com");
        assertThat(strict.verify(h, body, "WH-1")).isFalse();
    }

    /** 测试证书：运行时用 JDK keytool 生成自签证书（不进仓库）。 */
    record TestCert(X509Certificate cert, PrivateKey signer) {

        static TestCert generate(Path dir, String alias, String dname) throws Exception {
            File ks = dir.resolve(alias + ".p12").toFile();
            String keytool =
                    Path.of(System.getProperty("java.home"), "bin", "keytool").toString();
            Process p = new ProcessBuilder(
                            keytool,
                            "-genkeypair",
                            "-alias",
                            alias,
                            "-keyalg",
                            "RSA",
                            "-keysize",
                            "2048",
                            "-sigalg",
                            "SHA256withRSA",
                            "-dname",
                            dname,
                            "-validity",
                            "2",
                            "-storetype",
                            "PKCS12",
                            "-keystore",
                            ks.getAbsolutePath(),
                            "-storepass",
                            "changeit",
                            "-keypass",
                            "changeit")
                    .redirectErrorStream(true)
                    .start();
            String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            if (p.waitFor() != 0) {
                throw new IllegalStateException("keytool failed: " + out);
            }
            KeyStore store = KeyStore.getInstance("PKCS12");
            try (var in = Files.newInputStream(ks.toPath())) {
                store.load(in, "changeit".toCharArray());
            }
            X509Certificate cert = (X509Certificate) store.getCertificate(alias);
            return new TestCert(cert, (PrivateKey) store.getKey(alias, "changeit".toCharArray()));
        }

        byte[] pem() throws Exception {
            return ("-----BEGIN CERTIFICATE-----\n"
                            + Base64.getMimeEncoder(64, "\n".getBytes()).encodeToString(cert.getEncoded())
                            + "\n-----END CERTIFICATE-----\n")
                    .getBytes(StandardCharsets.US_ASCII);
        }

        String sign(String base) throws Exception {
            Signature s = Signature.getInstance("SHA256withRSA");
            s.initSign(signer);
            s.update(base.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(s.sign());
        }
    }
}
