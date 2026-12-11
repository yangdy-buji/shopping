package com.yuanyuan.plugin.paymentpaypal;

import com.yuanyuan.plugin.paymentpaypal.PayPalClient.PayPalHttpException;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.payment.ParsedWebhook;
import com.yuanyuan.spi.payment.PaymentReasons;
import com.yuanyuan.spi.payment.WebhookPort;
import com.yuanyuan.spi.payment.WebhookRequest;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;

/** PayPal webhook 验签（api 或证书）与解析。 */
final class PayPalWebhooks implements WebhookPort {

    private static final Logger log = LoggerFactory.getLogger(PayPalWebhooks.class);

    private final PayPalClient client;
    private final Map<String, PayPalWebhookVerifier> verifiers = new ConcurrentHashMap<>();

    PayPalWebhooks(PayPalClient client) {
        this.client = client;
    }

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

    private static SpiException signatureInvalid() {
        return SpiException.invalidRequest(
                PaymentReasons.WEBHOOK_SIGNATURE_INVALID, "paypal webhook signature invalid");
    }

    private PayPalWebhookVerifier verifier(CallContext ctx) {
        String hostsSetting = ctx.setting("cert-hosts").orElse("");
        List<String> hosts = hostsSetting.isBlank()
                ? PayPalPaymentProvider.DEFAULT_CERT_HOSTS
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
                            HttpResponse<String> res = client.send(
                                    ctx,
                                    HttpRequest.newBuilder(uri)
                                            .timeout(PayPalClient.readTimeout(ctx))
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
            JsonNode r = client.call(ctx, "POST", "/v1/notifications/verify-webhook-signature", req, null);
            return "SUCCESS".equals(PayPalJson.text(r, "verification_status"));
        } catch (PayPalHttpException e) {
            if (e.status >= 400 && e.status < 500 && e.status != 401 && e.status != 429) {
                return false; // 请求不完整（缺头）等
            }
            throw client.fail("verify-webhook-signature", e);
        }
    }

    private static String q(String s) {
        return s == null ? "null" : PayPalJson.JSON.writeValueAsString(s);
    }
}
