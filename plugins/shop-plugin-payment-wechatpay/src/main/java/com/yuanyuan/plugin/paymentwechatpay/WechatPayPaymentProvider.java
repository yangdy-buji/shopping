package com.yuanyuan.plugin.paymentwechatpay;

import com.yuanyuan.common.Money;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.HealthStatus;
import com.yuanyuan.spi.ProviderDescriptor;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.payment.ConfirmRequest;
import com.yuanyuan.spi.payment.CreatePaymentRequest;
import com.yuanyuan.spi.payment.DisputesPort;
import com.yuanyuan.spi.payment.EventPage;
import com.yuanyuan.spi.payment.EventType;
import com.yuanyuan.spi.payment.FailReason;
import com.yuanyuan.spi.payment.FrontAction;
import com.yuanyuan.spi.payment.MethodPreview;
import com.yuanyuan.spi.payment.MethodType;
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
import com.yuanyuan.spi.payment.RefundStatus;
import com.yuanyuan.spi.payment.RefundsPort;
import com.yuanyuan.spi.payment.SettlementBatch;
import com.yuanyuan.spi.payment.SettlementLine;
import com.yuanyuan.spi.payment.ShippingInfoPort;
import com.yuanyuan.spi.payment.WalletPort;
import com.yuanyuan.spi.payment.WebhookPort;
import com.yuanyuan.spi.payment.WebhookRequest;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Currency;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * 微信支付 APIv3 直连商户接入包（中国站 C3-1b，变更 cn-#30）。
 *
 * <ul>
 *   <li>连接凭证：{@code merchantPrivateKey}（商户 API 私钥 PKCS#8 PEM）、{@code apiV3Key}（32 字节）、{@code wechatpayPublicKey}（微信支付公钥 PEM）；
 *       参数：{@code mchid}、{@code appid}、{@code merchant-serial-no}、{@code notify-url}（必填）、{@code wechatpay-public-key-id}（PUB_KEY_ID_…，填了就
 *       核对应答与回调的 Wechatpay-Serial）、{@code base-url}（缺省 https://api.mch.weixin.qq.com）、{@code description}、{@code verify-responses}（缺省
 *       true）、{@code webhook-tolerance-seconds}（300）、{@code bill-ready-hour}（北京时间 10 点）、{@code connect-timeout-ms}（3000）、{@code read-timeout-ms}（10000）
 *   <li>渠道支付号 = 商户订单号 out_trade_no = 平台 txnNo（幂等键在请求体里）；扣款号 = 微信订单号 transaction_id；渠道退款号 = 商户退款单号
 *       out_refund_no = 平台 attemptNo（查询退款、回调、账单同口径）
 *   <li>建单：带付款人 openid 走 JSAPI（小程序 / 公众号，前端动作 WECHAT_JSAPI = wx.requestPayment 参数包），否则 Native（QR_CODE = code_url）；
 *       只收人民币。没有服务端确认：买家在微信里付款，结果以回调与查询为准（inspect / confirm 不支持）
 *   <li>小程序发货信息录入（契约 1.2，cn-#36）见 {@link WechatShippingInfo}：另需凭证 {@code miniProgramAppSecret}
 *   <li>取消 = 先查单，已支付抛 INVALID_REQUEST（STATE）让平台按成功推进，否则关单
 *   <li>错误：401 → AUTH_FAILED；403 NOT_ENOUGH（商户余额不足）→ RETRYABLE，其余 403 → AUTH_FAILED（TRADE_ERROR / RULE_LIMIT 为 STATE）；404 → TOKEN_INVALID；
 *       429 → RATE_LIMITED；5xx、网络错误 → UNKNOWN_OUTCOME；其余 4xx → STATE。退款的业务规则拒绝（400 INVALID_REQUEST）没有单独的「已全额退款」码，
 *       一律 BUSINESS_REJECTED（ALREADY_REFUNDED）转人工核对，不释放可退额度
 * </ul>
 * 日志只记状态码与错误码，不记请求 / 应答体（含 openid）。
 */
