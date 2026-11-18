package com.yuanyuan.spi.support;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiOperation;

/**
 * 入站请求的验签与标准化（不经熔断：验签是本地计算，失败是对方的问题）。验签失败、时间戳超出时间窗、密钥未配置抛 {@code INVALID_REQUEST}
 * （{@link SupportReasons#SIGNATURE_INVALID}）；请求体不是合规负载抛 {@link SupportReasons#MALFORMED_PAYLOAD}，字段超过平台落库长度抛
 * {@link SupportReasons#FIELD_TOO_LONG}（都是 {@code INVALID_REQUEST}，平台回 400）。
 */
public interface WebhookPort {

    /**
     * 验签并标准化一条 webhook。不认识的事件类型返回 {@code eventType = null}（平台收件箱记 IGNORED）。长度上限：事件 id 128、会话 id 64、消息 id 40
     * （与平台落库列一致，超长拒绝而不是截断）。
     */
    @SpiOperation(timeoutMs = SupportTimeouts.INBOUND_MS)
    ParsedTicketWebhook parseWebhook(CallContext ctx, WebhookRequest request);

    /** 验签并解析工具侧栏的请求（坐席在工具里打开侧栏时，工具带签名调平台）。会话 id 上限 64。 */
    @SpiOperation(timeoutMs = SupportTimeouts.INBOUND_MS)
    SidebarRequest verifySidebar(CallContext ctx, WebhookRequest request);
}
