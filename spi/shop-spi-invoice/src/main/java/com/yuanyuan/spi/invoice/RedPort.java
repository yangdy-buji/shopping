package com.yuanyuan.spi.invoice;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiOperation;

/** 红冲端口（{@link InvoiceCapability#RED}）。幂等与错误分类同 {@link InvoicePort}；红票结果用 {@link InvoicePort#query} 按红冲请求号查。 */
public interface RedPort {

    /** 全额红冲原蓝票。原票不存在、未开成或已红冲 → {@link InvoiceSubmission.Rejected}（{@link InvoiceReasons#ORIGINAL_INVALID}）。 */
    @SpiOperation(breaker = true, timeoutMs = InvoiceTimeouts.WRITE_MS)
    InvoiceSubmission reverse(CallContext ctx, InvoiceRedRequest request);
}
