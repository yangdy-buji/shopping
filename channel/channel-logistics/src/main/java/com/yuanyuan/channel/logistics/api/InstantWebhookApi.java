package com.yuanyuan.channel.logistics.api;

import com.yuanyuan.channel.logistics.api.LogisticsWebhookApi.WebhookAck;
import java.util.Map;

/**
 * 即时配送服务商的入站推送（中国站，cn-#170）。只被 web-hook 调用：按连接验签 → 原文密文写 logistics_webhook_inbox（与物流推送同一张表，
 * (provider, 事件 id) 去重）→ 同一事务发布 {@code ChannelInstantDeliveryEvent}。
 */
public interface InstantWebhookApi {

    /**
     * @param provider 服务商（快递鸟为 kdniao-instant）
     * @param headers 请求头（名称小写）
     * @param body 原始请求体
     * @throws com.yuanyuan.common.BizException CHANNEL_LOGISTICS_WEBHOOK_SIGNATURE_INVALID（验签失败、连接不存在，web-hook 回 400）；
     *     CHANNEL_LOGISTICS_UNAVAILABLE（接入包不可用，服务商会重推）
     */
    WebhookAck receive(String provider, String connectionId, Map<String, String> headers, byte[] body);
}
