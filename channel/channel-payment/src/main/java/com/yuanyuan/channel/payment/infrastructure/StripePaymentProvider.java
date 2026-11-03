package com.yuanyuan.channel.payment.infrastructure;

import com.stripe.StripeClient;
import com.stripe.exception.AuthenticationException;
import com.stripe.exception.CardException;
import com.stripe.exception.InvalidRequestException;
import com.stripe.exception.RateLimitException;
import com.stripe.exception.SignatureVerificationException;
import com.stripe.exception.StripeException;
import com.stripe.model.Event;
import com.stripe.model.PaymentIntent;
import com.stripe.model.StripeCollection;
import com.stripe.net.ApiResource;
import com.stripe.net.RequestOptions;
import com.stripe.net.Webhook;
import com.stripe.param.DisputeUpdateParams;
import com.stripe.param.EventListParams;
import com.stripe.param.PaymentIntentConfirmParams;
import com.stripe.param.PaymentIntentCreateParams;
import com.stripe.param.PaymentIntentRetrieveParams;
import com.stripe.param.RefundCreateParams;
import com.yuanyuan.channel.payment.api.CaptureMode;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelConfirmCommand;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelCreatePaymentCommand;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelEventView;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelPaymentQueryResult;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelPaymentResult;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelRefundCommand;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelRefundResult;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.DisputeEvidenceCommand;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.DisputeQueryResult;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.FrontAction;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.PaymentMethodPreview;
import com.yuanyuan.channel.payment.api.ChannelPaymentError;
import com.yuanyuan.channel.payment.api.ChannelStatus;
import com.yuanyuan.channel.payment.api.FailReason;
import com.yuanyuan.channel.payment.api.SetupFutureUsage;
import com.yuanyuan.channel.payment.domain.PaymentProvider;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.crypto.Hashes;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;

/**
 * Stripe 渠道（支付“Stripe 对接映射”）：唯一依赖 Stripe SDK 的地方。请求用 SDK（固定版本 34.0.0），响应读原始 JSON（{@link StripeJson}）。
 *
 * <ul>
 *   <li>先收集、后创建：createPayment 只创建 PaymentIntent（不确认），confirm 用前端 Payment Element 生成的 ConfirmationToken 确认
 *   <li>支付方式：Stripe 当前 API 用 allowed_payment_method_types，Apple Pay / Google Pay 是 card 的钱包形态，不是独立类型——
 *       一期只传 card（设计“显式限定 card、apple_pay、google_pay”，变更 #60）
 *   <li>幂等：创建用 txnNo、确认用 txnNo + 令牌哈希、退款用 attemptNo 作 Idempotency-Key；网络重试由 SDK 带同一键执行
 *   <li>base URL 可配置：dev / 测试指向 stripe-mock，生产为 api.stripe.com；API Key 为空时调用即报渠道不可用（启动不失败）
 * </ul>
 */
class StripePaymentProvider implements PaymentProvider {

    private static final Logger log = LoggerFactory.getLogger(StripePaymentProvider.class);

    /** 补拉最多翻页数（每页 100 条）：超过即截断，见 {@link #listEvents}。 */
    static final int MAX_EVENT_PAGES = 50;

    private final StripeProperties props;
    /** 可为空（单测不注册指标）。 */
    private final MeterRegistry meters;

    private volatile StripeClient client;

    StripePaymentProvider(StripeProperties props) {
        this(props, null);
    }

    StripePaymentProvider(StripeProperties props, MeterRegistry meters) {
        this.props = props;
        this.meters = meters;
    }

    @Override
    public String code() {
        return StripeJson.PROVIDER;
    }

