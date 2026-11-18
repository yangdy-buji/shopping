package com.yuanyuan.supply.api;

import java.util.Map;

/**
 * Webhook 收件箱入口（web-hook 的 {@code POST /webhooks/supply/{providerCode}/{connectionId}} 调用；评审页 B2）：经接入包
 * {@code WebhookPort.verify} 验签（失败 {@code SUP_WEBHOOK_SIGNATURE_INVALID}，401，不落库）→ 写 {@code supply_inbox}（去重键唯一，
 * 重复直接应答）→ 返回接入包的应答体。供应链未开通或连接不存在时 {@code SUP_WEBHOOK_NOT_FOUND}（404）。消费是异步的（supply.inbox-consume）。
 */
public interface SupplyInboxApi {

    /**
     * @param headers 请求头（名小写）
     * @param body 原始请求体
     */
    InboxAck receive(String providerCode, String connectionId, Map<String, String> headers, byte[] body);

    /** @param duplicate 去重键已存在（之前收过） */
    record InboxAck(boolean duplicate, byte[] body) {}
}
