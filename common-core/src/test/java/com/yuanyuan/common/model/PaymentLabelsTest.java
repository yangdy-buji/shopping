package com.yuanyuan.common.model;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** 支付显示名统一（UAT E8：邮件曾写 “Paypal”）。 */
class PaymentLabelsTest {

    @Test
    void methodsUseOfficialNames() {
        assertThat(PaymentLabels.method("PAYPAL")).isEqualTo("PayPal");
        assertThat(PaymentLabels.method("paypal")).isEqualTo("PayPal");
        assertThat(PaymentLabels.method("APPLE_PAY")).isEqualTo("Apple Pay");
        assertThat(PaymentLabels.method("GOOGLE_PAY")).isEqualTo("Google Pay");
        assertThat(PaymentLabels.method("US_BANK_ACCOUNT")).isEqualTo("Bank account");
        assertThat(PaymentLabels.method("CARD")).isEqualTo("Card");
        assertThat(PaymentLabels.method(null)).isEqualTo("Card");
        assertThat(PaymentLabels.method(" ")).isEqualTo("Card");
        assertThat(PaymentLabels.method("CASH_APP_PAY")).isEqualTo("Cash App Pay");
        // 零元单内部“无需支付”（变更 iteration-5 #781）
        assertThat(PaymentLabels.method("NONE")).isEqualTo("No payment needed");
    }

    @Test
    void brandsUseOfficialNames() {
        assertThat(PaymentLabels.brand("visa")).isEqualTo("Visa");
        assertThat(PaymentLabels.brand("VISA")).isEqualTo("Visa");
        assertThat(PaymentLabels.brand("amex")).isEqualTo("American Express");
        assertThat(PaymentLabels.brand("American Express")).isEqualTo("American Express");
        assertThat(PaymentLabels.brand("jcb")).isEqualTo("JCB");
        assertThat(PaymentLabels.brand("unionpay")).isEqualTo("UnionPay");
        assertThat(PaymentLabels.brand("diners")).isEqualTo("Diners Club");
        assertThat(PaymentLabels.brand("mastercard")).isEqualTo("Mastercard");
        assertThat(PaymentLabels.brand("paypal")).isEqualTo("PayPal");
        assertThat(PaymentLabels.brand("unknown")).isEqualTo("Card");
        assertThat(PaymentLabels.brand(null)).isEqualTo("Card");
        assertThat(PaymentLabels.brand("new_brand")).isEqualTo("New Brand");
    }

    @Test
    void payPalByMethodOrBrand() {
        assertThat(PaymentLabels.isPayPal("PAYPAL", null)).isTrue();
        assertThat(PaymentLabels.isPayPal(null, "paypal")).isTrue();
        assertThat(PaymentLabels.isPayPal("CARD", "visa")).isFalse();
        assertThat(PaymentLabels.isPayPal(null, null)).isFalse();
    }
}
