package com.yuanyuan.spi.logistics;

import java.util.List;

/**
 * 一次 webhook 请求的解析结果（契约 1.1，中国站 C3-3a，变更 cn-#33）：一次推送可含多单（快递鸟一次最多 10 单、每单全量轨迹），
 * 平台对每条通知分别去重、落收件箱与发布；供应商要求特定应答时带上应答正文（快递鸟要 JSON，否则 15 / 30 分钟后重推）。
 *
 * @param notifications 至少一条
 * @param ackBody 应答正文；为空时平台回自己的 JSON 回执
 * @param ackContentType 应答正文的内容类型（如 {@code application/json}）；为空按 {@code text/plain}
 */
public record ParsedWebhook(List<ShippingNotification> notifications, String ackBody, String ackContentType) {

    public ParsedWebhook {
        if (notifications == null || notifications.isEmpty()) {
            throw new IllegalArgumentException("at least one notification");
        }
        notifications = List.copyOf(notifications);
    }

    /** 契约 1.0 的形状：一条通知、平台回执。 */
    public static ParsedWebhook of(ShippingNotification notification) {
        return new ParsedWebhook(List.of(notification), null, null);
    }
}
