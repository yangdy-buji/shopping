package com.yuanyuan.plugin.messagingaliyunsms;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.HealthStatus;
import com.yuanyuan.spi.ProviderDescriptor;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.messaging.EmailPort;
import com.yuanyuan.spi.messaging.MessagingCapability;
import com.yuanyuan.spi.messaging.MessagingProvider;
import com.yuanyuan.spi.messaging.MessagingReasons;
import com.yuanyuan.spi.messaging.SendOutcome;
import com.yuanyuan.spi.messaging.SmsMessage;
import com.yuanyuan.spi.messaging.SmsPort;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 阿里云短信提供方（契约 {@link MessagingProvider}，提供方 code {@code aliyun-sms}，包 {@code messaging-aliyun-sms}；中国站 cn-#12、cn-#27）：
 * 只发模板短信（Dysmsapi {@code SendSms}，版本 2017-05-25），不发邮件。不用阿里云 SDK：一个接口、签名简单，JDK {@link HttpClient} 即可。
 *
 * <ul>
 *   <li>连接：凭证 {@code accessKeyId}、{@code accessKeySecret}；参数 {@code sign-name}（短信签名，须在阿里云审核通过）、
 *       {@code templates}（通知模板编码到阿里云模板号，{@code AUTH_OTP:SMS_123456,KEY2:SMS_...}）、{@code endpoint}（缺省
 *       https://dysmsapi.aliyuncs.com）、{@code region-id}（缺省 cn-hangzhou）、{@code timeout-ms}（缺省 5000）。
 *   <li>手机号：{@code +86} 开头的取 11 位国内号码，其他国家去掉 {@code +}（国家码 + 号码）。
 *   <li>结果：{@code Code=OK} → 受理（消息 id 为 BizId）；号码不合法、模板 / 签名 / 变量不合法、单号码流控（{@code isv.BUSINESS_LIMIT_CONTROL}、
 *       {@code isv.DAY_LIMIT_CONTROL}）、黑名单、没有对应模板 → 终态拒绝；{@code Throttling*} → RATE_LIMITED；AccessKey 无效、签名不符、无权限 →
 *       AUTH_FAILED；欠费 → QUOTA_EXHAUSTED；账号异常、停服 → ACCOUNT_SUSPENDED；{@code isp.*}、5xx、网络错误、超时 → RETRYABLE。
 *   <li>异常消息与拒绝说明只有操作、HTTP 状态与阿里云错误码，不含手机号、模板变量（验证码）与阿里云返回的 Message（可能回显号码）。
 *   <li>不在包内重试；health 只看凭证与签名是否配置，不访问阿里云。
 * </ul>
 */
public final class AliyunSmsProvider implements MessagingProvider {

    /** 提供方 code（= 运行时熔断名）。 */
    public static final String CODE = "aliyun-sms";

    static final String DEFAULT_ENDPOINT = "https://dysmsapi.aliyuncs.com";
    static final String DEFAULT_REGION = "cn-hangzhou";
    static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(5);

    private static final Set<String> CAPABILITIES = Set.of(MessagingCapability.SMS.name());
    private static final Pattern CN_MOBILE = Pattern.compile("^\\+861[3-9]\\d{9}$");
    private static final Pattern E164 = Pattern.compile("^\\+[1-9]\\d{6,14}$");
    private static final Pattern TEMPLATE_CODE = Pattern.compile("^[A-Za-z0-9_]{1,64}$");
    private static final DateTimeFormatter TIMESTAMP = DateTimeFormatter.ISO_INSTANT;

    private final Clock clock;
    private final JsonMapper json = JsonMapper.builder().build();
    private final Map<Duration, HttpClient> clients = new ConcurrentHashMap<>();
    private final SmsPort sms = this::send;

    /** ServiceLoader 用的无参构造。 */
    public AliyunSmsProvider() {
        this(Clock.systemUTC());
    }

    AliyunSmsProvider(Clock clock) {
        this.clock = clock;
    }

