package com.yuanyuan.plugin.paymentpaypal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.yuanyuan.common.Money;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.HealthStatus;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.payment.ConfirmRequest;
import com.yuanyuan.spi.payment.DisputeEvidence;
import com.yuanyuan.spi.payment.DisputesPort;
import com.yuanyuan.spi.payment.FailReason;
import com.yuanyuan.spi.payment.PaymentOutcome;
import com.yuanyuan.spi.payment.PaymentStatus;
import com.yuanyuan.spi.payment.PaymentsPort;
import com.yuanyuan.spi.payment.ReconciliationPort;
import com.yuanyuan.spi.payment.RefundOutcome;
import com.yuanyuan.spi.payment.RefundRequest;
import com.yuanyuan.spi.payment.RefundStatus;
import com.yuanyuan.spi.payment.RefundsPort;
import com.yuanyuan.spi.payment.WalletOrderRequest;
import com.yuanyuan.spi.payment.WalletPort;
import com.yuanyuan.spi.payment.WebhookPort;
import com.yuanyuan.spi.payment.WebhookRequest;
import com.yuanyuan.spi.tck.payment.TckCallContexts;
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
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * PayPal 接入包（M5，移植自平台 channel-payment 的 PayPalPaymentProviderTest，断言不变）：用 JDK HttpServer 桩应答 PayPal 接口，验证鉴权与
 * token 刷新、请求形态（PayPal-Request-Id、金额字符串、custom_id、原始事件拼入验签请求）、错误翻译（被拒为失败结果、超期退款为永久失败、已全额退款、
 * 401 / 429 / 404 / 5xx）。paypal-mock 端到端在 app 的 PayPalFlowIntegrationTest。
 *
 * <p>与旧测试的差异：
 *
 * <ul>
 *   <li>错误由 {@code BizException(ChannelPaymentError)} 改为 {@link SpiException} 的 kind + reasonCode：AUTH_FAILED → AUTH_FAILED；
 *       RATE_LIMITED → RATE_LIMITED；TOKEN_INVALID / STATE / WEBHOOK_SIGNATURE_INVALID → INVALID_REQUEST + 同名 reasonCode；
 *       ALREADY_REFUNDED → BUSINESS_REJECTED + ALREADY_REFUNDED；UNAVAILABLE（5xx / IO）→ UNKNOWN_OUTCOME；PROVIDER_UNKNOWN → UNSUPPORTED。
 *   <li>未配置：health 为 DOWN，调用抛 AUTH_FAILED（平台在调用前按 health 判掉并报 UNAVAILABLE）；webhook id 为空仍 fail closed。
 *   <li>熔断用例（breaker*，原用 ChannelCircuitBreakingPaymentProvider / PaymentChannelConfiguration）不移植：熔断移到运行时，由 app 的
 *       {@code PaymentChannelIntegrationTest#circuitOpenCarriesNotSent} 与运行时 {@code ShopInvocationGuardTest} 覆盖；其中与熔断无关的断言
 *       （声明被拒不抛异常、空 capture 体保持处理中、结果未知后重试用同一 PayPal-Request-Id、未知事件类型的 webhook 照样解析出事件号）保留为
 *       不带熔断的用例。
 *   <li>cert 模式：verifier 现在由包按设置（webhook-verification=cert、cert-hosts、cert-trust-pem）构造，证书经真实 HTTPS 下载，测试没有注入点；
 *       因此直接测同包的 {@link PayPalWebhookVerifier}（断言原样保留），旧测试里经 provider 走 cert 模式解析 webhook 的那一句不再保留。
 * </ul>
 */
class PayPalPluginTest {

    HttpServer server;
    final Map<String, Function<HttpExchange, Reply>> routes = new ConcurrentHashMap<>();
    final List<Recorded> requests = new ArrayList<>();
    final AtomicInteger tokens = new AtomicInteger();
    PayPalPaymentProvider provider;
    CallContext ctx;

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
        provider = new PayPalPaymentProvider();
        ctx = ctx("api");
    }

    /** 同一测试内复用同一个 ctx：令牌缓存在 ctx 上。 */
    CallContext ctx(String mode) {
        Map<String, String> settings = new HashMap<>();
        settings.put("base-url", "http://127.0.0.1:" + server.getAddress().getPort());
        settings.put("client-id", "cid");
        settings.put("webhook-verification", mode);
        settings.put("brand-name", "Yuanyuan");
        settings.put("connect-timeout-ms", "2000");
        settings.put("read-timeout-ms", "5000");
        return TckCallContexts.of(Map.of("clientSecret", "secret", "webhookId", "WH-1"), settings);
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    PaymentsPort payments() {
        return provider.payments().orElseThrow();
    }

    RefundsPort refunds() {
        return provider.refunds().orElseThrow();
    }

    DisputesPort disputes() {
        return provider.disputes().orElseThrow();
    }

    ReconciliationPort reconciliation() {
        return provider.reconciliation().orElseThrow();
    }

    WalletPort wallet() {
        return provider.wallet().orElseThrow();
    }

    WebhookPort webhooks() {
        return provider.webhooks();
    }

    Recorded last(String pathPrefix) {
        synchronized (requests) {
            return requests.reversed().stream()
                    .filter(r -> r.path().startsWith(pathPrefix))
                    .findFirst()
                    .orElseThrow();
        }
    }

    /** provide-evidence 的 multipart 里 input 部分的 evidences[].evidence_type。 */
    static List<String> evidenceTypes(String multipart) {
        String json = multipart.substring(multipart.indexOf('{'), multipart.lastIndexOf('}') + 1);
        List<String> types = new ArrayList<>();
        PayPalJson.JSON
                .readTree(json)
                .path("evidences")
                .forEach(e -> types.add(e.path("evidence_type").asString()));
        return types;
    }

    static void assertSpi(SpiException e, SpiException.Kind kind, String reason) {
        assertThat(e.kind()).isEqualTo(kind);
        if (reason != null) {
            assertThat(e.reasonCode()).contains(reason);
        }
    }

    static void assertThrowsSpi(ThrowingCallable call, SpiException.Kind kind, String reason) {
        assertThatThrownBy(call).isInstanceOfSatisfying(SpiException.class, e -> assertSpi(e, kind, reason));
    }

    // ---------- 原熔断用例中与熔断无关的断言 ----------

    static ConfirmRequest capture() {
        return new ConfirmRequest("TXN1", "ABC", "ABC");
    }

    @Test
    void unknownCaptureRetriesUseOneRequestId() {
        routes.put("POST /v2/checkout/orders/ABC/capture", ex -> new Reply(503, "{}"));
        for (int i = 0; i < 4; i++) {
            assertThrowsSpi(() -> payments().confirm(ctx, capture()), SpiException.Kind.UNKNOWN_OUTCOME, null);
        }
        routes.put("POST /v2/checkout/orders/ABC/capture", ex -> new Reply(201, PayPalJsonTest.COMPLETED));
        assertThat(payments().confirm(ctx, capture()).status()).isEqualTo(PaymentStatus.SUCCEEDED);
        assertThat(payments().confirm(ctx, capture()).status()).isEqualTo(PaymentStatus.SUCCEEDED);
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
    void declinedCaptureDoesNotThrowAndEmptyCaptureBodyStaysPending() {
        routes.put(
                "POST /v2/checkout/orders/ABC/capture",
                ex -> new Reply(
                        422, "{\"name\":\"UNPROCESSABLE_ENTITY\",\"details\":[{\"issue\":\"INSTRUMENT_DECLINED\"}]}"));
        for (int i = 0; i < 8; i++) {
            assertThat(payments().confirm(ctx, capture()).status()).isEqualTo(PaymentStatus.FAILED);
        }
        // 空响应：结果未知，按处理中（不是失败），由查询推进
        routes.put("POST /v2/checkout/orders/ABC/capture", ex -> new Reply(200, ""));
        assertThat(payments().confirm(ctx, capture()).status()).isEqualTo(PaymentStatus.PROCESSING);
    }

    @Test
    void apiVerifiedWebhookWithUnhandledTypeStillCarriesEventId() {
        routes.put(
                "POST /v1/notifications/verify-webhook-signature",
                ex -> new Reply(200, "{\"verification_status\":\"SUCCESS\"}"));
        var parsed = webhooks()
                .parse(
                        ctx,
                        new WebhookRequest(
                                Map.of(
                                        "paypal-transmission-id", "t",
                                        "paypal-transmission-time", "2026-01-01T00:00:00Z",
                                        "paypal-transmission-sig", "s",
                                        "paypal-cert-url", "https://api.paypal.com/c",
                                        "paypal-auth-algo", "SHA256withRSA"),
                                "{\"id\":\"WH1\",\"event_type\":\"OTHER\"}".getBytes(StandardCharsets.UTF_8)));
        assertThat(parsed.channelEventId()).isEqualTo("WH1");
    }

    // ---------- 钱包、收款、退款 ----------

    @Test
    void createsWalletOrderWithIdempotencyKeyAmountStringAndBinding() {
        routes.put("POST /v2/checkout/orders", ex -> new Reply(201, PayPalJsonTest.CREATED));
        var v = wallet().createWalletOrder(
                        ctx, new WalletOrderRequest("ppo:sid:tok", Money.usd("100"), "bind-1", "Order", null, null));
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
        wallet().createWalletOrder(ctx, new WalletOrderRequest("k2", Money.usd("1"), null, null, null, null));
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
        assertThat(wallet().queryWalletOrder(ctx, "ABC").approved()).isTrue();
        assertThat(tokens.get()).isEqualTo(2);
    }

    @Test
    void captureUsesTxnNoAndMapsDeclineAndAlreadyCaptured() {
        routes.put("POST /v2/checkout/orders/ABC/capture", ex -> new Reply(201, PayPalJsonTest.COMPLETED));
        PaymentOutcome ok = payments().confirm(ctx, new ConfirmRequest("TXN1", "ABC", "ABC"));
        assertThat(ok.status()).isEqualTo(PaymentStatus.SUCCEEDED);
        assertThat(last("/v2/checkout/orders/ABC/capture").headers()).containsEntry("paypal-request-id", "TXN1");

        routes.put(
                "POST /v2/checkout/orders/ABC/capture",
                ex -> new Reply(
                        422, "{\"name\":\"UNPROCESSABLE_ENTITY\",\"details\":[{\"issue\":\"INSTRUMENT_DECLINED\"}]}"));
        PaymentOutcome declined = payments().confirm(ctx, new ConfirmRequest("TXN2", "ABC", "ABC"));
        assertThat(declined.status()).isEqualTo(PaymentStatus.FAILED);
        assertThat(declined.failReason()).isEqualTo(FailReason.CARD_DECLINED);
        assertThat(declined.channelFailCode()).isEqualTo("INSTRUMENT_DECLINED");

        routes.put(
                "POST /v2/checkout/orders/ABC/capture",
                ex -> new Reply(422, "{\"details\":[{\"issue\":\"ORDER_ALREADY_CAPTURED\"}]}"));
        routes.put("GET /v2/checkout/orders/ABC", ex -> new Reply(200, PayPalJsonTest.COMPLETED));
        assertThat(payments()
                        .confirm(ctx, new ConfirmRequest("TXN3", "ABC", "ABC"))
                        .status())
                .isEqualTo(PaymentStatus.SUCCEEDED);

        routes.put(
                "POST /v2/checkout/orders/ABC/capture",
                ex -> new Reply(422, "{\"details\":[{\"issue\":\"ORDER_NOT_APPROVED\"}]}"));
        assertThrowsSpi(
                () -> payments().confirm(ctx, new ConfirmRequest("TXN4", "ABC", "ABC")),
                SpiException.Kind.INVALID_REQUEST,
                "STATE");
    }

    @Test
    void cancelIsANoOpUnlessCaptured() {
        routes.put("GET /v2/checkout/orders/ABC", ex -> new Reply(200, PayPalJsonTest.APPROVED));
        payments().cancel(ctx, "ABC");
        routes.put("GET /v2/checkout/orders/ABC", ex -> new Reply(200, PayPalJsonTest.COMPLETED));
        assertThrowsSpi(() -> payments().cancel(ctx, "ABC"), SpiException.Kind.INVALID_REQUEST, "STATE");
    }

    @Test
    void refundsByCaptureAndMapsRejections() {
        routes.put(
                "POST /v2/payments/captures/CAP1/refund",
                ex -> new Reply(
                        201,
                        "{\"id\":\"R1\",\"status\":\"COMPLETED\",\"amount\":{\"currency_code\":\"USD\",\"value\":\"20.00\"}}"));
        RefundOutcome ok = refunds()
                .refund(ctx, new RefundRequest("RA1", "RF1", "ORDER1", "CAP1", Money.usd("20"), null, Map.of()));
        assertThat(ok.status()).isEqualTo(RefundStatus.SUCCEEDED);
        assertThat(ok.channelRefundId()).isEqualTo("R1");
        Recorded r = last("/v2/payments/captures/CAP1/refund");
        assertThat(r.headers()).containsEntry("paypal-request-id", "RA1");
        assertThat(r.body()).contains("\"value\":\"20.00\"").contains("\"invoice_id\":\"RF1\"");

        routes.put(
                "POST /v2/payments/captures/CAP1/refund",
                ex -> new Reply(422, "{\"details\":[{\"issue\":\"REFUND_TIME_LIMIT_EXCEEDED\"}]}"));
        RefundOutcome late = refunds()
                .refund(ctx, new RefundRequest("RA2", "RF2", "ORDER1", "CAP1", Money.usd("20"), null, Map.of()));
        assertThat(late.status()).isEqualTo(RefundStatus.FAILED);
        assertThat(late.channelFailCode()).isEqualTo("REFUND_TIME_LIMIT_EXCEEDED");

        routes.put(
                "POST /v2/payments/captures/CAP1/refund",
                ex -> new Reply(422, "{\"details\":[{\"issue\":\"CAPTURE_FULLY_REFUNDED\"}]}"));
        assertThrowsSpi(
                () -> refunds()
                        .refund(
                                ctx,
                                new RefundRequest("RA3", "RF3", "ORDER1", "CAP1", Money.usd("20"), null, Map.of())),
                SpiException.Kind.BUSINESS_REJECTED,
                "ALREADY_REFUNDED");

        // 没有扣款号时按订单查 capture
        routes.put("GET /v2/checkout/orders/ORDER9", ex -> new Reply(200, PayPalJsonTest.COMPLETED));
        routes.put(
                "POST /v2/payments/captures/3C679366HH908993F/refund",
                ex -> new Reply(201, "{\"id\":\"R9\",\"status\":\"PENDING\"}"));
        assertThat(refunds()
                        .refund(ctx, new RefundRequest("RA9", "RF9", "ORDER9", null, Money.usd("1"), null, Map.of()))
                        .status())
                .isEqualTo(RefundStatus.PENDING);
    }

    @Test
    void translatesHttpErrors() {
        assertSpi(PayPalClient.translate(401, null), SpiException.Kind.AUTH_FAILED, null);
        assertSpi(PayPalClient.translate(403, "PERMISSION_DENIED"), SpiException.Kind.AUTH_FAILED, null);
        assertSpi(PayPalClient.translate(429, "RATE_LIMIT_REACHED"), SpiException.Kind.RATE_LIMITED, null);
        assertSpi(
                PayPalClient.translate(404, "INVALID_RESOURCE_ID"), SpiException.Kind.INVALID_REQUEST, "TOKEN_INVALID");
        assertSpi(PayPalClient.translate(422, "ORDER_NOT_APPROVED"), SpiException.Kind.INVALID_REQUEST, "STATE");
        assertSpi(PayPalClient.translate(503, null), SpiException.Kind.UNKNOWN_OUTCOME, null);
        routes.put("GET /v2/checkout/orders/ABC", ex -> new Reply(503, "{}"));
        assertThrowsSpi(() -> payments().query(ctx, "ABC"), SpiException.Kind.UNKNOWN_OUTCOME, null);
        assertThrowsSpi(() -> payments().query(ctx, "../evil"), SpiException.Kind.INVALID_REQUEST, "TOKEN_INVALID");
    }

    @Test
    void notConfiguredIsNotReadyAndFailsClosed() {
        CallContext empty = TckCallContexts.of(
                Map.of("clientSecret", "", "webhookId", ""),
                Map.of(
                        "base-url", "http://127.0.0.1:1",
                        "client-id", "",
                        "webhook-verification", "api",
                        "connect-timeout-ms", "1000",
                        "read-timeout-ms", "1000"));
        assertThat(provider.health(empty).state()).isEqualTo(HealthStatus.State.DOWN);
        assertThat(provider.clientConfig(empty)).containsEntry("environment", "mock");
        // 平台在调用前按 health 判掉并报 UNAVAILABLE；包本身对未配置的连接抛 AUTH_FAILED
        assertThrowsSpi(() -> payments().query(empty, "ABC"), SpiException.Kind.AUTH_FAILED, null);
        assertThrowsSpi(
                () -> webhooks()
                        .parse(empty, new WebhookRequest(Map.of("paypal-transmission-sig", "x"), "{}".getBytes())),
                SpiException.Kind.INVALID_REQUEST,
                "WEBHOOK_SIGNATURE_INVALID");
    }

    // ---------- webhook、补拉、对账 ----------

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

    WebhookRequest webhook(Map<String, String> h, String body) {
        return new WebhookRequest(h, body.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void apiVerificationSplicesTheRawEventAndHonoursTheVerdict() {
        routes.put(
                "POST /v1/notifications/verify-webhook-signature",
                ex -> new Reply(200, "{\"verification_status\":\"SUCCESS\"}"));
        var parsed = webhooks().parse(ctx, webhook(headers(), EVENT));
        assertThat(parsed.event().channelPaymentId()).isEqualTo("ABC");
        String sent = last("/v1/notifications/verify-webhook-signature").body();
        // 原文逐字节拼入（含原有的两个空格与 "10.0"），不经重新序列化
        assertThat(sent).contains("\"webhook_event\":" + EVENT).contains("\"webhook_id\":\"WH-1\"");

        routes.put(
                "POST /v1/notifications/verify-webhook-signature",
                ex -> new Reply(200, "{\"verification_status\":\"FAILURE\"}"));
        assertThrowsSpi(
                () -> webhooks().parse(ctx, webhook(headers(), EVENT)),
                SpiException.Kind.INVALID_REQUEST,
                "WEBHOOK_SIGNATURE_INVALID");

        routes.put("POST /v1/notifications/verify-webhook-signature", ex -> new Reply(503, "{}"));
        assertThrowsSpi(
                () -> webhooks().parse(ctx, webhook(headers(), EVENT)), SpiException.Kind.UNKNOWN_OUTCOME, null);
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
        assertThat(reconciliation()
                        .listEvents(ctx, java.time.Instant.now().minusSeconds(7200))
                        .events())
                .extracting(e -> e.eventId())
                .containsExactly("WH-8", "WH-9");
    }

    /** PayPal 事件列表 page_size 上限 100：超过回 400，漏回调兜底从不成功（2026-12-14 staging 每小时失败）。 */
    @Test
    void listEventsRequestsAtMostOneHundredPerPage() {
        routes.put("GET /v1/notifications/webhooks-events", ex -> new Reply(200, "{\"events\":[],\"links\":[]}"));
        reconciliation().listEvents(ctx, java.time.Instant.now().minusSeconds(7200));
        assertThat(last("/v1/notifications/webhooks-events").path()).contains("page_size=100&");
    }

    /** 时间参数只到整秒：带小数秒 PayPal 回 400，漏回调补拉失败（2026-12-25 staging 与沙箱实测）。 */
    @Test
    void listEventsSendsWholeSecondTimestamps() {
        routes.put("GET /v1/notifications/webhooks-events", ex -> new Reply(200, "{\"events\":[],\"links\":[]}"));
        reconciliation().listEvents(ctx, java.time.Instant.parse("2026-12-25T08:15:30.123456789Z"));
        assertThat(last("/v1/notifications/webhooks-events").path())
                .contains("start_time=2026-12-25T08:15:30Z&")
                .containsPattern("end_time=\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}Z$");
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
        var batch = reconciliation().fetchSettlement(ctx, java.time.LocalDate.of(2026, 11, 20));
        assertThat(batch.lines()).extracting(l -> l.channelRef()).containsExactly("A", "B");
        assertThat(last("/v1/reporting/transactions").path())
                .contains("start_date=2026-11-20T00%3A00%3A00%2B0000")
                .contains("end_date=2026-11-21T00%3A00%3A00%2B0000");
    }

    /** 争议结案的 T1106 + T0114 按收款号查出争议后合成一条 DISPUTE 明细；查不到争议时逐笔记 ADJUSTMENT（2026-12-04 沙箱核实的形态）。 */
    @Test
    void disputeSettlementLinesAreMergedUnderTheDisputeFoundByCapture() {
        String line = "{\"transaction_info\":{\"transaction_id\":\"%s\",\"transaction_event_code\":\"%s\","
                + "\"paypal_reference_id\":\"%s\",\"transaction_initiation_date\":\"2026-12-04T14:58:35+0000\","
                + "\"transaction_amount\":{\"currency_code\":\"USD\",\"value\":\"%s\"},\"transaction_status\":\"%s\"}}";
        routes.put(
                "GET /v1/reporting/transactions",
                ex -> new Reply(
                        200,
                        "{\"transaction_details\":["
                                + String.join(
                                        ",",
                                        line.formatted("FEE1", "T0114", "CAP1", "-15.00", "S"),
                                        line.formatted("REV1", "T1106", "CAP1", "-134.45", "S"),
                                        line.formatted("HOLD1", "T1111", "CAP1", "134.45", "D"),
                                        line.formatted("REV2", "T1106", "CAP2", "-20.00", "S"))
                                + "],\"total_pages\":1}"));
        routes.put(
                "GET /v1/customer/disputes",
                ex -> new Reply(
                        200,
                        ex.getRequestURI().getQuery().contains("disputed_transaction_id=CAP1")
                                ? "{\"items\":[{\"dispute_id\":\"PP-R-1\",\"dispute_life_cycle_stage\":\"CHARGEBACK\","
                                        + "\"dispute_amount\":{\"currency_code\":\"USD\",\"value\":\"134.45\"}}]}"
                                : "{\"items\":[]}"));

        var lines = reconciliation()
                .fetchSettlement(ctx, java.time.LocalDate.of(2026, 12, 4))
                .lines();

        assertThat(lines).hasSize(2);
        assertThat(lines.get(0).type()).isEqualTo("DISPUTE");
        assertThat(lines.get(0).channelRef()).isEqualTo("PP-R-1");
        assertThat(lines.get(0).balanceTxnId()).isEqualTo("PP-R-1:fee");
        assertThat(lines.get(0).gross()).isEqualTo(Money.usd("-134.45"));
        assertThat(lines.get(0).fee()).isEqualTo(Money.usd("15.00"));
        assertThat(lines.get(1).type()).isEqualTo("ADJUSTMENT");
        assertThat(lines.get(1).channelRef()).isEqualTo("REV2");
    }

    @Test
    void webhookBodyMustBeExactlyOneJsonObjectBeforeItIsSplicedIntoTheVerifyRequest() {
        routes.put(
                "POST /v1/notifications/verify-webhook-signature",
                ex -> new Reply(200, "{\"verification_status\":\"SUCCESS\"}"));
        for (String bad : List.of(EVENT + ",\"webhook_id\":\"WH-EVIL\"", "[" + EVENT + "]", "\"x\"")) {
            assertThrowsSpi(
                    () -> webhooks().parse(ctx, webhook(headers(), bad)),
                    SpiException.Kind.INVALID_REQUEST,
                    "WEBHOOK_SIGNATURE_INVALID");
        }
        synchronized (requests) {
            assertThat(requests).noneMatch(r -> r.path().startsWith("/v1/notifications/verify-webhook-signature"));
        }
    }

    // ---------- 拒付 ----------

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

        var q = disputes().query(ctx, "PP-D-1");
        assertThat(q.status()).isEqualTo("under_review");
        assertThat(q.channelChargeId()).isEqualTo("CAP1");
        assertThat(q.amount()).isEqualTo(Money.usd("40.00"));
        assertThat(q.evidenceDueBy()).isNotNull();

        disputes().accept(ctx, "PP-D-1");
        assertThat(last("/v1/customer/disputes/PP-D-1/accept-claim").headers())
                .containsEntry("paypal-request-id", "accept:PP-D-1");

        disputes()
                .submitEvidence(
                        ctx,
                        new DisputeEvidence(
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
                .contains("product_description: Kettle")
                .doesNotContain("shipping_tracking_number:");
        // 沙箱核实（#117 ④，2026-12-03）：一次提交多条证据时 PayPal 要求每条带 item_id（400 ITEM_ID_IS_MANDATORY_FOR_MULTIPLE_EVIDENCES），
        // 争议商品又没有 item_id，所以只发一条：有运单时为 PROOF_OF_FULFILLMENT，其余字段放进同一条的 notes
        assertThat(evidenceTypes(ev.body())).containsExactly("PROOF_OF_FULFILLMENT");

        disputes()
                .submitEvidence(
                        ctx,
                        new DisputeEvidence(
                                "PP-D-1",
                                "EV1B",
                                new java.util.LinkedHashMap<>(
                                        Map.of("shipping_carrier", "USPS", "product_description", "Kettle")),
                                true));
        Recorded noTracking = last("/v1/customer/disputes/PP-D-1/provide-evidence");
        assertThat(evidenceTypes(noTracking.body())).containsExactly("OTHER");
        assertThat(noTracking.body()).contains("shipping_carrier: USPS").contains("product_description: Kettle");

        routes.put(
                "POST /v1/customer/disputes/PP-D-1/provide-evidence",
                ex -> new Reply(422, "{\"details\":[{\"issue\":\"DISPUTE_ALREADY_RESOLVED\"}]}"));
        assertThrowsSpi(
                () -> disputes()
                        .submitEvidence(
                                ctx, new DisputeEvidence("PP-D-1", "EV2", Map.of("uncategorized_text", "x"), true)),
                SpiException.Kind.INVALID_REQUEST,
                "STATE");
        assertThat(provider.health(ctx).isUp()).isTrue();
        assertThat(provider.clientConfig(ctx)).containsEntry("clientId", "cid");
        assertThrowsSpi(() -> wallet().ensureCustomer(ctx, "BUYER:1"), SpiException.Kind.UNSUPPORTED, null);
        assertThrowsSpi(() -> payments().create(ctx, null), SpiException.Kind.INVALID_REQUEST, "STATE");
    }

    @Test
    void inspectNeedsAnApprovedOrderAndRefundQueryMapsStatus() {
        routes.put("GET /v2/checkout/orders/ABC", ex -> new Reply(200, PayPalJsonTest.CREATED));
        assertThrowsSpi(() -> payments().inspect(ctx, "ABC"), SpiException.Kind.INVALID_REQUEST, "TOKEN_INVALID");
        routes.put("GET /v2/checkout/orders/ABC", ex -> new Reply(200, PayPalJsonTest.APPROVED));
        assertThat(payments().inspect(ctx, "ABC").fingerprint()).isEqualTo("paypal:QYR5Z8XDVJNXQ");
        routes.put(
                "GET /v2/payments/refunds/R1",
                ex -> new Reply(
                        200, "{\"id\":\"R1\",\"status\":\"FAILED\",\"status_details\":{\"reason\":\"ECHECK\"}}"));
        RefundOutcome r = refunds().query(ctx, "R1");
        assertThat(r.status()).isEqualTo(RefundStatus.FAILED);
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
                PayPalPaymentProvider.DEFAULT_CERT_HOSTS,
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
                new PayPalWebhookVerifier(PayPalPaymentProvider.DEFAULT_CERT_HOSTS, null, certs::get, "paypal.com");
        assertThat(strict.verify(h, body, "WH-1")).isFalse();
    }

    /** 全局 review 2026-12-19 S-01：自签叶子后面拼一张受信证书不能让整条链通过。 */
    @Test
    void certModeRejectsUntrustedLeafFollowedByATrustedCertificate(@TempDir Path dir) throws Exception {
        TestCert forged = TestCert.generate(dir, "forged", "CN=messageverificationcerts.paypal.com");
        TestCert trusted = TestCert.generate(dir, "trusted", "CN=Some Trusted Root");
        byte[] chain = (new String(forged.pem(), StandardCharsets.US_ASCII)
                        + new String(trusted.pem(), StandardCharsets.US_ASCII))
                .getBytes(StandardCharsets.US_ASCII);
        Map<URI, byte[]> certs = Map.of(URI.create("https://api.paypal.com/certs/forged"), chain);
        // 只有第二张是信任锚；叶子不是由它签发的
        PayPalWebhookVerifier verifier = new PayPalWebhookVerifier(
                PayPalPaymentProvider.DEFAULT_CERT_HOSTS,
                new String(trusted.pem(), StandardCharsets.US_ASCII),
                certs::get,
                "paypal.com");
        byte[] body = EVENT.getBytes(StandardCharsets.UTF_8);
        Map<String, String> h = new HashMap<>(headers());
        h.put("paypal-cert-url", "https://api.paypal.com/certs/forged");
        h.put(
                "paypal-transmission-sig",
                forged.sign(PayPalWebhookVerifier.signatureBase("t-1", "2026-11-20T10:00:00Z", "WH-1", body)));
        assertThat(verifier.verify(h, body, "WH-1")).isFalse();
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
