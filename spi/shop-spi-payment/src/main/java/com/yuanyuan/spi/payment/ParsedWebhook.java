package com.yuanyuan.spi.payment;

/**
 * @param event 标准化事件；不关心的事件类型为空（平台只落收件箱、不发布）
 * @param ackBody 渠道要求的应答正文（契约 1.1 追加，中国站 cn-#32）：不为空时平台对这次投递（含重复、忽略的事件）回 200 text/plain 原样正文，
 *     如支付宝异步通知要回 {@code success}，否则会反复重发；为空时平台回 JSON 回执（Stripe、PayPal、微信支付）
 */
public record ParsedWebhook(String channelEventId, String rawType, PaymentEvent event, String ackBody) {

    /** 契约 1.0 的形状：平台回 JSON 回执。 */
    public ParsedWebhook(String channelEventId, String rawType, PaymentEvent event) {
        this(channelEventId, rawType, event, null);
    }
}
