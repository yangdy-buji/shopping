package com.yuanyuan.payment.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 按发起端的可用性：收银台列表与发起付款共用 {@link PaymentMethodType#availableOn}，列出来的就付得了。 */
class PaymentMethodTypeTest {

    static List<PaymentMethodType> on(String client) {
        return Arrays.stream(PaymentMethodType.values())
                .filter(m -> m.availableOn(client))
                .toList();
    }

    @Test
    void wechatMiniProgramOffersWechatPayOnly() {
        assertThat(on("miniprogram")).containsExactly(PaymentMethodType.WECHAT_PAY);
    }

    @Test
    void appOffersNeitherAlipayNorWechatPay() {
        assertThat(on("app"))
                .doesNotContain(PaymentMethodType.ALIPAY, PaymentMethodType.WECHAT_PAY)
                .contains(PaymentMethodType.CARD, PaymentMethodType.PAYPAL);
    }

    @Test
    void wechatBrowserHasNoAlipayAndPaysWechatViaOfficialAccountJsapiOnPhones() {
        assertThat(on("wechat-h5"))
                .doesNotContain(PaymentMethodType.ALIPAY)
                .contains(PaymentMethodType.WECHAT_PAY, PaymentMethodType.CARD);
        assertThat(on("wechat-web")).doesNotContain(PaymentMethodType.ALIPAY).contains(PaymentMethodType.WECHAT_PAY);
    }

    @Test
    void mobileBrowserHasNoWechatQrCode() {
        assertThat(on("h5")).doesNotContain(PaymentMethodType.WECHAT_PAY).contains(PaymentMethodType.ALIPAY);
    }

    @Test
    void desktopBrowserOffersEverything() {
        assertThat(on(null)).containsExactly(PaymentMethodType.values());
        assertThat(on("web")).containsExactly(PaymentMethodType.values());
    }
}
