package com.yuanyuan.channel.logistics.api;

import java.util.Map;

/**
 * 物流入站 webhook（专题“系统交互”§2 入站流水线；仿 channel-payment 的 PaymentWebhookApi）。只被 web-hook 调用：/webhooks/logistics/{provider}
 * 收到请求后原样转交。本模块按 provider 选 {@link LogisticsProvider#parseWebhook} 验签 → 原文写 logistics_webhook_inbox（(provider, channel_event_id) 唯一，
 * 重复投递直接返回成功）→ 在同一事务内发布标准事件 {@code com.yuanyuan.events.channel.logistics} 的 ChannelTrackingEvent / ChannelCostAdjustedEvent /
 * ChannelVoidResultEvent（只有本模块能构造）→ 返回，web-hook 据结果 7 秒内回 2xx（变更 iteration-3 #13）。
 */
public interface LogisticsWebhookApi {

    /**
     * @param provider easypost（本地模拟服务按同一签名方式自签）
     * @param headers 原始请求头（名称小写）
     * @param body 原始请求体（验签需要逐字节原文）
     * @throws com.yuanyuan.common.BizException CHANNEL_LOGISTICS_WEBHOOK_SIGNATURE_INVALID（web-hook 回 400）
     */
    WebhookAck receive(String provider, Map<String, String> headers, byte[] body);

    /** @param status RECEIVED / PUBLISHED / DUPLICATE / IGNORED（不关心的事件类型或测试模式事件） */
    record WebhookAck(String provider, String channelEventId, String status) {}
}
