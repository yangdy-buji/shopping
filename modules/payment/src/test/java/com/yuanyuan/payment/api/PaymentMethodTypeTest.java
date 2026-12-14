package com.yuanyuan.payment.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

/** 按发起端的可用性：收银台列表与发起付款共用 {@link PaymentMethodType#availableOn}。 */
class PaymentMethodTypeTest {

    @Test
    void wechatMiniProgramOffersWechatPayOnly() {
        assertThat(Arrays.stream(PaymentMethodType.values()).filter(m -> m.availableOn("miniprogram")))
                .containsExactly(PaymentMethodType.WECHAT_PAY);
    }

    @Test
    void appOffersEverythingButAlipay() {
        for (PaymentMethodType m : PaymentMethodType.values()) {
            assertThat(m.availableOn("app")).as("%s", m).isEqualTo(m != PaymentMethodType.ALIPAY);
        }
    }

    @Test
    void browsersOfferEverything() {
        for (PaymentMethodType m : PaymentMethodType.values()) {
            for (String client : new String[] {null, "web", "h5"}) {
                assertThat(m.availableOn(client)).as("%s on %s", m, client).isTrue();
            }
        }
    }
}
