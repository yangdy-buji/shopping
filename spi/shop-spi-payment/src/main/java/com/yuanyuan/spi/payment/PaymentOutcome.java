package com.yuanyuan.spi.payment;

import java.util.Objects;

/**
 * 建单与确认的结果（密封类型，平台 SPI 计划 M5）。卡被拒等业务结果是 {@link Failed}，不抛异常。每种结果都带渠道支付号与前端动作
 * （Stripe 的 client secret 在任何状态下都会返回，收银台据此继续）。
 */
public sealed interface PaymentOutcome
        permits PaymentOutcome.AwaitingMethod,
                PaymentOutcome.RequiresAction,
                PaymentOutcome.Processing,
                PaymentOutcome.Succeeded,
                PaymentOutcome.Failed,
                PaymentOutcome.Canceled {

    String channelPaymentId();

    FrontAction frontAction();

    /** 对应的渠道状态。 */
    PaymentStatus status();

    /** 渠道失败码原文；只有 {@link Failed} 有。 */
    default String channelFailCode() {
        return null;
    }

    /** 失败原因；只有 {@link Failed} 有。 */
    default FailReason failReason() {
        return null;
    }

    /** 已建单、等待买家提供支付方式（Stripe requires_payment_method；PayPal 未扣款的订单）。 */
    record AwaitingMethod(String channelPaymentId, FrontAction frontAction) implements PaymentOutcome {
        public PaymentStatus status() {
            return PaymentStatus.REQUIRES_PAYMENT_METHOD;
        }
    }

    /** 需要买家完成验证（3DS）。 */
    record RequiresAction(String channelPaymentId, FrontAction frontAction) implements PaymentOutcome {
        public PaymentStatus status() {
            return PaymentStatus.REQUIRES_ACTION;
        }
    }

    record Processing(String channelPaymentId, FrontAction frontAction) implements PaymentOutcome {
        public PaymentStatus status() {
            return PaymentStatus.PROCESSING;
        }
    }

    record Succeeded(String channelPaymentId, FrontAction frontAction) implements PaymentOutcome {
        public PaymentStatus status() {
            return PaymentStatus.SUCCEEDED;
        }
    }

    /**
     * @param channelFailCode 渠道失败码原文（Stripe decline_code / code；PayPal issue）
     */
    record Failed(String channelPaymentId, FrontAction frontAction, String channelFailCode, FailReason failReason)
            implements PaymentOutcome {
        public PaymentStatus status() {
            return PaymentStatus.FAILED;
        }
    }

    record Canceled(String channelPaymentId, FrontAction frontAction) implements PaymentOutcome {
        public PaymentStatus status() {
            return PaymentStatus.CANCELED;
        }
    }

    /** 按渠道状态构造；失败码与原因只在 FAILED 时保留。 */
    static PaymentOutcome of(
            PaymentStatus status,
            String channelPaymentId,
            FrontAction frontAction,
            String channelFailCode,
            FailReason failReason) {
        FrontAction fa = frontAction == null ? FrontAction.none() : frontAction;
        return switch (Objects.requireNonNull(status, "status")) {
            case REQUIRES_PAYMENT_METHOD -> new AwaitingMethod(channelPaymentId, fa);
            case REQUIRES_ACTION -> new RequiresAction(channelPaymentId, fa);
            case PROCESSING -> new Processing(channelPaymentId, fa);
            case SUCCEEDED -> new Succeeded(channelPaymentId, fa);
            case FAILED -> new Failed(channelPaymentId, fa, channelFailCode, failReason);
            case CANCELED -> new Canceled(channelPaymentId, fa);
        };
    }
}
