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
        Map<String, String> metadata) {}
