package com.yuanyuan.channel.open.api;

import java.time.Instant;
import java.util.Map;

/**
 * 外部客服工具出站接口（通用适配，用户决定 #3）：只被 cs 调用（ArchUnit：channel-open 只被 cs 与 web-hook 依赖）。按 provider 路由到适配器；
 * Gorgias / Zendesk 选定前由桩实现（provider = stub：验签按共享密钥 HMAC，fetchTicket 返回空，写操作只记日志）。迭代 3 新增，实现随切片 5。
 */
public interface SupportToolApi {

    /**
     * 校验外部工具侧栏请求的签名（cs 侧栏查询入口转调）。
     *
     * @throws com.yuanyuan.common.BizException CHANNEL_OPEN_SIGNATURE_INVALID
     */
    SidebarRequest verifySidebarRequest(String provider, Map<String, String> headers, byte[] body);

    /** 取外部会话快照（按邮箱识别买家时用）；不存在返回 null。 */
    TicketSnapshot fetchTicket(String provider, String ticketId);

    /** 回写外部工具的自定义字段（如 caseNo、订单号、工单状态）；幂等。 */
    void updateTicketFields(String provider, String ticketId, Map<String, String> fields);

    /** 隐私删除：通知外部工具删除会话（法律保留中的工单由 cs 跳过，不调用）。 */
    void deleteConversation(String provider, String ticketId);

    /**
     * @param ticketId 侧栏所在会话
     * @param customerEmail 明文邮箱（只用于按邮箱识别买家，不落日志；toString 已掩码）
     */
    record SidebarRequest(String provider, String ticketId, String customerEmail, String buyerToken, String orderNo) {
        @Override
        public String toString() {
            return "SidebarRequest[provider=" + provider + ", ticketId=" + ticketId + ", customerEmail=***, orderNo="
                    + orderNo + "]";
        }
    }

    /** @param customerEmail / customerName 明文个人信息，toString 已掩码 */
    record TicketSnapshot(
            String provider,
            String ticketId,
            String status,
            String subject,
            String customerEmail,
            String customerName,
            Instant createdAt,
            Instant firstAgentReplyAt) {
        @Override
        public String toString() {
            return "TicketSnapshot[provider=" + provider + ", ticketId=" + ticketId + ", status=" + status
                    + ", customerEmail=***, customerName=***]";
        }
    }
}
