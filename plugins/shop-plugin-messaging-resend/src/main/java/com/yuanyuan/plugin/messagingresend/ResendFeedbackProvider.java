package com.yuanyuan.plugin.messagingresend;

import com.yuanyuan.pluginkit.PluginSettings;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.HealthStatus;
import com.yuanyuan.spi.ProviderDescriptor;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.messaging.EmailPort;
import com.yuanyuan.spi.messaging.FeedbackBatch;
import com.yuanyuan.spi.messaging.FeedbackPort;
import com.yuanyuan.spi.messaging.FeedbackRequest;
import com.yuanyuan.spi.messaging.MailFeedback;
import com.yuanyuan.spi.messaging.MessagingCapability;
import com.yuanyuan.spi.messaging.MessagingProvider;
import com.yuanyuan.spi.messaging.MessagingReasons;
import com.yuanyuan.spi.messaging.SmsPort;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Resend 退信与投诉回调（消息契约 1.1 回调端口，提供方 code {@code resend}，包 {@code messaging-resend}）。只做回调、不发信：Resend 的发信走
 * SMTP 接入包（{@code smtp.resend.com:587}，用户名 {@code resend}、口令为 API Key），换服务商只改 SMTP 连接参数。
 *
 * <ul>
 *   <li>连接：凭证 {@code signingSecret}（Resend 后台 webhook 详情页的 Signing Secret，{@code whsec_…}）；没有参数。
 *   <li>验签见 {@link SvixSignature}；不通过一律 {@code INVALID_REQUEST}（{@link MessagingReasons#FEEDBACK_SIGNATURE_INVALID}）。
 *   <li>{@code email.bounced} 且 {@code data.bounce.type} 为 {@code Permanent} → 每个 {@code data.to} 一条硬退信；{@code Temporary} 等其他类型忽略
 *       （Resend 文档：bounced 事件表示收件服务器永久拒收，type 另有 Temporary，保守起见只认 Permanent）。
 *   <li>{@code email.complained} → 每个 {@code data.to} 一条投诉。其他事件（sent、delivered、opened……）验签后忽略。
 *   <li>异常消息不含收件地址与正文；health 只看签名密钥是否配置。
 * </ul>
 */
public final class ResendFeedbackProvider implements MessagingProvider {

    /** 提供方 code（= 运行时熔断名、回调路径 {@code /webhooks/messaging/resend/<连接>}）。 */
    public static final String CODE = "resend";

    private static final Set<String> CAPABILITIES = Set.of(MessagingCapability.EMAIL_FEEDBACK.name());

    private final JsonMapper json = JsonMapper.builder().build();
    private final FeedbackPort feedback = this::parse;

    /** ServiceLoader 用的无参构造。 */
    public ResendFeedbackProvider() {}

    @Override
    public ProviderDescriptor descriptor() {
        return new ProviderDescriptor(CODE, "Resend webhooks", "1.1", CAPABILITIES);
    }

    @Override
    public HealthStatus health(CallContext ctx) {
        return PluginSettings.present(ctx.credentials().get("signingSecret"))
                ? HealthStatus.up(ctx.clock().instant())
                : HealthStatus.down("resend signingSecret missing", ctx.clock().instant());
    }

    @Override
    public Optional<EmailPort> email() {
        return Optional.empty();
    }

    @Override
    public Optional<SmsPort> sms() {
        return Optional.empty();
    }

    @Override
    public Optional<FeedbackPort> feedback() {
        return Optional.of(feedback);
    }

    private FeedbackBatch parse(CallContext ctx, FeedbackRequest request) {
        Map<String, String> h = request.headers();
        byte[] body = request.body();
        String secret = ctx.credentials().get("signingSecret").orElse(null);
        String id = h.get("svix-id");
        String failure = SvixSignature.verify(
                secret,
                id,
                h.get("svix-timestamp"),
                h.get("svix-signature"),
                body,
                ctx.clock().instant());
        if (failure != null) {
            throw invalid(failure);
        }
        JsonNode root;
        try {
            root = json.readTree(body);
        } catch (JacksonException e) {
            throw invalid("body is not JSON");
        }
        if (root == null || !root.isObject()) {
            throw invalid("body is not a webhook event");
        }
        String type = text(root.get("type"));
        JsonNode data = root.path("data");
        MailFeedback.Type kind = switch (type) {
            case "email.bounced" ->
                "Permanent".equalsIgnoreCase(text(data.path("bounce").get("type")))
                        ? MailFeedback.Type.HARD_BOUNCE
                        : null;
            case "email.complained" -> MailFeedback.Type.COMPLAINT;
            default -> null;
        };
        if (kind == null) {
            return FeedbackBatch.ignored(id, type);
        }
        String messageId = text(data.get("email_id"));
        List<MailFeedback> items = new ArrayList<>();
        JsonNode to = data.get("to");
        if (to != null && to.isArray()) {
            for (JsonNode n : to) {
                addAddress(items, kind, text(n), messageId);
            }
        } else {
            addAddress(items, kind, text(to), messageId);
        }
        return new FeedbackBatch(id, type, items);
    }

    /** {@code to} 可能是 {@code "Name <a@b>"}：只取尖括号里的地址。 */
    private static void addAddress(List<MailFeedback> items, MailFeedback.Type kind, String raw, String messageId) {
        String a = raw.trim();
        int lt = a.lastIndexOf('<');
        int gt = a.lastIndexOf('>');
        if (lt >= 0 && gt > lt) {
            a = a.substring(lt + 1, gt).trim();
        }
        if (a.indexOf('@') > 0) {
            items.add(new MailFeedback(kind, a, messageId));
        }
    }

    private static String text(JsonNode n) {
        return n == null || n.isNull() || !n.isValueNode() ? "" : n.asString();
    }

    private static SpiException invalid(String why) {
        return SpiException.invalidRequest(MessagingReasons.FEEDBACK_SIGNATURE_INVALID, "resend webhook: " + why);
    }
}
