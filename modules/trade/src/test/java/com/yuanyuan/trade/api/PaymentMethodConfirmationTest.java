package com.yuanyuan.trade.api;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** 支付方式确认凭证（切片 P A28，变更 iteration-4 #366）：确认令牌或已保存的卡二选一。 */
class PaymentMethodConfirmationTest {

    @Test
    void presentWithTokenOrSavedCard() {
        assertThat(new CheckoutApi.PaymentMethodConfirmation("CARD", "ctoken").present())
                .isTrue();
        assertThat(new CheckoutApi.PaymentMethodConfirmation("CARD", " ").present())
                .isFalse();
        assertThat(new CheckoutApi.PaymentMethodConfirmation("CARD", null).present())
                .isFalse();
        var saved = new CheckoutApi.PaymentMethodConfirmation("CARD", null, 7L, false);
        assertThat(saved.present()).isTrue();
        assertThat(new CheckoutApi.PaymentMethodConfirmation("CARD", "c").savePaymentMethod())
                .isFalse();
        assertThat(new CheckoutApi.PaymentMethodConfirmation("CARD", "c").savedMethodId())
                .isNull();
    }
}
