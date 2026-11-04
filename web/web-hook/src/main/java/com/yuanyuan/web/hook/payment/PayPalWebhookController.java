package com.yuanyuan.web.hook.payment;

import com.yuanyuan.channel.payment.api.PaymentWebhookApi;
import com.yuanyuan.web.hook.WebhookRequests;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * PayPal webhook（迭代 5 切片 5E；支付“PayPal 渠道（一期，直连）”）：原样转交 PaymentWebhookApi，由 channel-payment 按 PayPal 规则验签
 * （默认调 verify-webhook-signature，原始请求体逐字节参与）→ 收件箱 → 发布 ChannelPaymentEvent；验签失败 400，渠道验签接口不可用 5xx（PayPal 重投）。
 * 与 Stripe 入口相同：/webhooks 不走会话与 CSRF，请求体按原始字节读取。不编排业务、不读写表。
 */
@Tag(name = "webhook-payment")
@RestController
class PayPalWebhookController {

    private final PaymentWebhookApi webhooks;

    PayPalWebhookController(PaymentWebhookApi webhooks) {
        this.webhooks = webhooks;
    }

    record Ack(boolean received, String status) {}

    @Operation(summary = "PayPal 事件回调（PAYPAL-TRANSMISSION-* 头验签）")
    @PostMapping(path = "/webhooks/paypal")
    Ack paypal(@RequestBody(required = false) byte[] body, HttpServletRequest request) {
        PaymentWebhookApi.WebhookAck ack =
                webhooks.receive("paypal", WebhookRequests.headers(request), WebhookRequests.body(body));
        return new Ack(true, ack.status());
    }
}
