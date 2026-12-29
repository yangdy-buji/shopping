package com.yuanyuan.plugin.paymentstripe;

import com.stripe.StripeClient;
import com.stripe.exception.AuthenticationException;
import com.stripe.exception.CardException;
import com.stripe.exception.InvalidRequestException;
import com.stripe.exception.RateLimitException;
import com.stripe.exception.SignatureVerificationException;
import com.stripe.exception.StripeException;
import com.stripe.model.BalanceTransaction;
import com.stripe.model.Event;
import com.stripe.model.PaymentIntent;
import com.stripe.model.StripeCollection;
import com.stripe.net.ApiResource;
import com.stripe.net.RequestOptions;
import com.stripe.net.Webhook;
import com.stripe.param.BalanceTransactionListParams;
import com.stripe.param.CustomerCreateParams;
import com.stripe.param.DisputeUpdateParams;
import com.stripe.param.EventListParams;
import com.stripe.param.PaymentIntentConfirmParams;
import com.stripe.param.PaymentIntentCreateParams;
import com.stripe.param.PaymentIntentRetrieveParams;
import com.stripe.param.RefundCreateParams;
import com.yuanyuan.pluginkit.PluginSettings;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.HealthStatus;
import com.yuanyuan.spi.ProviderDescriptor;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.payment.CaptureMode;
import com.yuanyuan.spi.payment.ConfirmRequest;
import com.yuanyuan.spi.payment.CreatePaymentRequest;
import com.yuanyuan.spi.payment.DisputeDetails;
import com.yuanyuan.spi.payment.DisputeEvidence;
import com.yuanyuan.spi.payment.DisputesPort;
import com.yuanyuan.spi.payment.EventPage;
import com.yuanyuan.spi.payment.FailReason;
import com.yuanyuan.spi.payment.FrontAction;
import com.yuanyuan.spi.payment.MethodPreview;
import com.yuanyuan.spi.payment.ParsedWebhook;
import com.yuanyuan.spi.payment.PaymentCapability;
import com.yuanyuan.spi.payment.PaymentDetails;
import com.yuanyuan.spi.payment.PaymentEvent;
import com.yuanyuan.spi.payment.PaymentOutcome;
import com.yuanyuan.spi.payment.PaymentProvider;
import com.yuanyuan.spi.payment.PaymentReasons;
import com.yuanyuan.spi.payment.PaymentsPort;
import com.yuanyuan.spi.payment.ReconciliationPort;
import com.yuanyuan.spi.payment.RefundOutcome;
import com.yuanyuan.spi.payment.RefundRequest;
import com.yuanyuan.spi.payment.RefundsPort;
import com.yuanyuan.spi.payment.SellerPayoutPort;
import com.yuanyuan.spi.payment.SettlementBatch;
import com.yuanyuan.spi.payment.SettlementLine;
import com.yuanyuan.spi.payment.SetupFutureUsage;
import com.yuanyuan.spi.payment.WalletOrder;
import com.yuanyuan.spi.payment.WalletOrderRequest;
import com.yuanyuan.spi.payment.WalletPort;
import com.yuanyuan.spi.payment.WebhookPort;
import com.yuanyuan.spi.payment.WebhookRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;

/**
 * Stripe 接入包（平台 SPI 计划 M5；支付页「Stripe 对接映射」）：移植自平台 channel-payment 的 {@code StripePaymentProvider}，请求形态逐项不变——
 * 请求用 SDK（stripe-java 34.0.0，包的私有依赖），响应读原始 JSON（{@link StripeJson}）。
 *
 * <ul>
 *   <li>连接凭证：{@code apiKey}、{@code webhookSecret}；参数：{@code base-url}、{@code connect-timeout-ms}（2000）、{@code read-timeout-ms}
 *       （10000）、{@code max-network-retries}（1）、{@code webhook-tolerance-seconds}（300）、{@code return-url}
 *   <li>SDK 客户端按「连接 + 密钥指纹 + 参数」缓存：不同连接各用各的账号，密钥轮换后自动换新客户端
 *   <li>幂等：建单 txnNo、确认 txnNo + 令牌哈希（已保存的卡 txnNo:saved）、退款 attemptNo、证据提交记录号、Customer {@code cus:} + payerRef
 *   <li>错误：401 / 403 → AUTH_FAILED；429 → RATE_LIMITED；已全额退款 → BUSINESS_REJECTED（ALREADY_REFUNDED）；对象不存在、确认令牌无效 →
 *       INVALID_REQUEST（TOKEN_INVALID）；其余 4xx → INVALID_REQUEST（STATE）；超时、5xx、2xx 空响应 → UNKNOWN_OUTCOME（请求可能已执行，平台走补偿）
 * </ul>
 */