public final class WechatPayPaymentProvider implements PaymentProvider {

    private static final Logger log = LoggerFactory.getLogger(WechatPayPaymentProvider.class);

    public static final String CODE = "wechatpay";

    static final String DEFAULT_BASE_URL = "https://api.mch.weixin.qq.com";
    static final JsonMapper JSON = JsonMapper.builder().build();
    static final Currency CNY = Currency.getInstance("CNY");
    /** 商户订单号 / 退款单号允许的字符（官方：数字、大小写字母、_-|*，退款单号另可 @）。 */
    static final Pattern OUT_NO = Pattern.compile("[A-Za-z0-9_\\-|*@]{1,64}");

    static final Set<String> CAPABILITIES = Stream.of(
                    PaymentCapability.WECHAT_PAY,
                    PaymentCapability.REFUND,
                    PaymentCapability.PARTIAL_REFUND,
                    PaymentCapability.SETTLEMENT_REPORT,
                    PaymentCapability.SHIPPING_INFO)
            .map(Enum::name)
            .collect(Collectors.toUnmodifiableSet());

    private final Map<Long, HttpClient> clients = new ConcurrentHashMap<>();
    private final Payments payments = new Payments();
    private final Refunds refunds = new Refunds();
    private final Reconciliation reconciliation = new Reconciliation();
    private final Webhooks webhooks = new Webhooks();
    private final WechatShippingInfo shippingInfo = new WechatShippingInfo();

    @Override
    public ProviderDescriptor descriptor() {
        return new ProviderDescriptor(CODE, "WeChat Pay", "1.2", CAPABILITIES);
    }

    /** 商户号、AppID、证书序列号、回调地址与三项凭证齐全即 UP（不访问微信）。 */
    @Override
    public HealthStatus health(CallContext ctx) {
        return configured(ctx)
                ? HealthStatus.up(ctx.clock().instant())
                : HealthStatus.down(
                        "mchid / appid / serial / notify-url / keys missing",
                        ctx.clock().instant());
    }

    @Override
    public WebhookPort webhooks() {
        return webhooks;
    }

    /** 前端公开参数：AppID（小程序 / 公众号调起支付用）。 */
    @Override
    public Map<String, String> clientConfig(CallContext ctx) {
        return Map.of("appId", ctx.setting("appid").orElse(""));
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
        return Optional.empty();
    }

    @Override
    public Optional<ReconciliationPort> reconciliation() {
        return Optional.of(reconciliation);
    }

    @Override
    public Optional<WalletPort> wallet() {
        return Optional.empty();
    }

    /** 小程序发货信息录入（契约 1.2，cn-#36）；凭证 miniProgramAppSecret 缺失时上传返回 REJECTED（NOT_CONFIGURED），不影响收款。 */
    @Override
    public Optional<ShippingInfoPort> shippingInfo() {
        return Optional.of(shippingInfo);
    }

    // ---------------------------------------------------------------- 配置

    static boolean configured(CallContext ctx) {
        return Stream.of("mchid", "appid", "merchant-serial-no", "notify-url").allMatch(k -> present(ctx.setting(k)))
                && Stream.of("merchantPrivateKey", "apiV3Key", "wechatpayPublicKey")
                        .allMatch(k -> present(ctx.credentials().get(k)));
    }

    private static boolean present(Optional<String> v) {
        return v.filter(s -> !s.isBlank()).isPresent();
    }

    private static String required(CallContext ctx, String key) {
        return ctx.setting(key)
                .filter(s -> !s.isBlank())
                .orElseThrow(() -> SpiException.authFailed("wechatpay setting missing: " + key));
    }

