package com.yuanyuan.spi.supply;

import com.yuanyuan.common.Money;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.SpiOperation;
import java.time.Instant;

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

    /**
     * 余额流水（平台 SPI S9 兼容扩展，platform-spi #904）：{@code [from, to)} 内发生的流水，按 {@code cursor} 分页（首页传 null）；同一流水的
     * {@link WalletTxn#extTxnId()} 稳定。不支持时抛 {@code UNSUPPORTED}（缺省实现即是），平台据此跳过该连接的流水对账。只有声明了
     * {@link SupplierCapability#WALLET_BALANCE} 的提供方才会被调用。契约版本仍为 1.0（只加缺省方法，已有包不改也能编译与通过 TCK）；
     * 单设能力枚举 WALLET_STATEMENT 并升 1.1 需改现有断言，待确认后再做。
     */
    @SpiOperation(timeoutMs = SupplyTimeouts.QUERY_MS)
    default WalletStatement statement(CallContext ctx, Instant from, Instant to, String cursor) {
        throw SpiException.unsupported("statement");
    }
}
