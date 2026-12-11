package com.yuanyuan.plugin.paymentalipay;

import com.yuanyuan.pluginkit.PluginSettings;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.payment.PaymentReasons;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/** 支付宝网关客户端：连接参数、请求签名、应答验签与错误分类。日志只记接口名与错误码。 */
final class AlipayClient {

    private static final Logger log = LoggerFactory.getLogger(AlipayClient.class);

    static final String DEFAULT_GATEWAY = "https://openapi.alipay.com/gateway.do";

    private final Map<Long, HttpClient> clients = new ConcurrentHashMap<>();

    static boolean configured(CallContext ctx) {
        return Stream.of("app-id", "notify-url").allMatch(k -> PluginSettings.present(ctx.setting(k)))
                && Stream.of("appPrivateKey", "alipayPublicKey")
                        .allMatch(k -> PluginSettings.present(ctx.credentials().get(k)));
    }

    static String gateway(CallContext ctx) {
        return ctx.setting("gateway-url").filter(s -> !s.isBlank()).orElse(DEFAULT_GATEWAY);
    }

    HttpClient http(CallContext ctx) {
        long connect = PluginSettings.longValue(ctx, "connect-timeout-ms", 3000);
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

    static PublicKey alipayKey(CallContext ctx) {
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
        p.put("app_id", PluginSettings.required(ctx, "app-id", "alipay"));
        p.put("method", method);
        p.put("format", "JSON");
        p.put("charset", "utf-8");
        p.put("sign_type", "RSA2");
        p.put(
                "timestamp",
                LocalDateTime.ofInstant(ctx.clock().instant(), AlipayBill.BEIJING)
                        .format(AlipayMapping.TIME));
        p.put("version", "1.0");
        p.putAll(extra);
        p.put("biz_content", AlipayPaymentProvider.JSON.writeValueAsString(biz));
        p.put("sign", AlipayCrypto.sign(appKey(ctx), AlipayCrypto.signContent(p, Set.of("sign"))));
        return p;
    }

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
                .timeout(Duration.ofMillis(PluginSettings.longValue(ctx, "read-timeout-ms", 10000)))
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
            body = AlipayPaymentProvider.JSON.readTree(raw);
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

    /** 查单；支付宝上还没有这笔交易（买家没打开过跳转地址）返回 null。 */
    JsonNode queryOrder(CallContext ctx, String outTradeNo) {
        Reply r = call(ctx, "alipay.trade.query", AlipayMapping.outTrade(outTradeNo));
        if (r.ok()) {
            return r.body();
        }
        if ("40004".equals(r.code()) && "ACQ.TRADE_NOT_EXIST".equals(r.subCode())) {
            return null;
        }
        throw classify("query", r, false);
    }
}
