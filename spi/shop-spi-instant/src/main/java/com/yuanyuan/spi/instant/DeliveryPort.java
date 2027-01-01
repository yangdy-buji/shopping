package com.yuanyuan.spi.instant;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiOperation;
import java.util.Optional;

/**
 * 配送端口。错误分类：连接没建立、限流 → RETRYABLE / RATE_LIMITED；凭证无效 → AUTH_FAILED；下单、取消的读超时与 5xx → UNKNOWN_OUTCOME；
 * 询价、查单的网络错误与 5xx → RETRYABLE；请求在提交前就不合格 → INVALID_REQUEST。
 */
public interface DeliveryPort {

    /** 询价。一家运力都报不出价时返回空的报价列表与各家原因，不抛异常。报价只是预估，实际以 {@link InstantOrder#cost()} 为准。 */
    @SpiOperation(breaker = true, timeoutMs = InstantTimeouts.QUOTE_MS)
    InstantQuotes quote(CallContext ctx, InstantQuoteRequest request);

    /**
     * 下单叫骑手。{@code clientOrderNo} 重复时服务商若能给出原来的订单就返回它，给不出则抛 {@code UNKNOWN_OUTCOME}（已经叫过，不能换号重叫）。
     */
    @SpiOperation(breaker = true, timeoutMs = InstantTimeouts.WRITE_MS)
    InstantOrderOutcome create(CallContext ctx, CreateInstantOrderRequest request);

    /** 取消前试算：现在能不能取消、违约金多少。不改变订单。 */
    @SpiOperation(timeoutMs = InstantTimeouts.QUERY_MS)
    InstantCancelResult previewCancel(CallContext ctx, CancelInstantOrderRequest request);

    /** 取消。已经取消的视为成功；已取货等不能取消时返回 {@code cancelled = false} 与原因。 */
    @SpiOperation(timeoutMs = InstantTimeouts.WRITE_MS)
    InstantCancelResult cancel(CallContext ctx, CancelInstantOrderRequest request);

    /** 按服务商单号查当前状态；服务商没有这个单号时返回空。 */
    @SpiOperation(timeoutMs = InstantTimeouts.QUERY_MS)
    Optional<InstantOrder> query(CallContext ctx, String providerOrderNo);
}
