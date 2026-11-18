package com.yuanyuan.spi.payment;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiOperation;

/** 拒付端口（不经熔断：运营操作，失败由人重试）。证据可能含收件人姓名与地址，包只发给渠道、不写日志。 */
public interface DisputesPort {

    @SpiOperation(timeoutMs = PaymentTimeouts.QUERY_MS)
    DisputeDetails query(CallContext ctx, String channelDisputeId);

    /** 提交（或暂存）证据；幂等键 {@link DisputeEvidence#idempotencyKey()}（提交记录号）。 */
    @SpiOperation(timeoutMs = PaymentTimeouts.WRITE_MS)
    DisputeDetails submitEvidence(CallContext ctx, DisputeEvidence evidence);

    @SpiOperation(timeoutMs = PaymentTimeouts.WRITE_MS)
    DisputeDetails accept(CallContext ctx, String channelDisputeId);
}
