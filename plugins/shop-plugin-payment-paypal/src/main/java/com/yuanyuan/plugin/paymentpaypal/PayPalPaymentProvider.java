package com.yuanyuan.plugin.paymentpaypal;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.HealthStatus;
import com.yuanyuan.spi.ProviderDescriptor;
import com.yuanyuan.spi.payment.DisputesPort;
import com.yuanyuan.spi.payment.PaymentCapability;
import com.yuanyuan.spi.payment.PaymentProvider;
import com.yuanyuan.spi.payment.PaymentsPort;
import com.yuanyuan.spi.payment.ReconciliationPort;
import com.yuanyuan.spi.payment.RefundsPort;
import com.yuanyuan.spi.payment.WalletPort;
import com.yuanyuan.spi.payment.WebhookPort;
import java.net.http.HttpClient;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * PayPal 接入包（平台 SPI 计划 M5）：移植自平台 channel-payment 的 {@code PayPalPaymentProvider}（Orders v2、Payments v2、Disputes v1、
 * Transaction Search），请求形态逐项不变；HTTP 改用 JDK {@link HttpClient}（固定 HTTP/1.1：模拟服务不处理 h2c 升级，iteration-5 #591），
 * JSON 用包私有的 Jackson。
 *
 * <ul>
 *   <li>连接凭证：{@code clientSecret}、{@code webhookId}；参数：{@code base-url}、{@code client-id}、{@code webhook-verification}（api | cert）、
 *       {@code cert-hosts}、{@code cert-trust-pem}、{@code environment}、{@code brand-name}、{@code connect-timeout-ms}（3000）、{@code read-timeout-ms}（15000）
 *   <li>OAuth2 client_credentials 令牌存在 {@code CallContext.tokens()}（平台按「包 / 连接」隔离），提前 5 分钟换新；401 清令牌重试一次
 *   <li>幂等头 PayPal-Request-Id：建单 requestId、capture txnNo、退款 attemptNo、证据提交记录号、接受索赔 {@code accept:} + 争议号
 *   <li>next 链接只取路径与查询串，按连接的 base-url 请求（不跟随渠道给出的主机）
 *   <li>错误：401 / 403 → AUTH_FAILED；429 → RATE_LIMITED；404 → INVALID_REQUEST（TOKEN_INVALID）；CAPTURE_FULLY_REFUNDED → BUSINESS_REJECTED
 *       （ALREADY_REFUNDED）；其余 4xx → INVALID_REQUEST（STATE）；5xx、网络错误 → UNKNOWN_OUTCOME
 * </ul>
 *
 * 本类只声明能力并装配；调用与错误翻译在 {@link PayPalClient}，各能力各一个类（iteration-5 #878）。
 *
 * <p>日志只记状态码、issue 与 debug id，不记请求 / 响应体（付款人姓名、邮箱属于个人信息）。
 */
public final class PayPalPaymentProvider implements PaymentProvider {

    public static final String CODE = "paypal";

    static final List<String> DEFAULT_CERT_HOSTS =
            List.of("api.paypal.com", "api-m.paypal.com", "api.sandbox.paypal.com", "api-m.sandbox.paypal.com");

    static final Set<String> CAPABILITIES = Stream.of(
                    PaymentCapability.PAYPAL_WALLET,
                    PaymentCapability.WALLET_ORDER,
                    PaymentCapability.REFUND,
                    PaymentCapability.PARTIAL_REFUND,
                    PaymentCapability.DISPUTE_EVIDENCE,
                    PaymentCapability.DISPUTE_ACCEPT,
                    PaymentCapability.SETTLEMENT_REPORT,
                    PaymentCapability.EVENT_BACKFILL)
            .map(Enum::name)
            .collect(Collectors.toUnmodifiableSet());

    private final Clock clock;
    private final PayPalPayments payments;
    private final PayPalRefunds refunds;
    private final PayPalDisputes disputes;
    private final PayPalReconciliation reconciliation;
    private final PayPalWallet wallet;
    private final PayPalWebhooks webhooks;

    /** ServiceLoader 用的无参构造。 */
    public PayPalPaymentProvider() {
        this(Clock.systemUTC());
    }

    PayPalPaymentProvider(Clock clock) {
        this.clock = clock;
        PayPalClient client = new PayPalClient(clock);
        this.payments = new PayPalPayments(client);
        this.refunds = new PayPalRefunds(client);
        this.disputes = new PayPalDisputes(client);
        this.reconciliation = new PayPalReconciliation(client, clock);
        this.wallet = new PayPalWallet(client);
        this.webhooks = new PayPalWebhooks(client);
    }

    @Override
    public ProviderDescriptor descriptor() {
        return new ProviderDescriptor(CODE, "PayPal", "1.0", CAPABILITIES);
    }

    /** client id 与 secret 齐全即 UP（不访问 PayPal）。 */
    @Override
    public HealthStatus health(CallContext ctx) {
        return PayPalClient.configured(ctx)
                ? HealthStatus.up(clock.instant())
                : HealthStatus.down("client-id / clientSecret missing", clock.instant());
    }

    @Override
    public WebhookPort webhooks() {
        return webhooks;
    }

    /** 前端 JS SDK 的公开参数：clientId 与 environment（live / sandbox / mock）。 */
    @Override
    public Map<String, String> clientConfig(CallContext ctx) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("clientId", ctx.setting("client-id").orElse(""));
        m.put("environment", resolvedEnvironment(ctx));
        return m;
    }

    @Override
    public Optional<PaymentsPort> payments() {
        return Optional.of(payments);
    }

    @Override
    public Optional<RefundsPort> refunds() {
        return Optional.of(refunds);
    }

    @Override
    public Optional<DisputesPort> disputes() {
        return Optional.of(disputes);
    }

    @Override
    public Optional<ReconciliationPort> reconciliation() {
        return Optional.of(reconciliation);
    }

    @Override
    public Optional<WalletPort> wallet() {
        return Optional.of(wallet);
    }

    /** live / sandbox / mock：显式配置优先，否则按 base-url 推断（不是 PayPal 域名的一律视为 mock）。 */
    static String resolvedEnvironment(CallContext ctx) {
        String env = ctx.setting("environment").orElse("");
        if (!env.isBlank()) {
            return env.trim().toLowerCase(Locale.ROOT);
        }
        String u = ctx.setting("base-url").orElse("").toLowerCase(Locale.ROOT);
        if (u.contains("sandbox.paypal.com")) {
            return "sandbox";
        }
        if (u.contains("paypal.com")) {
            return "live";
        }
        return "mock";
    }
}
