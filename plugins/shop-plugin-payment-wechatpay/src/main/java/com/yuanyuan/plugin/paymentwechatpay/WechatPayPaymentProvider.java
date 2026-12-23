package com.yuanyuan.plugin.paymentwechatpay;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.HealthStatus;
import com.yuanyuan.spi.ProviderDescriptor;
import com.yuanyuan.spi.payment.DisputesPort;
import com.yuanyuan.spi.payment.PaymentCapability;
import com.yuanyuan.spi.payment.PaymentProvider;
import com.yuanyuan.spi.payment.PaymentsPort;
import com.yuanyuan.spi.payment.ReconciliationPort;
import com.yuanyuan.spi.payment.RefundsPort;
import com.yuanyuan.spi.payment.ShippingInfoPort;
import com.yuanyuan.spi.payment.WalletPort;
import com.yuanyuan.spi.payment.WebhookPort;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import tools.jackson.databind.json.JsonMapper;

/**
 * 微信支付 APIv3 直连商户接入包（中国站 C3-1b，变更 cn-#30）。
 *
 * <ul>
 *   <li>连接凭证：{@code merchantPrivateKey}（商户 API 私钥 PKCS#8 PEM）、{@code apiV3Key}（32 字节）、{@code wechatpayPublicKey}（微信支付公钥 PEM）；
 *       参数：{@code mchid}、{@code appid}、{@code merchant-serial-no}、{@code notify-url}（必填）、{@code wechatpay-public-key-id}（PUB_KEY_ID_…，填了就
 *       核对应答与回调的 Wechatpay-Serial）、{@code base-url}（缺省 https://api.mch.weixin.qq.com）、{@code description}、{@code verify-responses}（缺省
 *       true）、{@code oa-appid}（公众号 AppID，手机微信内置浏览器的公众号 JSAPI 用，须与商户号绑定，cn-#68；不用可不填）、
 *       {@code h5-enabled}（缺省 false；商户号开通 H5 支付后设 true，手机浏览器才有微信支付，cn-#87）、{@code return-url}（H5 付款后浏览器回到的页面，
 *       {@code {parent}} 换成父单号；不填则回到发起页）、{@code webhook-tolerance-seconds}（300）、{@code bill-ready-hour}（北京时间 10 点）、{@code connect-timeout-ms}（3000）、{@code read-timeout-ms}（10000）
 *   <li>渠道支付号 = 商户订单号 out_trade_no = 平台 txnNo（幂等键在请求体里）；扣款号 = 微信订单号 transaction_id；渠道退款号 = 商户退款单号
 *       out_refund_no = 平台 attemptNo（查询退款、回调、账单同口径）
 *   <li>建单：带付款人 openid 走 JSAPI（小程序用 {@code appid}；发起端 {@code wechat-h5} 为公众号，用 {@code oa-appid}；前端动作 WECHAT_JSAPI =
 *       wx.requestPayment / WeixinJSBridge 参数包）；发起端 {@code h5}（手机浏览器）走 H5 支付（REDIRECT_URL = h5_url，5 分钟有效）；否则 Native（QR_CODE = code_url）；
 *       只收人民币。没有服务端确认：买家在微信里付款，结果以回调与查询为准（inspect / confirm 不支持）
 *   <li>小程序发货信息录入（契约 1.2，cn-#36）见 {@link WechatShippingInfo}：另需凭证 {@code miniProgramAppSecret}
 *   <li>取消 = 先查单，已支付抛 INVALID_REQUEST（STATE）让平台按成功推进，否则关单
 *   <li>错误：401 → AUTH_FAILED；403 NOT_ENOUGH（商户余额不足）→ RETRYABLE，其余 403 → AUTH_FAILED（TRADE_ERROR / RULE_LIMIT 为 STATE）；404 → TOKEN_INVALID；
 *       429 → RATE_LIMITED；5xx、网络错误 → UNKNOWN_OUTCOME；其余 4xx → STATE。退款的业务规则拒绝（400 INVALID_REQUEST）没有单独的「已全额退款」码，
 *       一律 BUSINESS_REJECTED（ALREADY_REFUNDED）转人工核对，不释放可退额度
 * </ul>
 * 本类只声明能力并装配；HTTP 与签名在 {@link WechatPayClient}，报文转换在 {@link WechatPayMapping}，各能力各一个类（iteration-5 #879）。
 *
 * <p>日志只记状态码与错误码，不记请求 / 应答体（含 openid）。
 */
public final class WechatPayPaymentProvider implements PaymentProvider {

    public static final String CODE = "wechatpay";

    static final JsonMapper JSON = JsonMapper.builder().build();
    static final Set<String> CAPABILITIES = Stream.of(
                    PaymentCapability.WECHAT_PAY,
                    PaymentCapability.REFUND,
                    PaymentCapability.PARTIAL_REFUND,
                    PaymentCapability.SETTLEMENT_REPORT,
                    PaymentCapability.SHIPPING_INFO)
            .map(Enum::name)
            .collect(Collectors.toUnmodifiableSet());

    private final WechatPayClient client = new WechatPayClient();
    private final WechatPayPayments payments = new WechatPayPayments(client);
    private final WechatPayRefunds refunds = new WechatPayRefunds(client);
    private final WechatPayReconciliation reconciliation = new WechatPayReconciliation(client);
    private final WechatPayWebhooks webhooks = new WechatPayWebhooks();
    private final WechatShippingInfo shippingInfo = new WechatShippingInfo();

    @Override
    public ProviderDescriptor descriptor() {
        return new ProviderDescriptor(CODE, "WeChat Pay", "1.3", CAPABILITIES);
    }

    /** 商户号、AppID、证书序列号、回调地址与三项凭证齐全即 UP（不访问微信）。 */
    @Override
    public HealthStatus health(CallContext ctx) {
        return WechatPayClient.configured(ctx)
                ? HealthStatus.up(ctx.clock().instant())
                : HealthStatus.down(
                        "mchid / appid / serial / notify-url / keys missing",
                        ctx.clock().instant());
    }

    @Override
    public WebhookPort webhooks() {
        return webhooks;
    }

    /** 前端公开参数：AppID（小程序 / 公众号调起支付用）；开通了 H5 支付另带 {@code h5Enabled=true}（平台据此决定手机浏览器列不列微信支付，cn-#87）。 */
    @Override
    public Map<String, String> clientConfig(CallContext ctx) {
        String appId = ctx.setting("appid").orElse("");
        return WechatPayPayments.h5Enabled(ctx) ? Map.of("appId", appId, "h5Enabled", "true") : Map.of("appId", appId);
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

    /** 小程序发货信息录入（契约 1.2，cn-#36）；凭证 miniProgramAppSecret 缺失时上传返回 REJECTED（NOT_CONFIGURED），不影响收款。 */
    @Override
    public Optional<ShippingInfoPort> shippingInfo() {
        return Optional.of(shippingInfo);
    }
}
