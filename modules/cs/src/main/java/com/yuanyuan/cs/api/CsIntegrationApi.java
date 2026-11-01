package com.yuanyuan.cs.api;

import java.time.Instant;

/**
 * 外部客服工具接入（客服 §4 CsIntegrationApi）。入站链路：web-hook → channel-open SupportWebhookApi（验签、写收件箱）→ 应用事件 ChannelTicketEvent →
 * cs 监听器调用本接口（web-hook 不能调用领域模块，设计写“web-hook / web-open 直接调 onTicketEvent”，变更 iteration-3 #20）。
 * 迭代 3 新增，实现随切片 5（外部工具未选定，用户决定 #3：通用适配 + channel-open 桩）。
 */
public interface CsIntegrationApi {

    /**
     * ticket.created / message.created / ticket.closed：按 provider + ticketId 查绑定，无则建 INQUIRY 工单并绑定（buyerToken 优先识别买家，
     * 否则按邮箱经 channel-open fetchTicket 匹配）；回写首次响应时间、状态与摘要。按 provider + eventId 去重。返回工单号（设计返回 void，
     * 时序图要求回写外部工具的自定义字段，变更 #20）。
     */
    String onTicketEvent(ExternalTicketEvent event);

    /**
     * @param eventType TICKET_CREATED / MESSAGE_CREATED / TICKET_CLOSED
     * @param customerEmailHash 邮箱哈希（不传明文，渠道事件不得含个人信息）
     * @param buyerToken 买家端“联系客服”带上的签名令牌，可空
     */
    record ExternalTicketEvent(
            String provider,
            String eventId,
            String eventType,
            String ticketId,
            String messageId,
            String customerEmailHash,
            String buyerToken,
            String orderNo,
            Instant occurredAt,
            boolean fromAgent) {}
}
