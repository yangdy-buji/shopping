package com.yuanyuan.spi.payment;

import com.yuanyuan.common.Money;
import java.util.Objects;

/**
 * 转账给商家（契约 1.4，#1068）。
 *
 * @param transferNo 平台转账单号，一个单号在渠道最多成功一次
 * @param attempt 第几次尝试，从 1 起：渠道明确拒绝后加一；结果未知时用原值重发（幂等键 = 单号 + 次数）
 * @param resend 之前发过：渠道的幂等键可能已过期，先查有没有已成功的，有就直接返回
 */
public record PayoutTransferRequest(
        String transferNo, int attempt, boolean resend, String channelAccountId, Money amount) {

    public PayoutTransferRequest {
        Objects.requireNonNull(transferNo, "transferNo");
        Objects.requireNonNull(channelAccountId, "channelAccountId");
        Objects.requireNonNull(amount, "amount");
    }
}