    static String baseUrl(CallContext ctx) {
        return ctx.setting("base-url")
                .filter(s -> !s.isBlank())
                .orElse(DEFAULT_BASE_URL)
                .replaceAll("/$", "");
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

    private static PrivateKey merchantKey(CallContext ctx) {
        try {
            return WechatPayCrypto.privateKey(ctx.credentials().require("merchantPrivateKey"));
        } catch (IllegalArgumentException e) {
            throw SpiException.authFailed(e.getMessage());
        }
    }

    // ---------------------------------------------------------------- HTTP

    /** 一次已签名的请求；body 为空时是 GET。 */
    record Reply(int status, String body, Map<String, String> headers) {}

    Reply call(CallContext ctx, String method, String pathAndQuery, String body, boolean raw) {
        ctx.checkDeadline();
        String mchid = required(ctx, "mchid");
        String serial = required(ctx, "merchant-serial-no");
        long ts = ctx.clock().instant().getEpochSecond();
        String auth = WechatPayCrypto.authorization(mchid, serial, merchantKey(ctx), method, pathAndQuery, ts, body);
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(baseUrl(ctx) + pathAndQuery))
                .timeout(Duration.ofMillis(longSetting(ctx, "read-timeout-ms", 10000)))
                .header("Authorization", auth)
                .header("Accept", raw ? "*/*" : "application/json")
                .header("User-Agent", "shop-plugin-payment-wechatpay");
        if (body == null) {
            b.GET();
        } else {
            b.header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        }
        HttpResponse<byte[]> res;
        try {
            res = http(ctx).send(b.build(), HttpResponse.BodyHandlers.ofByteArray());
        } catch (IOException e) {
            throw SpiException.unknownOutcome("wechatpay " + method + " " + pathOnly(pathAndQuery) + " io error", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw SpiException.unknownOutcome("wechatpay call interrupted", e);
        }
        String text = new String(res.body(), StandardCharsets.UTF_8);
        Map<String, String> headers = new LinkedHashMap<>();
        res.headers()
                .map()
                .forEach((k, v) -> headers.put(k.toLowerCase(java.util.Locale.ROOT), v.isEmpty() ? "" : v.getFirst()));
        Reply reply = new Reply(res.statusCode(), text, headers);
        if (res.statusCode() / 100 == 2 && !raw && !text.isEmpty()) {
            verifyResponse(ctx, reply);
        }
        return reply;
    }

    /** 应答验签（官方建议）：verify-responses=false 只给测试用。下载的账单文件不签名，由 SHA1 校验。 */
    private static void verifyResponse(CallContext ctx, Reply r) {
        if (!ctx.setting("verify-responses").map(Boolean::parseBoolean).orElse(true)) {
            return;
        }
        if (!signatureValid(ctx, r.headers(), r.body())) {
            log.error(
                    "wechatpay response signature invalid for connection {}",
                    ctx.connection().connectionId());
            throw SpiException.unknownOutcome("wechatpay response signature invalid", null);
        }
    }

    /** 应答与回调共用：头齐全、序列号对得上（配置了公钥 ID 时）、签名对。时间差在回调里另查。 */
    static boolean signatureValid(CallContext ctx, Map<String, String> headers, String body) {
        String pem = ctx.credentials().get("wechatpayPublicKey").orElse(null);
        String ts = headers.get("wechatpay-timestamp");
        String nonce = headers.get("wechatpay-nonce");
        String sig = headers.get("wechatpay-signature");
        String serial = headers.get("wechatpay-serial");
        if (pem == null || pem.isBlank() || ts == null || nonce == null || sig == null) {
            return false;
        }
        String expectedSerial = ctx.setting("wechatpay-public-key-id").orElse("");
        if (!expectedSerial.isBlank() && !expectedSerial.equals(serial)) {
            return false;
        }
        PublicKey key;
        try {
            key = WechatPayCrypto.publicKey(pem);
        } catch (IllegalArgumentException e) {
            return false;
        }
        return WechatPayCrypto.verify(key, WechatPayCrypto.responseMessage(ts, nonce, body), sig);
    }

    private static String pathOnly(String p) {
        int q = p.indexOf('?');
        return q < 0 ? p : p.substring(0, q);
    }

    /** 非 2xx 按分类抛出；refund 为真时 400 INVALID_REQUEST 视为退款业务拒绝（见类注释）。 */
    static SpiException classify(String op, Reply r, boolean refund) {
        String code = "";
        try {
            JsonNode n = JSON.readTree(r.body());
            code = n.path("code").asString("");
        } catch (JacksonException | IllegalArgumentException ignored) {
            // 非 JSON 应答：按状态码分类
        }
        int s = r.status();
        log.warn("wechatpay {} failed: status={} code={}", op, s, code);
        String msg = "wechatpay " + op + " " + s + " " + code;
        if (s == 401) {
            return SpiException.authFailed(msg);
        }
        if (s == 403) {
            return switch (code) {
                case "NOT_ENOUGH" -> SpiException.retryable(msg);
                case "TRADE_ERROR", "RULE_LIMIT", "USER_ACCOUNT_ABNORMAL" ->
                    SpiException.invalidRequest(PaymentReasons.STATE, msg);
                default -> SpiException.authFailed(msg);
            };
        }
        if (s == 404) {
            return SpiException.invalidRequest(PaymentReasons.TOKEN_INVALID, msg);
        }
        if (s == 429) {
            return SpiException.rateLimited(msg, null);
        }
        if (s >= 500) {
            return SpiException.unknownOutcome(msg, null);
        }
        if (refund && s == 400 && "INVALID_REQUEST".equals(code)) {
            return SpiException.businessRejected(PaymentReasons.ALREADY_REFUNDED, msg);
        }
        return SpiException.invalidRequest(PaymentReasons.STATE, msg);
    }

    private JsonNode json(CallContext ctx, String op, String method, String path, String body, boolean refund) {
        Reply r = call(ctx, method, path, body, false);
        if (r.status() / 100 != 2) {
            throw classify(op, r, refund);
        }
        if (r.body().isEmpty()) {
            return JSON.createObjectNode();
        }
        try {
            return JSON.readTree(r.body());
        } catch (JacksonException e) {
            throw SpiException.unknownOutcome("wechatpay " + op + " returned non-json", null);
        }
    }

    // ---------------------------------------------------------------- 工具

    static String outNo(String v, String what) {
        if (v == null || !OUT_NO.matcher(v).matches()) {
            throw SpiException.invalidRequest(PaymentReasons.TOKEN_INVALID, "wechatpay " + what + " malformed");
        }
        return v;
    }

    /** 元 → 分（人民币两位小数）。 */
    static long fen(Money m) {
        if (!CNY.equals(m.currency())) {
            throw SpiException.invalidRequest(PaymentReasons.STATE, "wechatpay supports CNY only");
        }
        return m.amount().movePointRight(2).longValueExact();
    }

    static Money yuan(long fen) {
        return Money.of(BigDecimal.valueOf(fen, 2), CNY);
    }

    static Money amountOf(JsonNode amount, String field) {
        JsonNode v = amount.path(field);
        return v.isMissingNode() || v.isNull() ? null : yuan(v.asLong());
    }

    private static String limit(String s, int codePoints) {
        if (s == null) {
            return null;
        }
        return s.codePointCount(0, s.length()) <= codePoints ? s : s.substring(0, s.offsetByCodePoints(0, codePoints));
    }

    static Instant time(String rfc3339, Instant fallback) {
        if (rfc3339 == null || rfc3339.isBlank()) {
            return fallback;
        }
        try {
            return OffsetDateTime.parse(rfc3339).toInstant();
        } catch (RuntimeException e) {
            return fallback;
        }
    }

    /** trade_state → 渠道状态。REFUND（转入退款）说明已付过款，按成功；USERPAYING 为处理中；NOTPAY 等待付款；CLOSED / REVOKED 已取消；PAYERROR 失败。 */
    static PaymentStatus status(String tradeState) {
        return switch (tradeState == null ? "" : tradeState) {
            case "SUCCESS", "REFUND" -> PaymentStatus.SUCCEEDED;
            case "USERPAYING" -> PaymentStatus.PROCESSING;
            case "CLOSED", "REVOKED" -> PaymentStatus.CANCELED;
            case "PAYERROR" -> PaymentStatus.FAILED;
            default -> PaymentStatus.REQUIRES_PAYMENT_METHOD;
        };
    }

    static RefundStatus refundStatus(String s) {
        return switch (s == null ? "" : s) {
            case "SUCCESS" -> RefundStatus.SUCCEEDED;
            case "CLOSED" -> RefundStatus.CANCELED;
            case "ABNORMAL" -> RefundStatus.FAILED;
            default -> RefundStatus.PENDING;
        };
    }

    private JsonNode queryOrder(CallContext ctx, String outTradeNo) {
        return json(
                ctx,
                "query",
                "GET",
                "/v3/pay/transactions/out-trade-no/" + outNo(outTradeNo, "out_trade_no") + "?mchid="
                        + required(ctx, "mchid"),
                null,
                false);
    }

    // ---------------------------------------------------------------- 收款

    final class Payments implements PaymentsPort {

        @Override
        public PaymentOutcome create(CallContext ctx, CreatePaymentRequest req) {
            String outTradeNo = outNo(req.txnNo(), "out_trade_no");
            if (outTradeNo.length() < 6 || outTradeNo.length() > 32) {
                throw SpiException.invalidRequest(PaymentReasons.STATE, "wechatpay out_trade_no must be 6-32 chars");
            }
            long total = fen(req.amount());
            boolean jsapi = req.payerOpenId() != null && !req.payerOpenId().isBlank();
            String appid = required(ctx, "appid");
            ObjectNode body = JSON.createObjectNode();
            body.put("appid", appid);
            body.put("mchid", required(ctx, "mchid"));
            body.put("description", limit(description(ctx, req), 127));
            body.put("out_trade_no", outTradeNo);
            body.put("notify_url", required(ctx, "notify-url"));
            ObjectNode amount = body.putObject("amount");
            amount.put("total", total);
            amount.put("currency", "CNY");
            if (jsapi) {
                body.putObject("payer").put("openid", req.payerOpenId());
            }
            String path = jsapi ? "/v3/pay/transactions/jsapi" : "/v3/pay/transactions/native";
            JsonNode res = json(ctx, "create", "POST", path, JSON.writeValueAsString(body), false);
            FrontAction fa;
            if (jsapi) {
                String prepayId = res.path("prepay_id").asString("");
                if (prepayId.isBlank()) {
                    throw SpiException.unknownOutcome("wechatpay jsapi returned no prepay_id", null);
                }
                fa = new FrontAction(FrontAction.Type.WECHAT_JSAPI, jsapiParams(ctx, appid, prepayId));
            } else {
                String codeUrl = res.path("code_url").asString("");
                if (codeUrl.isBlank()) {
                    throw SpiException.unknownOutcome("wechatpay native returned no code_url", null);
                }
                fa = new FrontAction(FrontAction.Type.QR_CODE, codeUrl);
            }
            return new PaymentOutcome.AwaitingMethod(outTradeNo, fa);
        }

        private String description(CallContext ctx, CreatePaymentRequest req) {
            if (req.statementDescriptor() != null && !req.statementDescriptor().isBlank()) {
                return req.statementDescriptor();
            }
            String base = ctx.setting("description").filter(s -> !s.isBlank()).orElse("订单支付");
            return req.transferGroup() == null ? base : base + " " + req.transferGroup();
        }

        /** wx.requestPayment 参数包：paySign = SHA256withRSA(appId\ntimeStamp\nnonceStr\npackage\n)。 */
        private String jsapiParams(CallContext ctx, String appid, String prepayId) {
            String ts = String.valueOf(ctx.clock().instant().getEpochSecond());
            String nonce = WechatPayCrypto.nonce();
            String pkg = "prepay_id=" + prepayId;
            String paySign =
                    WechatPayCrypto.sign(merchantKey(ctx), appid + "\n" + ts + "\n" + nonce + "\n" + pkg + "\n");
            ObjectNode p = JSON.createObjectNode();
            p.put("appId", appid);
            p.put("timeStamp", ts);
            p.put("nonceStr", nonce);
            p.put("package", pkg);
            p.put("signType", "RSA");
            p.put("paySign", paySign);
            return JSON.writeValueAsString(p);
        }

        @Override
        public MethodPreview inspect(CallContext ctx, String confirmationToken) {
            throw SpiException.unsupported("wechatpay inspect");
        }

        @Override
        public PaymentOutcome confirm(CallContext ctx, ConfirmRequest request) {
            throw SpiException.unsupported("wechatpay confirm");
        }

        @Override
        public PaymentDetails query(CallContext ctx, String channelPaymentId) {
            return details(queryOrder(ctx, channelPaymentId), channelPaymentId);
        }

        @Override
        public void cancel(CallContext ctx, String channelPaymentId) {
            JsonNode order = queryOrder(ctx, channelPaymentId);
            PaymentStatus st = status(order.path("trade_state").asString(""));
            if (st == PaymentStatus.SUCCEEDED) {
                // 已付款不能关单：交给平台按成功推进（只认一笔成功 / 重复支付退款）
                throw SpiException.invalidRequest(PaymentReasons.STATE, "wechatpay order already paid");
            }
            if (st == PaymentStatus.CANCELED) {
                return;
            }
            ObjectNode body = JSON.createObjectNode();
            body.put("mchid", required(ctx, "mchid"));
            json(
                    ctx,
                    "close",
                    "POST",
                    "/v3/pay/transactions/out-trade-no/" + outNo(channelPaymentId, "out_trade_no") + "/close",
                    JSON.writeValueAsString(body),
                    false);
        }
    }

    static PaymentDetails details(JsonNode o, String outTradeNo) {
        String state = o.path("trade_state").asString("");
        PaymentStatus st = status(state);
        JsonNode amount = o.path("amount");
        Money total = amountOf(amount, "total");
        Money received = st == PaymentStatus.SUCCEEDED ? total : null;
        String txnId = o.path("transaction_id").asString(null);
        String openid = o.path("payer").path("openid").asString(null);
        MethodPreview method = openid == null || openid.isBlank()
                ? null
                : new MethodPreview(null, MethodType.WECHAT_PAY, "wechat:" + openid, "wechat", null, null, null, "CN");
        String failCode = st == PaymentStatus.FAILED ? state : null;
        return new PaymentDetails(
                o.path("out_trade_no").asString(outTradeNo),
                st,
                total,
                received,
                txnId,
                txnId,
                failCode,
                st == PaymentStatus.FAILED ? FailReason.CHANNEL_ERROR : null,
                method,
                null,
                null);
    }

    // ---------------------------------------------------------------- 退款

    final class Refunds implements RefundsPort {

        @Override
        public RefundOutcome refund(CallContext ctx, RefundRequest req) {
            String outTradeNo = outNo(req.channelPaymentId(), "out_trade_no");
            String outRefundNo = outNo(req.attemptNo(), "out_refund_no");
            long refund = fen(req.amount());
            // 微信退款要原订单总额：先查单（未支付的订单不能退款）
            JsonNode order = queryOrder(ctx, outTradeNo);
            if (status(order.path("trade_state").asString("")) != PaymentStatus.SUCCEEDED) {
                throw SpiException.invalidRequest(PaymentReasons.STATE, "wechatpay order not paid");
            }
            long total = order.path("amount").path("total").asLong();
            ObjectNode body = JSON.createObjectNode();
            body.put("out_trade_no", outTradeNo);
            body.put("out_refund_no", outRefundNo);
            if (req.reason() != null && !req.reason().isBlank()) {
                body.put("reason", limit(req.reason(), 80));
            }
            body.put("notify_url", required(ctx, "notify-url"));
            ObjectNode amount = body.putObject("amount");
            amount.put("refund", refund);
            amount.put("total", total);
            amount.put("currency", "CNY");
            JsonNode res =
                    json(ctx, "refund", "POST", "/v3/refund/domestic/refunds", JSON.writeValueAsString(body), true);
            return refundOutcome(res, outRefundNo, req.amount());
        }

        @Override
        public RefundOutcome query(CallContext ctx, String channelRefundId) {
            JsonNode res = json(
                    ctx,
                    "refund-query",
                    "GET",
                    "/v3/refund/domestic/refunds/" + outNo(channelRefundId, "out_refund_no"),
                    null,
                    true);
            return refundOutcome(res, channelRefundId, null);
        }
    }

    static RefundOutcome refundOutcome(JsonNode r, String outRefundNo, Money fallback) {
        String status = r.path("status").asString("");
        Money amount = amountOf(r.path("amount"), "refund");
        RefundStatus st = refundStatus(status);
        return RefundOutcome.of(
                st,
                r.path("out_refund_no").asString(outRefundNo),
                amount == null ? fallback : amount,
                st == RefundStatus.FAILED || st == RefundStatus.CANCELED ? status : null);
    }

    // ---------------------------------------------------------------- 回调

    final class Webhooks implements WebhookPort {

        @Override
        public ParsedWebhook parse(CallContext ctx, WebhookRequest req) {
            String body = new String(req.body(), StandardCharsets.UTF_8);
            String apiV3Key = ctx.credentials().get("apiV3Key").orElse("");
            if (apiV3Key.isBlank() || !signatureValid(ctx, req.headers(), body)) {
                throw invalidSignature("signature invalid or keys missing");
            }
            long ts;
            try {
                ts = Long.parseLong(req.headers().get("wechatpay-timestamp").trim());
            } catch (NumberFormatException e) {
                throw invalidSignature("timestamp malformed");
            }
            long tolerance = longSetting(ctx, "webhook-tolerance-seconds", 300);
            if (Math.abs(ctx.clock().instant().getEpochSecond() - ts) > tolerance) {
                throw invalidSignature("timestamp outside tolerance");
            }
            JsonNode n;
            JsonNode r;
            try {
                n = JSON.readTree(body);
                JsonNode res = n.path("resource");
                r = JSON.readTree(WechatPayCrypto.decrypt(
                        apiV3Key,
                        res.path("associated_data").asString(""),
                        res.path("nonce").asString(""),
                        res.path("ciphertext").asString("")));
            } catch (JacksonException | GeneralSecurityException e) {
                throw invalidSignature("resource cannot be decrypted");
            }
            String mchid = ctx.setting("mchid").orElse("");
            if (!mchid.isBlank()
                    && r.has("mchid")
                    && !mchid.equals(r.path("mchid").asString(""))) {
                throw invalidSignature("mchid mismatch");
            }
            String id = n.path("id").asString("");
            String type = n.path("event_type").asString("");
            Instant created =
                    time(n.path("create_time").asString(null), ctx.clock().instant());
            return new ParsedWebhook(id, type, event(id, type, r, created));
        }

        private SpiException invalidSignature(String why) {
            return SpiException.invalidRequest(PaymentReasons.WEBHOOK_SIGNATURE_INVALID, "wechatpay webhook " + why);
        }
    }

    static PaymentEvent event(String id, String type, JsonNode r, Instant created) {
        String outTradeNo = r.path("out_trade_no").asString(null);
        String txnId = r.path("transaction_id").asString(null);
        Instant at = time(r.path("success_time").asString(null), created);
        return switch (type) {
            case "TRANSACTION.SUCCESS" ->
                new PaymentEvent(
                        id,
                        EventType.PAYMENT_SUCCEEDED,
                        type,
                        outTradeNo,
                        txnId,
                        null,
                        null,
                        txnId,
                        amountOf(r.path("amount"), "total"),
                        null,
                        null,
                        null,
                        at);
            case "REFUND.SUCCESS", "REFUND.ABNORMAL", "REFUND.CLOSED" -> {
                boolean ok = type.equals("REFUND.SUCCESS");
                yield new PaymentEvent(
                        id,
                        ok ? EventType.REFUND_SUCCEEDED : EventType.REFUND_FAILED,
                        type,
                        outTradeNo,
                        txnId,
                        r.path("out_refund_no").asString(null),
                        null,
                        r.path("refund_id").asString(null),
                        amountOf(r.path("amount"), "refund"),
                        null,
                        ok ? null : r.path("refund_status").asString(type),
                        null,
                        at);
            }
            default -> null;
        };
    }

    // ---------------------------------------------------------------- 对账

    final class Reconciliation implements ReconciliationPort {

        /**
         * UTC 日 [day, day + 1) 跨北京日 day 与 day + 1 两份账单：都取下来，按交易时间过滤。账单在次日 10 点后生成；还没到出账时间就拿不到
         * （账单不存在 / 生成中）抛 RETRYABLE，不用不完整的明细对账；过了出账时间仍「账单不存在」视为当日无交易。
         */
        @Override
        public SettlementBatch fetchSettlement(CallContext ctx, LocalDate day) {
            Instant from = day.atStartOfDay(ZoneOffset.UTC).toInstant();
            Instant to = day.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant();
            List<SettlementLine> lines = new ArrayList<>();
            for (LocalDate billDate : List.of(day, day.plusDays(1))) {
                for (SettlementLine l : bill(ctx, billDate)) {
                    if (!l.occurredAt().isBefore(from) && l.occurredAt().isBefore(to)) {
                        lines.add(l);
                    }
                }
            }
            return new SettlementBatch(day, lines);
        }

        private List<SettlementLine> bill(CallContext ctx, LocalDate billDate) {
            Reply r = call(ctx, "GET", "/v3/bill/tradebill?bill_date=" + billDate + "&bill_type=ALL", null, false);
            if (r.status() / 100 != 2) {
                String code = "";
                try {
                    code = JSON.readTree(r.body()).path("code").asString("");
                } catch (JacksonException ignored) {
                    // 按状态码分类
                }
                if (r.status() == 400 && ("NO_STATEMENT_EXIST".equals(code) || "STATEMENT_CREATING".equals(code))) {
                    if ("NO_STATEMENT_EXIST".equals(code) && pastReadyTime(ctx, billDate)) {
                        return List.of();
                    }
                    throw SpiException.retryable("wechatpay bill " + billDate + " not ready: " + code);
                }
                throw classify("tradebill", r, false);
            }
            JsonNode meta;
            try {
                meta = JSON.readTree(r.body());
            } catch (JacksonException e) {
                throw SpiException.retryable("wechatpay tradebill returned non-json");
            }
            String url = meta.path("download_url").asString("");
            String hash = meta.path("hash_value").asString("");
            URI u = URI.create(url);
            String pathAndQuery = u.getRawPath() + (u.getRawQuery() == null ? "" : "?" + u.getRawQuery());
            Reply file = call(ctx, "GET", pathAndQuery, null, true);
            if (file.status() / 100 != 2) {
                throw SpiException.retryable("wechatpay bill download " + file.status());
            }
            byte[] bytes = file.body().getBytes(StandardCharsets.UTF_8);
            if (!hash.isBlank() && !hash.equalsIgnoreCase(WechatPayCrypto.sha1Hex(bytes))) {
                throw SpiException.retryable("wechatpay bill " + billDate + " hash mismatch");
            }
            try {
                return WechatPayBill.parse(file.body());
            } catch (RuntimeException e) {
                throw SpiException.retryable("wechatpay bill " + billDate + " unparsable: "
                        + e.getClass().getSimpleName());
            }
        }

        /**
         * 账单 date 在北京时间 date + 1 的 bill-ready-hour（缺省 10 点）后生成，留 30 分钟余量。有交易但还在生成时微信返回 STATEMENT_CREATING
         * （照样重试），过了这个时间仍「账单不存在」就是当日没有交易。
         */
        private boolean pastReadyTime(CallContext ctx, LocalDate billDate) {
            Instant ready = LocalDateTime.of(billDate.plusDays(1), java.time.LocalTime.MIDNIGHT)
                    .plusHours(longSetting(ctx, "bill-ready-hour", 10))
                    .plusMinutes(30)
                    .atZone(WechatPayBill.BEIJING)
                    .toInstant();
            return !ctx.clock().instant().isBefore(ready);
        }

        @Override
        public EventPage listEvents(CallContext ctx, Instant since) {
            throw SpiException.unsupported("wechatpay listEvents");
        }
    }
}
