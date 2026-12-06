package com.yuanyuan.spi.tax;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiOperation;
import java.util.List;

/**
 * 税务交易端口。写操作带平台生成的幂等键（提交 {@code commit-<calculationId>}、冲回 {@code reverse-<冲回单号>-<被冲回交易>}），同样的输入重复调用得到同一结果。
 * 计算已过期或交易不存在抛 {@code INVALID_REQUEST}（{@link TaxReasons#NOT_FOUND}），其余被拒的请求抛 {@code INVALID_REQUEST}。
 */
public interface TransactionPort {

    /**
     * 把计算提交为税务交易，返回全部交易行（引擎分页的在这里取全）。
     *
     * @param reference 交易的业务参考号（子单号）
     * @param idempotencyKey 平台生成的幂等键
     */
    @SpiOperation(breaker = true, timeoutMs = TaxTimeouts.WRITE_MS)
    TaxTransaction createFromCalculation(
            CallContext ctx, String calculationId, String reference, String idempotencyKey);

    /** 整笔或按行冲回已提交的交易。 */
    @SpiOperation(breaker = true, timeoutMs = TaxTimeouts.WRITE_MS)
    TaxReversal reverse(CallContext ctx, TaxReversalRequest request);

    /** 交易的全部行（查询，不经熔断）。 */
    @SpiOperation(timeoutMs = TaxTimeouts.QUERY_MS)
    List<TaxTransactionLine> lineItems(CallContext ctx, String transactionId);
}