public final class StripePaymentProvider implements PaymentProvider {

    private static final Logger log = LoggerFactory.getLogger(StripePaymentProvider.class);

    public static final String CODE = "stripe";

    /** 补拉最多翻页数（每页 100 条）：超过即截断，见 {@link Reconciliation#listEvents}。 */
    static final int MAX_EVENT_PAGES = 50;

    /** 日对账翻页上限（每页 100 条）：超过即报错，不用不完整的明细对账。 */
    static final int MAX_SETTLEMENT_PAGES = 100;

    static final Set<String> CAPABILITIES = Stream.of(
                    PaymentCapability.CARD,
                    PaymentCapability.APPLE_PAY,
                    PaymentCapability.GOOGLE_PAY,
                    PaymentCapability.SAVED_METHODS,
                    PaymentCapability.REFUND,
                    PaymentCapability.PARTIAL_REFUND,
                    PaymentCapability.DISPUTE_EVIDENCE,
                    PaymentCapability.DISPUTE_ACCEPT,
                    PaymentCapability.SETTLEMENT_REPORT,
                    PaymentCapability.EVENT_BACKFILL,
                    PaymentCapability.SELLER_PAYOUT)
            .map(Enum::name)
            .collect(Collectors.toUnmodifiableSet());

    /** Stripe dispute evidence 的文本字段白名单（文件类字段一期不传）。 */
    static final Set<String> EVIDENCE_FIELDS = Set.of(
            "access_activity_log",
            "billing_address",
            "cancellation_policy_disclosure",
            "cancellation_rebuttal",
            "customer_email_address",
            "customer_name",
            "customer_purchase_ip",
            "duplicate_charge_explanation",
            "product_description",
            "refund_policy_disclosure",
            "refund_refusal_explanation",
            "service_date",
            "shipping_address",
            "shipping_carrier",
            "shipping_date",
            "shipping_tracking_number",
            "uncategorized_text");

    private final Clock clock;
    private final Map<String, StripeClient> clients = new ConcurrentHashMap<>();
    private final Payments payments = new Payments();
    private final Refunds refunds = new Refunds();
    private final Disputes disputes = new Disputes();
    private final Reconciliation reconciliation = new Reconciliation();
    private final Wallet wallet = new Wallet();
    private final Webhooks webhooks = new Webhooks();
    private final StripeSellerPayouts sellerPayouts = new StripeSellerPayouts(this);

    /** ServiceLoader 用的无参构造。 */
    public StripePaymentProvider() {
        this(Clock.systemUTC());
    }

    StripePaymentProvider(Clock clock) {
        this.clock = clock;
    }

    @Override
    public ProviderDescriptor descriptor() {
        return new ProviderDescriptor(CODE, "Stripe", "1.0", CAPABILITIES);
    }

    /** API Key 已配置即 UP（不访问 Stripe；平台据此判断渠道已就绪）。 */
    @Override
    public HealthStatus health(CallContext ctx) {
        return ctx.credentials().get("apiKey").filter(k -> !k.isBlank()).isPresent()
                ? HealthStatus.up(clock.instant())
                : HealthStatus.down("apiKey missing", clock.instant());
    }

    @Override
    public WebhookPort webhooks() {
        return webhooks;
    }

