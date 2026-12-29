package com.yuanyuan.spi.payment;

import java.util.Objects;

/**
 * 合单支付里的一笔子单（契约 1.5，多商家中国站 iteration-5 #1070）。
 *
 * @param channelPaymentId 合单的渠道支付号（建单返回的那个）
 * @param splitNo 子单号，见 {@link PaymentSplit#splitNo()}
 * @param channelAccountId 收款商家在渠道的账户号
 */
public record SplitRef(String channelPaymentId, String splitNo, String channelAccountId) {

    public SplitRef {
        Objects.requireNonNull(channelPaymentId, "channelPaymentId");
        Objects.requireNonNull(splitNo, "splitNo");
        Objects.requireNonNull(channelAccountId, "channelAccountId");
    }
}
