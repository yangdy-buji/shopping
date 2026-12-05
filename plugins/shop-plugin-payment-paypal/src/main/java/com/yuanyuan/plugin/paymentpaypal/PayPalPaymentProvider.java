package com.yuanyuan.plugin.paymentpaypal;

import com.yuanyuan.common.Money;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.HealthStatus;
import com.yuanyuan.spi.ProviderDescriptor;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.TokenCache;
import com.yuanyuan.spi.payment.ConfirmRequest;
import com.yuanyuan.spi.payment.CreatePaymentRequest;
import com.yuanyuan.spi.payment.DisputeDetails;
import com.yuanyuan.spi.payment.DisputeEvidence;
import com.yuanyuan.spi.payment.DisputesPort;
import com.yuanyuan.spi.payment.EventPage;
import com.yuanyuan.spi.payment.FrontAction;
import com.yuanyuan.spi.payment.MethodPreview;
import com.yuanyuan.spi.payment.ParsedWebhook;
import com.yuanyuan.spi.payment.PaymentCapability;
import com.yuanyuan.spi.payment.PaymentDetails;
import com.yuanyuan.spi.payment.PaymentEvent;
import com.yuanyuan.spi.payment.PaymentOutcome;
import com.yuanyuan.spi.payment.PaymentProvider;
import com.yuanyuan.spi.payment.PaymentReasons;
import com.yuanyuan.spi.payment.PaymentStatus;
import com.yuanyuan.spi.payment.PaymentsPort;
import com.yuanyuan.spi.payment.ReconciliationPort;
import com.yuanyuan.spi.payment.RefundOutcome;
import com.yuanyuan.spi.payment.RefundRequest;
import com.yuanyuan.spi.payment.RefundsPort;
import com.yuanyuan.spi.payment.SettlementBatch;
import com.yuanyuan.spi.payment.SettlementLine;
import com.yuanyuan.spi.payment.WalletOrder;
import com.yuanyuan.spi.payment.WalletOrderRequest;
import com.yuanyuan.spi.payment.WalletPort;
import com.yuanyuan.spi.payment.WebhookPort;
import com.yuanyuan.spi.payment.WebhookRequest;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * PayPal 接入包（平台 SPI 计划 M5）：移植自平台 channel-payment 的 {@code PayPalPaymentProvider}（Orders v2、Payments v2、Disputes v1、
 * Transaction Search），请求形态逐项不变；HTTP 改用 JDK {@link HttpClient}（固定 HTTP/1.1：模拟服务不处理 h2c 升级，iteration-5 #591），
 * JSON 用包私有的 Jackson。
 *
 * <ul>
 *   <li>连接凭证：{@code clientSecret}、{@code webhookId}；参数：{@code base-url}、{@code client-id}、{@code webhook-verification}（api | cert）、
 *       {@code cert-hosts}、{@code cert-trust-pem}、{@code environment}、{@code brand-name}、{@code connect-timeout-ms}（3000）、{@code read-timeout-ms}（15000）
 *   <li>OAuth2 client_credentials 令牌存在 {@code CallContext.tokens()}（平台按「包 / 连接」隔离），提前 5 分钟换新；401 清令牌重试一次
 *   <li>幂等头 PayPal-Request-Id：建单 requestId、capture txnNo、退款 attemptNo、证据提交记录号、接受索赔 {@code accept:} + 争议号
 *   <li>next 链接只取路径与查询串，按连接的 base-url 请求（不跟随渠道给出的主机）
 *   <li>错误：401 / 403 → AUTH_FAILED；429 → RATE_LIMITED；404 → INVALID_REQUEST（TOKEN_INVALID）；CAPTURE_FULLY_REFUNDED → BUSINESS_REJECTED
 *       （ALREADY_REFUNDED）；其余 4xx → INVALID_REQUEST（STATE）；5xx、网络错误 → UNKNOWN_OUTCOME
 * </ul>
 *
 * 日志只记状态码、issue 与 debug id，不记请求 / 响应体（付款人姓名、邮箱属于个人信息）。
 */
public final class PayPalPaymentProvider implements PaymentProvider {

    private static final Logger log = LoggerFactory.getLogger(PayPalPaymentProvider.class);

    public static final String CODE = "paypal";

    /** 补拉最多翻页数（每页 300 条）。 */
    static final int MAX_EVENT_PAGES = 50;
    /** 对账翻页上限（每页 500 条）。 */
    static final int MAX_SETTLEMENT_PAGES = 100;

    static final List<String> DEFAULT_CERT_HOSTS =
            List.of("api.paypal.com", "api-m.paypal.com", "api.sandbox.paypal.com", "api-m.sandbox.paypal.com");

