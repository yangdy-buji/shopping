package com.yuanyuan.channel.logistics.api;

import java.util.Map;

/**
 * 物流入站 webhook（专题“系统交互”§2 入站流水线；仿 channel-payment 的 PaymentWebhookApi）。只被 web-hook 调用：/webhooks/logistics/{provider}
 * 收到请求后原样转交。本模块按 provider 选 {@link LogisticsProvider#parseWebhook} 验签 → 原文写 logistics_webhook_inbox（(provider, channel_event_id) 唯一，
 * 重复投递直接返回成功）→ 在同一事务内发布标准事件 {@code com.yuanyuan.events.channel.logistics} 的 ChannelTrackingEvent / ChannelCostAdjustedEvent /
 * ChannelVoidResultEvent（只有本模块能构造）→ 返回，web-hook 据结果 7 秒内回 2xx（变更 iteration-3 #13）。
 */
public interface LogisticsWebhookApi {

    /** 推送地址最后一段的密钥转交时用的头名（cn-#126，供应商推送没有签名时用）；请求自己带的同名头由 web-hook 丢弃。 */
    String PATH_TOKEN_HEADER = com.yuanyuan.spi.logistics.WebhookRequest.PATH_TOKEN;

    /**
     * @param provider easypost（本地模拟服务按同一签名方式自签）
     * @param headers 原始请求头（名称小写）
     * @param body 原始请求体（验签需要逐字节原文）
     * @throws com.yuanyuan.common.BizException CHANNEL_LOGISTICS_WEBHOOK_SIGNATURE_INVALID（web-hook 回 400）
     */
    WebhookAck receive(String provider, Map<String, String> headers, byte[] body);

    /**
     * 统一入口 {@code /webhooks/logistics/{code}/{connectionId}}（平台 SPI 计划 M3，SPI 规范页「Webhook」）：按指定连接验签，其余同上；
     * 旧路径 {@code /webhooks/logistics/{provider}} 是默认连接的别名。不存在的连接按验签失败拒绝。收件箱去重键不变（同一事件经两条路径只记一行）。
     */
    default WebhookAck receive(String provider, String connectionId, Map<String, String> headers, byte[] body) {
        if (connectionId == null) {
            return receive(provider, headers, body);
        }
        throw new UnsupportedOperationException("connection-scoped logistics webhooks");
    }

    /**
     * @param status RECEIVED / PUBLISHED / DUPLICATE / IGNORED（不关心的事件类型或测试模式事件）；一次多单时任一单发布即 PUBLISHED，否则有重复为 DUPLICATE
     * @param channelEventId 一次多单时为第一单的事件 ID
     * @param responseBody 供应商要求的应答正文（cn-#33，快递鸟 JSON），为空时 web-hook 回自己的回执
     * @param responseContentType 应答正文的内容类型，为空按 text/plain
     */
    record WebhookAck(
            String provider, String channelEventId, String status, String responseBody, String responseContentType) {

        public WebhookAck(String provider, String channelEventId, String status) {
            this(provider, channelEventId, status, null, null);
        }
    }
}