    private StripeClient client() {
        StripeClient c = client;
        if (c == null) {
            if (props.apiKey() == null || props.apiKey().isBlank()) {
                log.error("stripe api key is not configured (shop.channel.stripe.api-key)");
                throw new BizException(ChannelPaymentError.CHANNEL_PAYMENT_UNAVAILABLE);
            }
            synchronized (this) {
                if (client == null) {
                    client = StripeClient.builder()
                            .setApiKey(props.apiKey())
                            .setApiBase(props.baseUrl())
                            .setConnectTimeout(props.connectTimeoutMs())
                            .setReadTimeout(props.readTimeoutMs())
                            .setMaxNetworkRetries(props.maxNetworkRetries())
                            .build();
                }
                c = client;
            }
        }
        return c;
    }

    @Override
    public ChannelPaymentResult createPayment(ChannelCreatePaymentCommand cmd) {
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
        PaymentIntent pi = call(() -> client().v1().paymentIntents().create(b.build(), idem(cmd.txnNo())));
        return StripeJson.paymentResult(json(pi));
    }

    @Override
    public PaymentMethodPreview inspect(String confirmationToken) {
        if (confirmationToken == null || confirmationToken.isBlank()) {
            throw new BizException(ChannelPaymentError.CHANNEL_PAYMENT_TOKEN_INVALID);
        }
        return StripeJson.confirmationTokenPreview(
                json(call(() -> client().v1().confirmationTokens().retrieve(confirmationToken))));
    }

    @Override
    public ChannelPaymentResult confirm(ChannelConfirmCommand cmd) {
        PaymentIntentConfirmParams.Builder b =
                PaymentIntentConfirmParams.builder().setConfirmationToken(cmd.confirmationToken());
        if (props.returnUrl() != null && !props.returnUrl().isBlank()) {
            b.setReturnUrl(props.returnUrl());
        }
        String key =
                cmd.txnNo() + ":" + Hashes.sha256Hex(cmd.confirmationToken()).substring(0, 16);
        try {
            PaymentIntent pi = client().v1().paymentIntents().confirm(cmd.channelPaymentId(), b.build(), idem(key));
            return StripeJson.paymentResult(json(pi));
        } catch (CardException e) {
            // 卡被拒：Stripe 以 402 返回，PaymentIntent 回到 requires_payment_method，可换卡再确认
            String code = e.getDeclineCode() != null ? e.getDeclineCode() : e.getCode();
            return new ChannelPaymentResult(
                    cmd.channelPaymentId(),
                    ChannelStatus.FAILED,
                    new FrontAction(FrontAction.Type.NONE, null),
                    code,
                    StripeJson.failReason(code) == FailReason.UNKNOWN
                            ? FailReason.CARD_DECLINED
                            : StripeJson.failReason(code));
        } catch (StripeException e) {
            throw fail(e);
        }
    }

    @Override
    public ChannelPaymentQueryResult queryPayment(String channelPaymentId) {
        PaymentIntentRetrieveParams params = PaymentIntentRetrieveParams.builder()
                .addExpand("latest_charge")
                .addExpand("payment_method")
                .build();
        PaymentIntent pi =
                call(() -> client().v1().paymentIntents().retrieve(channelPaymentId, params, (RequestOptions) null));
        return StripeJson.queryResult(json(pi));
    }

    @Override
    public void cancelPayment(String channelPaymentId) {
        call(() -> client().v1().paymentIntents().cancel(channelPaymentId));
    }

    @Override
    public ChannelRefundResult refund(ChannelRefundCommand cmd) {
        RefundCreateParams.Builder b = RefundCreateParams.builder()
                .setPaymentIntent(cmd.channelPaymentId())
                .setAmount(StripeJson.toMinor(cmd.amount()))
                .putMetadata("refund_no", cmd.refundNo())
                .putMetadata("attempt_no", cmd.attemptNo());
        if (cmd.metadata() != null) {
            b.putAllMetadata(cmd.metadata());
        }
        return StripeJson.refundResult(json(
                call(() -> client().v1().refunds().create(b.build(), idem(cmd.attemptNo())))));
    }

