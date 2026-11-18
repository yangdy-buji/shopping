package com.yuanyuan.channel.payment.infrastructure.legacy;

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
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.SettlementBatchView;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.SettlementLineView;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.WalletOrderCommand;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.WalletOrderView;
import com.yuanyuan.channel.payment.api.ChannelPaymentError;
import com.yuanyuan.channel.payment.api.ChannelStatus;
import com.yuanyuan.channel.payment.api.RefundChannelStatus;
import com.yuanyuan.channel.payment.domain.PaymentProvider;
import com.yuanyuan.common.BizException;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * PayPal 直连渠道（支付“PayPal 渠道（一期，直连）”；迭代 5 切片 5E）：Checkout Orders v2 + Payments v2 REST，唯一调用 PayPal API 的类，
 * 不用 PayPal SDK（RestClient + 原始 JSON，见 {@link PayPalJson}）。
 *
 * <ul>
 *   <li>鉴权：OAuth2 client_credentials 取 access token，缓存到过期前 5 分钟；401 时刷新一次重试
 *   <li>先建单、买家批准、再扣款：{@link #createWalletOrder}（落单前，intent = CAPTURE，custom_id = 付款方绑定标识）→ 买家在 PayPal 批准
 *       → payment 落单后 {@link #queryWalletOrder} 核对状态、金额与绑定 → {@link #confirm} capture（PayPal-Request-Id = txnNo）
 *   <li>幂等：建单 requestId、capture txnNo、退款 attemptNo 作 PayPal-Request-Id
 *   <li>关单：未 capture 的订单无法作废（PayPal 订单 3 小时后自动过期），{@link #cancelPayment} 只确认未扣款；已扣款抛 STATE
 *   <li>webhook：默认调 verify-webhook-signature（原始请求体逐字节拼入，避免重新序列化导致验签失败）；cert 模式本地验签
 * </ul>
 * 日志只记状态码、issue 与 debug id，不记请求 / 响应体（付款人姓名、邮箱属于个人信息）。
 */
class PayPalPaymentProvider implements PaymentProvider {

    private static final Logger log = LoggerFactory.getLogger(PayPalPaymentProvider.class);

    /** 补拉最多翻页数（每页 300 条）。 */
    static final int MAX_EVENT_PAGES = 50;
    /** 对账翻页上限（每页 500 条）。 */
    static final int MAX_SETTLEMENT_PAGES = 100;

    private static final DateTimeFormatter SEARCH_TIME =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssxx").withZone(ZoneOffset.UTC);

    private final PayPalProperties props;
    private final RestClient http;
    private final PayPalWebhookVerifier certVerifier;
    private final MeterRegistry meters;
    private final Clock clock;

    private volatile String token;
    private volatile Instant tokenExpiresAt = Instant.EPOCH;

    PayPalPaymentProvider(
            PayPalProperties props,
            RestClient http,
            PayPalWebhookVerifier certVerifier,
            MeterRegistry meters,
            Clock clock) {
        this.props = props;
        this.http = http;
        this.certVerifier = certVerifier;
        this.meters = meters;
        this.clock = clock;
    }

    @Override
    public String code() {
        return PayPalJson.PROVIDER;
    }

    @Override
    public boolean ready() {
        return props.configured();
    }

    @Override
    public Map<String, String> clientConfig() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("clientId", props.clientId() == null ? "" : props.clientId());
        m.put("environment", props.resolvedEnvironment());
        return m;
    }

    // ---------- 鉴权 ----------

    private String accessToken(boolean refresh) {
        if (!props.configured()) {
            log.error("paypal client id / secret not configured (shop.channel.paypal.client-id / client-secret)");
            throw new BizException(ChannelPaymentError.CHANNEL_PAYMENT_UNAVAILABLE);
        }
        String t = token;
        if (!refresh && t != null && clock.instant().isBefore(tokenExpiresAt)) {
            return t;
        }
        synchronized (this) {
            if (!refresh && token != null && clock.instant().isBefore(tokenExpiresAt)) {
                return token;
            }
            String basic = Base64.getEncoder()
                    .encodeToString((props.clientId() + ":" + props.clientSecret()).getBytes(StandardCharsets.UTF_8));
            try {
                String body = http.post()
                        .uri(URI.create(props.baseUrl().replaceAll("/$", "") + "/v1/oauth2/token"))
                        .header("Authorization", "Basic " + basic)
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .body("grant_type=client_credentials")
                        .retrieve()
                        .body(String.class);
                JsonNode n = PayPalJson.parse(body);
                token = PayPalJson.text(n, "access_token");
                long ttl = n.path("expires_in").asLong(3600);
                tokenExpiresAt = clock.instant().plusSeconds(Math.max(ttl - 300, 30));
                return token;
            } catch (RestClientResponseException e) {
                throw fail("oauth", e);
            } catch (RestClientException e) {
                throw unavailable("oauth", e);
            }
        }
    }

    // ---------- HTTP ----------

    /** 带 Bearer 调用；401 刷新 token 重试一次。返回 JSON（204 / 空体返回空对象）。 */
    JsonNode call(HttpMethod method, String path, String jsonBody, String requestId) {
        for (int attempt = 0; ; attempt++) {
            String bearer = accessToken(attempt > 0);
            try {
                RestClient.RequestBodySpec spec = http.method(method)
                        .uri(URI.create(props.baseUrl().replaceAll("/$", "") + path))
                        .header("Authorization", "Bearer " + bearer)
                        .header("Prefer", "return=representation")
                        .accept(MediaType.APPLICATION_JSON);
                if (requestId != null) {
                    spec = spec.header("PayPal-Request-Id", requestId);
                }
                if (jsonBody != null) {
                    spec = spec.contentType(MediaType.APPLICATION_JSON).body(jsonBody);
                }
                String body = spec.retrieve().body(String.class);
                return body == null || body.isBlank() ? PayPalJson.JSON.createObjectNode() : PayPalJson.parse(body);
            } catch (RestClientResponseException e) {
                if (e.getStatusCode().value() == 401 && attempt == 0) {
                    continue;
                }
                throw new PayPalHttpException(
                        e.getStatusCode().value(), PayPalJson.issue(e.getResponseBodyAsString()), e);
            } catch (RestClientException e) {
                throw unavailable(path, e);
            }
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

    private JsonNode callOrFail(HttpMethod method, String path, String body, String requestId) {
        try {
            return call(method, path, body, requestId);
        } catch (PayPalHttpException e) {
            throw fail(path, e);
        }
    }

    // ---------- 钱包订单 ----------

    @Override
    public WalletOrderView createWalletOrder(WalletOrderCommand cmd) {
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
        ObjectNode ctx = body.putObject("payment_source").putObject("paypal").putObject("experience_context");
        ctx.put("shipping_preference", "NO_SHIPPING"); // 收货地址以本站为准，不用 PayPal 账户里的地址
        ctx.put("user_action", "PAY_NOW");
        if (props.brandName() != null && !props.brandName().isBlank()) {
            ctx.put("brand_name", props.brandName());
        }
        if (cmd.returnUrl() != null) {
            ctx.put("return_url", cmd.returnUrl());
        }
        if (cmd.cancelUrl() != null) {
            ctx.put("cancel_url", cmd.cancelUrl());
        }
        JsonNode order = callOrFail(HttpMethod.POST, "/v2/checkout/orders", body.toString(), cmd.requestId());
        return PayPalJson.walletOrder(order);
    }

    @Override
    public WalletOrderView queryWalletOrder(String channelOrderId) {
        return PayPalJson.walletOrder(getOrder(channelOrderId));
    }

    private JsonNode getOrder(String orderId) {
        if (orderId == null || !orderId.matches("[A-Za-z0-9-]{1,64}")) {
            throw new BizException(ChannelPaymentError.CHANNEL_PAYMENT_TOKEN_INVALID);
        }
        return callOrFail(HttpMethod.GET, "/v2/checkout/orders/" + orderId, null, null);
    }

    // ---------- PaymentProvider ----------

    /** PayPal 不在落单后建单：渠道订单在落单前由 createWalletOrder 建好，落单后由 payment 绑定到尝试上。 */
    @Override
    public ChannelPaymentResult createPayment(ChannelCreatePaymentCommand cmd) {
        throw new BizException(ChannelPaymentError.CHANNEL_PAYMENT_STATE);
    }

    /** 确认令牌 = 已批准的 PayPal 订单号：取付款人身份（payer id），不扣款。 */
    @Override
    public PaymentMethodPreview inspect(String confirmationToken) {
        WalletOrderView o = queryWalletOrder(confirmationToken);
        if (!o.approved() || o.payer() == null) {
            throw new BizException(ChannelPaymentError.CHANNEL_PAYMENT_TOKEN_INVALID);
        }
        return o.payer();
    }

    /**
     * capture（PayPal-Request-Id = txnNo，网络重试或重复提交返回同一结果）。资金来源被拒（INSTRUMENT_DECLINED 等）返回 FAILED，
     * 订单已被 capture（ORDER_ALREADY_CAPTURED，多半是上次请求超时但已成功）按查询结果返回。
     */
    @Override
    public ChannelPaymentResult confirm(ChannelConfirmCommand cmd) {
        String orderId = cmd.channelPaymentId();
        try {
            JsonNode order = call(HttpMethod.POST, "/v2/checkout/orders/" + orderId + "/capture", "{}", cmd.txnNo());
            return PayPalJson.paymentResult(order);
        } catch (PayPalHttpException e) {
            if (e.issue != null && PayPalJson.DECLINE_ISSUES.contains(e.issue)) {
                log.info("paypal capture declined: order={} issue={}", orderId, e.issue);
                return new ChannelPaymentResult(
                        orderId,
                        ChannelStatus.FAILED,
                        new FrontAction(FrontAction.Type.NONE, null),
                        e.issue,
                        PayPalJson.failReason(e.issue));
            }
            if ("ORDER_ALREADY_CAPTURED".equals(e.issue)) {
                return PayPalJson.paymentResult(getOrder(orderId));
            }
            throw fail("capture", e);
        }
    }

    @Override
    public ChannelPaymentQueryResult queryPayment(String channelPaymentId) {
        return PayPalJson.queryResult(getOrder(channelPaymentId));
    }

    /** PayPal CAPTURE 订单没有作废接口：未扣款即视为已作废（不会再 capture，3 小时后渠道自动过期）；已扣款或处理中抛 STATE。 */
    @Override
    public void cancelPayment(String channelPaymentId) {
        ChannelStatus st = PayPalJson.status(getOrder(channelPaymentId));
        if (st == ChannelStatus.SUCCEEDED || st == ChannelStatus.PROCESSING) {
            throw new BizException(ChannelPaymentError.CHANNEL_PAYMENT_STATE);
        }
    }

    /**
     * 按 capture 退款（PayPal-Request-Id = attemptNo）。渠道明确拒绝（超过可退期限、超额等）返回 FAILED + issue（REFUND_TIME_LIMIT_EXCEEDED
     * 由支付按永久失败转线下退款）；已全额退款抛 ALREADY_REFUNDED（不能释放可退额度）。
     */
    @Override
    public ChannelRefundResult refund(ChannelRefundCommand cmd) {
        String captureId = cmd.channelChargeId();
        if (captureId == null) {
            JsonNode cap = PayPalJson.capture(getOrder(cmd.channelPaymentId()));
            captureId = PayPalJson.text(cap, "id");
        }
        if (captureId == null) {
            throw new BizException(ChannelPaymentError.CHANNEL_PAYMENT_STATE);
        }
        ObjectNode body = PayPalJson.JSON.createObjectNode();
        ObjectNode amount = body.putObject("amount");
        amount.put("currency_code", cmd.amount().currency().getCurrencyCode());
        amount.put("value", PayPalJson.value(cmd.amount()));
        body.put("invoice_id", cmd.refundNo());
        try {
            JsonNode r = call(
                    HttpMethod.POST,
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
                return new ChannelRefundResult(null, RefundChannelStatus.FAILED, cmd.amount(), e.issue);
            }
            throw fail("refund", e);
        }
    }

    @Override
    public ChannelRefundResult queryRefund(String channelRefundId) {
        return PayPalJson.refundResult(
                callOrFail(HttpMethod.GET, "/v2/payments/refunds/" + channelRefundId, null, null));
    }

    @Override
    public List<ChannelEventView> listEvents(Instant since) {
        List<ChannelEventView> out = new ArrayList<>();
        String path = "/v1/notifications/webhooks-events?page_size=300&start_time="
                + DateTimeFormatter.ISO_INSTANT.format(since) + "&end_time="
                + DateTimeFormatter.ISO_INSTANT.format(clock.instant());
        boolean more = false;
        for (int page = 0; page < MAX_EVENT_PAGES && path != null; page++) {
            JsonNode body = callOrFail(HttpMethod.GET, path, null, null);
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
            if (meters != null) {
                meters.counter("shop_payment_event_backfill_truncated", "provider", PayPalJson.PROVIDER)
                        .increment();
            }
        }
        return out;
    }

    /** next 链接只取路径与查询串，按配置的 base URL 请求（不跟随渠道给出的主机）。 */
    static String nextLink(JsonNode body) {
        for (JsonNode l : body.path("links")) {
            if ("next".equals(PayPalJson.text(l, "rel")) && PayPalJson.text(l, "href") != null) {
                URI u = URI.create(PayPalJson.text(l, "href"));
                return u.getRawPath() + (u.getRawQuery() == null ? "" : "?" + u.getRawQuery());
            }
        }
        return null;
    }

    @Override
    public DisputeQueryResult queryDispute(String channelDisputeId) {
        return PayPalJson.disputeResult(
                callOrFail(HttpMethod.GET, "/v1/customer/disputes/" + channelDisputeId, null, null));
    }

    /**
     * 提交证据（POST /v1/customer/disputes/{id}/provide-evidence，multipart 的 input 部分）：有承运商与运单号时作 PROOF_OF_FULFILLMENT，
     * 其余文本字段拼成 OTHER 的 notes。不传文件。证据可能含收件人姓名与地址：只发给渠道，不写日志。
     */
    @Override
    public DisputeQueryResult submitDisputeEvidence(DisputeEvidenceCommand cmd) {
        Map<String, String> f = cmd.fields() == null ? Map.of() : cmd.fields();
        ObjectNode input = PayPalJson.JSON.createObjectNode();
        ArrayNode evidences = input.putArray("evidences");
        if (f.get("shipping_tracking_number") != null && f.get("shipping_carrier") != null) {
            ObjectNode e = evidences.addObject();
            e.put("evidence_type", "PROOF_OF_FULFILLMENT");
            ObjectNode info = e.putObject("evidence_info");
            ObjectNode track = info.putArray("tracking_info").addObject();
            track.put("carrier_name", "OTHER");
            track.put("carrier_name_other", f.get("shipping_carrier"));
            track.put("tracking_number", f.get("shipping_tracking_number"));
        }
        StringBuilder notes = new StringBuilder();
        f.forEach((k, v) -> {
            if (v != null && !v.isBlank() && !k.startsWith("shipping_tracking") && !"shipping_carrier".equals(k)) {
                notes.append(k).append(": ").append(v).append('\n');
            }
        });
        if (!notes.isEmpty()) {
            ObjectNode e = evidences.addObject();
            e.put("evidence_type", "OTHER");
            e.put("notes", notes.length() > 2000 ? notes.substring(0, 2000) : notes.toString());
        }
        String boundary = "----yy" + UUID.randomUUID().toString().replace("-", "");
        String multipart = "--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"input\"; filename=\"input.json\"\r\n"
                + "Content-Type: application/json\r\n\r\n"
                + input + "\r\n--" + boundary + "--\r\n";
        try {
            callMultipart(
                    "/v1/customer/disputes/" + cmd.channelDisputeId() + "/provide-evidence",
                    multipart,
                    boundary,
                    cmd.idempotencyKey());
        } catch (PayPalHttpException e) {
            throw fail("provide-evidence", e);
        }
        return queryDispute(cmd.channelDisputeId());
    }

    private void callMultipart(String path, String body, String boundary, String requestId) {
        for (int attempt = 0; ; attempt++) {
            String bearer = accessToken(attempt > 0);
            try {
                http.post()
                        .uri(URI.create(props.baseUrl().replaceAll("/$", "") + path))
                        .header("Authorization", "Bearer " + bearer)
                        .header("PayPal-Request-Id", requestId)
                        .contentType(MediaType.parseMediaType("multipart/form-data; boundary=" + boundary))
                        .body(body.getBytes(StandardCharsets.UTF_8))
                        .retrieve()
                        .toBodilessEntity();
                return;
            } catch (RestClientResponseException e) {
                if (e.getStatusCode().value() == 401 && attempt == 0) {
                    continue;
                }
                throw new PayPalHttpException(
                        e.getStatusCode().value(), PayPalJson.issue(e.getResponseBodyAsString()), e);
            } catch (RestClientException e) {
                throw unavailable(path, e);
            }
        }
    }

    /** 接受索赔（POST accept-claim），之后渠道发 CUSTOMER.DISPUTE.RESOLVED（ACCEPTED → lost）。 */
    @Override
    public DisputeQueryResult acceptDispute(String channelDisputeId) {
        callOrFail(
                HttpMethod.POST,
                "/v1/customer/disputes/" + channelDisputeId + "/accept-claim",
                "{\"note\":\"Accepted by merchant\"}",
                "accept:" + channelDisputeId);
        return queryDispute(channelDisputeId);
    }

    /**
     * 渠道日结算明细：Transaction Search（GET /v1/reporting/transactions，[day, day + 1) UTC，fields = all，每页 500）。
     * PayPal 明细约 3 小时后可查；日对账 UTC 03:00 跑前一日，跨日时点差由 PENDING_NEXT_DAY 次日复核兜底。超过翻页上限报错，不用不完整的明细对账。
     */
    @Override
    public SettlementBatchView fetchSettlement(LocalDate day) {
        String start = SEARCH_TIME.format(day.atStartOfDay(ZoneOffset.UTC).toInstant());
        String end =
                SEARCH_TIME.format(day.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant());
        List<SettlementLineView> lines = new ArrayList<>();
        for (int page = 1; page <= MAX_SETTLEMENT_PAGES; page++) {
            String path = "/v1/reporting/transactions?fields=all&page_size=500&page=" + page + "&start_date="
                    + enc(start) + "&end_date=" + enc(end);
            JsonNode body = callOrFail(HttpMethod.GET, path, null, null);
            for (JsonNode t : body.path("transaction_details")) {
                SettlementLineView l = PayPalJson.settlementLine(t);
                if (l != null) {
                    lines.add(l);
                }
            }
            int total = body.path("total_pages").asInt(1);
            if (page >= total) {
                return new SettlementBatchView(PayPalJson.PROVIDER, day, lines);
            }
        }
        log.error(
                "paypal settlement for {} exceeds {} pages; refusing to reconcile a partial batch",
                day,
                MAX_SETTLEMENT_PAGES);
        throw new BizException(ChannelPaymentError.CHANNEL_PAYMENT_UNAVAILABLE);
    }

    private static String enc(String s) {
        return java.net.URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    /** PayPal Vault 一期不做（二期按 SavedPaymentCapability 接入）。 */
    @Override
    public String ensureCustomer(String payerRef) {
        throw new BizException(ChannelPaymentError.CHANNEL_PAYMENT_PROVIDER_UNKNOWN);
    }

    @Override
    public void detachPaymentMethod(String channelPaymentMethodId) {
        throw new BizException(ChannelPaymentError.CHANNEL_PAYMENT_PROVIDER_UNKNOWN);
    }

    // ---------- webhook ----------

    @Override
    public ParsedWebhook parseWebhook(Map<String, String> headers, byte[] body) {
        Map<String, String> h = headers == null ? Map.of() : headers;
        byte[] raw = body == null ? new byte[0] : body;
        if (props.webhookId() == null || props.webhookId().isBlank() || h.get("paypal-transmission-sig") == null) {
            log.warn(
                    "paypal webhook rejected: {}",
                    props.webhookId() == null || props.webhookId().isBlank() ? "webhook id missing" : "no signature");
            throw new BizException(ChannelPaymentError.CHANNEL_PAYMENT_WEBHOOK_SIGNATURE_INVALID);
        }
        JsonNode evt;
        try {
            evt = PayPalJson.parseWebhookBody(new String(raw, StandardCharsets.UTF_8));
        } catch (RuntimeException e) {
            throw new BizException(ChannelPaymentError.CHANNEL_PAYMENT_WEBHOOK_SIGNATURE_INVALID);
        }
        boolean ok = props.certMode() ? certVerifier.verify(h, raw, props.webhookId()) : verifyByApi(h, raw);
        if (!ok) {
            log.warn("paypal webhook signature invalid");
            throw new BizException(ChannelPaymentError.CHANNEL_PAYMENT_WEBHOOK_SIGNATURE_INVALID);
        }
        return PayPalJson.event(evt);
    }

    /**
     * POST /v1/notifications/verify-webhook-signature。webhook_event 用原始请求体逐字节拼入（重新序列化会改变字段顺序 / 数字格式，
     * PayPal 按原文计算 CRC32，验签必失败）。渠道不可用时抛 UNAVAILABLE（web-hook 回 5xx，PayPal 稍后重投）。
     */
    boolean verifyByApi(Map<String, String> h, byte[] raw) {
        String req = "{\"auth_algo\":" + q(h.get("paypal-auth-algo"))
                + ",\"cert_url\":" + q(h.get("paypal-cert-url"))
                + ",\"transmission_id\":" + q(h.get("paypal-transmission-id"))
                + ",\"transmission_sig\":" + q(h.get("paypal-transmission-sig"))
                + ",\"transmission_time\":" + q(h.get("paypal-transmission-time"))
                + ",\"webhook_id\":" + q(props.webhookId())
                + ",\"webhook_event\":" + new String(raw, StandardCharsets.UTF_8) + "}";
        try {
            JsonNode r = call(HttpMethod.POST, "/v1/notifications/verify-webhook-signature", req, null);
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

    // ---------- 错误翻译 ----------

    /**
     * 渠道错误 → 渠道错误码（日志只记状态码与 issue）：401 / 403 → AUTH_FAILED；429 → RATE_LIMITED；404 → TOKEN_INVALID（订单号不存在）；
     * CAPTURE_FULLY_REFUNDED → ALREADY_REFUNDED；其余 4xx（订单未批准、已扣款、状态不符）→ STATE；5xx → UNAVAILABLE。
     */
    BizException fail(String op, PayPalHttpException e) {
        ChannelPaymentError err = translate(e.status, e.issue);
        log.warn("paypal {} failed: status={} issue={}", op, e.status, e.issue);
        count(err);
        if (err == ChannelPaymentError.CHANNEL_PAYMENT_AUTH_FAILED) {
            log.error("paypal authentication / permission failed: check shop.channel.paypal.client-id / client-secret");
        }
        return new BizException(err);
    }

    private BizException fail(String op, RestClientResponseException e) {
        return fail(
                op,
                new PayPalHttpException(e.getStatusCode().value(), PayPalJson.issue(e.getResponseBodyAsString()), e));
    }

    private BizException unavailable(String op, RestClientException e) {
        log.warn("paypal {} unavailable: {}", op, e.getClass().getSimpleName());
        count(ChannelPaymentError.CHANNEL_PAYMENT_UNAVAILABLE);
        return new BizException(ChannelPaymentError.CHANNEL_PAYMENT_UNAVAILABLE);
    }

    static ChannelPaymentError translate(int status, String issue) {
        if ("CAPTURE_FULLY_REFUNDED".equals(issue)) {
            return ChannelPaymentError.CHANNEL_PAYMENT_ALREADY_REFUNDED;
        }
        if (status == 401 || status == 403) {
            return ChannelPaymentError.CHANNEL_PAYMENT_AUTH_FAILED;
        }
        if (status == 429) {
            return ChannelPaymentError.CHANNEL_PAYMENT_RATE_LIMITED;
        }
        if (status == 404) {
            return ChannelPaymentError.CHANNEL_PAYMENT_TOKEN_INVALID;
        }
        if (status >= 400 && status < 500) {
            return ChannelPaymentError.CHANNEL_PAYMENT_STATE;
        }
        return ChannelPaymentError.CHANNEL_PAYMENT_UNAVAILABLE;
    }

    private void count(ChannelPaymentError err) {
        String kind = switch (err) {
            case CHANNEL_PAYMENT_AUTH_FAILED -> "auth";
            case CHANNEL_PAYMENT_RATE_LIMITED -> "rate_limited";
            case CHANNEL_PAYMENT_UNAVAILABLE -> "unavailable";
            default -> null;
        };
        if (kind != null && meters != null) {
            meters.counter("shop_payment_channel_errors", "provider", PayPalJson.PROVIDER, "kind", kind)
                    .increment();
        }
    }
}
