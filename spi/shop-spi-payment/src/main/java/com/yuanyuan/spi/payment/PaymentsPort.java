package com.yuanyuan.spi.payment;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiOperation;

/**
 * 收款端口。幂等键由平台生成：建单用 txnNo，确认用 txnNo 加令牌哈希（使用已保存的卡时为 {@code txnNo:saved}；钱包类 capture 用 txnNo）。
 * 经熔断：create、inspect、confirm；不经：query、cancel（补偿与关单必须能发出去）。
 */
public interface PaymentsPort {

    /** 建渠道支付（Stripe PaymentIntent）。钱包类提供方没有落单后建单，抛 {@code INVALID_REQUEST}（{@link PaymentReasons#STATE}）。 */
    @SpiOperation(breaker = true, timeoutMs = PaymentTimeouts.WRITE_MS)
    PaymentOutcome create(CallContext ctx, CreatePaymentRequest request);

    /** 预览确认令牌对应的支付方式（卡指纹、品牌、尾号；PayPal 为付款人），不扣款。令牌无效抛 {@link PaymentReasons#TOKEN_INVALID}。 */
    @SpiOperation(breaker = true, timeoutMs = PaymentTimeouts.WRITE_MS)
    MethodPreview inspect(CallContext ctx, String confirmationToken);

    /** 确认（服务端确认 / capture）。卡被拒返回 {@link PaymentOutcome.Failed}，不抛异常。 */
    @SpiOperation(breaker = true, timeoutMs = PaymentTimeouts.WRITE_MS)
    PaymentOutcome confirm(CallContext ctx, ConfirmRequest request);

    @SpiOperation(timeoutMs = PaymentTimeouts.QUERY_MS)
    PaymentDetails query(CallContext ctx, String channelPaymentId);

    /** 取消未终结的支付；已成功时抛 {@code INVALID_REQUEST}（{@link PaymentReasons#STATE}）。 */
    @SpiOperation(timeoutMs = PaymentTimeouts.QUERY_MS)
    void cancel(CallContext ctx, String channelPaymentId);
}