    @Override
    public Map<String, String> clientConfig(CallContext ctx) {
        return Map.of();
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

    @Override
    public Optional<SellerPayoutPort> sellerPayouts() {
        return Optional.of(sellerPayouts);
    }

    // ---------------------------------------------------------------- 收款

    final class Payments implements PaymentsPort {

        @Override
        public PaymentOutcome create(CallContext ctx, CreatePaymentRequest cmd) {
            PaymentIntentCreateParams.Builder b = PaymentIntentCreateParams.builder()
                    .setAmount(StripeJson.toMinor(cmd.amount()))
                    .setCurrency(cmd.amount().currency().getCurrencyCode().toLowerCase(Locale.ROOT))
                    .addAllowedPaymentMethodType(PaymentIntentCreateParams.AllowedPaymentMethodType.CARD)
                    .setCaptureMethod(
                            cmd.captureMode() == CaptureMode.MANUAL
                                    ? PaymentIntentCreateParams.CaptureMethod.MANUAL
                                    : PaymentIntentCreateParams.CaptureMethod.AUTOMATIC)
                    .putMetadata("pay_no", cmd.payNo())
                    .putMetadata("txn_no", cmd.txnNo());
            if (cmd.metadata() != null) {
                b.putAllMetadata(cmd.metadata());
            }
            if (cmd.transferGroup() != null) {
                b.setTransferGroup(cmd.transferGroup());
            }
            if (cmd.statementDescriptor() != null) {
                b.setStatementDescriptorSuffix(cmd.statementDescriptor());
            }
            if (cmd.channelCustomerId() != null) {
                b.setCustomer(cmd.channelCustomerId());
            }
            if (cmd.channelPaymentMethodId() != null) {
                b.setPaymentMethod(cmd.channelPaymentMethodId());
            }
            if (cmd.setupFutureUsage() != null) {
                b.setSetupFutureUsage(
                        cmd.setupFutureUsage() == SetupFutureUsage.OFF_SESSION
                                ? PaymentIntentCreateParams.SetupFutureUsage.OFF_SESSION
                                : PaymentIntentCreateParams.SetupFutureUsage.ON_SESSION);
            }
            PaymentIntent pi = call(() -> client(ctx).v1().paymentIntents().create(b.build(), idem(cmd.txnNo())));
            return StripeJson.paymentResult(json(pi));
        }

        @Override
        public MethodPreview inspect(CallContext ctx, String confirmationToken) {
            if (confirmationToken == null || confirmationToken.isBlank()) {
                throw SpiException.invalidRequest(PaymentReasons.TOKEN_INVALID, "confirmation token is blank");
            }
            return StripeJson.confirmationTokenPreview(
                    json(call(() -> client(ctx).v1().confirmationTokens().retrieve(confirmationToken))));
        }

        @Override
        public PaymentOutcome confirm(CallContext ctx, ConfirmRequest cmd) {
            PaymentIntentConfirmParams.Builder b = PaymentIntentConfirmParams.builder();
            boolean saved =
                    cmd.confirmationToken() == null || cmd.confirmationToken().isBlank();
            if (!saved) {
                b.setConfirmationToken(cmd.confirmationToken());
            }
            String returnUrl = ctx.setting("return-url").orElse("");
            if (!returnUrl.isBlank()) {
                b.setReturnUrl(returnUrl);
            }
            // 已保存的卡：PaymentIntent 创建时已带 customer 与 payment_method，直接确认
            String key = saved
                    ? cmd.txnNo() + ":saved"
                    : cmd.txnNo() + ":" + sha256Hex(cmd.confirmationToken()).substring(0, 16);
            StripeClient client = client(ctx);
            try {
                PaymentIntent pi = client.v1().paymentIntents().confirm(cmd.channelPaymentId(), b.build(), idem(key));
                return StripeJson.paymentResult(json(pi));
            } catch (CardException e) {
                // 卡被拒：Stripe 以 402 返回，PaymentIntent 回到 requires_payment_method，可换卡再确认
                String code = e.getDeclineCode() != null ? e.getDeclineCode() : e.getCode();
                return new PaymentOutcome.Failed(
                        cmd.channelPaymentId(),
                        FrontAction.none(),
                        code,
                        StripeJson.failReason(code) == FailReason.UNKNOWN
                                ? FailReason.CARD_DECLINED
                                : StripeJson.failReason(code));
            } catch (StripeException e) {
                throw translate(e);
            } catch (NullPointerException e) {
                throw malformedResponse(e);
            }
        }

        @Override
        public PaymentDetails query(CallContext ctx, String channelPaymentId) {
            // latest_charge.balance_transaction 取收款手续费；payment_method 取保存卡所需的品牌、尾号与有效期
            PaymentIntentRetrieveParams params = PaymentIntentRetrieveParams.builder()
                    .addExpand("latest_charge.balance_transaction")
                    .addExpand("payment_method")
                    .build();
            PaymentIntent pi = call(
                    () -> client(ctx).v1().paymentIntents().retrieve(channelPaymentId, params, (RequestOptions) null));
            return StripeJson.queryResult(json(pi));
        }

        @Override
        public void cancel(CallContext ctx, String channelPaymentId) {
            call(() -> client(ctx).v1().paymentIntents().cancel(channelPaymentId));
        }
    }

    // ---------------------------------------------------------------- 退款

    final class Refunds implements RefundsPort {

        @Override
        public RefundOutcome refund(CallContext ctx, RefundRequest cmd) {
            RefundCreateParams.Builder b = RefundCreateParams.builder()
                    .setPaymentIntent(cmd.channelPaymentId())
                    .setAmount(StripeJson.toMinor(cmd.amount()))
                    .putMetadata("refund_no", cmd.refundNo())
                    .putMetadata("attempt_no", cmd.attemptNo());
            if (cmd.metadata() != null) {
                b.putAllMetadata(cmd.metadata());
            }
            return StripeJson.refundResult(json(
                    call(() -> client(ctx).v1().refunds().create(b.build(), idem(cmd.attemptNo())))));
        }

        @Override
        public RefundOutcome query(CallContext ctx, String channelRefundId) {
            return StripeJson.refundResult(
                    json(call(() -> client(ctx).v1().refunds().retrieve(channelRefundId))));
        }
    }

    // ---------------------------------------------------------------- 拒付

    final class Disputes implements DisputesPort {

        @Override
        public DisputeDetails query(CallContext ctx, String channelDisputeId) {
            return StripeJson.disputeResult(
                    json(call(() -> client(ctx).v1().disputes().retrieve(channelDisputeId))));
        }

        /** 证据只传文本字段白名单，submit = true 时立即提交给发卡行。证据可能含收件人姓名与地址：只发给渠道，不写日志。 */
        @Override
        public DisputeDetails submitEvidence(CallContext ctx, DisputeEvidence cmd) {
            DisputeUpdateParams.Evidence.Builder ev = DisputeUpdateParams.Evidence.builder();
            if (cmd.fields() != null) {
                cmd.fields().forEach((k, v) -> {
                    if (k != null && v != null && !v.isBlank() && EVIDENCE_FIELDS.contains(k)) {
                        ev.putExtraParam(k, v);
                    }
                });
            }
            DisputeUpdateParams params = DisputeUpdateParams.builder()
                    .setEvidence(ev.build())
                    .setSubmit(cmd.submit())
                    .build();
            return StripeJson.disputeResult(json(call(() ->
                    client(ctx).v1().disputes().update(cmd.channelDisputeId(), params, idem(cmd.idempotencyKey())))));
        }

        @Override
        public DisputeDetails accept(CallContext ctx, String channelDisputeId) {
            return StripeJson.disputeResult(
                    json(call(() -> client(ctx).v1().disputes().close(channelDisputeId))));
        }
    }

    // ---------------------------------------------------------------- 对账

    final class Reconciliation implements ReconciliationPort {

        /** 按 UTC 日 [day, day + 1) 的 created 翻页拉取 Balance Transactions（展开 data.source）；超过翻页上限抛 RETRYABLE。 */
        @Override
        public SettlementBatch fetchSettlement(CallContext ctx, LocalDate day) {
            long from = day.atStartOfDay(ZoneOffset.UTC).toEpochSecond();
            long to = day.plusDays(1).atStartOfDay(ZoneOffset.UTC).toEpochSecond();
            List<SettlementLine> lines = new ArrayList<>();
            String after = null;
            StripeClient client = client(ctx);
            for (int page = 0; page < MAX_SETTLEMENT_PAGES; page++) {
                BalanceTransactionListParams.Builder b = BalanceTransactionListParams.builder()
                        .setLimit(100L)
                        .addExpand("data.source")
                        .setCreated(BalanceTransactionListParams.Created.builder()
                                .setGte(from)
                                .setLt(to)
                                .build());
                if (after != null) {
                    b.setStartingAfter(after);
                }
                BalanceTransactionListParams params = b.build();
                StripeCollection<BalanceTransaction> col =
                        call(() -> client.v1().balanceTransactions().list(params));
                JsonNode body = StripeJson.parse(col.getLastResponse().body());
                JsonNode data = body.path("data");
                for (JsonNode bt : data) {
                    lines.add(StripeJson.settlementLine(bt));
                    after = StripeJson.text(bt, "id");
                }
                if (!body.path("has_more").asBoolean(false) || data.isEmpty()) {
                    return new SettlementBatch(day, lines);
                }
            }
            log.error(
                    "stripe settlement for {} exceeds {} pages; refusing to reconcile a partial batch",
                    day,
                    MAX_SETTLEMENT_PAGES);
            throw SpiException.retryable("stripe settlement exceeds " + MAX_SETTLEMENT_PAGES + " pages");
        }

        /**
         * 补拉：Stripe 事件列表按创建时间倒序，截断丢掉的是窗口里最早的那批事件。补拉每小时一次、窗口 2 小时，正常远不到 5000 条；
         * 截断时置 {@link EventPage#truncated()}，由平台打点告警。
         */
        @Override
        public EventPage listEvents(CallContext ctx, Instant since) {
            List<PaymentEvent> out = new ArrayList<>();
            String after = null;
            boolean hasMore = false;
            StripeClient client = client(ctx);
            for (int page = 0; page < MAX_EVENT_PAGES; page++) {
                EventListParams.Builder b = EventListParams.builder()
                        .setLimit(100L)
                        .setCreated(EventListParams.Created.builder()
                                .setGte(since.getEpochSecond())
                                .build());
                if (after != null) {
                    b.setStartingAfter(after);
                }
                EventListParams params = b.build();
                StripeCollection<Event> col = call(() -> client.v1().events().list(params));
                JsonNode body = StripeJson.parse(col.getLastResponse().body());
                JsonNode data = body.path("data");
                for (JsonNode evt : data) {
                    ParsedWebhook p = StripeJson.event(evt);
                    if (p.event() != null) {
                        out.add(p.event());
                    }
                    after = StripeJson.text(evt, "id");
                }
                hasMore = body.path("has_more").asBoolean(false) && !data.isEmpty();
                if (!hasMore) {
                    break;
                }
            }
            if (hasMore) {
                log.error(
                        "stripe event backfill truncated at {} pages ({} events): the oldest events since {} were not fetched",
                        MAX_EVENT_PAGES,
                        out.size(),
                        since);
            }
            return new EventPage(out, hasMore);
        }
    }

    // ---------------------------------------------------------------- 已保存的卡

    final class Wallet implements WalletPort {

        @Override
        public WalletOrder createWalletOrder(CallContext ctx, WalletOrderRequest request) {
            throw SpiException.unsupported("createWalletOrder");
        }

        @Override
        public WalletOrder queryWalletOrder(CallContext ctx, String channelOrderId) {
            throw SpiException.unsupported("queryWalletOrder");
        }

        /** 建 Customer：不传邮箱、姓名等个人信息，metadata 只放 payer_ref；Idempotency-Key = "cus:" + payerRef。 */
        @Override
        public String ensureCustomer(CallContext ctx, String payerRef) {
            CustomerCreateParams params = CustomerCreateParams.builder()
                    .putMetadata("payer_ref", payerRef)
                    .build();
            return StripeJson.text(
                    json(call(() -> client(ctx).v1().customers().create(params, idem("cus:" + payerRef)))), "id");
        }

        /** 解除已保存的卡：已解除或不存在（resource_missing / 状态不符）视为成功。 */
        @Override
        public void detachPaymentMethod(CallContext ctx, String channelPaymentMethodId) {
            try {
                call(() -> client(ctx).v1().paymentMethods().detach(channelPaymentMethodId));
            } catch (SpiException e) {
                if (e.kind() == SpiException.Kind.INVALID_REQUEST
                        && e.reasonCode()
                                .filter(r -> r.equals(PaymentReasons.TOKEN_INVALID) || r.equals(PaymentReasons.STATE))
                                .isPresent()) {
                    return;
                }
                throw e;
            }
        }
    }

    // ---------------------------------------------------------------- webhook

    final class Webhooks implements WebhookPort {

        @Override
        public ParsedWebhook parse(CallContext ctx, WebhookRequest request) {
            String secret = ctx.credentials().get("webhookSecret").orElse(null);
            String sig = request.headers().get("stripe-signature");
            String payload = new String(request.body(), StandardCharsets.UTF_8);
            if (secret == null || secret.isBlank() || sig == null || sig.isBlank()) {
                // 未配置 webhook 密钥时一律拒绝（fail closed）
                log.warn(
                        "stripe webhook rejected: {}",
                        secret == null || secret.isBlank() ? "secret missing" : "no signature");
                throw signatureInvalid();
            }
            long tolerance = PluginSettings.longValue(ctx, "webhook-tolerance-seconds", 300);
            try {
                Webhook.Signature.verifyHeader(payload, sig, secret, tolerance);
            } catch (SignatureVerificationException e) {
                log.warn("stripe webhook signature invalid");
                throw signatureInvalid();
            }
            JsonNode evt;
            try {
                evt = StripeJson.parse(payload);
            } catch (RuntimeException e) {
                throw signatureInvalid();
            }
            return StripeJson.event(evt);
        }
    }

    private static SpiException signatureInvalid() {
        return SpiException.invalidRequest(
                PaymentReasons.WEBHOOK_SIGNATURE_INVALID, "stripe webhook signature invalid");
    }

    // ---------------------------------------------------------------- 客户端与工具

    /** 按连接取 SDK 客户端；密钥为空抛 AUTH_FAILED（平台在调用前已按 health 判掉未就绪的连接）。 */
    StripeClient client(CallContext ctx) {
        String apiKey =
                ctx.credentials().get("apiKey").filter(k -> !k.isBlank()).orElse(null);
        if (apiKey == null) {
            log.error(
                    "stripe api key is not configured for connection {}",
                    ctx.connection().connectionId());
            throw SpiException.authFailed("stripe apiKey missing");
        }
        String baseUrl = PluginSettings.nonBlank(ctx, "base-url").orElse("https://api.stripe.com");
        int connectTimeout = (int) PluginSettings.longValue(ctx, "connect-timeout-ms", 2000);
        int readTimeout = (int) PluginSettings.longValue(ctx, "read-timeout-ms", 10000);
        int retries = (int) PluginSettings.longValue(ctx, "max-network-retries", 1);
        String key = ctx.connection().connectionId() + "|" + sha256Hex(apiKey) + "|" + baseUrl + "|" + connectTimeout
                + "|" + readTimeout + "|" + retries;
        return clients.computeIfAbsent(key, k -> {
            // 同一连接只留最新的客户端（密钥轮换后旧客户端作废）
            clients.keySet().removeIf(old -> old.startsWith(ctx.connection().connectionId() + "|"));
            return StripeClient.builder()
                    .setApiKey(apiKey)
                    .setApiBase(baseUrl)
                    .setConnectTimeout(connectTimeout)
                    .setReadTimeout(readTimeout)
                    .setMaxNetworkRetries(retries)
                    .build();
        });
    }

    static RequestOptions idem(String key) {
        return RequestOptions.builder().setIdempotencyKey(key).build();
    }

    private static JsonNode json(ApiResource r) {
        return StripeJson.parse(r.getLastResponse().body());
    }

    @FunctionalInterface
    interface StripeCall<T> {
        T get() throws StripeException;
    }

    static <T> T call(StripeCall<T> c) {
        try {
            return c.get();
        } catch (StripeException e) {
            throw translate(e);
        } catch (NullPointerException e) {
            throw malformedResponse(e);
        }
    }

    /**
     * 渠道返回 2xx 但响应体为空或不是 JSON：SDK 反序列化得到空对象后抛 NPE。请求可能已被执行，结果未知（平台按 UNAVAILABLE 走补偿）。
     * 只包 SDK 调用，不吞本地逻辑的空指针；日志不带响应内容。
     */
    static SpiException malformedResponse(RuntimeException e) {
        log.warn(
                "stripe returned an empty or malformed response: {}",
                e.getClass().getSimpleName());
        return SpiException.unknownOutcome("stripe returned an empty or malformed response", null);
    }

    /**
     * 渠道错误 → 契约错误分类（日志只记 code 与 request id，不把渠道原文透传）。
     *
     * <ul>
     *   <li>InvalidRequestException：charge_already_refunded → BUSINESS_REJECTED（ALREADY_REFUNDED）；payment_intent_unexpected_state →
     *       INVALID_REQUEST（STATE）；resource_missing、confirmation_token* → INVALID_REQUEST（TOKEN_INVALID）；其余 4xx → STATE；非 4xx → UNKNOWN_OUTCOME
     *   <li>AuthenticationException（401 / 403）→ AUTH_FAILED；RateLimitException（429）→ RATE_LIMITED：请求都未被执行
     *   <li>其余（网络超时、5xx）→ UNKNOWN_OUTCOME：请求可能已到达渠道，平台以同一幂等键重发或查询
     * </ul>
     */
    static SpiException translate(StripeException e) {
        log.warn(
                "stripe call failed: status={} code={} requestId={} type={}",
                e.getStatusCode(),
                e.getCode(),
                e.getRequestId(),
                e.getClass().getSimpleName());
        return switch (e) {
            case InvalidRequestException ire -> invalidRequest(ire);
            case AuthenticationException _ -> {
                log.error(
                        "stripe authentication / permission failed: check the connection apiKey (requestId={})",
                        e.getRequestId());
                yield SpiException.authFailed("stripe authentication failed");
            }
            case RateLimitException _ -> SpiException.rateLimited("stripe rate limited", null);
            default ->
                SpiException.unknownOutcome(
                        "stripe call failed: " + e.getClass().getSimpleName(), null);
        };
    }

    private static SpiException invalidRequest(InvalidRequestException e) {
        String code = e.getCode();
        if ("charge_already_refunded".equals(code)) {
            return SpiException.businessRejected(PaymentReasons.ALREADY_REFUNDED, "stripe charge already refunded");
        }
        if ("payment_intent_unexpected_state".equals(code)) {
            return SpiException.invalidRequest(PaymentReasons.STATE, "stripe payment intent unexpected state");
        }
        if ("resource_missing".equals(code) || code != null && code.startsWith("confirmation_token")) {
            return SpiException.invalidRequest(PaymentReasons.TOKEN_INVALID, "stripe object missing or token invalid");
        }
        Integer status = e.getStatusCode();
        return status != null && status >= 400 && status < 500
                ? SpiException.invalidRequest(PaymentReasons.STATE, "stripe rejected the request: " + status)
                : SpiException.unknownOutcome("stripe invalid request without 4xx status", null);
    }

    static String sha256Hex(String s) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
