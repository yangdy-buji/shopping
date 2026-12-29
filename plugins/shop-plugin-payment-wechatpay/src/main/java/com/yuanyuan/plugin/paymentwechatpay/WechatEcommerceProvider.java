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
import com.yuanyuan.spi.payment.SellerApplymentPort;
import com.yuanyuan.spi.payment.SplitSettlementPort;
import com.yuanyuan.spi.payment.WalletPort;
import com.yuanyuan.spi.payment.WebhookPort;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * 微信支付平台收付通（多商家中国站，iteration-5 #1070）：入驻商家各有一个二级商户号，买家用合单支付一次付清，每个商家的货款冻结在自己的
 * 二级商户号里，平台按结算单分账。与直连商户的 {@link WechatPayPaymentProvider} 是同一个包里的两个提供方，连接与凭证互不相干。
 *
 * <ul>
 *   <li>连接参数与凭证同直连商户，其中 {@code mchid} 是平台商户号；另有 {@code merchant-name}（平台商户全称，填了就在第一次分账前把平台登记为分账接收方）
 *   <li>渠道支付号 = 合单商户订单号 = 平台 txnNo；子单的商户订单号 = {@code splitNo}；渠道退款号 = 「二级商户号/商户退款单号」（微信查退款必须带二级商户号）
 *   <li>没有子单的建单一律拒绝：钱不能误进平台自己的商户号
 *   <li>分账分两步：先分给平台（不完结），成功后再完结解冻。一步做完时，如果平台那一笔被关闭，佣金会跟着解冻给商家
 * </ul>
 */
public final class WechatEcommerceProvider implements PaymentProvider {

    public static final String CODE = "wechatpay-ecommerce";

    static final Set<String> CAPABILITIES = Stream.of(
                    PaymentCapability.WECHAT_PAY,
                    PaymentCapability.REFUND,
                    PaymentCapability.PARTIAL_REFUND,
                    PaymentCapability.SETTLEMENT_REPORT,
                    PaymentCapability.SPLIT_SETTLEMENT,
                    PaymentCapability.SELLER_APPLYMENT,
                    PaymentCapability.SHIPPING_INFO)
            .map(Enum::name)
            .collect(Collectors.toUnmodifiableSet());

    private final WechatPayClient client = new WechatPayClient();
    private final WechatEcommercePayments payments = new WechatEcommercePayments(client);
    private final WechatEcommerceRefunds refunds = new WechatEcommerceRefunds(client);
    private final WechatEcommerceSplits splits = new WechatEcommerceSplits(client);
    private final WechatEcommerceApplyments applyments = new WechatEcommerceApplyments(client);
    private final WechatShippingInfo shippingInfo = new WechatShippingInfo();
    private final WechatPayReconciliation reconciliation = new WechatPayReconciliation(client, true);
    private final WechatPayWebhooks webhooks = new WechatPayWebhooks(WechatEcommerceMapping::event);

    @Override
    public ProviderDescriptor descriptor() {
        return new ProviderDescriptor(CODE, "WeChat Pay (marketplace)", "1.5", CAPABILITIES);
    }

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

    @Override
    public Map<String, String> clientConfig(CallContext ctx) {
        return WechatPayPayments.publicConfig(ctx);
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

    @Override
    public Optional<SplitSettlementPort> splitSettlement() {
        return Optional.of(splits);
    }

    @Override
    public Optional<com.yuanyuan.spi.payment.ShippingInfoPort> shippingInfo() {
        return Optional.of(shippingInfo);
    }

    @Override
    public Optional<SellerApplymentPort> sellerApplyments() {
        return Optional.of(applyments);
    }
}
