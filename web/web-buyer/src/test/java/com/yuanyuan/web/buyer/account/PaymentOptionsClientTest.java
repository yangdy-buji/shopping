package com.yuanyuan.web.buyer.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.payment.api.PaymentApi;
import com.yuanyuan.payment.api.PaymentMethodType;
import com.yuanyuan.payment.api.SavedMethodApi;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

/** 收银台支付方式（cn-#32）：支付宝只有网页跳转，小程序与 App 不出这个选项；浏览器照常。 */
class PaymentOptionsClientTest {

    static final Instant NOW = Instant.parse("2026-12-03T00:00:00Z");

    final PaymentApi payment = mock(PaymentApi.class);
    final PaymentMethodController controller = new PaymentMethodController(mock(SavedMethodApi.class), payment);

    static MockHttpServletRequest buyer(String clientType) {
        MockHttpServletRequest http = new MockHttpServletRequest();
        if (clientType != null) {
            http.addHeader("X-Client-Type", clientType);
        }
        http.getSession(true)
                .setAttribute(
                        Auth.PRINCIPAL_ATTR,
                        new SessionPrincipal(SessionPrincipal.BUYER, 42L, null, "b", Set.of(), NOW, NOW, 1L));
        return http;
    }

    @Test
    void eachClientSeesOnlyMethodsItCanPayWith() {
        when(payment.paymentOptions(eq(42L), any()))
                .thenReturn(List.of(
                        new PaymentApi.PaymentOptionView(PaymentMethodType.WECHAT_PAY, "wechatpay", Map.of()),
                        new PaymentApi.PaymentOptionView(PaymentMethodType.ALIPAY, "alipay", Map.of())));

        assertThat(controller.options(null, buyer(null)))
                .extracting(PaymentMethodController.PaymentOption::method)
                .containsExactly("WECHAT_PAY", "ALIPAY");
        assertThat(controller.options(null, buyer("miniprogram")))
                .extracting(PaymentMethodController.PaymentOption::method)
                .containsExactly("WECHAT_PAY");
        assertThat(controller.options(null, buyer("app")))
                .extracting(PaymentMethodController.PaymentOption::method)
                .isEmpty();
        assertThat(controller.options(null, buyer("h5")))
                .extracting(PaymentMethodController.PaymentOption::method)
                .containsExactly("ALIPAY");
        MockHttpServletRequest wechatOnPhone = buyer("h5");
        wechatOnPhone.addHeader("User-Agent", "Mozilla/5.0 (iPhone) AppleWebKit/605.1.15 MicroMessenger/8.0.50");
        assertThat(controller.options(null, wechatOnPhone))
                .extracting(PaymentMethodController.PaymentOption::method)
                .isEmpty();
        MockHttpServletRequest wechatOnDesktop = buyer("web");
        wechatOnDesktop.addHeader("User-Agent", "Mozilla/5.0 (Windows NT 10.0) WindowsWechat MicroMessenger/7.0");
        assertThat(controller.options(null, wechatOnDesktop))
                .extracting(PaymentMethodController.PaymentOption::method)
                .containsExactly("WECHAT_PAY");
    }

    @Test
    void wechatMiniProgramSeesWechatPayOnly() {
        when(payment.paymentOptions(eq(42L), any()))
                .thenReturn(List.of(
                        new PaymentApi.PaymentOptionView(PaymentMethodType.CARD, "stripe", Map.of()),
                        new PaymentApi.PaymentOptionView(PaymentMethodType.PAYPAL, "paypal", Map.of()),
                        new PaymentApi.PaymentOptionView(PaymentMethodType.WECHAT_PAY, "wechatpay", Map.of()),
                        new PaymentApi.PaymentOptionView(PaymentMethodType.ALIPAY, "alipay", Map.of())));

        assertThat(controller.options(null, buyer("miniprogram")))
                .extracting(PaymentMethodController.PaymentOption::method)
                .containsExactly("WECHAT_PAY");
        assertThat(controller.options(null, buyer("app")))
                .extracting(PaymentMethodController.PaymentOption::method)
                .containsExactly("CARD", "PAYPAL");
    }
}
