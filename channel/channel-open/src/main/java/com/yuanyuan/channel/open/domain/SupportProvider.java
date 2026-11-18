package com.yuanyuan.channel.open.domain;

import com.yuanyuan.channel.open.api.SupportToolApi;
import java.time.Instant;
import java.util.Map;

/**
 * 外部客服工具适配器（模块内部）：一个 provider 一个实现，一期只有桩 {@code STUB}（用户决定 #3）。平台 SPI 计划 M2 起实现是
 * {@code application.SupportSpiAdapter}：验签、把厂商负载标准化为 {@link ParsedTicketWebhook}、出站调用都经运行时交给客服工具接入包
 * （契约 {@code shop-spi-support}，通用桩在 {@code plugins/shop-plugin-support-stub}）；Gorgias / Zendesk 选定后新增一个接入包与一行装配，
 * cs、web-hook 与本接口不变。不含业务规则。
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

    /**
     * 按连接验签（新路径 {@code /webhooks/support/{code}/{connectionId}}，平台 SPI 计划 M2）；缺省忽略连接。
     *
     * @param connectionId 连接 id；{@code null} 为默认连接
     */
    default ParsedTicketWebhook parseWebhook(String connectionId, Map<String, String> headers, byte[] body) {
        return parseWebhook(headers, body);
    }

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
