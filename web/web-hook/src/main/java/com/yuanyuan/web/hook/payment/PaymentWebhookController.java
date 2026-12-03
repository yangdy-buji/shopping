package com.yuanyuan.web.hook.payment;

import com.yuanyuan.channel.payment.api.PaymentWebhookApi;
import com.yuanyuan.web.hook.WebhookRequests;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * 支付 webhook 的统一入口（平台 SPI 计划 M5；SPI 规范页「webhook 入口」）：{@code /webhooks/payment/{code}/{connectionId}}，用该连接的密钥验签
 * （Stripe 的 webhookSecret、PayPal 的 webhookId）。旧路径 /webhooks/stripe、/webhooks/paypal 保留为默认连接的别名；外部后台登记新路径属于
 * 上线前配置（handoff）。与旧入口相同：不走会话与 CSRF，请求体按原始字节读取；收件箱去重键不变，同一事件从哪条路径进来都只发布一次。
 */
@Tag(name = "webhook-payment")
@RestController
class PaymentWebhookController {

    private final PaymentWebhookApi webhooks;

    PaymentWebhookController(PaymentWebhookApi webhooks) {
        this.webhooks = webhooks;
    }

    record Ack(boolean received, String status) {}

    /**
     * 渠道要求固定应答正文时（支付宝异步通知要回 {@code success}，否则约 25 小时内反复重发；cn-#32）回 200 text/plain 原样正文，重复与忽略的事件也一样；
     * 其余渠道回 JSON 回执。支付宝通知是表单（application/x-www-form-urlencoded）：请求体按原始字节读，前面的过滤器先读了参数时由 Spring 按参数还原。
     */
    @Operation(summary = "支付事件回调（按连接验签）")
    @PostMapping(path = "/webhooks/payment/{code:[a-z0-9-]{1,32}}/{connectionId:[A-Za-z0-9._-]{1,64}}")
    ResponseEntity<?> receive(
            @PathVariable String code,
            @PathVariable String connectionId,
            @RequestBody(required = false) byte[] body,
            HttpServletRequest request) {
        PaymentWebhookApi.WebhookAck ack =
                webhooks.receive(code, connectionId, WebhookRequests.headers(request), WebhookRequests.body(body));
        if (ack.responseBody() != null) {
            return ResponseEntity.ok().contentType(MediaType.TEXT_PLAIN).body(ack.responseBody());
        }
        return ResponseEntity.ok(new Ack(true, ack.status()));
    }
}