    @Override
    public ProviderDescriptor descriptor() {
        return new ProviderDescriptor(CODE, "Alibaba Cloud SMS", "1.0", CAPABILITIES);
    }

    @Override
    public HealthStatus health(CallContext ctx) {
        boolean ok = present(ctx.credentials().get("accessKeyId"))
                && present(ctx.credentials().get("accessKeySecret"))
                && present(ctx.setting("sign-name"));
        return ok
                ? HealthStatus.up(clock.instant())
                : HealthStatus.down("aliyun-sms accessKeyId / accessKeySecret / sign-name missing", clock.instant());
    }

    @Override
    public Optional<EmailPort> email() {
        return Optional.empty();
    }

    @Override
    public Optional<SmsPort> sms() {
        return Optional.of(sms);
    }

    // ---------------------------------------------------------------- 发送

    private SendOutcome send(CallContext ctx, SmsMessage message) {
        String phone = phoneNumbers(message.to());
        if (phone == null) {
            return new SendOutcome.Rejected(MessagingReasons.REJECTED, "aliyun-sms: phone number not E.164");
        }
        String templateCode = templates(ctx).get(message.templateKey());
        if (templateCode == null) {
            return new SendOutcome.Rejected(
                    MessagingReasons.REJECTED, "aliyun-sms: no template mapped for " + message.templateKey());
        }
        String signName = ctx.setting("sign-name")
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .orElseThrow(() -> SpiException.invalidRequest("aliyun-sms: sign-name missing"));
        String keyId = ctx.credentials()
                .get("accessKeyId")
                .filter(s -> !s.isBlank())
                .orElseThrow(() -> SpiException.authFailed("aliyun-sms: accessKeyId missing"));
        String secret = ctx.credentials()
                .get("accessKeySecret")
                .filter(s -> !s.isBlank())
                .orElseThrow(() -> SpiException.authFailed("aliyun-sms: accessKeySecret missing"));

        Map<String, String> params = new LinkedHashMap<>();
        params.put("AccessKeyId", keyId);
        params.put("Action", "SendSms");
        params.put("Format", "JSON");
        params.put("PhoneNumbers", phone);
        params.put(
                "RegionId", ctx.setting("region-id").filter(s -> !s.isBlank()).orElse(DEFAULT_REGION));
        params.put("SignName", signName);
        params.put("SignatureMethod", "HMAC-SHA1");
        params.put("SignatureNonce", UUID.randomUUID().toString());
        params.put("SignatureVersion", "1.0");
        params.put("TemplateCode", templateCode);
        if (!message.params().isEmpty()) {
            params.put("TemplateParam", json.writeValueAsString(message.params()));
        }
        params.put("Timestamp", TIMESTAMP.format(clock.instant().truncatedTo(ChronoUnit.SECONDS)));
        params.put("Version", "2017-05-25");
        String body = AliyunRpcSigner.canonicalQuery(params) + "&Signature="
                + AliyunRpcSigner.percentEncode(AliyunRpcSigner.sign("POST", params, secret));

        ctx.checkDeadline();
        HttpResponse<String> res = post(ctx, body);
        String code = code(res.body());
        if (res.statusCode() == 200 && "OK".equals(code)) {
            String bizId = field(res.body(), "BizId");
            String requestId = field(res.body(), "RequestId");
            String id = bizId != null ? bizId : requestId;
            if (id == null || id.isBlank()) {
                throw SpiException.retryable("aliyun-sms send: OK without BizId");
            }
            return new SendOutcome.Accepted(id);
        }
        return classify(res.statusCode(), code);
    }

