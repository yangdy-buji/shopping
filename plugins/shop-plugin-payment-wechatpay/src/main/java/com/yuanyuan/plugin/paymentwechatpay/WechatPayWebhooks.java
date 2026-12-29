package com.yuanyuan.plugin.paymentwechatpay;

import com.yuanyuan.pluginkit.PluginSettings;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.payment.ParsedWebhook;
import com.yuanyuan.spi.payment.PaymentEvent;
import com.yuanyuan.spi.payment.PaymentReasons;
import com.yuanyuan.spi.payment.WebhookPort;
import com.yuanyuan.spi.payment.WebhookRequest;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Instant;
import java.util.List;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;

/** 微信支付回调：验签、解密与解析。 */
final class WechatPayWebhooks implements WebhookPort {

    /** 解密后的通知 → 标准事件；不关心的返回空。 */
    interface EventMapper {
        PaymentEvent map(String id, String type, JsonNode resource, Instant created);
    }

    private final EventMapper events;

    WechatPayWebhooks(EventMapper events) {
        this.events = events;
    }

    @Override
    public ParsedWebhook parse(CallContext ctx, WebhookRequest req) {
        String body = new String(req.body(), StandardCharsets.UTF_8);
        String apiV3Key = ctx.credentials().get("apiV3Key").orElse("");
        if (apiV3Key.isBlank() || !WechatPayClient.signatureValid(ctx, req.headers(), body)) {
            throw invalidSignature("signature invalid or keys missing");
        }
        long ts;
        try {
            ts = Long.parseLong(req.headers().get("wechatpay-timestamp").trim());
        } catch (NumberFormatException e) {
            throw invalidSignature("timestamp malformed");
        }
        long tolerance = PluginSettings.longValue(ctx, "webhook-tolerance-seconds", 300);
        if (Math.abs(ctx.clock().instant().getEpochSecond() - ts) > tolerance) {
            throw invalidSignature("timestamp outside tolerance");
        }
        JsonNode n;
        JsonNode r;
        try {
            n = WechatPayPaymentProvider.JSON.readTree(body);
            JsonNode res = n.path("resource");
            r = WechatPayPaymentProvider.JSON.readTree(WechatPayCrypto.decrypt(
                    apiV3Key,
                    res.path("associated_data").asString(""),
                    res.path("nonce").asString(""),
                    res.path("ciphertext").asString("")));
        } catch (JacksonException | GeneralSecurityException e) {
            throw invalidSignature("resource cannot be decrypted");
        }
        String mchid = ctx.setting("mchid").orElse("");
        for (String field : List.of("mchid", "combine_mchid", "sp_mchid")) {
            if (!mchid.isBlank() && r.has(field) && !mchid.equals(r.path(field).asString(""))) {
                throw invalidSignature("mchid mismatch");
            }
        }
        String id = n.path("id").asString("");
        String type = n.path("event_type").asString("");
        Instant created = WechatPayMapping.time(
                n.path("create_time").asString(null), ctx.clock().instant());
        return new ParsedWebhook(id, type, events.map(id, type, r, created));
    }

    private SpiException invalidSignature(String why) {
        return SpiException.invalidRequest(PaymentReasons.WEBHOOK_SIGNATURE_INVALID, "wechatpay webhook " + why);
    }
}