    static final String TOKEN_KEY = "access-token";

    private static final DateTimeFormatter SEARCH_TIME =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssxx").withZone(ZoneOffset.UTC);

    static final Set<String> CAPABILITIES = Stream.of(
                    PaymentCapability.PAYPAL_WALLET,
                    PaymentCapability.WALLET_ORDER,
                    PaymentCapability.REFUND,
                    PaymentCapability.PARTIAL_REFUND,
                    PaymentCapability.DISPUTE_EVIDENCE,
                    PaymentCapability.DISPUTE_ACCEPT,
                    PaymentCapability.SETTLEMENT_REPORT,
                    PaymentCapability.EVENT_BACKFILL)
            .map(Enum::name)
            .collect(Collectors.toUnmodifiableSet());

    private final Clock clock;
    private final Map<Long, HttpClient> clients = new ConcurrentHashMap<>();
    private final Map<String, PayPalWebhookVerifier> verifiers = new ConcurrentHashMap<>();
    private final Payments payments = new Payments();
    private final Refunds refunds = new Refunds();
    private final Disputes disputes = new Disputes();
    private final Reconciliation reconciliation = new Reconciliation();
    private final Wallet wallet = new Wallet();
    private final Webhooks webhooks = new Webhooks();

    /** ServiceLoader 用的无参构造。 */
    public PayPalPaymentProvider() {
        this(Clock.systemUTC());
    }

    PayPalPaymentProvider(Clock clock) {
        this.clock = clock;
    }

    @Override
    public ProviderDescriptor descriptor() {
        return new ProviderDescriptor(CODE, "PayPal", "1.0", CAPABILITIES);
    }

    /** client id 与 secret 齐全即 UP（不访问 PayPal）。 */
    @Override
    public HealthStatus health(CallContext ctx) {
        return configured(ctx)
                ? HealthStatus.up(clock.instant())
                : HealthStatus.down("client-id / clientSecret missing", clock.instant());
    }

    @Override
    public WebhookPort webhooks() {
        return webhooks;
    }

