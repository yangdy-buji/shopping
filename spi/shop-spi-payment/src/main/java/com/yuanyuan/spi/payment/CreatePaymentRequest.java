package com.yuanyuan.spi.payment;

import com.yuanyuan.common.Money;
import java.util.Map;
import java.util.Set;

/**
 * 建渠道支付。
 *
 * @param txnNo 支付尝试流水号，作幂等键
 * @param allowedMethods 一期 CARD / APPLE_PAY / GOOGLE_PAY
 * @param transferGroup 父单号
 * @param metadata 只放业务号，不放个人信息
 * @param payerOpenId 微信支付 JSAPI / 小程序的付款人 openid（契约 1.1，中国站 cn-#7）；其他方式为空。属于个人标识，不进日志
 * @param clientType 发起端：web / h5 / miniprogram / app（契约 1.1）；为空按 web
 */
public record CreatePaymentRequest(
        String txnNo,
        String payNo,
        Money amount,
        Set<MethodType> allowedMethods,
        String channelCustomerId,
        String channelPaymentMethodId,
        SetupFutureUsage setupFutureUsage,
        CaptureMode captureMode,
        String statementDescriptor,
        String transferGroup,
        Map<String, String> metadata,
        String payerOpenId,
        String clientType) {

    /** 契约 1.0 的形状（11 参）：付款人 openid 与发起端为空。 */
    public CreatePaymentRequest(
            String txnNo,
            String payNo,
            Money amount,
            Set<MethodType> allowedMethods,
            String channelCustomerId,
            String channelPaymentMethodId,
            SetupFutureUsage setupFutureUsage,
            CaptureMode captureMode,
            String statementDescriptor,
            String transferGroup,
            Map<String, String> metadata) {
        this(
                txnNo,
                payNo,
                amount,
                allowedMethods,
                channelCustomerId,
                channelPaymentMethodId,
                setupFutureUsage,
                captureMode,
                statementDescriptor,
                transferGroup,
                metadata,
                null,
                null);
    }

    @Override
    public String toString() {
        return "CreatePaymentRequest[txnNo=" + txnNo + ", payNo=" + payNo + ", amount=" + amount + ", allowedMethods="
                + allowedMethods + ", payerOpenId=" + (payerOpenId == null ? null : "***") + ", clientType="
                + clientType + "]";
    }
}
