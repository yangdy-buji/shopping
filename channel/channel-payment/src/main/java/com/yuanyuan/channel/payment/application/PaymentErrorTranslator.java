package com.yuanyuan.channel.payment.application;

import com.yuanyuan.channel.payment.api.ChannelPaymentError;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.payment.PaymentReasons;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Map;

/**
 * 接入包或运行时给出的 {@link SpiException} → 现有错误码（平台 SPI 计划 M5 步骤 3，与旧实现逐项一致）。
 *
 * <ul>
 *   <li>运行时没有发出（熔断打开、并发上限）→ CHANNEL_PAYMENT_UNAVAILABLE，文案变体 circuitOpen，details {@code notSent = true}（先判这一条：
 *       运行时的拒绝分类是 RETRYABLE，按分类映射会丢掉「没发出」）
 *   <li>RETRYABLE、UNKNOWN_OUTCOME（含运行时超时、2xx 空响应）、QUOTA_EXHAUSTED → UNAVAILABLE（结果未知，走补偿）
 *   <li>RATE_LIMITED → RATE_LIMITED；AUTH_FAILED、ACCOUNT_SUSPENDED → AUTH_FAILED
 *   <li>INVALID_REQUEST：原因 TOKEN_INVALID → TOKEN_INVALID；WEBHOOK_SIGNATURE_INVALID → WEBHOOK_SIGNATURE_INVALID；其余 → STATE
 *   <li>BUSINESS_REJECTED：原因 ALREADY_REFUNDED → ALREADY_REFUNDED；其余 → STATE
 *   <li>UNSUPPORTED（含端口缺失、包不可用）→ PROVIDER_UNKNOWN（同旧接口的默认方法）
 * </ul>
 *
 * {@code shop_payment_channel_errors_total{provider, kind = auth | rate_limited | unavailable}} 在这里打点（原来在旧实现里打）；运行时挡下的不计，
 * 与旧熔断包装一致。
 */
final class PaymentErrorTranslator {

    private final MeterRegistry meters;

    PaymentErrorTranslator(MeterRegistry meters) {
        this.meters = meters;
    }

    BizException translate(String provider, SpiException e) {
        if (e.notSent()) {
            return new BizException(
                    ChannelPaymentError.CHANNEL_PAYMENT_UNAVAILABLE,
                    MessageText.variant(ChannelPaymentError.CHANNEL_PAYMENT_UNAVAILABLE, "circuitOpen"),
                    Map.of(ChannelPaymentError.NOT_SENT_DETAIL, true));
        }
        ChannelPaymentError error = error(e);
        String kind = switch (error) {
            case CHANNEL_PAYMENT_AUTH_FAILED -> "auth";
            case CHANNEL_PAYMENT_RATE_LIMITED -> "rate_limited";
            case CHANNEL_PAYMENT_UNAVAILABLE -> "unavailable";
            default -> null;
        };
        if (kind != null && meters != null) {
            meters.counter("shop_payment_channel_errors", "provider", provider, "kind", kind)
                    .increment();
        }
        return new BizException(error);
    }

    static ChannelPaymentError error(SpiException e) {
        String reason = e.reasonCode().orElse("");
        return switch (e.kind()) {
            case RETRYABLE, UNKNOWN_OUTCOME, QUOTA_EXHAUSTED -> ChannelPaymentError.CHANNEL_PAYMENT_UNAVAILABLE;
            case RATE_LIMITED -> ChannelPaymentError.CHANNEL_PAYMENT_RATE_LIMITED;
            case AUTH_FAILED, ACCOUNT_SUSPENDED -> ChannelPaymentError.CHANNEL_PAYMENT_AUTH_FAILED;
            case INVALID_REQUEST ->
                switch (reason) {
                    case PaymentReasons.TOKEN_INVALID -> ChannelPaymentError.CHANNEL_PAYMENT_TOKEN_INVALID;
                    case PaymentReasons.WEBHOOK_SIGNATURE_INVALID ->
                        ChannelPaymentError.CHANNEL_PAYMENT_WEBHOOK_SIGNATURE_INVALID;
                    default -> ChannelPaymentError.CHANNEL_PAYMENT_STATE;
                };
            case BUSINESS_REJECTED ->
                PaymentReasons.ALREADY_REFUNDED.equals(reason)
                        ? ChannelPaymentError.CHANNEL_PAYMENT_ALREADY_REFUNDED
                        : ChannelPaymentError.CHANNEL_PAYMENT_STATE;
            case UNSUPPORTED -> ChannelPaymentError.CHANNEL_PAYMENT_PROVIDER_UNKNOWN;
        };
    }
}