    @Override
    public ChannelRefundResult queryRefund(String channelRefundId) {
        return StripeJson.refundResult(json(call(() -> client().v1().refunds().retrieve(channelRefundId))));
    }

    @Override
    public List<ChannelEventView> listEvents(Instant since) {
        List<ChannelEventView> out = new ArrayList<>();
        String after = null;
        boolean hasMore = false;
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
            StripeCollection<Event> col = call(() -> client().v1().events().list(params));
            JsonNode body = StripeJson.parse(col.getLastResponse().body());
            JsonNode data = body.path("data");
            for (JsonNode evt : data) {
                PaymentProvider.ParsedWebhook p = StripeJson.event(evt);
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
            // Stripe 事件列表按创建时间倒序：截断丢掉的是窗口里最早的那批事件。补拉每小时一次、窗口 2 小时，
            // 正常量级远不到 5000 条；出现即说明事件量异常（或窗口过大），告警后人工缩小窗口重放或查 webhook 投递
            log.error(
                    "stripe event backfill truncated at {} pages ({} events): the oldest events since {} were not fetched",
                    MAX_EVENT_PAGES,
                    out.size(),
                    since);
            if (meters != null) {
                meters.counter("shop_payment_event_backfill_truncated", "provider", StripeJson.PROVIDER)
                        .increment();
            }
        }
        return out;
    }

    @Override
    public DisputeQueryResult queryDispute(String channelDisputeId) {
        return StripeJson.disputeResult(json(call(() -> client().v1().disputes().retrieve(channelDisputeId))));
    }

    /**
     * 证据只传文本字段（DisputeUpdateParams.Evidence 的同名参数），submit = true 时立即提交给发卡行（之后不可再改）。
     * 证据可能含收件人姓名与地址：只发给渠道，不写日志。
     */
    @Override
    public DisputeQueryResult submitDisputeEvidence(DisputeEvidenceCommand cmd) {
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
        return StripeJson.disputeResult(json(call(
                () -> client().v1().disputes().update(cmd.channelDisputeId(), params, idem(cmd.idempotencyKey())))));
    }

    @Override
    public DisputeQueryResult acceptDispute(String channelDisputeId) {
        return StripeJson.disputeResult(json(call(() -> client().v1().disputes().close(channelDisputeId))));
    }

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

    @Override
    public ParsedWebhook parseWebhook(Map<String, String> headers, byte[] body) {
        String secret = props.webhookSecret();
        String sig = headers == null ? null : headers.get("stripe-signature");
        String payload = new String(body == null ? new byte[0] : body, StandardCharsets.UTF_8);
        if (secret == null || secret.isBlank() || sig == null || sig.isBlank()) {
            // 未配置 webhook 密钥时一律拒绝（fail closed）
            log.warn(
                    "stripe webhook rejected: {}",
                    secret == null || secret.isBlank() ? "secret missing" : "no signature");
            throw new BizException(ChannelPaymentError.CHANNEL_PAYMENT_WEBHOOK_SIGNATURE_INVALID);
        }
        try {
            Webhook.Signature.verifyHeader(payload, sig, secret, props.webhookToleranceSeconds());
        } catch (SignatureVerificationException e) {
            log.warn("stripe webhook signature invalid");
            throw new BizException(ChannelPaymentError.CHANNEL_PAYMENT_WEBHOOK_SIGNATURE_INVALID);
        }
        JsonNode evt;
        try {
            evt = StripeJson.parse(payload);
        } catch (RuntimeException e) {
            throw new BizException(ChannelPaymentError.CHANNEL_PAYMENT_WEBHOOK_SIGNATURE_INVALID);
        }
        return StripeJson.event(evt);
    }

    // ---------- 工具 ----------

    private static RequestOptions idem(String key) {
        return RequestOptions.builder().setIdempotencyKey(key).build();
    }

    private static JsonNode json(ApiResource r) {
        return StripeJson.parse(r.getLastResponse().body());
    }

