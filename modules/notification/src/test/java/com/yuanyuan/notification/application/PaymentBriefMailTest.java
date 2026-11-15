package com.yuanyuan.notification.application;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** 订单确认邮件的 “Paid with”（UAT E8：曾写 “Paypal”）：显示名与订单详情同一张表（PaymentLabels，变更 iteration-5 #752）。 */
class PaymentBriefMailTest {

    @Test
    void paidWithUsesOfficialNames() {
        assertThat(TradeMailListener.paymentBrief("PAYPAL", "paypal", null)).isEqualTo("PayPal");
        assertThat(TradeMailListener.paymentBrief("PAYPAL", null, null)).isEqualTo("PayPal");
        assertThat(TradeMailListener.paymentBrief("CARD", "visa", "4242")).isEqualTo("Visa ending in 4242");
        assertThat(TradeMailListener.paymentBrief("CARD", "amex", "0005")).isEqualTo("American Express ending in 0005");
        assertThat(TradeMailListener.paymentBrief("CARD", null, "4242")).isEqualTo("Card ending in 4242");
        assertThat(TradeMailListener.paymentBrief("GOOGLE_PAY", null, null)).isEqualTo("Google Pay");
        assertThat(TradeMailListener.paymentBrief(null, null, null)).isEqualTo("Card");
        // 零元单：没有卡信息，写“无需支付”（变更 iteration-5 #781）
        assertThat(TradeMailListener.paymentBrief("NONE", null, null)).isEqualTo("No payment needed");
    }
}
