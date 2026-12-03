package com.yuanyuan.channel.payment.api;

import java.util.Map;

/**
 * 入站 webhook（专题“系统交互”§2 入站流水线；支付“webhook 处理”）。只被 web-hook 调用：/webhooks/{provider} 收到请求后原样转交。
 * 本模块验签（Stripe-Signature + 时间戳防重放）→ 原文写 payment_webhook_inbox（(provider, channel_event_id) 唯一，重复投递直接返回成功）
 * → 转为标准事件并在同一事务内发布 {@code com.yuanyuan.events.channel.payment.ChannelPaymentEvent}（只有本模块能构造）→ 返回，
 * web-hook 据结果快速回 2xx。
 *
 * <p>设计只写“web-hook 写收件箱再由渠道模块发应用事件”，未给入口签名；事件只能由本模块构造，因此由本接口承接（变更 #19）。
 */
public interface PaymentWebhookApi {

    /**
     * @param provider stripe / paypal
     * @param headers 原始请求头（名称小写）
     * @param body 原始请求体（验签需要逐字节原文）
     * @throws com.yuanyuan.common.BizException CHANNEL_PAYMENT_WEBHOOK_SIGNATURE_INVALID（web-hook 回 400）
     */
    WebhookAck receive(String provider, Map<String, String> headers, byte[] body);

    /**
     * 统一入口 {@code /webhooks/payment/{code}/{connectionId}}（平台 SPI 计划 M5）：用该连接的密钥验签。旧路径 /webhooks/stripe、/webhooks/paypal
     * 是默认连接的别名（{@link #receive(String, Map, byte[])}）。
     *
     * @param connectionId 连接 id；{@code null} 为默认连接
     */
    default WebhookAck receive(String provider, String connectionId, Map<String, String> headers, byte[] body) {
        return receive(provider, headers, body);
    }

    /**
     * @param status RECEIVED / PUBLISHED / DUPLICATE / IGNORED（不关心的事件类型）
     * @param responseBody 渠道要求的应答正文（支付宝异步通知回 {@code success}，cn-#32）：不为空时 web-hook 原样回 text/plain，否则回 JSON 回执
     */
    record WebhookAck(String provider, String channelEventId, String status, String responseBody) {

        public WebhookAck(String provider, String channelEventId, String status) {
            this(provider, channelEventId, status, null);
        }
    }
}
