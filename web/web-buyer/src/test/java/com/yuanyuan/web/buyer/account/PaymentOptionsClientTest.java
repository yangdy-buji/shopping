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
import com.yuanyuan.trade.api.BuyerOrderApi;
import com.yuanyuan.trade.api.CheckoutApi;
import com.yuanyuan.web.buyer.auth.WechatPayer;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

/** 收银台支付方式（cn-#32、cn-#68）：只列本发起端付得了的；手机微信内置浏览器的微信支付走公众号 JSAPI。 */
class PaymentOptionsClientTest {

    static final Instant NOW = Instant.parse("2026-12-03T00:00:00Z");

    final PaymentApi payment = mock(PaymentApi.class);
    final WechatPayer wechatPayer = mock(WechatPayer.class);
    final CheckoutApi checkouts = mock(CheckoutApi.class);
    final BuyerOrderApi orders = mock(BuyerOrderApi.class);
    final PaymentMethodController controller =
            new PaymentMethodController(mock(SavedMethodApi.class), payment, wechatPayer, checkouts, orders);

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
        when(payment.paymentOptions(eq(42L), any(), eq(false)))
                .thenReturn(List.of(
                        new PaymentApi.PaymentOptionView(PaymentMethodType.WECHAT_PAY, "wechatpay", Map.of()),
                        new PaymentApi.PaymentOptionView(PaymentMethodType.ALIPAY, "alipay", Map.of())));

        assertThat(controller.options(null, null, null, buyer(null)))
                .extracting(PaymentMethodController.PaymentOption::method)
                .containsExactly("WECHAT_PAY", "ALIPAY");
        assertThat(controller.options(null, null, null, buyer("miniprogram")))
                .extracting(PaymentMethodController.PaymentOption::method)
                .containsExactly("WECHAT_PAY");
        assertThat(controller.options(null, null, null, buyer("app")))
                .extracting(PaymentMethodController.PaymentOption::method)
                .isEmpty();
        assertThat(controller.options(null, null, null, buyer("h5")))
                .extracting(PaymentMethodController.PaymentOption::method)
                .containsExactly("ALIPAY");
        when(wechatPayer.officialAccountPayer(eq(42L), any())).thenReturn(WechatPayer.OfficialAccountPayer.READY);
        assertThat(controller.options(null, null, null, wechatOnPhone()))
                .extracting(PaymentMethodController.PaymentOption::method)
                .containsExactly("WECHAT_PAY");
        MockHttpServletRequest wechatOnDesktop = buyer("web");
        wechatOnDesktop.addHeader("User-Agent", "Mozilla/5.0 (Windows NT 10.0) WindowsWechat MicroMessenger/7.0");
        assertThat(controller.options(null, null, null, wechatOnDesktop))
                .extracting(PaymentMethodController.PaymentOption::method)
                .containsExactly("WECHAT_PAY");
    }

    /** 手机浏览器（cn-#87）：商户号开通微信 H5 支付后才列微信支付。 */
    @Test
    void mobileBrowserOffersWechatPayOnceH5PayIsEnabled() {
        when(payment.paymentOptions(eq(42L), any(), eq(false)))
                .thenReturn(List.of(
                        new PaymentApi.PaymentOptionView(
                                PaymentMethodType.WECHAT_PAY,
                                "wechatpay",
                                Map.of(PaymentMethodType.WECHAT_H5_ENABLED, "true")),
                        new PaymentApi.PaymentOptionView(PaymentMethodType.ALIPAY, "alipay", Map.of())));

        assertThat(controller.options(null, null, null, buyer("h5")))
                .extracting(PaymentMethodController.PaymentOption::method)
                .containsExactly("WECHAT_PAY", "ALIPAY");
        assertThat(controller.options(null, null, null, buyer("app"))).isEmpty();
    }

    static MockHttpServletRequest wechatOnPhone() {
        MockHttpServletRequest http = buyer("h5");
        http.addHeader("User-Agent", "Mozilla/5.0 (iPhone) AppleWebKit/605.1.15 MicroMessenger/8.0.50");
        return http;
    }

    /** 手机微信内置浏览器（cn-#68）：微信支付走公众号 JSAPI；还没有 openid 带静默授权地址，没配公众号不列。 */
    @Test
    void wechatBrowserOnPhoneOffersOfficialAccountJsapi() {
        when(payment.paymentOptions(eq(42L), any(), eq(false)))
                .thenReturn(List.of(
                        new PaymentApi.PaymentOptionView(PaymentMethodType.WECHAT_PAY, "wechatpay", Map.of()),
                        new PaymentApi.PaymentOptionView(PaymentMethodType.ALIPAY, "alipay", Map.of())));

        when(wechatPayer.officialAccountPayer(eq(42L), any())).thenReturn(WechatPayer.OfficialAccountPayer.NEEDS_AUTH);
        assertThat(controller.options(null, null, null, wechatOnPhone()))
                .singleElement()
                .satisfies(o -> {
                    assertThat(o.method()).isEqualTo("WECHAT_PAY");
                    assertThat(o.clientConfig()).containsEntry("payerAuthUrl", "/api/buyer/v1/auth/wechat/payer");
                });

        when(wechatPayer.officialAccountPayer(eq(42L), any())).thenReturn(WechatPayer.OfficialAccountPayer.UNAVAILABLE);
        assertThat(controller.options(null, null, null, wechatOnPhone())).isEmpty();
    }

    /** 入驻商家的订单（iteration-5 #1071）：结算页按结算单、重新付款页按父单问支付要能收这种订单的方式。 */
    @Test
    void ordersOfMarketplaceSellersAskForMethodsThatCanPaySellers() {
        when(payment.paymentOptions(eq(42L), any(), eq(true)))
                .thenReturn(List.of(new PaymentApi.PaymentOptionView(
                        PaymentMethodType.WECHAT_PAY, "wechatpay-ecommerce", Map.of())));
        when(checkouts.marketplace(42L, "CK1")).thenReturn(true);
        when(orders.marketplace(42L, "P1")).thenReturn(true);

        assertThat(controller.options(null, "CK1", null, buyer(null)))
                .extracting(PaymentMethodController.PaymentOption::provider)
                .containsExactly("wechatpay-ecommerce");
        assertThat(controller.options(null, null, "P1", buyer(null))).hasSize(1);
        assertThat(controller.options(null, null, "P2", buyer(null))).isEmpty();
    }

    @Test
    void wechatMiniProgramSeesWechatPayOnly() {
        when(payment.paymentOptions(eq(42L), any(), eq(false)))
                .thenReturn(List.of(
                        new PaymentApi.PaymentOptionView(PaymentMethodType.CARD, "stripe", Map.of()),
                        new PaymentApi.PaymentOptionView(PaymentMethodType.PAYPAL, "paypal", Map.of()),
                        new PaymentApi.PaymentOptionView(PaymentMethodType.WECHAT_PAY, "wechatpay", Map.of()),
                        new PaymentApi.PaymentOptionView(PaymentMethodType.ALIPAY, "alipay", Map.of())));

        assertThat(controller.options(null, null, null, buyer("miniprogram")))
                .extracting(PaymentMethodController.PaymentOption::method)
                .containsExactly("WECHAT_PAY");
        assertThat(controller.options(null, null, null, buyer("app")))
                .extracting(PaymentMethodController.PaymentOption::method)
                .containsExactly("CARD", "PAYPAL");
    }
}