    /** 前端 JS SDK 的公开参数：clientId 与 environment（live / sandbox / mock）。 */
    @Override
    public Map<String, String> clientConfig(CallContext ctx) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("clientId", ctx.setting("client-id").orElse(""));
        m.put("environment", resolvedEnvironment(ctx));
        return m;
    }

    @Override
    public Optional<PaymentsPort> payments() {
        return Optional.of(payments);
    }

    @Override
    public Optional<RefundsPort> refunds() {
        return Optional.of(refunds);
    }

    @Override
    public Optional<DisputesPort> disputes() {
        return Optional.of(disputes);
    }

    @Override
    public Optional<ReconciliationPort> reconciliation() {
        return Optional.of(reconciliation);
    }

    @Override
    public Optional<WalletPort> wallet() {
        return Optional.of(wallet);
    }

    // ---------------------------------------------------------------- 配置

    static boolean configured(CallContext ctx) {
        return ctx.setting("client-id").filter(s -> !s.isBlank()).isPresent()
                && ctx.credentials()
                        .get("clientSecret")
                        .filter(s -> !s.isBlank())
                        .isPresent();
    }

    static String baseUrl(CallContext ctx) {
        return ctx.setting("base-url")
                .filter(s -> !s.isBlank())
                .orElse("https://api-m.paypal.com")
                .replaceAll("/$", "");
    }

    /** live / sandbox / mock：显式配置优先，否则按 base-url 推断（不是 PayPal 域名的一律视为 mock）。 */
    static String resolvedEnvironment(CallContext ctx) {
        String env = ctx.setting("environment").orElse("");
        if (!env.isBlank()) {
            return env.trim().toLowerCase(Locale.ROOT);
        }
        String u = ctx.setting("base-url").orElse("").toLowerCase(Locale.ROOT);
        if (u.contains("sandbox.paypal.com")) {
            return "sandbox";
        }
        if (u.contains("paypal.com")) {
            return "live";
        }
        return "mock";
    }

    static long longSetting(CallContext ctx, String key, long fallback) {
        return ctx.setting(key)
                .filter(s -> !s.isBlank())
                .map(s -> Long.parseLong(s.trim()))
                .orElse(fallback);
    }

    private HttpClient http(CallContext ctx) {
        long connect = longSetting(ctx, "connect-timeout-ms", 3000);
        return clients.computeIfAbsent(
                connect,
                c -> HttpClient.newBuilder()
                        .version(HttpClient.Version.HTTP_1_1)
                        .connectTimeout(Duration.ofMillis(c))
                        .followRedirects(HttpClient.Redirect.NEVER)
                        .build());
    }

    private static Duration readTimeout(CallContext ctx) {
        return Duration.ofMillis(longSetting(ctx, "read-timeout-ms", 15000));
    }

    // ---------------------------------------------------------------- 鉴权

    private String accessToken(CallContext ctx) {
        if (!configured(ctx)) {
            log.error(
                    "paypal client id / secret not configured for connection {}",
                    ctx.connection().connectionId());
            throw SpiException.authFailed("paypal client-id / clientSecret missing");
        }
        return ctx.tokens().get(TOKEN_KEY, () -> fetchToken(ctx));
    }

    private TokenCache.Token fetchToken(CallContext ctx) {
        String basic = Base64.getEncoder()
                .encodeToString((ctx.setting("client-id").orElse("") + ":"
                                + ctx.credentials().require("clientSecret"))
                        .getBytes(StandardCharsets.UTF_8));
        HttpRequest req = HttpRequest.newBuilder(URI.create(baseUrl(ctx) + "/v1/oauth2/token"))
                .timeout(readTimeout(ctx))
                .header("Authorization", "Basic " + basic)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString("grant_type=client_credentials"))
                .build();
        HttpResponse<String> res = send(ctx, req, "oauth");
        if (res.statusCode() >= 400) {
            throw fail("oauth", new PayPalHttpException(res.statusCode(), PayPalJson.issue(res.body()), null));
        }
        JsonNode n = PayPalJson.parse(res.body());
        String token = PayPalJson.text(n, "access_token");
        if (token == null) {
            throw SpiException.unknownOutcome("paypal oauth returned no token", null);
        }
        long ttl = n.path("expires_in").asLong(3600);
        return new TokenCache.Token(token, clock.instant().plusSeconds(Math.max(ttl - 300, 30)));
    }

    // ---------------------------------------------------------------- HTTP

    private HttpResponse<String> send(CallContext ctx, HttpRequest req, String op) {
        try {
            return http(ctx).send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (IOException e) {
            log.warn("paypal {} unavailable: {}", op, e.getClass().getSimpleName());
            throw SpiException.unknownOutcome(
                    "paypal " + op + " unavailable: " + e.getClass().getSimpleName(), null);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw SpiException.unknownOutcome("paypal " + op + " interrupted", null);
        }
    }

    /** 带 Bearer 调用；401 清令牌重试一次。返回 JSON（204 / 空体返回空对象）。渠道错误抛 {@link PayPalHttpException}。 */
    JsonNode call(CallContext ctx, String method, String path, String jsonBody, String requestId) {
        for (int attempt = 0; ; attempt++) {
            String bearer = accessToken(ctx);
            HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(baseUrl(ctx) + path))
                    .timeout(readTimeout(ctx))
                    .header("Authorization", "Bearer " + bearer)
                    .header("Prefer", "return=representation")
                    .header("Accept", "application/json");
            if (requestId != null) {
                b.header("PayPal-Request-Id", requestId);
            }
            if (jsonBody != null) {
                b.header("Content-Type", "application/json");
                b.method(method, HttpRequest.BodyPublishers.ofString(jsonBody, StandardCharsets.UTF_8));
            } else {
                b.method(method, HttpRequest.BodyPublishers.noBody());
            }
            HttpResponse<String> res = send(ctx, b.build(), path);
            int status = res.statusCode();
            if (status == 401 && attempt == 0) {
                ctx.tokens().invalidate(TOKEN_KEY);
                continue;
            }
            if (status >= 400) {
                throw new PayPalHttpException(status, PayPalJson.issue(res.body()), null);
            }
            String body = res.body();
            return body == null || body.isBlank() ? PayPalJson.JSON.createObjectNode() : PayPalJson.parse(body);
        }
    }

    /** 渠道返回的错误（带 HTTP 状态与 issue），由各调用点决定是业务结果（如被拒）还是渠道错误。 */
    static final class PayPalHttpException extends RuntimeException {
        final int status;
        final String issue;

        PayPalHttpException(int status, String issue, Throwable cause) {
            super("paypal " + status + " " + issue, cause);
            this.status = status;
            this.issue = issue;
        }
    }

    private JsonNode callOrFail(CallContext ctx, String method, String path, String body, String requestId) {
        try {
            return call(ctx, method, path, body, requestId);
        } catch (PayPalHttpException e) {
            throw fail(path, e);
        }
    }

    private JsonNode getOrder(CallContext ctx, String orderId) {
        if (orderId == null || !orderId.matches("[A-Za-z0-9-]{1,64}")) {
            throw SpiException.invalidRequest(PaymentReasons.TOKEN_INVALID, "paypal order id is malformed");
        }
        return callOrFail(ctx, "GET", "/v2/checkout/orders/" + orderId, null, null);
    }

    // ---------------------------------------------------------------- 收款

    final class Payments implements PaymentsPort {

        /** PayPal 不在落单后建单：渠道订单在落单前由 createWalletOrder 建好。 */
        @Override
        public PaymentOutcome create(CallContext ctx, CreatePaymentRequest request) {
            throw SpiException.invalidRequest(PaymentReasons.STATE, "paypal orders are created before the order");
        }

        /** 确认令牌 = 已批准的 PayPal 订单号：取付款人身份（payer id），不扣款。 */
        @Override
        public MethodPreview inspect(CallContext ctx, String confirmationToken) {
            WalletOrder o = PayPalJson.walletOrder(getOrder(ctx, confirmationToken));
            if (!o.approved() || o.payer() == null) {
                throw SpiException.invalidRequest(PaymentReasons.TOKEN_INVALID, "paypal order not approved");
            }
            return o.payer();
        }

        /**
         * capture（PayPal-Request-Id = txnNo）。资金来源被拒（INSTRUMENT_DECLINED 等）返回 FAILED；订单已被 capture（ORDER_ALREADY_CAPTURED）
         * 按查询结果返回。
         */
        @Override
        public PaymentOutcome confirm(CallContext ctx, ConfirmRequest cmd) {
            String orderId = cmd.channelPaymentId();
            try {
                JsonNode order = call(ctx, "POST", "/v2/checkout/orders/" + orderId + "/capture", "{}", cmd.txnNo());
                return PayPalJson.paymentResult(order);
            } catch (PayPalHttpException e) {
                if (e.issue != null && PayPalJson.DECLINE_ISSUES.contains(e.issue)) {
                    log.info("paypal capture declined: order={} issue={}", orderId, e.issue);
                    return new PaymentOutcome.Failed(
                            orderId, FrontAction.none(), e.issue, PayPalJson.failReason(e.issue));
                }
                if ("ORDER_ALREADY_CAPTURED".equals(e.issue)) {
                    return PayPalJson.paymentResult(getOrder(ctx, orderId));
                }
                throw fail("capture", e);
            }
        }

        @Override
        public PaymentDetails query(CallContext ctx, String channelPaymentId) {
            return PayPalJson.queryResult(getOrder(ctx, channelPaymentId));
        }

        /** CAPTURE 订单没有作废接口：未扣款即视为已作废；已扣款或处理中抛 STATE。 */
        @Override
        public void cancel(CallContext ctx, String channelPaymentId) {
            PaymentStatus st = PayPalJson.status(getOrder(ctx, channelPaymentId));
            if (st == PaymentStatus.SUCCEEDED || st == PaymentStatus.PROCESSING) {
                throw SpiException.invalidRequest(PaymentReasons.STATE, "paypal order already captured");
            }
        }
    }

    // ---------------------------------------------------------------- 退款

    final class Refunds implements RefundsPort {

        /** 按 capture 退款（PayPal-Request-Id = attemptNo）。渠道明确拒绝返回 FAILED + issue；已全额退款抛 ALREADY_REFUNDED。 */
        @Override
        public RefundOutcome refund(CallContext ctx, RefundRequest cmd) {
            String captureId = cmd.channelChargeId();
            if (captureId == null) {
                JsonNode cap = PayPalJson.capture(getOrder(ctx, cmd.channelPaymentId()));
                captureId = PayPalJson.text(cap, "id");
            }
            if (captureId == null) {
                throw SpiException.invalidRequest(PaymentReasons.STATE, "paypal order has no capture");
            }
            ObjectNode body = PayPalJson.JSON.createObjectNode();
            ObjectNode amount = body.putObject("amount");
            amount.put("currency_code", cmd.amount().currency().getCurrencyCode());
            amount.put("value", PayPalJson.value(cmd.amount()));
            body.put("invoice_id", cmd.refundNo());
            try {
                JsonNode r = call(
                        ctx,
                        "POST",
                        "/v2/payments/captures/" + captureId + "/refund",
                        body.toString(),
                        cmd.attemptNo());
                return PayPalJson.refundResult(r);
            } catch (PayPalHttpException e) {
                if ("CAPTURE_FULLY_REFUNDED".equals(e.issue)) {
                    throw fail("refund", e);
                }
                if (e.status == 422 && e.issue != null && PayPalJson.REFUND_REJECT_ISSUES.contains(e.issue)) {
                    log.warn("paypal refund rejected: refund={} issue={}", cmd.refundNo(), e.issue);
                    return new RefundOutcome.Failed(null, cmd.amount(), e.issue);
                }
                throw fail("refund", e);
            }
        }

        @Override
        public RefundOutcome query(CallContext ctx, String channelRefundId) {
            return PayPalJson.refundResult(
                    callOrFail(ctx, "GET", "/v2/payments/refunds/" + channelRefundId, null, null));
        }
    }

    // ---------------------------------------------------------------- 拒付

    final class Disputes implements DisputesPort {

        @Override
        public DisputeDetails query(CallContext ctx, String channelDisputeId) {
            return PayPalJson.disputeResult(
                    callOrFail(ctx, "GET", "/v1/customer/disputes/" + channelDisputeId, null, null));
        }

        /**
         * 提交证据（provide-evidence，multipart 的 input 部分）：只发**一条**证据——有承运商与运单号时作 PROOF_OF_FULFILLMENT（带 tracking_info），
         * 否则作 OTHER；其余文本字段拼进这一条的 notes。一次多条时 PayPal 要求每条带 item_id（沙箱 400 ITEM_ID_IS_MANDATORY_FOR_MULTIPLE_EVIDENCES，
         * 2026-12-03 核实），而争议商品没有 item_id，所以不拆条。不传文件。证据可能含收件人姓名与地址：只发给渠道，不写日志。
         */
        @Override
        public DisputeDetails submitEvidence(CallContext ctx, DisputeEvidence cmd) {
            Map<String, String> f = cmd.fields() == null ? Map.of() : cmd.fields();
            ObjectNode input = PayPalJson.JSON.createObjectNode();
            ObjectNode ev = input.putArray("evidences").addObject();
            boolean tracked = f.get("shipping_tracking_number") != null && f.get("shipping_carrier") != null;
            StringBuilder notes = new StringBuilder();
            f.forEach((k, v) -> {
                boolean inTracking = tracked && (k.startsWith("shipping_tracking") || "shipping_carrier".equals(k));
                if (v != null && !v.isBlank() && !inTracking) {
                    notes.append(k).append(": ").append(v).append('\n');
                }
            });
            ev.put("evidence_type", tracked ? "PROOF_OF_FULFILLMENT" : "OTHER");
            if (tracked) {
                ObjectNode track =
                        ev.putObject("evidence_info").putArray("tracking_info").addObject();
                track.put("carrier_name", "OTHER");
                track.put("carrier_name_other", f.get("shipping_carrier"));
                track.put("tracking_number", f.get("shipping_tracking_number"));
            }
            if (!notes.isEmpty()) {
                ev.put("notes", notes.length() > 2000 ? notes.substring(0, 2000) : notes.toString());
            }
            String boundary = "----yy" + UUID.randomUUID().toString().replace("-", "");
            String multipart = "--" + boundary + "\r\n"
                    + "Content-Disposition: form-data; name=\"input\"; filename=\"input.json\"\r\n"
                    + "Content-Type: application/json\r\n\r\n"
                    + input + "\r\n--" + boundary + "--\r\n";
            try {
                callMultipart(
                        ctx,
                        "/v1/customer/disputes/" + cmd.channelDisputeId() + "/provide-evidence",
                        multipart,
                        boundary,
                        cmd.idempotencyKey());
            } catch (PayPalHttpException e) {
                throw fail("provide-evidence", e);
            }
            return query(ctx, cmd.channelDisputeId());
        }

        /** 接受索赔（POST accept-claim），之后渠道发 CUSTOMER.DISPUTE.RESOLVED（ACCEPTED → lost）。 */
        @Override
        public DisputeDetails accept(CallContext ctx, String channelDisputeId) {
            callOrFail(
                    ctx,
                    "POST",
                    "/v1/customer/disputes/" + channelDisputeId + "/accept-claim",
                    "{\"note\":\"Accepted by merchant\"}",
                    "accept:" + channelDisputeId);
            return query(ctx, channelDisputeId);
        }
    }

    private void callMultipart(CallContext ctx, String path, String body, String boundary, String requestId) {
        for (int attempt = 0; ; attempt++) {
            String bearer = accessToken(ctx);
            HttpRequest req = HttpRequest.newBuilder(URI.create(baseUrl(ctx) + path))
                    .timeout(readTimeout(ctx))
                    .header("Authorization", "Bearer " + bearer)
                    .header("PayPal-Request-Id", requestId)
                    .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                    .POST(HttpRequest.BodyPublishers.ofByteArray(body.getBytes(StandardCharsets.UTF_8)))
                    .build();
            HttpResponse<String> res = send(ctx, req, path);
            if (res.statusCode() == 401 && attempt == 0) {
                ctx.tokens().invalidate(TOKEN_KEY);
                continue;
            }
            if (res.statusCode() >= 400) {
                throw new PayPalHttpException(res.statusCode(), PayPalJson.issue(res.body()), null);
            }
            return;
        }
    }

    // ---------------------------------------------------------------- 对账

    final class Reconciliation implements ReconciliationPort {

        /**
         * Transaction Search（GET /v1/reporting/transactions，[day, day + 1) UTC，fields = all，每页 500）。超过翻页上限抛 RETRYABLE，
         * 不用不完整的明细对账。争议结案明细（T1106 扣回、T0114 争议费）按收款号分组，查出争议号后合成一条 DISPUTE 明细（{@link #disputeLines}）。
         */
        @Override
        public SettlementBatch fetchSettlement(CallContext ctx, LocalDate day) {
            String start = SEARCH_TIME.format(day.atStartOfDay(ZoneOffset.UTC).toInstant());
            String end = SEARCH_TIME.format(
                    day.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant());
            List<SettlementLine> lines = new ArrayList<>();
            Map<String, List<JsonNode>> disputeGroups = new LinkedHashMap<>();
            for (int page = 1; page <= MAX_SETTLEMENT_PAGES; page++) {
                String path = "/v1/reporting/transactions?fields=all&page_size=500&page=" + page + "&start_date="
                        + enc(start) + "&end_date=" + enc(end);
                JsonNode body = callOrFail(ctx, "GET", path, null, null);
                for (JsonNode t : body.path("transaction_details")) {
                    if (PayPalJson.disputeSettlementCode(t) != null && PayPalJson.referenceId(t) != null) {
                        disputeGroups
                                .computeIfAbsent(PayPalJson.referenceId(t), k -> new ArrayList<>())
                                .add(t);
                        continue;
                    }
                    SettlementLine l = PayPalJson.settlementLine(t);
                    if (l != null) {
                        lines.add(l);
                    }
                }
                int total = body.path("total_pages").asInt(1);
                if (page >= total) {
                    disputeGroups.forEach((capture, group) -> lines.addAll(disputeLines(ctx, capture, group)));
                    return new SettlementBatch(day, lines);
                }
            }
            log.error(
                    "paypal settlement for {} exceeds {} pages; refusing to reconcile a partial batch",
                    day,
                    MAX_SETTLEMENT_PAGES);
            throw SpiException.retryable("paypal settlement exceeds " + MAX_SETTLEMENT_PAGES + " pages");
        }

        /**
         * 一笔收款当天的争议结案明细：按收款号查争议（GET /v1/customer/disputes?disputed_transaction_id=）选出正式争议，合成 DISPUTE 明细；
         * 查不到、选不出唯一的或只有争议费时，逐笔按普通明细记（ADJUSTMENT 进待办）。查询失败不让整批对账失败，同样退回普通明细。
         */
        List<SettlementLine> disputeLines(CallContext ctx, String captureId, List<JsonNode> group) {
            Money reversed = null;
            for (JsonNode t : group) {
                if ("T1106".equals(PayPalJson.disputeSettlementCode(t))) {
                    reversed = PayPalJson.money(t.path("transaction_info").path("transaction_amount"));
                }
            }
            SettlementLine merged = null;
            if (reversed != null) {
                try {
                    JsonNode list = callOrFail(
                            ctx, "GET", "/v1/customer/disputes?disputed_transaction_id=" + enc(captureId), null, null);
                    String disputeId = PayPalJson.pickDispute(list, reversed);
                    merged = disputeId == null ? null : PayPalJson.disputeLine(disputeId, group);
                    if (disputeId == null) {
                        log.warn("paypal settlement: no unique dispute for reversed capture {}", captureId);
                    }
                } catch (SpiException e) {
                    log.warn("paypal settlement: dispute lookup for capture {} failed: {}", captureId, e.kind());
                }
            }
            if (merged != null) {
                return List.of(merged);
            }
            List<SettlementLine> plain = new ArrayList<>();
            for (JsonNode t : group) {
                SettlementLine l = PayPalJson.settlementLine(t);
                if (l != null) {
                    plain.add(l);
                }
            }
            return plain;
        }

        @Override
        public EventPage listEvents(CallContext ctx, Instant since) {
            List<PaymentEvent> out = new ArrayList<>();
            String path = "/v1/notifications/webhooks-events?page_size=300&start_time="
                    + DateTimeFormatter.ISO_INSTANT.format(since) + "&end_time="
                    + DateTimeFormatter.ISO_INSTANT.format(clock.instant());
            boolean more = false;
            for (int page = 0; page < MAX_EVENT_PAGES && path != null; page++) {
                JsonNode body = callOrFail(ctx, "GET", path, null, null);
                for (JsonNode evt : body.path("events")) {
                    ParsedWebhook p = PayPalJson.event(evt);
                    if (p.event() != null) {
                        out.add(p.event());
                    }
                }
                path = nextLink(body);
                more = path != null;
            }
            if (more) {
                log.error(
                        "paypal event backfill truncated at {} pages ({} events) since {}",
                        MAX_EVENT_PAGES,
                        out.size(),
                        since);
            }
            return new EventPage(out, more);
        }
    }

    /** next 链接只取路径与查询串，按连接的 base URL 请求（不跟随渠道给出的主机）。 */
    static String nextLink(JsonNode body) {
        for (JsonNode l : body.path("links")) {
            if ("next".equals(PayPalJson.text(l, "rel")) && PayPalJson.text(l, "href") != null) {
                URI u = URI.create(PayPalJson.text(l, "href"));
                return u.getRawPath() + (u.getRawQuery() == null ? "" : "?" + u.getRawQuery());
            }
        }
        return null;
    }

    private static String enc(String s) {
        return java.net.URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    // ---------------------------------------------------------------- 钱包

    final class Wallet implements WalletPort {

        @Override
        public WalletOrder createWalletOrder(CallContext ctx, WalletOrderRequest cmd) {
            ObjectNode body = PayPalJson.JSON.createObjectNode();
            body.put("intent", "CAPTURE");
            ArrayNode units = body.putArray("purchase_units");
            ObjectNode unit = units.addObject();
            unit.put("reference_id", "default");
            ObjectNode amount = unit.putObject("amount");
            amount.put("currency_code", cmd.amount().currency().getCurrencyCode());
            amount.put("value", PayPalJson.value(cmd.amount()));
            if (cmd.payerBinding() != null) {
                unit.put("custom_id", cmd.payerBinding());
            }
            if (cmd.description() != null) {
                unit.put(
                        "description",
                        cmd.description().length() > 127 ? cmd.description().substring(0, 127) : cmd.description());
            }
            ObjectNode xp = body.putObject("payment_source").putObject("paypal").putObject("experience_context");
            xp.put("shipping_preference", "NO_SHIPPING"); // 收货地址以本站为准，不用 PayPal 账户里的地址
            xp.put("user_action", "PAY_NOW");
            String brand = ctx.setting("brand-name").orElse("");
            if (!brand.isBlank()) {
                xp.put("brand_name", brand);
            }
            if (cmd.returnUrl() != null) {
                xp.put("return_url", cmd.returnUrl());
            }
            if (cmd.cancelUrl() != null) {
                xp.put("cancel_url", cmd.cancelUrl());
            }
            JsonNode order = callOrFail(ctx, "POST", "/v2/checkout/orders", body.toString(), cmd.requestId());
            return PayPalJson.walletOrder(order);
        }

        @Override
        public WalletOrder queryWalletOrder(CallContext ctx, String channelOrderId) {
            return PayPalJson.walletOrder(getOrder(ctx, channelOrderId));
        }

        /** PayPal Vault 一期不做。 */
        @Override
        public String ensureCustomer(CallContext ctx, String payerRef) {
            throw SpiException.unsupported("ensureCustomer");
        }

        @Override
        public void detachPaymentMethod(CallContext ctx, String channelPaymentMethodId) {
            throw SpiException.unsupported("detachPaymentMethod");
        }
    }

    // ---------------------------------------------------------------- webhook

    final class Webhooks implements WebhookPort {

        @Override
        public ParsedWebhook parse(CallContext ctx, WebhookRequest request) {
            Map<String, String> h = request.headers();
            byte[] raw = request.body();
            String webhookId = ctx.credentials().get("webhookId").orElse("");
            if (webhookId.isBlank() || h.get("paypal-transmission-sig") == null) {
                log.warn("paypal webhook rejected: {}", webhookId.isBlank() ? "webhook id missing" : "no signature");
                throw signatureInvalid();
            }
            JsonNode evt;
            try {
                evt = PayPalJson.parseWebhookBody(new String(raw, StandardCharsets.UTF_8));
            } catch (RuntimeException e) {
                throw signatureInvalid();
            }
            boolean cert =
                    "cert".equalsIgnoreCase(ctx.setting("webhook-verification").orElse("api"));
            boolean ok = cert ? verifier(ctx).verify(h, raw, webhookId) : verifyByApi(ctx, h, raw, webhookId);
            if (!ok) {
                log.warn("paypal webhook signature invalid");
                throw signatureInvalid();
            }
            return PayPalJson.event(evt);
        }
    }

    private static SpiException signatureInvalid() {
        return SpiException.invalidRequest(
                PaymentReasons.WEBHOOK_SIGNATURE_INVALID, "paypal webhook signature invalid");
    }

    private PayPalWebhookVerifier verifier(CallContext ctx) {
        String hostsSetting = ctx.setting("cert-hosts").orElse("");
        List<String> hosts = hostsSetting.isBlank()
                ? DEFAULT_CERT_HOSTS
                : Arrays.stream(hostsSetting.split(","))
                        .map(String::trim)
                        .filter(s -> !s.isEmpty())
                        .toList();
        String trustPem = ctx.setting("cert-trust-pem").orElse("");
        String key = ctx.connection().connectionId() + "|" + hosts + "|" + trustPem.hashCode();
        return verifiers.computeIfAbsent(
                key,
                k -> new PayPalWebhookVerifier(
                        hosts,
                        trustPem,
                        uri -> {
                            HttpResponse<String> res = send(
                                    ctx,
                                    HttpRequest.newBuilder(uri)
                                            .timeout(readTimeout(ctx))
                                            .GET()
                                            .build(),
                                    "cert");
                            if (res.statusCode() >= 400) {
                                throw new IllegalStateException("cert download failed: " + res.statusCode());
                            }
                            return res.body().getBytes(StandardCharsets.ISO_8859_1);
                        },
                        "paypal.com"));
    }

    /**
     * POST /v1/notifications/verify-webhook-signature。webhook_event 用原始请求体逐字节拼入（重新序列化会改变字段顺序 / 数字格式，
     * PayPal 按原文计算 CRC32，验签必失败）。渠道不可用时抛 UNKNOWN_OUTCOME（web-hook 回 5xx，PayPal 稍后重投）。
     */
    boolean verifyByApi(CallContext ctx, Map<String, String> h, byte[] raw, String webhookId) {
        String req = "{\"auth_algo\":" + q(h.get("paypal-auth-algo"))
                + ",\"cert_url\":" + q(h.get("paypal-cert-url"))
                + ",\"transmission_id\":" + q(h.get("paypal-transmission-id"))
                + ",\"transmission_sig\":" + q(h.get("paypal-transmission-sig"))
                + ",\"transmission_time\":" + q(h.get("paypal-transmission-time"))
                + ",\"webhook_id\":" + q(webhookId)
                + ",\"webhook_event\":" + new String(raw, StandardCharsets.UTF_8) + "}";
        try {
            JsonNode r = call(ctx, "POST", "/v1/notifications/verify-webhook-signature", req, null);
            return "SUCCESS".equals(PayPalJson.text(r, "verification_status"));
        } catch (PayPalHttpException e) {
            if (e.status >= 400 && e.status < 500 && e.status != 401 && e.status != 429) {
                return false; // 请求不完整（缺头）等
            }
            throw fail("verify-webhook-signature", e);
        }
    }

    private static String q(String s) {
        return s == null ? "null" : PayPalJson.JSON.writeValueAsString(s);
    }

    // ---------------------------------------------------------------- 错误翻译

    SpiException fail(String op, PayPalHttpException e) {
        log.warn("paypal {} failed: status={} issue={}", op, e.status, e.issue);
        SpiException x = translate(e.status, e.issue);
        if (x.kind() == SpiException.Kind.AUTH_FAILED) {
            log.error("paypal authentication / permission failed: check the connection client-id / clientSecret");
        }
        return x;
    }

    /**
     * 渠道错误 → 契约错误分类：CAPTURE_FULLY_REFUNDED → BUSINESS_REJECTED（ALREADY_REFUNDED）；401 / 403 → AUTH_FAILED；429 → RATE_LIMITED；
     * 404 → INVALID_REQUEST（TOKEN_INVALID）；其余 4xx → INVALID_REQUEST（STATE）；5xx → UNKNOWN_OUTCOME。
     */
    static SpiException translate(int status, String issue) {
        if ("CAPTURE_FULLY_REFUNDED".equals(issue)) {
            return SpiException.businessRejected(PaymentReasons.ALREADY_REFUNDED, "paypal capture fully refunded");
        }
        if (status == 401 || status == 403) {
            return SpiException.authFailed("paypal authentication failed: " + status);
        }
        if (status == 429) {
            return SpiException.rateLimited("paypal rate limited", null);
        }
        if (status == 404) {
            return SpiException.invalidRequest(PaymentReasons.TOKEN_INVALID, "paypal object not found");
        }
        if (status >= 400 && status < 500) {
            return SpiException.invalidRequest(PaymentReasons.STATE, "paypal rejected the request: " + status);
        }
        return SpiException.unknownOutcome("paypal call failed: " + status, null);
    }
}
