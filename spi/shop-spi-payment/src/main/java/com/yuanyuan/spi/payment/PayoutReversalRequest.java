package com.yuanyuan.spi.payment;

import com.yuanyuan.common.Money;
import java.util.Objects;

/**
 * 撤回转账（契约 1.4，#1068）。
 *
 * @param reversalNo 平台撤回单号，一个单号在渠道最多成功一次
 * @param attempt 同 {@link PayoutTransferRequest#attempt()}
 * @param resend 同 {@link PayoutTransferRequest#resend()}
 * @param channelTransferId 原转账的渠道单号
 */
public record PayoutReversalRequest(
        String reversalNo, int attempt, boolean resend, String channelTransferId, Money amount) {

    public PayoutReversalRequest {
        Objects.requireNonNull(reversalNo, "reversalNo");
        Objects.requireNonNull(channelTransferId, "channelTransferId");
        Objects.requireNonNull(amount, "amount");
    }
}
