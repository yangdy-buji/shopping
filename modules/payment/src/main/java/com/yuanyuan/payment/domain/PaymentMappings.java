package com.yuanyuan.payment.domain;

import com.yuanyuan.channel.payment.api.ChannelStatus;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.payment.api.FailReason;
import com.yuanyuan.payment.api.PaymentMethodType;
import com.yuanyuan.payment.api.TxnStatus;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Currency;

/**
 * 渠道类型与支付类型的映射（变更 #18：两边各自定义同名枚举，由本模块映射），以及面向买家的通用失败提示（支付“失败原因标准化”）。
 */
public final class PaymentMappings {

    private PaymentMappings() {}

    /** 设计 ChannelStatus 注释：REQUIRES_PAYMENT_METHOD → CREATED / FAILED；REQUIRES_ACTION、PROCESSING → PROCESSING。 */
    public static TxnStatus toTxnStatus(ChannelStatus s) {
        return switch (s) {
            case REQUIRES_PAYMENT_METHOD -> TxnStatus.CREATED;
            case REQUIRES_ACTION, PROCESSING -> TxnStatus.PROCESSING;
            case SUCCEEDED -> TxnStatus.SUCCEEDED;
            case FAILED -> TxnStatus.FAILED;
            case CANCELED -> TxnStatus.CANCELED;
        };
    }

    public static FailReason toFailReason(com.yuanyuan.channel.payment.api.FailReason r) {
        return r == null ? FailReason.UNKNOWN : FailReason.valueOf(r.name());
    }

    public static FailReason failReason(String code) {
        if (code == null) {
            return null;
        }
        try {
            return FailReason.valueOf(code);
        } catch (IllegalArgumentException e) {
            return FailReason.UNKNOWN;
        }
    }

    /** NONE（内部“无需支付”）没有渠道对应值，永不映射（变更 iteration-5 #781）。 */
    public static com.yuanyuan.channel.payment.api.PaymentMethodType toChannel(PaymentMethodType m) {
        if (m == null || m == PaymentMethodType.NONE) {
            throw new IllegalArgumentException("payment method has no channel mapping: " + m);
        }
        return com.yuanyuan.channel.payment.api.PaymentMethodType.valueOf(m.name());
    }

    public static PaymentMethodType fromChannel(com.yuanyuan.channel.payment.api.PaymentMethodType m) {
        return PaymentMethodType.valueOf(m.name());
    }

    /** 失败提示只给通用原因（防盗卡测试）：卡类问题提示换卡，渠道问题提示稍后重试。 */
    public static String buyerMessage(FailReason r) {
        if (r == null) {
            return null;
        }
        return switch (r) {
            case INSUFFICIENT_FUNDS, CARD_DECLINED, EXPIRED_CARD, AUTH_FAILED, AUTH_REQUIRED ->
                "Your payment was declined. Please try a different card.";
            case RISK_BLOCKED -> "We couldn't process this payment. Please try a different payment method.";
            case CHANNEL_ERROR -> "Payments are temporarily unavailable. Please try again shortly.";
            case UNKNOWN -> "Your payment could not be completed. Please try again or use a different card.";
        };
    }

    // ---------- 金额与时间 ----------

    public static Money money(BigDecimal amount, String currency) {
        return amount == null
                ? null
                : Money.of(amount, Currency.getInstance(currency == null ? SiteContext.currencyCode() : currency));
    }

    public static LocalDateTime utc(Instant i) {
        return i == null ? null : LocalDateTime.ofInstant(i, ZoneOffset.UTC);
    }

    public static Instant instant(LocalDateTime t) {
        return t == null ? null : t.toInstant(ZoneOffset.UTC);
    }
}
