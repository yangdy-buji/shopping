package com.yuanyuan.web.hook.payment;

import com.yuanyuan.channel.payment.api.PaymentWebhookApi;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Stripe webhook（API 与鉴权规范 §10；专题“系统交互”入站流水线）：原样转交 PaymentWebhookApi（验签 → 收件箱 → 发布 ChannelPaymentEvent），
 * 据结果快速回 2xx；验签失败由 CHANNEL_PAYMENT_WEBHOOK_SIGNATURE_INVALID 映射为 400（规范“验签失败返回 400 并告警”）。
 * /webhooks 不走会话与 CSRF（CsrfFilter、AccessInterceptor 只作用于 /api），请求体按原始字节读取，验签需要逐字节原文。
 * 不编排业务、不读写表。
 */
@Tag(name = "webhook-payment")
@RestController
class StripeWebhookController {

    private final PaymentWebhookApi webhooks;

    StripeWebhookController(PaymentWebhookApi webhooks) {
        this.webhooks = webhooks;
    }

    record Ack(boolean received, String status) {}

    @Operation(summary = "Stripe 事件回调（Stripe-Signature 验签）")
    @PostMapping(path = "/webhooks/stripe")
    Ack stripe(@RequestBody(required = false) byte[] body, HttpServletRequest request) {
        PaymentWebhookApi.WebhookAck ack =
                webhooks.receive("stripe", headers(request), body == null ? new byte[0] : body);
        return new Ack(true, ack.status());
    }

    static Map<String, String> headers(HttpServletRequest request) {
        Map<String, String> h = new LinkedHashMap<>();
        for (String name : Collections.list(request.getHeaderNames())) {
            h.put(name.toLowerCase(Locale.ROOT), request.getHeader(name));
        }
        return h;
    }
}
