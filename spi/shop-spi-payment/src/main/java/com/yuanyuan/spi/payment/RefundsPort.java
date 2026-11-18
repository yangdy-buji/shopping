package com.yuanyuan.spi.payment;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiOperation;

/** 退款端口。幂等键 attemptNo（每次渠道请求新建）。渠道明确拒绝（超过可退期限等）返回 {@link RefundOutcome.Failed}；已全额退款抛 {@code BUSINESS_REJECTED}（{@link PaymentReasons#ALREADY_REFUNDED}）。 */
public interface RefundsPort {

    @SpiOperation(breaker = true, timeoutMs = PaymentTimeouts.WRITE_MS)
    RefundOutcome refund(CallContext ctx, RefundRequest request);

    @SpiOperation(timeoutMs = PaymentTimeouts.QUERY_MS)
    RefundOutcome query(CallContext ctx, String channelRefundId);
}
