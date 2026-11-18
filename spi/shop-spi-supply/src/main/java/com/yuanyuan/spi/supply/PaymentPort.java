package com.yuanyuan.spi.supply;

import com.yuanyuan.common.Money;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.SpiOperation;

/**
 * 平台向供应商付款（按单付款或预付余额扣款）。账期与线下付款的供应商不实现。
 */
public interface PaymentPort {

    /**
     * 为一个等待付款的供应商订单付款。{@code idempotencyKey} 由平台生成，同一个键重复调用只扣一次款、返回同一结果。供应商应付与
     * {@code expected} 不一致时抛 {@code BUSINESS_REJECTED}（{@link RejectReasonCode#PRICE_CHANGED}）；余额不足是结果
     * （{@link PaymentOutcome.Result#INSUFFICIENT_FUNDS}），不抛异常。
     */
    @SpiOperation(breaker = true, timeoutMs = SupplyTimeouts.WRITE_MS)
    PaymentOutcome pay(CallContext ctx, SupplierOrderRef ref, Money expected, String idempotencyKey);

    /** 预付余额（{@link SupplierCapability#WALLET_BALANCE}）；没声明时抛 {@code UNSUPPORTED}（缺省实现即是）。 */
    @SpiOperation(timeoutMs = SupplyTimeouts.QUERY_MS)
    default WalletBalance balance(CallContext ctx) {
        throw SpiException.unsupported("balance");
    }
}
