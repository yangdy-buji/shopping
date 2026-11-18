package com.yuanyuan.spi.payment;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiOperation;
import java.time.Instant;
import java.time.LocalDate;

/** 对账端口：拿渠道侧事实与本地对齐（日结算明细、事件补拉）。不经熔断。 */
public interface ReconciliationPort {

    /** UTC 日 [day, day + 1) 的结算明细；超过翻页上限抛 {@code RETRYABLE}（不用不完整的明细对账）。 */
    @SpiOperation(timeoutMs = PaymentTimeouts.BATCH_MS)
    SettlementBatch fetchSettlement(CallContext ctx, LocalDate day);

    /** 补拉 since 之后的事件（只返回标准化结果）；超过翻页上限时截断并置 {@link EventPage#truncated()}，由平台打点告警。 */
    @SpiOperation(timeoutMs = PaymentTimeouts.BATCH_MS)
    EventPage listEvents(CallContext ctx, Instant since);
}
