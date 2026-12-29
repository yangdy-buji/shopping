package com.yuanyuan.plugin.paymentwechatpay;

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
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;

/** 微信支付 APIv3 的 HTTP 客户端：连接参数、请求签名、应答验签与错误分类。日志只记状态码与错误码。 */
final class WechatPayClient {

    private static final Logger log = LoggerFactory.getLogger(WechatPayClient.class);

    static final String DEFAULT_BASE_URL = "https://api.mch.weixin.qq.com";

    private final Map<Long, HttpClient> clients = new ConcurrentHashMap<>();

    static boolean configured(CallContext ctx) {
        return Stream.of("mchid", "appid", "merchant-serial-no", "notify-url")
                        .allMatch(k -> PluginSettings.present(ctx.setting(k)))
                && Stream.of("merchantPrivateKey", "apiV3Key", "wechatpayPublicKey")
                        .allMatch(k -> PluginSettings.present(ctx.credentials().get(k)));
    }

    static String baseUrl(CallContext ctx) {
        return PluginSettings.baseUrl(ctx, "base-url", DEFAULT_BASE_URL);
    }

    private HttpClient http(CallContext ctx) {
        long connect = PluginSettings.longValue(ctx, "connect-timeout-ms", 3000);
        return clients.computeIfAbsent(
                connect,
                c -> HttpClient.newBuilder()
                        .version(HttpClient.Version.HTTP_1_1)
                        .connectTimeout(Duration.ofMillis(c))
                        .followRedirects(HttpClient.Redirect.NEVER)
                        .build());
    }

    static PrivateKey merchantKey(CallContext ctx) {
        try {
            return WechatPayCrypto.privateKey(ctx.credentials().require("merchantPrivateKey"));
        } catch (IllegalArgumentException e) {
            throw SpiException.authFailed(e.getMessage());
        }
    }

    /** 一次已签名的请求；body 为空时是 GET。 */
    record Reply(int status, String body, Map<String, String> headers) {}

    Reply call(CallContext ctx, String method, String pathAndQuery, String body, boolean raw) {
        return send(ctx, method, pathAndQuery, body, raw, null, null);
    }

    /** 上传图片：签名只签 meta，正文是 multipart（官方「图片上传」）。 */
    Reply upload(CallContext ctx, String path, String meta, String contentType, byte[] multipart) {
        return send(ctx, "POST", path, meta, false, contentType, multipart);
    }

    /** signed 是参与签名的正文；payload 为空时它就是请求体。带加密字段的请求须告诉微信用的是哪把公钥，所以一律带 Wechatpay-Serial。 */
    private Reply send(
            CallContext ctx,
            String method,
            String pathAndQuery,
            String signed,
            boolean raw,
            String contentType,
            byte[] payload) {
        ctx.checkDeadline();
        String mchid = PluginSettings.required(ctx, "mchid", "wechatpay");
        String serial = PluginSettings.required(ctx, "merchant-serial-no", "wechatpay");
        long ts = ctx.clock().instant().getEpochSecond();
        String auth = WechatPayCrypto.authorization(mchid, serial, merchantKey(ctx), method, pathAndQuery, ts, signed);
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(baseUrl(ctx) + pathAndQuery))
                .timeout(Duration.ofMillis(PluginSettings.longValue(ctx, "read-timeout-ms", 10000)))
                .header("Authorization", auth)
                .header("Accept", raw ? "*/*" : "application/json")
                .header("User-Agent", "shop-plugin-payment-wechatpay");
        PluginSettings.nonBlank(ctx, "wechatpay-public-key-id").ifPresent(id -> b.header("Wechatpay-Serial", id));
        if (signed == null) {
            b.GET();
        } else if (payload != null) {
            b.header("Content-Type", contentType).POST(HttpRequest.BodyPublishers.ofByteArray(payload));
        } else {
            b.header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(signed, StandardCharsets.UTF_8));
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

    /** 应答里的错误码；不是 JSON 时为空串。 */
    static String errorCode(Reply r) {
        try {
            return WechatPayPaymentProvider.JSON.readTree(r.body()).path("code").asString("");
        } catch (JacksonException | IllegalArgumentException e) {
            return "";
        }
    }

    /** 非 2xx 按分类抛出；refund 为真时 400 INVALID_REQUEST 视为退款业务拒绝（见类注释）。 */
    static SpiException classify(String op, Reply r, boolean refund) {
        String code = errorCode(r);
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

    JsonNode json(CallContext ctx, String op, String method, String path, String body, boolean refund) {
        Reply r = call(ctx, method, path, body, false);
        if (r.status() / 100 != 2) {
            throw classify(op, r, refund);
        }
        if (r.body().isEmpty()) {
            return WechatPayPaymentProvider.JSON.createObjectNode();
        }
        try {
            return WechatPayPaymentProvider.JSON.readTree(r.body());
        } catch (JacksonException e) {
            throw SpiException.unknownOutcome("wechatpay " + op + " returned non-json", null);
        }
    }

    JsonNode queryOrder(CallContext ctx, String outTradeNo) {
        return json(
                ctx,
                "query",
                "GET",
                "/v3/pay/transactions/out-trade-no/" + WechatPayMapping.outNo(outTradeNo, "out_trade_no") + "?mchid="
                        + PluginSettings.required(ctx, "mchid", "wechatpay"),
                null,
                false);
    }
}
