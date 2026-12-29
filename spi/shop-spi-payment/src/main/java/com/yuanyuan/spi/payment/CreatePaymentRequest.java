package com.yuanyuan.spi.payment;

import com.yuanyuan.common.Money;
import java.util.List;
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
 * @param payerClientIp 付款人浏览器的公网 IP（契约 1.3，中国站 cn-#87）：微信 H5 支付下单必填；其他方式可为空。不进日志
 * @param splits 合单支付的子单，金额合计等于 {@code amount}（契约 1.5，#1070）；普通支付为空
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
        String clientType,
        String payerClientIp,
        List<PaymentSplit> splits) {

    public CreatePaymentRequest {
        splits = splits == null ? List.of() : List.copyOf(splits);
    }

    /** 契约 1.3 的形状（14 参）：没有子单。 */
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
            Map<String, String> metadata,
            String payerOpenId,
            String clientType,
            String payerClientIp) {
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
                payerOpenId,
                clientType,
                payerClientIp,
                List.of());
    }

    /** 契约 1.1 的形状（13 参）：付款人 IP 为空。 */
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
            Map<String, String> metadata,
            String payerOpenId,
            String clientType) {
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
                payerOpenId,
                clientType,
                null);
    }

    /** 契约 1.0 的形状（11 参）：付款人 openid、发起端与付款人 IP 为空。 */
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
