package com.yuanyuan.spi.payment;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiOperation;

/**
 * 钱包端口（平台 SPI 计划 M5-6）：钱包类订单（PayPal「先建单、买家批准、再扣款」）与已保存的支付工具（Customer、解除绑定）。
 * 只实现其中一类的提供方，另一类方法抛 {@code UNSUPPORTED}。经熔断：createWalletOrder、queryWalletOrder、ensureCustomer；不经：detach。
 */
public interface WalletPort {

    /** 幂等键 requestId。 */
    @SpiOperation(breaker = true, timeoutMs = PaymentTimeouts.WRITE_MS)
    WalletOrder createWalletOrder(CallContext ctx, WalletOrderRequest request);

    @SpiOperation(breaker = true, timeoutMs = PaymentTimeouts.QUERY_MS)
    WalletOrder queryWalletOrder(CallContext ctx, String channelOrderId);

    /** 确保付款方在渠道有 Customer；不传个人信息，payerRef 同时作幂等键的一部分。返回 Customer ID。 */
    @SpiOperation(breaker = true, timeoutMs = PaymentTimeouts.WRITE_MS)
    String ensureCustomer(CallContext ctx, String payerRef);

    /** 解除已保存的支付方式；已解除视为成功。 */
    @SpiOperation(timeoutMs = PaymentTimeouts.QUERY_MS)
    void detachPaymentMethod(CallContext ctx, String channelPaymentMethodId);
}
