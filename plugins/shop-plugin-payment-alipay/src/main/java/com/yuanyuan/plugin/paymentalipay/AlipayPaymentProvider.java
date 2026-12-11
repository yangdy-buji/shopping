package com.yuanyuan.plugin.paymentalipay;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.HealthStatus;
import com.yuanyuan.spi.ProviderDescriptor;
import com.yuanyuan.spi.payment.DisputesPort;
import com.yuanyuan.spi.payment.ParsedWebhook;
import com.yuanyuan.spi.payment.PaymentCapability;
import com.yuanyuan.spi.payment.PaymentProvider;
import com.yuanyuan.spi.payment.PaymentsPort;
import com.yuanyuan.spi.payment.ReconciliationPort;
import com.yuanyuan.spi.payment.RefundsPort;
import com.yuanyuan.spi.payment.WalletPort;
import com.yuanyuan.spi.payment.WebhookPort;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import tools.jackson.databind.json.JsonMapper;

/**
 * 支付宝开放平台经典网关接入包（中国站 C3-2，变更 cn-#32），公钥模式、RSA2。
 *
 * <ul>
 *   <li>连接凭证：{@code appPrivateKey}（应用私钥，PKCS#8，可不带 PEM 头）、{@code alipayPublicKey}（支付宝公钥）；参数：{@code app-id}、
 *       {@code notify-url}（必填，https）、{@code return-url}（付款后浏览器回到的页面，{@code {parent}} 换成父单号）、{@code seller-id}（填了就核对通知的
 *       seller_id）、{@code gateway-url}（缺省 https://openapi.alipay.com/gateway.do）、{@code subject}、{@code time-expire-minutes}（30）、
 *       {@code verify-responses}（缺省 true，只有 TCK 关）、{@code bill-ready-hour}（10）、{@code connect-timeout-ms}（3000）、{@code read-timeout-ms}（10000）
 *   <li>渠道支付号 = 商户订单号 out_trade_no = 平台 txnNo；扣款号 = 支付宝交易号 trade_no；渠道退款号 = {@code out_trade_no:out_request_no}
 *       （out_request_no = 平台 attemptNo；查退款要两个号）
 *   <li>建单不访问支付宝：本地签好电脑网站支付（page.pay）或手机网站支付（wap.pay，发起端 h5）的网关地址，前端动作 REDIRECT_URL；买家打开地址时
 *       支付宝才建单，所以在这之前查单是「交易不存在」，按等待付款返回。time_expire 让被替换的旧地址过期不能再付。只收人民币；小程序与 App 不支持
 *   <li>没有服务端确认（inspect / confirm 不支持），结果以异步通知与查单为准。取消 = 先查单：不存在或已关闭直接返回，已支付抛 STATE，否则关单
 *   <li>同步应答一律 HTTP 200，看 code / sub_code：20000 → UNKNOWN_OUTCOME（限流 sub_code 为 RATE_LIMITED）；20001、40006、验签 / AppID 类 40002 → AUTH_FAILED；
 *       40004 的 ACQ.SYSTEM_ERROR → UNKNOWN_OUTCOME，ACQ.SELLER_BALANCE_NOT_ENOUGH → RETRYABLE，ACQ.TRADE_NOT_EXIST → TOKEN_INVALID；退款的
 *       交易状态不对 / 已完结 / 金额超过可退 → BUSINESS_REJECTED（ALREADY_REFUNDED，平台转人工）；其余 → STATE
 *   <li>异步通知回 {@code success}（{@link ParsedWebhook#ackBody()}）；退款不靠通知，靠退款应答与退款查询
 * </ul>
 * 本类只声明能力并装配；HTTP 与签名在 {@link AlipayClient}，报文转换在 {@link AlipayMapping}，各能力各一个类（iteration-5 #880）。
 *
 * <p>日志只记接口名与错误码，不记请求 / 应答体（含买家账号）。
 */
public final class AlipayPaymentProvider implements PaymentProvider {

    public static final String CODE = "alipay";

    static final String ACK = "success";
    static final JsonMapper JSON = JsonMapper.builder().build();
    static final Set<String> CAPABILITIES = Stream.of(
                    PaymentCapability.ALIPAY,
                    PaymentCapability.REFUND,
                    PaymentCapability.PARTIAL_REFUND,
                    PaymentCapability.SETTLEMENT_REPORT)
            .map(Enum::name)
            .collect(Collectors.toUnmodifiableSet());

    private final AlipayClient api = new AlipayClient();
    private final AlipayPayments payments = new AlipayPayments(api);
    private final AlipayRefunds refunds = new AlipayRefunds(api);
    private final AlipayReconciliation reconciliation = new AlipayReconciliation(api);
    private final AlipayWebhooks webhooks = new AlipayWebhooks();

    @Override
    public ProviderDescriptor descriptor() {
        return new ProviderDescriptor(CODE, "Alipay", "1.1", CAPABILITIES);
    }

    /** AppID、回调地址与两项密钥齐全即 UP（不访问支付宝）。 */
    @Override
    public HealthStatus health(CallContext ctx) {
        return AlipayClient.configured(ctx)
                ? HealthStatus.up(ctx.clock().instant())
                : HealthStatus.down(
                        "app-id / notify-url / keys missing", ctx.clock().instant());
    }

    @Override
    public WebhookPort webhooks() {
        return webhooks;
    }

    /** 前端没有要用的公开参数（跳转地址由服务端签好）。 */
    @Override
    public Map<String, String> clientConfig(CallContext ctx) {
        return Map.of();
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
        return Optional.empty();
    }

    @Override
    public Optional<ReconciliationPort> reconciliation() {
        return Optional.of(reconciliation);
    }

    @Override
    public Optional<WalletPort> wallet() {
        return Optional.empty();
    }
}
