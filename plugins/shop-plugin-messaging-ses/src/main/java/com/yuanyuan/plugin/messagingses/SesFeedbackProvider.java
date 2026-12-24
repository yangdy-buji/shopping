package com.yuanyuan.plugin.messagingses;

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
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.Signature;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Amazon SES 退信与投诉回调（消息契约 1.1 回调端口，提供方 code {@code ses}，包 {@code messaging-ses}）。只做回调、不发信：SES 的发信走 SMTP 接入包
 * （{@code email-smtp.<区域>.amazonaws.com:587}，SMTP 凭证），换服务商只改 SMTP 连接参数。
 *
 * <p>SES 的配置集（或发信身份的通知）把 Bounce、Complaint 事件发到一个 SNS 主题，主题以 HTTPS 订阅推到
 * {@code https://hooks.{base}/webhooks/messaging/ses/<连接>}。
 *
 * <ul>
 *   <li>连接：参数 {@code topic-arn}（必填，只收这个主题的消息）；不需要凭证（SNS 用 AWS 的证书签名）。测试参数
 *       {@code cert-host-pattern}（缺省 {@code sns\.[a-z0-9-]+\.amazonaws\.com(\.cn)?}）、{@code allow-http-cert}（缺省 false），生产不要改。
 *   <li>验签：按 SignatureVersion 1（SHA1withRSA）或 2（SHA256withRSA）用 SigningCertURL 的证书验；证书地址必须是 https、主机匹配上面的规则、以
 *       {@code .pem} 结尾，证书按地址缓存在进程内。主题不符、验签失败、缺字段 → {@code INVALID_REQUEST}（{@link MessagingReasons#FEEDBACK_SIGNATURE_INVALID}）。
 *   <li>SubscriptionConfirmation：验签通过后访问 SubscribeURL（同样只允许 sns.*.amazonaws.com）确认订阅，返回空批次；UnsubscribeConfirmation 忽略。
 *   <li>Notification 的 Message 是 SES 事件 JSON（配置集的 {@code eventType} 或身份通知的 {@code notificationType}）：Bounce 且 {@code bounceType}
 *       为 Permanent → 每个 bouncedRecipients 一条硬退信；Complaint → 每个 complainedRecipients 一条投诉；其他（Delivery、Send、Transient 退信……）忽略。
 *   <li>异常消息不含收件地址；拿证书与确认订阅遇到网络错误或 5xx 按 RETRYABLE（SNS 会重投），4xx 按 INVALID_REQUEST。health 只看 topic-arn 是否配置。
 * </ul>
 */
public final class SesFeedbackProvider implements MessagingProvider {

    /** 提供方 code（= 运行时熔断名、回调路径 {@code /webhooks/messaging/ses/<连接>}）。 */
    public static final String CODE = "ses";

    static final String DEFAULT_CERT_HOST = "sns\\.[a-z0-9-]+\\.amazonaws\\.com(\\.cn)?";
    static final Duration HTTP_TIMEOUT = Duration.ofSeconds(5);

    private static final Set<String> CAPABILITIES = Set.of(MessagingCapability.EMAIL_FEEDBACK.name());

    private final JsonMapper json = JsonMapper.builder().build();
    private final Map<String, X509Certificate> certificates = new ConcurrentHashMap<>();
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(HTTP_TIMEOUT)
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();
    private final FeedbackPort feedback = this::parse;

    /** ServiceLoader 用的无参构造。 */
    public SesFeedbackProvider() {}

    @Override
    public ProviderDescriptor descriptor() {
        return new ProviderDescriptor(CODE, "Amazon SES notifications via SNS", "1.1", CAPABILITIES);
    }

    @Override
    public HealthStatus health(CallContext ctx) {
        return PluginSettings.present(ctx.setting("topic-arn"))
                ? HealthStatus.up(ctx.clock().instant())
                : HealthStatus.down("ses topic-arn missing", ctx.clock().instant());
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

    // ---------------------------------------------------------------- 回调

    private FeedbackBatch parse(CallContext ctx, FeedbackRequest request) {
        String topic = PluginSettings.nonBlank(ctx, "topic-arn").orElseThrow(() -> invalid("topic-arn missing"));
        JsonNode root = readJson(request.body(), "body is not JSON");
        if (!root.isObject()) {
            throw invalid("body is not an SNS message");
        }
        SnsMessage m = SnsMessage.of(root);
        if (m.type().isEmpty() || m.messageId().isEmpty() || m.signature().isEmpty()) {
            throw invalid("SNS fields missing");
        }
        if (!topic.equals(m.topicArn())) {
            throw invalid("unexpected TopicArn");
        }
        Pattern certHost = Pattern.compile(
                PluginSettings.nonBlank(ctx, "cert-host-pattern").orElse(DEFAULT_CERT_HOST));
        boolean allowHttp = PluginSettings.nonBlank(ctx, "allow-http-cert")
                .map(Boolean::parseBoolean)
                .orElse(false);
        verify(m, certHost, allowHttp);
        return switch (m.type()) {
            case SnsMessage.SUBSCRIPTION_CONFIRMATION -> {
                confirm(m, certHost, allowHttp);
                yield FeedbackBatch.ignored(m.messageId(), m.type());
            }
            case SnsMessage.NOTIFICATION -> notification(m);
            default -> FeedbackBatch.ignored(m.messageId(), m.type());
        };
    }

    private FeedbackBatch notification(SnsMessage m) {
        JsonNode event = readJson(m.message().getBytes(StandardCharsets.UTF_8), "SNS Message is not SES JSON");
        String type = text(event.get("eventType"));
        if (type.isEmpty()) {
            type = text(event.get("notificationType"));
        }
        String messageId = text(event.path("mail").get("messageId"));
        List<MailFeedback> items = new ArrayList<>();
        switch (type) {
            case "Bounce" -> {
                JsonNode bounce = event.path("bounce");
                if ("Permanent".equalsIgnoreCase(text(bounce.get("bounceType")))) {
                    addRecipients(items, MailFeedback.Type.HARD_BOUNCE, bounce.get("bouncedRecipients"), messageId);
                }
            }
            case "Complaint" ->
                addRecipients(
                        items,
                        MailFeedback.Type.COMPLAINT,
                        event.path("complaint").get("complainedRecipients"),
                        messageId);
            default -> {
                // Delivery、Send、Reject、Open……：不写抑制名单
            }
        }
        return new FeedbackBatch(m.messageId(), "ses." + (type.isEmpty() ? "unknown" : type), items);
    }

    private static void addRecipients(
            List<MailFeedback> items, MailFeedback.Type kind, JsonNode list, String messageId) {
        if (list == null || !list.isArray()) {
            return;
        }
        for (JsonNode r : list) {
            String a = text(r.get("emailAddress")).trim();
            int lt = a.lastIndexOf('<');
            int gt = a.lastIndexOf('>');
            if (lt >= 0 && gt > lt) {
                a = a.substring(lt + 1, gt).trim();
            }
            if (a.indexOf('@') > 0) {
                items.add(new MailFeedback(kind, a, messageId));
            }
        }
    }

    // ---------------------------------------------------------------- SNS 签名与订阅确认

    private void verify(SnsMessage m, Pattern certHost, boolean allowHttp) {
        String algorithm = switch (m.signatureVersion()) {
            case "1" -> "SHA1withRSA";
            case "2" -> "SHA256withRSA";
            default -> throw invalid("unsupported SignatureVersion");
        };
        URI certUrl = awsUrl(m.signingCertUrl(), certHost, allowHttp, "SigningCertURL");
        if (!certUrl.getPath().endsWith(".pem")) {
            throw invalid("SigningCertURL is not a .pem");
        }
        X509Certificate cert = certificates.computeIfAbsent(certUrl.toString(), u -> fetchCertificate(certUrl));
        try {
            Signature s = Signature.getInstance(algorithm);
            s.initVerify(cert.getPublicKey());
            s.update(m.stringToSign().getBytes(StandardCharsets.UTF_8));
            if (!s.verify(Base64.getDecoder().decode(m.signature()))) {
                throw invalid("SNS signature mismatch");
            }
        } catch (IllegalArgumentException | GeneralSecurityException e) {
            throw invalid("SNS signature not verifiable");
        }
    }

    private X509Certificate fetchCertificate(URI url) {
        HttpResponse<byte[]> r = get(url, "signing certificate");
        try {
            return (X509Certificate)
                    CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(r.body()));
        } catch (GeneralSecurityException | ClassCastException e) {
            throw invalid("SigningCertURL did not return an X.509 certificate");
        }
    }

    private void confirm(SnsMessage m, Pattern certHost, boolean allowHttp) {
        get(awsUrl(m.subscribeUrl(), certHost, allowHttp, "SubscribeURL"), "subscription confirmation");
    }

    private HttpResponse<byte[]> get(URI url, String what) {
        try {
            HttpResponse<byte[]> r = http.send(
                    HttpRequest.newBuilder(url).timeout(HTTP_TIMEOUT).GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            if (r.statusCode() / 100 == 4) {
                // AWS 上不存在的证书或订阅地址：消息本身不可信，不让 SNS 重投
                throw invalid(what + ": HTTP " + r.statusCode());
            }
            if (r.statusCode() / 100 != 2) {
                throw SpiException.retryable("ses " + what + ": HTTP " + r.statusCode());
            }
            return r;
        } catch (IOException e) {
            throw SpiException.retryable("ses " + what + ": " + e.getClass().getSimpleName());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw SpiException.retryable("ses " + what + ": interrupted");
        }
    }

    /** 只信 AWS 的 SNS 主机：防止伪造消息让我们去取任意证书、访问任意地址。 */
    private static URI awsUrl(String raw, Pattern host, boolean allowHttp, String field) {
        URI u;
        try {
            u = URI.create(raw);
        } catch (IllegalArgumentException e) {
            throw invalid(field + " is not a URL");
        }
        boolean schemeOk = "https".equals(u.getScheme()) || (allowHttp && "http".equals(u.getScheme()));
        if (!schemeOk || u.getHost() == null || !host.matcher(u.getHost()).matches() || u.getUserInfo() != null) {
            throw invalid(field + " is not an SNS endpoint");
        }
        return u;
    }

    private JsonNode readJson(byte[] bytes, String why) {
        try {
            JsonNode n = json.readTree(bytes);
            if (n == null) {
                throw invalid(why);
            }
            return n;
        } catch (JacksonException e) {
            throw invalid(why);
        }
    }

    private static String text(JsonNode n) {
        return n == null || n.isNull() || !n.isValueNode() ? "" : n.asString();
    }

    private static SpiException invalid(String why) {
        return SpiException.invalidRequest(MessagingReasons.FEEDBACK_SIGNATURE_INVALID, "ses webhook: " + why);
    }
}
