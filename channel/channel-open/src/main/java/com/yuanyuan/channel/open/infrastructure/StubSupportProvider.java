package com.yuanyuan.channel.open.infrastructure;

import com.yuanyuan.channel.open.api.ChannelOpenError;
import com.yuanyuan.channel.open.api.SupportToolApi;
import com.yuanyuan.channel.open.domain.SharedSecretSigner;
import com.yuanyuan.channel.open.domain.SupportProvider;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.i18n.MessageText;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 通用桩（provider = STUB，用户决定 #3：Gorgias / Zendesk 未选定）：按共享密钥 HMAC 验签（{@link SharedSecretSigner}），
 * 负载为本平台定义的通用 JSON（见 channel-open CLAUDE.md）；出站调用不访问外部，只由 {@code SupportToolService} 记录调用。
 * fetchTicket 返回 null（没有外部会话可取）。
 */
@Component
class StubSupportProvider implements SupportProvider {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final SharedSecretSigner signer;
    private final Clock clock;

    StubSupportProvider(
            @Value("${shop.channel.support.stub.secret:}") String secret,
            @Value("${shop.channel.support.stub.tolerance-seconds:300}") long toleranceSeconds,
            Clock clock) {
        this.signer = new SharedSecretSigner(secret, Duration.ofSeconds(toleranceSeconds));
        this.clock = clock;
    }

    static final String CODE = "STUB";

    @Override
    public String code() {
        return CODE;
    }

    @Override
    public boolean callsExternal() {
        return false;
    }

    @Override
    public ParsedTicketWebhook parseWebhook(Map<String, String> headers, byte[] body) {
        signer.verify(headers, body, clock.instant());
        JsonNode n = read(body);
        String id = text(n, "id");
        String type = text(n, "type");
        if (id == null || type == null) {
            throw new BizException(
                    ChannelOpenError.CHANNEL_OPEN_SIGNATURE_INVALID,
                    MessageText.variant(ChannelOpenError.CHANNEL_OPEN_SIGNATURE_INVALID, "malformedPayload"));
        }
        JsonNode t = n.path("ticket");
        JsonNode m = n.path("message");
        // 长度与落库列一致（收件箱 channel_event_id 128、绑定 external_ticket_id 64、时间线 conversation_ref 128），超长直接拒绝而不是被截断
        limit(id, 128);
        limit(text(t, "id"), 64);
        limit(text(m, "id"), 40);
        String standard = switch (type) {
            case "ticket.created" -> "TICKET_CREATED";
            case "message.created" -> "MESSAGE_CREATED";
            case "ticket.closed" -> "TICKET_CLOSED";
            default -> null;
        };
        String createdAt = text(n, "created_at");
        Instant at;
        try {
            at = createdAt == null ? clock.instant() : Instant.parse(createdAt);
        } catch (RuntimeException e) {
            at = clock.instant();
        }
        return new ParsedTicketWebhook(
                id,
                type,
                standard,
                text(t, "id"),
                text(m, "id"),
                text(t, "customer_email"),
                text(t, "buyer_token"),
                text(t, "order_no"),
                m.path("from_agent").asBoolean(false),
                at);
    }

    @Override
    public SupportToolApi.SidebarRequest verifySidebar(Map<String, String> headers, byte[] body) {
        signer.verify(headers, body, clock.instant());
        JsonNode n = read(body);
        limit(text(n, "ticket_id"), 64);
        return new SupportToolApi.SidebarRequest(
                code(), text(n, "ticket_id"), text(n, "customer_email"), text(n, "buyer_token"), text(n, "order_no"));
    }

    @Override
    public SupportToolApi.TicketSnapshot fetchTicket(String ticketId) {
        return null;
    }

    @Override
    public void updateTicketFields(String ticketId, Map<String, String> fields) {
        // 桩：不访问外部，调用由 SupportToolService 记录
    }

    @Override
    public void deleteConversation(String ticketId) {
        // 桩：不访问外部
    }

    /** 测试与本地联调用：按同一密钥给负载签名。 */
    String sign(String timestamp, byte[] body) {
        return signer.sign(timestamp, body);
    }

    private static JsonNode read(byte[] body) {
        try {
            return JSON.readTree(body == null ? new byte[0] : body);
        } catch (RuntimeException e) {
            throw new BizException(
                    ChannelOpenError.CHANNEL_OPEN_SIGNATURE_INVALID,
                    MessageText.variant(ChannelOpenError.CHANNEL_OPEN_SIGNATURE_INVALID, "malformedPayload"));
        }
    }

    private static void limit(String value, int max) {
        if (value != null && value.length() > max) {
            throw new BizException(
                    ChannelOpenError.CHANNEL_OPEN_SIGNATURE_INVALID,
                    MessageText.variant(
                            ChannelOpenError.CHANNEL_OPEN_SIGNATURE_INVALID, "malformedPayloadFieldTooLong"));
        }
    }

    private static String text(JsonNode n, String field) {
        JsonNode v = n == null ? null : n.get(field);
        return v == null || v.isNull() ? null : v.asString();
    }
}
