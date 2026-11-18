package com.yuanyuan.channel.open.api;

import java.util.Map;

/**
 * 外部客服工具入站 webhook（仿 PaymentWebhookApi）：只被 web-hook 调用（/webhooks/support/{code}/{connectionId}，旧路径 /webhooks/support/{provider}
 * 是默认连接的别名）。验签 → 原文写 open_webhook_inbox
 * （(provider, channel_event_id) 唯一，重复投递直接返回成功）→ 同事务发布 {@code com.yuanyuan.events.channel.open.ChannelTicketEvent}（不含明文邮箱）。
 * cs 监听该事件后调用 CsIntegrationApi.onTicketEvent，并经 SupportToolApi.updateTicketFields 回写工单号（变更 iteration-3 #20）。迭代 3 新增，实现随切片 5。
 */
public interface SupportWebhookApi {

    /**
     * @param headers 原始请求头（名称小写）
     * @param body 原始请求体
     * @throws com.yuanyuan.common.BizException CHANNEL_OPEN_SIGNATURE_INVALID（web-hook 回 400）
     */
    WebhookAck receive(String provider, Map<String, String> headers, byte[] body);

    /**
     * 统一入口 {@code /webhooks/support/{code}/{connectionId}}（平台 SPI 计划 M2）：用该连接的密钥验签。旧路径 /webhooks/support/{provider} 是默认连接
     * 的别名（{@link #receive(String, Map, byte[])}）。收件箱去重键不变（provider + 事件 id），同一事件从哪条路径进来都只发布一次。
     *
     * @param connectionId 连接 id；{@code null} 为默认连接
     * @throws com.yuanyuan.common.BizException CHANNEL_OPEN_SIGNATURE_INVALID（含连接不存在或不属于该工具，不暴露连接是否存在）
     */
    default WebhookAck receive(String provider, String connectionId, Map<String, String> headers, byte[] body) {
        return receive(provider, headers, body);
    }

    /** @param status RECEIVED / PUBLISHED / DUPLICATE / IGNORED */
    record WebhookAck(String provider, String channelEventId, String status) {}
}