    @FunctionalInterface
    interface StripeCall<T> {
        T get() throws StripeException;
    }

    private <T> T call(StripeCall<T> c) {
        try {
            return c.get();
        } catch (StripeException e) {
            throw fail(e);
        }
    }

    /**
     * 翻译渠道错误并计数：鉴权失败与限流单独计（shop_payment_channel_errors_total{kind}），鉴权失败触发 P1 告警
     * （所有渠道调用都会失败，见 docs/runbook/incidents.md“支付渠道故障”）。
     */
    private BizException fail(StripeException e) {
        BizException b = translate(e);
        String kind = switch (ChannelPaymentError.valueOf(b.code())) {
            case CHANNEL_PAYMENT_AUTH_FAILED -> "auth";
            case CHANNEL_PAYMENT_RATE_LIMITED -> "rate_limited";
            case CHANNEL_PAYMENT_UNAVAILABLE -> "unavailable";
            default -> null;
        };
        if (kind != null && meters != null) {
            meters.counter("shop_payment_channel_errors", "provider", StripeJson.PROVIDER, "kind", kind)
                    .increment();
        }
        if ("auth".equals(kind)) {
            log.error(
                    "stripe authentication / permission failed: check shop.channel.stripe.api-key (requestId={})",
                    e.getRequestId());
        }
        return b;
    }

    /**
     * 渠道错误 → 渠道错误码；不把渠道原文透传给调用方（日志只记 code 与 request id）。
     *
     * <ul>
     *   <li>参数 / 状态类（InvalidRequestException）：PaymentIntent 状态不符 → STATE；已全额退款 → ALREADY_REFUNDED（不能当退款失败释放额度）；
     *       资源不存在、确认令牌无效 → TOKEN_INVALID；其余 4xx → STATE（调用方据此刷新状态或判定失败）
     *   <li>鉴权 / 权限失败（401 / 403）→ AUTH_FAILED（配置故障，P1 告警）；限流（429）→ RATE_LIMITED；二者请求都未被执行，按暂时性错误退避重试
     *   <li>其余（网络超时 ApiConnectionException、5xx 等）→ UNAVAILABLE：请求可能已到达渠道，调用方保持处理中，
     *       由兜底任务以同一 Idempotency-Key 重发或查询（支付“渠道调用失败”）
     * </ul>
     */
    static BizException translate(StripeException e) {
        log.warn(
                "stripe call failed: status={} code={} requestId={} type={}",
                e.getStatusCode(),
                e.getCode(),
                e.getRequestId(),
                e.getClass().getSimpleName());
        ChannelPaymentError error = switch (e) {
            case InvalidRequestException ire -> invalidRequest(ire);
            case AuthenticationException _ -> ChannelPaymentError.CHANNEL_PAYMENT_AUTH_FAILED;
            case RateLimitException _ -> ChannelPaymentError.CHANNEL_PAYMENT_RATE_LIMITED;
            default -> ChannelPaymentError.CHANNEL_PAYMENT_UNAVAILABLE;
        };
        return new BizException(error);
    }

    private static ChannelPaymentError invalidRequest(InvalidRequestException e) {
        String code = e.getCode();
        if ("charge_already_refunded".equals(code)) {
            return ChannelPaymentError.CHANNEL_PAYMENT_ALREADY_REFUNDED;
        }
        if ("payment_intent_unexpected_state".equals(code)) {
            return ChannelPaymentError.CHANNEL_PAYMENT_STATE;
        }
        if ("resource_missing".equals(code) || code != null && code.startsWith("confirmation_token")) {
            return ChannelPaymentError.CHANNEL_PAYMENT_TOKEN_INVALID;
        }
        Integer status = e.getStatusCode();
        return status != null && status >= 400 && status < 500
                ? ChannelPaymentError.CHANNEL_PAYMENT_STATE
                : ChannelPaymentError.CHANNEL_PAYMENT_UNAVAILABLE;
    }
}