    /** 错误码分类：终态拒绝返回，其余抛 {@link SpiException}。 */
    static SendOutcome classify(int status, String code) {
        String c = code == null ? "" : code;
        String text = "aliyun-sms send " + status + (c.isEmpty() ? "" : " " + c);
        if (c.startsWith("Throttling")) {
            throw SpiException.rateLimited(text, Duration.ofSeconds(60));
        }
        if (c.startsWith("InvalidAccessKeyId")
                || c.equals("SignatureDoesNotMatch")
                || c.equals("IncompleteSignature")
                || c.startsWith("Forbidden")
                || c.equals("isv.RAM_PERMISSION_DENY")
                || c.equals("isv.ACCOUNT_NOT_EXISTS")
                || status == 401) {
            throw SpiException.authFailed(text);
        }
        if (c.equals("isv.AMOUNT_NOT_ENOUGH")) {
            throw SpiException.quotaExhausted(text);
        }
        if (c.equals("isv.ACCOUNT_ABNORMAL") || c.equals("isv.OUT_OF_SERVICE")) {
            throw SpiException.accountSuspended(text);
        }
        if (c.startsWith("isp.") || c.equals("ServiceUnavailable") || c.startsWith("InternalError") || status >= 500) {
            throw SpiException.retryable(text);
        }
        if (c.startsWith("isv.") || (status >= 400 && status < 500 && !c.isEmpty())) {
            return new SendOutcome.Rejected(MessagingReasons.REJECTED, text);
        }
        throw SpiException.retryable(text);
    }

    private HttpResponse<String> post(CallContext ctx, String body) {
        Duration timeout =
                ctx.setting("timeout-ms").flatMap(AliyunSmsProvider::millis).orElse(DEFAULT_TIMEOUT);
        URI uri = URI.create(ctx.setting("endpoint")
                        .map(String::trim)
                        .filter(s -> !s.isEmpty())
                        .orElse(DEFAULT_ENDPOINT)
                        .replaceAll("/+$", "")
                + "/");
        HttpRequest req = HttpRequest.newBuilder(uri)
                .timeout(timeout)
                .header("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build();
        try {
            return client(timeout).send(req, HttpResponse.BodyHandlers.ofString());
        } catch (HttpTimeoutException e) {
            throw SpiException.retryable("aliyun-sms send: timeout", e);
        } catch (IOException e) {
            throw SpiException.retryable("aliyun-sms send: " + e.getClass().getSimpleName(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw SpiException.retryable("aliyun-sms send: interrupted", e);
        }
    }

    private HttpClient client(Duration timeout) {
        return clients.computeIfAbsent(
                timeout,
                t -> HttpClient.newBuilder()
                        .version(HttpClient.Version.HTTP_1_1)
                        .connectTimeout(t)
                        .build());
    }

    // ---------------------------------------------------------------- 工具

    /** 阿里云的号码写法：国内 11 位，其他国家为国家码 + 号码（不带 +）；不是 E.164 返回 null。 */
    static String phoneNumbers(String e164) {
        String p = e164 == null ? "" : e164.trim();
        if (CN_MOBILE.matcher(p).matches()) {
            return p.substring(3);
        }
        return E164.matcher(p).matches() && !p.startsWith("+86") ? p.substring(1) : null;
    }

    /** 连接参数 templates：{@code KEY:SMS_xxx}，逗号分隔；不合法的项忽略。 */
    static Map<String, String> templates(CallContext ctx) {
        Map<String, String> out = new LinkedHashMap<>();
        for (String item : ctx.setting("templates").orElse("").split(",")) {
            int i = item.indexOf(':');
            if (i <= 0) {
                continue;
            }
            String key = item.substring(0, i).trim();
            String code = item.substring(i + 1).trim();
            if (!key.isEmpty() && TEMPLATE_CODE.matcher(code).matches()) {
                out.put(key, code);
            }
        }
        return out;
    }

    private String code(String body) {
        return field(body, "Code");
    }

    private String field(String body, String name) {
        if (body == null || body.isBlank()) {
            return null;
        }
        try {
            JsonNode n = json.readTree(body).get(name);
            return n == null || n.isNull() ? null : n.asString();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static Optional<Duration> millis(String v) {
        try {
            long ms = Long.parseLong(v.trim());
            return ms > 0 ? Optional.of(Duration.ofMillis(ms)) : Optional.empty();
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }

    private static boolean present(Optional<String> v) {
        return v.filter(s -> !s.isBlank()).isPresent();
    }

    @Override
    public String toString() {
        return "AliyunSmsProvider[" + CODE + "]";
    }
}
