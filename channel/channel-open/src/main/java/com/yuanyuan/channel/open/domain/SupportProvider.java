package com.yuanyuan.channel.open.domain;

import com.yuanyuan.channel.open.api.SupportToolApi;
import java.time.Instant;
import java.util.Map;

/**
 * 外部客服工具适配器 SPI（模块内部）：Gorgias / Zendesk 选定后各实现一个；一期只有桩 {@code STUB}（用户决定 #3）。
 * 适配器负责验签、把厂商负载标准化为 {@link ParsedTicketWebhook}、出站调用；不含业务规则。
 */
public interface SupportProvider {

    /** 大写的 provider 编码（GORGIAS / ZENDESK / STUB）。 */
    String code();

    /** 是否真正访问外部工具；桩返回 false，调用日志记 STUBBED 以便区分联调与真实调用。 */
    default boolean callsExternal() {
        return true;
    }

    /**
     * 验签并解析 webhook。
     *
     * @throws com.yuanyuan.common.BizException CHANNEL_OPEN_SIGNATURE_INVALID
     */
    ParsedTicketWebhook parseWebhook(Map<String, String> headers, byte[] body);

    /** 验签并解析侧栏请求。 */
    SupportToolApi.SidebarRequest verifySidebar(Map<String, String> headers, byte[] body);

    SupportToolApi.TicketSnapshot fetchTicket(String ticketId);

    void updateTicketFields(String ticketId, Map<String, String> fields);

    void deleteConversation(String ticketId);

    /**
     * 标准化 webhook。eventType 为 null 表示不关心的事件（收件箱记 IGNORED）。
     *
     * @param customerEmail 明文邮箱，只用于计算哈希，不进事件与日志
     */
    record ParsedTicketWebhook(
            String channelEventId,
            String rawType,
            String eventType,
            String ticketId,
            String messageId,
            String customerEmail,
            String buyerToken,
            String orderNo,
            boolean fromAgent,
            Instant occurredAt) {
        @Override
        public String toString() {
            return "ParsedTicketWebhook[channelEventId=" + channelEventId + ", eventType=" + eventType + ", ticketId="
                    + ticketId + ", customerEmail=***]";
        }
    }
}
