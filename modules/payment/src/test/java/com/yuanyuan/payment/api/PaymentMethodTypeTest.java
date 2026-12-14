package com.yuanyuan.payment.api;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** 按发起端的可用性（cn-#32）：收银台列表与发起付款共用 {@link PaymentMethodType#availableOn}。 */
class PaymentMethodTypeTest {

    @Test
    void alipayIsOnlyAvailableInBrowsers() {
        assertThat(PaymentMethodType.ALIPAY.availableOn(null)).isTrue();
        assertThat(PaymentMethodType.ALIPAY.availableOn("web")).isTrue();
        assertThat(PaymentMethodType.ALIPAY.availableOn("h5")).isTrue();
        assertThat(PaymentMethodType.ALIPAY.availableOn("miniprogram")).isFalse();
        assertThat(PaymentMethodType.ALIPAY.availableOn("app")).isFalse();
    }

    @Test
    void otherMethodsAreAvailableOnEveryClient() {
        for (PaymentMethodType m : PaymentMethodType.values()) {
            if (m == PaymentMethodType.ALIPAY) {
                continue;
            }
            for (String client : new String[] {null, "web", "h5", "miniprogram", "app"}) {
                assertThat(m.availableOn(client)).as("%s on %s", m, client).isTrue();
            }
        }
    }
}
