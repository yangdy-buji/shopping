package com.yuanyuan.plugin.supportstub;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.HealthStatus;
import com.yuanyuan.spi.ProviderDescriptor;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.support.ParsedTicketWebhook;
import com.yuanyuan.spi.support.SidebarRequest;
import com.yuanyuan.spi.support.SupportCapability;
import com.yuanyuan.spi.support.SupportReasons;
import com.yuanyuan.spi.support.SupportToolProvider;
import com.yuanyuan.spi.support.TicketPort;
import com.yuanyuan.spi.support.TicketSnapshot;
import com.yuanyuan.spi.support.WebhookPort;
import com.yuanyuan.spi.support.WebhookRequest;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 客服工具通用桩（平台 SPI 计划 M2；用户决定 #3：Gorgias / Zendesk 未选定）。从平台 {@code channel-open} 的 {@code StubSupportProvider} 原样移植：
 *
 * <ul>
 *   <li>webhook 与侧栏请求按共享密钥 HMAC 验签（{@link SharedSecretSigner}，时间窗取连接参数 {@code tolerance-seconds}，缺省 300 秒）；密钥是连接凭证
 *       {@code secret}，为空或没配时一律拒绝；负载是平台定义的通用 JSON（iteration-3 #133）
 *   <li>工单端口不访问外部：取会话返回空，回写字段与删除会话什么都不做（平台调用记录记 STUBBED，因为本提供方不声明 {@code EXTERNAL_CALLS}）
 *   <li>时间一律取 {@code CallContext.clock()}；邮箱只在返回的模型里（toString 掩码），不写日志与异常消息
 * </ul>
 */
public class StubSupportToolProvider implements SupportToolProvider {

    /** 提供方 code（平台库里存大写 {@code STUB}，选包时转小写，M2-1）。 */
    public static final String CODE = "stub";

    static final String SECRET = "secret";
    static final String TOLERANCE_SECONDS = "tolerance-seconds";
    static final long DEFAULT_TOLERANCE_SECONDS = 300;

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static final ProviderDescriptor DESCRIPTOR = new ProviderDescriptor(
            CODE,
            "Support tool stub (shared-secret HMAC)",
            "1.0",
            Set.of(
                    SupportCapability.WEBHOOK.name(),
                    SupportCapability.SIDEBAR.name(),
                    SupportCapability.TICKET_READ.name(),
                    SupportCapability.TICKET_WRITE.name(),
                    SupportCapability.CONVERSATION_DELETE.name()));

    private final WebhookPort webhooks = new Webhooks();
    private final TicketPort tickets = new StubTickets();

    @Override
    public ProviderDescriptor descriptor() {
        return DESCRIPTOR;
    }

    @Override
    public HealthStatus health(CallContext ctx) {
        return secret(ctx).isPresent()
                ? HealthStatus.up(ctx.clock().instant())
                : HealthStatus.down(
                        "support tool secret not configured", ctx.clock().instant());
    }

    @Override
    public WebhookPort webhooks() {
        return webhooks;
    }

    @Override
    public Optional<TicketPort> tickets() {
        return Optional.of(tickets);
    }

    static SharedSecretSigner signer(CallContext ctx) {
        long seconds = ctx.setting(TOLERANCE_SECONDS)
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .map(Long::parseLong)
                .orElse(DEFAULT_TOLERANCE_SECONDS);
        return new SharedSecretSigner(secret(ctx).orElse(null), Duration.ofSeconds(seconds));
    }

    private static Optional<String> secret(CallContext ctx) {
        return ctx.credentials().get(SECRET).filter(s -> !s.isBlank());
    }

    private static final class Webhooks implements WebhookPort {

        @Override
        public ParsedTicketWebhook parseWebhook(CallContext ctx, WebhookRequest request) {
            Instant now = ctx.clock().instant();
            byte[] body = request.body();
            signer(ctx).verify(request.headers(), body, now);
            JsonNode n = read(body);
            String id = text(n, "id");
            String type = text(n, "type");
            if (id == null || type == null) {
                throw malformed("event id or type missing");
            }
            JsonNode t = n.path("ticket");
            JsonNode m = n.path("message");
            // 长度与平台落库列一致（收件箱 channel_event_id 128、绑定 external_ticket_id 64、时间线 conversation_ref 128），超长直接拒绝而不是被截断
            limit(id, 128, "event id");
            limit(text(t, "id"), 64, "ticket id");
            limit(text(m, "id"), 40, "message id");
            String standard = switch (type) {
                case "ticket.created" -> "TICKET_CREATED";
                case "message.created" -> "MESSAGE_CREATED";
                case "ticket.closed" -> "TICKET_CLOSED";
                default -> null;
            };
            String createdAt = text(n, "created_at");
            Instant at;
            try {
                at = createdAt == null ? now : Instant.parse(createdAt);
            } catch (RuntimeException e) {
                at = now;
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
        public SidebarRequest verifySidebar(CallContext ctx, WebhookRequest request) {
            byte[] body = request.body();
            signer(ctx).verify(request.headers(), body, ctx.clock().instant());
            JsonNode n = read(body);
            limit(text(n, "ticket_id"), 64, "ticket id");
            return new SidebarRequest(
                    text(n, "ticket_id"), text(n, "customer_email"), text(n, "buyer_token"), text(n, "order_no"));
        }
    }

    /** 桩：不访问外部，调用由平台记录。 */
    private static final class StubTickets implements TicketPort {

        @Override
        public Optional<TicketSnapshot> fetchTicket(CallContext ctx, String ticketId) {
            return Optional.empty();
        }

        @Override
        public void updateTicketFields(
                CallContext ctx, String ticketId, Map<String, String> fields, String idempotencyKey) {
            // 桩：不访问外部
        }

        @Override
        public void deleteConversation(CallContext ctx, String ticketId, String idempotencyKey) {
            // 桩：不访问外部
        }
    }

    private static JsonNode read(byte[] body) {
        try {
            return JSON.readTree(body == null ? new byte[0] : body);
        } catch (RuntimeException e) {
            throw malformed("payload is not JSON");
        }
    }

    private static void limit(String value, int max, String what) {
        if (value != null && value.length() > max) {
            throw SpiException.invalidRequest(SupportReasons.FIELD_TOO_LONG, what + " longer than " + max);
        }
    }

    private static SpiException malformed(String why) {
        return SpiException.invalidRequest(SupportReasons.MALFORMED_PAYLOAD, why);
    }

    private static String text(JsonNode n, String field) {
        JsonNode v = n == null ? null : n.get(field);
        return v == null || v.isNull() ? null : v.asString();
    }
}
