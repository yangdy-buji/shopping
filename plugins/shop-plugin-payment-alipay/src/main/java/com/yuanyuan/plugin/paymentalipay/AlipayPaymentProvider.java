package com.yuanyuan.plugin.paymentalipay;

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
import java.security.PrivateKey;
import java.security.PublicKey;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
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
 * 支付宝开放平台经典网关接入包（中国站 C3-2，变更 cn-#32），公钥模式、RSA2。
 *
 * <ul>
 *   <li>连接凭证：{@code appPrivateKey}（应用私钥，PKCS#8，可不带 PEM 头）、{@code alipayPublicKey}（支付宝公钥）；参数：{@code app-id}、
 *       {@code notify-url}（必填，https）、{@code return-url}（付款后浏览器回到的页面，{@code {parent}} 换成父单号）、{@code seller-id}（填了就核对通知的
 *       seller_id）、{@code gateway-url}（缺省 https://openapi.alipay.com/gateway.do）、{@code subject}、{@code time-expire-minutes}（30）、
 *       {@code verify-responses}（缺省 true，只有 TCK 关）、{@code bill-ready-hour}（10）、{@code connect-timeout-ms}（3000）、{@code read-timeout-ms}（10000）
 *   <li>渠道支付号 = 商户订单号 out_trade_no = 平台 txnNo；扣款号 = 支付宝交易号 trade_no；渠道退款号 = {@code out_trade_no:out_request_no}
 *       （out_request_no = 平台 attemptNo；查退款要两个号）
 *   <li>建单不访问支付宝：本地签好电脑网站支付（page.pay）或手机网站支付（wap.pay，发起端 h5）的网关地址，前端动作 REDIRECT_URL；买家打开地址时
 *       支付宝才建单，所以在这之前查单是「交易不存在」，按等待付款返回。time_expire 让被替换的旧地址过期不能再付。只收人民币；小程序与 App 不支持
 *   <li>没有服务端确认（inspect / confirm 不支持），结果以异步通知与查单为准。取消 = 先查单：不存在或已关闭直接返回，已支付抛 STATE，否则关单
 *   <li>同步应答一律 HTTP 200，看 code / sub_code：20000 → UNKNOWN_OUTCOME（限流 sub_code 为 RATE_LIMITED）；20001、40006、验签 / AppID 类 40002 → AUTH_FAILED；
 *       40004 的 ACQ.SYSTEM_ERROR → UNKNOWN_OUTCOME，ACQ.SELLER_BALANCE_NOT_ENOUGH → RETRYABLE，ACQ.TRADE_NOT_EXIST → TOKEN_INVALID；退款的
 *       交易状态不对 / 已完结 / 金额超过可退 → BUSINESS_REJECTED（ALREADY_REFUNDED，平台转人工）；其余 → STATE
 *   <li>异步通知回 {@code success}（{@link ParsedWebhook#ackBody()}）；退款不靠通知，靠退款应答与退款查询
 * </ul>
 * 日志只记接口名与错误码，不记请求 / 应答体（含买家账号）。
 */
public final class AlipayPaymentProvider implements PaymentProvider {

    private static final Logger log = LoggerFactory.getLogger(AlipayPaymentProvider.class);

    public static final String CODE = "alipay";

    static final String DEFAULT_GATEWAY = "https://openapi.alipay.com/gateway.do";
    static final String ACK = "success";
    static final JsonMapper JSON = JsonMapper.builder().build();
    static final Currency CNY = Currency.getInstance("CNY");
    /** 商户订单号 / 退款请求号：支付宝要求字母、数字、下划线（平台单号另含连字符），64 位以内。 */
    static final Pattern OUT_NO = Pattern.compile("[A-Za-z0-9_\\-]{1,64}");

    static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    static final Set<String> CAPABILITIES = Stream.of(
                    PaymentCapability.ALIPAY,
                    PaymentCapability.REFUND,
                    PaymentCapability.PARTIAL_REFUND,
                    PaymentCapability.SETTLEMENT_REPORT)
            .map(Enum::name)
            .collect(Collectors.toUnmodifiableSet());

    private final Map<Long, HttpClient> clients = new ConcurrentHashMap<>();
    private final Payments payments = new Payments();
    private final Refunds refunds = new Refunds();
    private final Reconciliation reconciliation = new Reconciliation();
    private final Webhooks webhooks = new Webhooks();

    @Override
    public ProviderDescriptor descriptor() {
        return new ProviderDescriptor(CODE, "Alipay", "1.1", CAPABILITIES);
    }

    /** AppID、回调地址与两项密钥齐全即 UP（不访问支付宝）。 */
    @Override
    public HealthStatus health(CallContext ctx) {
        return configured(ctx)
                ? HealthStatus.up(ctx.clock().instant())
                : HealthStatus.down(
                        "app-id / notify-url / keys missing", ctx.clock().instant());
    }

    @Override
    public WebhookPort webhooks() {
        return webhooks;
    }

    /** 前端没有要用的公开参数（跳转地址由服务端签好）。 */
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

    // ---------------------------------------------------------------- 配置

    static boolean configured(CallContext ctx) {
        return Stream.of("app-id", "notify-url").allMatch(k -> present(ctx.setting(k)))
                && Stream.of("appPrivateKey", "alipayPublicKey")
                        .allMatch(k -> present(ctx.credentials().get(k)));
    }

    private static boolean present(Optional<String> v) {
        return v.filter(s -> !s.isBlank()).isPresent();
    }

    private static String required(CallContext ctx, String key) {
        return ctx.setting(key)
                .filter(s -> !s.isBlank())
                .orElseThrow(() -> SpiException.authFailed("alipay setting missing: " + key));
    }

    static String gateway(CallContext ctx) {
        return ctx.setting("gateway-url").filter(s -> !s.isBlank()).orElse(DEFAULT_GATEWAY);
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

    private static PrivateKey appKey(CallContext ctx) {
        try {
            return AlipayCrypto.privateKey(ctx.credentials().require("appPrivateKey"));
        } catch (IllegalArgumentException e) {
            throw SpiException.authFailed(e.getMessage());
        }
    }

    private static PublicKey alipayKey(CallContext ctx) {
        String pem = ctx.credentials().get("alipayPublicKey").orElse(null);
        if (pem == null || pem.isBlank()) {
            return null;
        }
        try {
            return AlipayCrypto.publicKey(pem);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** 公共参数加业务参数并签名（timestamp 按北京时间）。 */
    static Map<String, String> signed(CallContext ctx, String method, Map<String, String> extra, ObjectNode biz) {
        Map<String, String> p = new LinkedHashMap<>();
        p.put("app_id", required(ctx, "app-id"));
        p.put("method", method);
        p.put("format", "JSON");
        p.put("charset", "utf-8");
        p.put("sign_type", "RSA2");
        p.put(
                "timestamp",
                LocalDateTime.ofInstant(ctx.clock().instant(), AlipayBill.BEIJING)
                        .format(TIME));
        p.put("version", "1.0");
        p.putAll(extra);
        p.put("biz_content", JSON.writeValueAsString(biz));
        p.put("sign", AlipayCrypto.sign(appKey(ctx), AlipayCrypto.signContent(p, Set.of("sign"))));
        return p;
    }

    // ---------------------------------------------------------------- 网关调用

    /** 一次网关应答：code 为 10000 即成功；body 为应答节点（已验签）。 */
    record Reply(String code, String subCode, JsonNode body) {

        boolean ok() {
            return "10000".equals(code);
        }
    }

    Reply call(CallContext ctx, String method, ObjectNode biz) {
        ctx.checkDeadline();
        String form = AlipayCrypto.form(signed(ctx, method, Map.of(), biz));
        HttpRequest req = HttpRequest.newBuilder(URI.create(gateway(ctx) + "?charset=utf-8"))
                .timeout(Duration.ofMillis(longSetting(ctx, "read-timeout-ms", 10000)))
                .header("Content-Type", "application/x-www-form-urlencoded;charset=utf-8")
                .header("Accept", "application/json")
                .header("User-Agent", "shop-plugin-payment-alipay")
                .POST(HttpRequest.BodyPublishers.ofString(form, StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> res;
        try {
            res = http(ctx).send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw SpiException.unknownOutcome("alipay " + method + " io error", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw SpiException.unknownOutcome("alipay call interrupted", e);
        }
        int s = res.statusCode();
        if (s / 100 != 2) {
            log.warn("alipay {} http status {}", method, s);
            if (s == 429) {
                throw SpiException.rateLimited("alipay " + method + " 429", null);
            }
            if (s == 401 || s == 403) {
                throw SpiException.authFailed("alipay " + method + " " + s);
            }
            throw SpiException.unknownOutcome("alipay " + method + " http " + s, null);
        }
        return reply(ctx, method, res.body());
    }

    /** 截取应答节点原文验签再解析；成功应答必须验签通过，失败应答带签名时也验。 */
    static Reply reply(CallContext ctx, String method, String text) {
        String node = method.replace('.', '_') + "_response";
        String raw = AlipayCrypto.rawField(text, node);
        if (raw == null) {
            raw = AlipayCrypto.rawField(text, "error_response");
        }
        if (raw == null || !raw.startsWith("{")) {
            throw SpiException.unknownOutcome("alipay " + method + " returned no response node", null);
        }
        JsonNode body;
        try {
            body = JSON.readTree(raw);
        } catch (JacksonException e) {
            throw SpiException.unknownOutcome("alipay " + method + " returned non-json", null);
        }
        String code = body.path("code").asString("");
        String sign = unquote(AlipayCrypto.rawField(text, "sign"));
        boolean verify =
                ctx.setting("verify-responses").map(Boolean::parseBoolean).orElse(true);
        if (verify && ("10000".equals(code) || sign != null)) {
            PublicKey key = alipayKey(ctx);
            if (key == null || !AlipayCrypto.verify(key, raw, sign)) {
                log.error(
                        "alipay {} response signature invalid for connection {}",
                        method,
                        ctx.connection().connectionId());
                throw SpiException.unknownOutcome("alipay response signature invalid", null);
            }
        }
        return new Reply(code, body.path("sub_code").asString(""), body);
    }

    private static String unquote(String raw) {
        if (raw == null || raw.length() < 2 || !raw.startsWith("\"")) {
            return null;
        }
        return raw.substring(1, raw.length() - 1).replace("\\/", "/");
    }

    /** 非 10000 按分类抛出；refund 为真时交易状态 / 金额类业务拒绝视为已退款（转人工）。 */
    static SpiException classify(String op, Reply r, boolean refund) {
        String code = r.code();
        String sub = r.subCode();
        log.warn("alipay {} failed: code={} sub_code={}", op, code, sub);
        String msg = "alipay " + op + " " + code + " " + sub;
        String lower = sub.toLowerCase(java.util.Locale.ROOT);
        if (lower.contains("call-limited") || lower.contains("call_limited")) {
            return SpiException.rateLimited(msg, null);
        }
        return switch (code) {
            case "20000" -> SpiException.unknownOutcome(msg, null);
            case "20001", "40006" -> SpiException.authFailed(msg);
            case "40002" ->
                lower.contains("signature") || lower.contains("app-id") || lower.contains("app_id")
                        ? SpiException.authFailed(msg)
                        : SpiException.invalidRequest(PaymentReasons.STATE, msg);
            case "40004" ->
                switch (sub) {
                    case "ACQ.SYSTEM_ERROR" -> SpiException.unknownOutcome(msg, null);
                    case "ACQ.SELLER_BALANCE_NOT_ENOUGH" -> SpiException.retryable(msg);
                    case "ACQ.TRADE_NOT_EXIST" -> SpiException.invalidRequest(PaymentReasons.TOKEN_INVALID, msg);
                    case "ACQ.TRADE_STATUS_ERROR", "ACQ.TRADE_HAS_FINISHED", "ACQ.REFUND_AMT_NOT_EQUAL_TOTAL" ->
                        refund
                                ? SpiException.businessRejected(PaymentReasons.ALREADY_REFUNDED, msg)
                                : SpiException.invalidRequest(PaymentReasons.STATE, msg);
                    default -> SpiException.invalidRequest(PaymentReasons.STATE, msg);
                };
            default -> SpiException.invalidRequest(PaymentReasons.STATE, msg);
        };
    }

    // ---------------------------------------------------------------- 工具

    static String outNo(String v, String what) {
        if (v == null || !OUT_NO.matcher(v).matches()) {
            throw SpiException.invalidRequest(PaymentReasons.TOKEN_INVALID, "alipay " + what + " malformed");
        }
        return v;
    }

    /** 渠道退款号：商户订单号与退款请求号（查退款两个都要）。 */
    static String refundId(String outTradeNo, String outRequestNo) {
        return outTradeNo + ":" + outRequestNo;
    }

    static String yuanText(Money m) {
        if (!CNY.equals(m.currency())) {
            throw SpiException.invalidRequest(PaymentReasons.STATE, "alipay supports CNY only");
        }
        return m.amount().setScale(2, java.math.RoundingMode.UNNECESSARY).toPlainString();
    }

    static Money yuan(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        return Money.of(new BigDecimal(text.trim()), CNY);
    }

    private static String limit(String s, int codePoints) {
        if (s == null) {
            return null;
        }
        return s.codePointCount(0, s.length()) <= codePoints ? s : s.substring(0, s.offsetByCodePoints(0, codePoints));
    }

    static Instant beijing(String text, Instant fallback) {
        if (text == null || text.isBlank()) {
            return fallback;
        }
        try {
            return LocalDateTime.parse(text.trim(), TIME)
                    .atZone(AlipayBill.BEIJING)
                    .toInstant();
        } catch (RuntimeException e) {
            return fallback;
        }
    }

    /** trade_status → 渠道状态。没有「付款失败」：付不了款的买家留在收银台，交易到期关闭。 */
    static PaymentStatus status(String tradeStatus) {
        return switch (tradeStatus == null ? "" : tradeStatus) {
            case "TRADE_SUCCESS", "TRADE_FINISHED" -> PaymentStatus.SUCCEEDED;
            case "TRADE_CLOSED" -> PaymentStatus.CANCELED;
            default -> PaymentStatus.REQUIRES_PAYMENT_METHOD;
        };
    }

    private static ObjectNode outTrade(String outTradeNo) {
        ObjectNode b = JSON.createObjectNode();
        b.put("out_trade_no", outNo(outTradeNo, "out_trade_no"));
        return b;
    }

    /** 查单；支付宝上还没有这笔交易（买家没打开过跳转地址）返回 null。 */
    private JsonNode queryOrder(CallContext ctx, String outTradeNo) {
        Reply r = call(ctx, "alipay.trade.query", outTrade(outTradeNo));
        if (r.ok()) {
            return r.body();
        }
        if ("40004".equals(r.code()) && "ACQ.TRADE_NOT_EXIST".equals(r.subCode())) {
            return null;
        }
        throw classify("query", r, false);
    }

    // ---------------------------------------------------------------- 收款

    final class Payments implements PaymentsPort {

        @Override
        public PaymentOutcome create(CallContext ctx, CreatePaymentRequest req) {
            String outTradeNo = outNo(req.txnNo(), "out_trade_no");
            String client = req.clientType() == null ? "web" : req.clientType();
            if (client.equals("miniprogram") || client.equals("app")) {
                throw SpiException.invalidRequest(PaymentReasons.STATE, "alipay page pay needs a browser: " + client);
            }
            boolean wap = client.equals("h5");
            ObjectNode biz = JSON.createObjectNode();
            biz.put("out_trade_no", outTradeNo);
            biz.put("total_amount", yuanText(req.amount()));
            biz.put("subject", limit(subject(ctx, req), 256));
            biz.put("product_code", wap ? "QUICK_WAP_WAY" : "FAST_INSTANT_TRADE_PAY");
            Instant expire =
                    ctx.clock().instant().plus(Duration.ofMinutes(longSetting(ctx, "time-expire-minutes", 30)));
            biz.put(
                    "time_expire",
                    LocalDateTime.ofInstant(expire, AlipayBill.BEIJING).format(TIME));
            Map<String, String> extra = new LinkedHashMap<>();
            extra.put("notify_url", required(ctx, "notify-url"));
            String ret = returnUrl(ctx, req.transferGroup());
            if (ret != null) {
                extra.put("return_url", ret);
                if (wap) {
                    biz.put("quit_url", ret);
                }
            }
            Map<String, String> p = signed(ctx, wap ? "alipay.trade.wap.pay" : "alipay.trade.page.pay", extra, biz);
            String url = gateway(ctx) + "?" + AlipayCrypto.form(p);
            return new PaymentOutcome.AwaitingMethod(outTradeNo, new FrontAction(FrontAction.Type.REDIRECT_URL, url));
        }

        private String subject(CallContext ctx, CreatePaymentRequest req) {
            if (req.statementDescriptor() != null && !req.statementDescriptor().isBlank()) {
                return req.statementDescriptor();
            }
            String base = ctx.setting("subject").filter(s -> !s.isBlank()).orElse("订单支付");
            return req.transferGroup() == null ? base : base + " " + req.transferGroup();
        }

        private String returnUrl(CallContext ctx, String parent) {
            String t = ctx.setting("return-url").filter(s -> !s.isBlank()).orElse(null);
            if (t == null) {
                return null;
            }
            return t.replace("{parent}", parent == null ? "" : AlipayCrypto.enc(parent));
        }

        @Override
        public MethodPreview inspect(CallContext ctx, String confirmationToken) {
            throw SpiException.unsupported("alipay inspect");
        }

        @Override
        public PaymentOutcome confirm(CallContext ctx, ConfirmRequest request) {
            throw SpiException.unsupported("alipay confirm");
        }

        @Override
        public PaymentDetails query(CallContext ctx, String channelPaymentId) {
            JsonNode o = queryOrder(ctx, channelPaymentId);
            if (o == null) {
                return new PaymentDetails(
                        channelPaymentId,
                        PaymentStatus.REQUIRES_PAYMENT_METHOD,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null);
            }
            return details(o, channelPaymentId);
        }

        @Override
        public void cancel(CallContext ctx, String channelPaymentId) {
            JsonNode order = queryOrder(ctx, channelPaymentId);
            if (order == null) {
                // 买家没打开过跳转地址：支付宝上没有单可关，旧地址在 time_expire 后不能再付；万一付了按重复支付退款
                return;
            }
            PaymentStatus st = status(order.path("trade_status").asString(""));
            if (st == PaymentStatus.SUCCEEDED) {
                throw SpiException.invalidRequest(PaymentReasons.STATE, "alipay trade already paid");
            }
            if (st == PaymentStatus.CANCELED) {
                return;
            }
            Reply r = call(ctx, "alipay.trade.close", outTrade(channelPaymentId));
            if (r.ok() || "ACQ.TRADE_NOT_EXIST".equals(r.subCode())) {
                return;
            }
            if ("ACQ.TRADE_STATUS_ERROR".equals(r.subCode())) {
                JsonNode again = queryOrder(ctx, channelPaymentId);
                if (again != null && status(again.path("trade_status").asString("")) == PaymentStatus.SUCCEEDED) {
                    throw SpiException.invalidRequest(PaymentReasons.STATE, "alipay trade already paid");
                }
                return;
            }
            throw classify("close", r, false);
        }
    }

    static PaymentDetails details(JsonNode o, String outTradeNo) {
        PaymentStatus st = status(o.path("trade_status").asString(""));
        Money total = yuan(o.path("total_amount").asString(null));
        Money received = st == PaymentStatus.SUCCEEDED ? total : null;
        String tradeNo = o.path("trade_no").asString(null);
        String buyer = o.path("buyer_open_id").asString(o.path("buyer_user_id").asString(null));
        MethodPreview method = buyer == null || buyer.isBlank()
                ? null
                : new MethodPreview(null, MethodType.ALIPAY, "alipay:" + buyer, "alipay", null, null, null, "CN");
        return new PaymentDetails(
                o.path("out_trade_no").asString(outTradeNo),
                st,
                total,
                received,
                tradeNo,
                tradeNo,
                null,
                null,
                method,
                null,
                null);
    }

    // ---------------------------------------------------------------- 退款

    final class Refunds implements RefundsPort {

        @Override
        public RefundOutcome refund(CallContext ctx, RefundRequest req) {
            String outTradeNo = outNo(req.channelPaymentId(), "out_trade_no");
            String outRequestNo = outNo(req.attemptNo(), "out_request_no");
            ObjectNode biz = JSON.createObjectNode();
            biz.put("out_trade_no", outTradeNo);
            biz.put("refund_amount", yuanText(req.amount()));
            biz.put("out_request_no", outRequestNo);
            if (req.reason() != null && !req.reason().isBlank()) {
                biz.put("refund_reason", limit(req.reason(), 256));
            }
            Reply r = call(ctx, "alipay.trade.refund", biz);
            if (!r.ok()) {
                throw classify("refund", r, true);
            }
            if ("Y".equals(r.body().path("fund_change").asString(""))) {
                return RefundOutcome.of(RefundStatus.SUCCEEDED, refundId(outTradeNo, outRequestNo), req.amount(), null);
            }
            // fund_change = N：同一退款请求号重复提交时也是 N（之前那次可能已退成），以退款查询为准
            RefundOutcome q = queryRefund(ctx, outTradeNo, outRequestNo);
            return q.amount() == null ? RefundOutcome.of(q.status(), q.channelRefundId(), req.amount(), null) : q;
        }

        @Override
        public RefundOutcome query(CallContext ctx, String channelRefundId) {
            int i = channelRefundId == null ? -1 : channelRefundId.indexOf(':');
            if (i <= 0) {
                throw SpiException.invalidRequest(PaymentReasons.TOKEN_INVALID, "alipay refund id malformed");
            }
            return queryRefund(ctx, channelRefundId.substring(0, i), channelRefundId.substring(i + 1));
        }

        /**
         * 退款查询：返回了这笔退款（out_request_no 有值）且 refund_status 为空或 REFUND_SUCCESS 即已退成；查不到退款记录按处理中（退款请求未到支付宝时
         * 平台按超时规则处理，不当成失败另起一笔）。
         */
        private RefundOutcome queryRefund(CallContext ctx, String outTradeNo, String outRequestNo) {
            ObjectNode biz = outTrade(outTradeNo);
            biz.put("out_request_no", outNo(outRequestNo, "out_request_no"));
            biz.putArray("query_options").add("gmt_refund_pay");
            Reply r = call(ctx, "alipay.trade.fastpay.refund.query", biz);
            if (!r.ok()) {
                throw classify("refund-query", r, true);
            }
            JsonNode b = r.body();
            String id = refundId(outTradeNo, outRequestNo);
            boolean found = !b.path("out_request_no").asString("").isBlank()
                    || !b.path("refund_amount").asString("").isBlank();
            String st = b.path("refund_status").asString("");
            RefundStatus status = found && (st.isBlank() || "REFUND_SUCCESS".equals(st))
                    ? RefundStatus.SUCCEEDED
                    : RefundStatus.PENDING;
            return RefundOutcome.of(status, id, yuan(b.path("refund_amount").asString(null)), null);
        }
    }

    // ---------------------------------------------------------------- 异步通知

    final class Webhooks implements WebhookPort {

        @Override
        public ParsedWebhook parse(CallContext ctx, WebhookRequest req) {
            Map<String, String> p = AlipayCrypto.parseForm(req.body());
            PublicKey key = alipayKey(ctx);
            String sign = p.get("sign");
            if (key == null
                    || !"RSA2".equals(p.get("sign_type"))
                    || !AlipayCrypto.verify(key, AlipayCrypto.signContent(p, Set.of("sign", "sign_type")), sign)) {
                throw invalidSignature("signature invalid or key missing");
            }
            String appId = ctx.setting("app-id").orElse("");
            if (!appId.isBlank() && !appId.equals(p.get("app_id"))) {
                throw invalidSignature("app_id mismatch");
            }
            String seller = ctx.setting("seller-id").orElse("");
            if (!seller.isBlank() && p.containsKey("seller_id") && !seller.equals(p.get("seller_id"))) {
                throw invalidSignature("seller_id mismatch");
            }
            String outTradeNo = p.getOrDefault("out_trade_no", "");
            String status = p.getOrDefault("trade_status", "");
            String outBizNo = p.getOrDefault("out_biz_no", "");
            boolean refundNotice = !outBizNo.isBlank()
                    || !p.getOrDefault("refund_fee", "").isBlank()
                    || !p.getOrDefault("gmt_refund", "").isBlank();
            // 收件箱去重键：同一交易同一状态只认一次（notify_id 是否在重发间不变未见承诺，不依赖它）
            String id = outTradeNo + ":" + status + (refundNotice ? ":" + outBizNo : "");
            PaymentEvent event = refundNotice ? null : event(id, p, ctx.clock().instant());
            return new ParsedWebhook(id, p.getOrDefault("notify_type", "trade_status_sync") + ":" + status, event, ACK);
        }

        private SpiException invalidSignature(String why) {
            return SpiException.invalidRequest(PaymentReasons.WEBHOOK_SIGNATURE_INVALID, "alipay notify " + why);
        }
    }

    /** 只发布付款成功；交易关闭（超时未付、全额退款后）不发布，由查单与关单推进；退款通知由退款应答与查询覆盖。 */
    static PaymentEvent event(String id, Map<String, String> p, Instant now) {
        String status = p.getOrDefault("trade_status", "");
        if (!status.equals("TRADE_SUCCESS") && !status.equals("TRADE_FINISHED")) {
            return null;
        }
        String tradeNo = p.get("trade_no");
        return new PaymentEvent(
                id,
                EventType.PAYMENT_SUCCEEDED,
                status,
                p.get("out_trade_no"),
                tradeNo,
                null,
                null,
                tradeNo,
                yuan(p.get("total_amount")),
                null,
                null,
                null,
                beijing(p.get("gmt_payment"), now));
    }

    // ---------------------------------------------------------------- 对账

    final class Reconciliation implements ReconciliationPort {

        /** UTC 日 [day, day + 1) 跨北京日 day 与 day + 1 两份账单：都取下来，按完成时间过滤（同微信支付）。 */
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
            ObjectNode biz = JSON.createObjectNode();
            biz.put("bill_type", "trade");
            biz.put("bill_date", billDate.toString());
            Reply r = call(ctx, "alipay.data.dataservice.bill.downloadurl.query", biz);
            if (!r.ok()) {
                if ("isp.bill_not_exist".equalsIgnoreCase(r.subCode())) {
                    if (pastReadyTime(ctx, billDate)) {
                        return List.of();
                    }
                    throw SpiException.retryable("alipay bill " + billDate + " not ready");
                }
                throw classify("bill", r, false);
            }
            String url = r.body().path("bill_download_url").asString("");
            if (url.isBlank()) {
                throw SpiException.retryable("alipay bill " + billDate + " has no download url");
            }
            byte[] zip = download(ctx, url, billDate);
            try {
                return AlipayBill.parseZip(zip);
            } catch (RuntimeException e) {
                throw SpiException.retryable("alipay bill " + billDate + " unparsable: "
                        + e.getClass().getSimpleName());
            }
        }

        /** 下载地址是另一台主机上的临时链接（不签名），按字节取 zip。 */
        private byte[] download(CallContext ctx, String url, LocalDate billDate) {
            ctx.checkDeadline();
            HttpRequest req;
            try {
                req = HttpRequest.newBuilder(URI.create(url))
                        .timeout(Duration.ofMillis(longSetting(ctx, "read-timeout-ms", 10000)))
                        .header("User-Agent", "shop-plugin-payment-alipay")
                        .GET()
                        .build();
            } catch (IllegalArgumentException e) {
                throw SpiException.retryable("alipay bill " + billDate + " url malformed");
            }
            HttpResponse<byte[]> res;
            try {
                res = http(ctx).send(req, HttpResponse.BodyHandlers.ofByteArray());
            } catch (IOException e) {
                throw SpiException.retryable("alipay bill download io error");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw SpiException.retryable("alipay bill download interrupted");
            }
            if (res.statusCode() / 100 != 2) {
                throw SpiException.retryable("alipay bill download " + res.statusCode());
            }
            return res.body();
        }

        /** 账单 date 在北京时间 date + 1 的 bill-ready-hour（缺省 10 点）后可下载，留 30 分钟余量；过了仍「账单不存在」就是当日没有交易。 */
        private boolean pastReadyTime(CallContext ctx, LocalDate billDate) {
            Instant ready = LocalDateTime.of(billDate.plusDays(1), LocalTime.MIDNIGHT)
                    .plusHours(longSetting(ctx, "bill-ready-hour", 10))
                    .plusMinutes(30)
                    .atZone(AlipayBill.BEIJING)
                    .toInstant();
            return !ctx.clock().instant().isBefore(ready);
        }

        @Override
        public EventPage listEvents(CallContext ctx, Instant since) {
            throw SpiException.unsupported("alipay listEvents");
        }
    }
}
