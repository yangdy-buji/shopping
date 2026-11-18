package com.yuanyuan.spi.payment;

/**
 * 支付契约的标准原因码（{@code SpiException.reasonCode()}），平台按它翻译成错误码（平台 SPI 计划 M5 步骤 3）。
 *
 * <ul>
 *   <li>{@code INVALID_REQUEST} + {@link #TOKEN_INVALID}：确认令牌 / 订单号 / 对象不存在或已过期（PayPal 404 同此）
 *   <li>{@code INVALID_REQUEST} + {@link #STATE}：渠道侧状态不允许（其余 4xx）
 *   <li>{@code INVALID_REQUEST} + {@link #WEBHOOK_SIGNATURE_INVALID}：webhook 验签失败
 *   <li>{@code BUSINESS_REJECTED} + {@link #ALREADY_REFUNDED}：该笔已全额退款（钱已经退出去，不能当退款失败）
 * </ul>
 */
public final class PaymentReasons {

    public static final String TOKEN_INVALID = "TOKEN_INVALID";
    public static final String STATE = "STATE";
    public static final String WEBHOOK_SIGNATURE_INVALID = "WEBHOOK_SIGNATURE_INVALID";
    public static final String ALREADY_REFUNDED = "ALREADY_REFUNDED";

    private PaymentReasons() {}
}
