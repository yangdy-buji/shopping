package com.yuanyuan.web.buyer.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.trade.api.CheckoutApi;
import com.yuanyuan.user.api.WechatAuthApi;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

/** 微信支付付款人（cn-#31、cn-#68）：小程序端按登录用户查 openid，手机微信内置浏览器查公众号 openid 或会话里静默授权得到的，网页不带；买家自带的确认令牌丢弃；支付宝只补发起端（cn-#32）；卡与 PayPal 原样返回。 */
class WechatPayerTest {

    final WechatAuthApi auth = mock(WechatAuthApi.class);
    final WechatConfiguration.WechatProperties props = new WechatConfiguration.WechatProperties(
            null,
            null,
            new WechatConfiguration.WechatProperties.App("wxMINI", "secret"),
            new WechatConfiguration.WechatProperties.App("wxH5", "secret"),
            null);
    final WechatPayer payer = new WechatPayer(auth, props);

    static MockHttpServletRequest client(String type) {
        MockHttpServletRequest r = new MockHttpServletRequest();
        if (type != null) {
            r.addHeader("X-Client-Type", type);
        }
        return r;
    }

    @Test
    void miniprogramLooksUpOpenidForTheMiniprogramAppId() {
        when(auth.openidOf(7L, "wxMINI")).thenReturn(Optional.of("oPAYER"));

        CheckoutApi.PaymentMethodConfirmation c = payer.enrich(
                new CheckoutApi.PaymentMethodConfirmation("WECHAT_PAY", "forged", null, false),
                7L,
                client("miniprogram"));

        assertThat(c.payerOpenId()).isEqualTo("oPAYER");
        assertThat(c.clientType()).isEqualTo("miniprogram");
        assertThat(c.confirmationRef()).isNull();
    }

    /** 小程序密码登录（cn-#156）：付款人是本会话的微信，不是账号上绑的那个。 */
    @Test
    void miniprogramPasswordLoginPaysWithTheWechatOfThisSession() {
        when(auth.openidOf(7L, "wxMINI")).thenReturn(Optional.of("oBOUND"));
        when(auth.pendingOpenid("TOKEN", "wxMINI")).thenReturn("oREVIEWER");
        MockHttpServletRequest http = client("miniprogram");
        WechatPayer.rememberMiniprogramPayer(http, payer.pendingMiniprogramOpenid("TOKEN"));

        CheckoutApi.PaymentMethodConfirmation c =
                payer.enrich(new CheckoutApi.PaymentMethodConfirmation("WECHAT_PAY", null), 7L, http);

        assertThat(c.payerOpenId()).isEqualTo("oREVIEWER");
    }

    @Test
    void webHasNoOpenid() {
        CheckoutApi.PaymentMethodConfirmation c =
                payer.enrich(new CheckoutApi.PaymentMethodConfirmation("WECHAT_PAY", null), 7L, client(null));

        assertThat(c.payerOpenId()).isNull();
        assertThat(c.clientType()).isEqualTo("web");
        verify(auth, never()).openidOf(org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void alipayGetsTheClientTypeButNoOpenidOrToken() {
        CheckoutApi.PaymentMethodConfirmation c = payer.enrich(
                new CheckoutApi.PaymentMethodConfirmation("ALIPAY", "forged", null, false), 7L, client("miniprogram"));

        assertThat(c.methodType()).isEqualTo("ALIPAY");
        assertThat(c.clientType()).isEqualTo("miniprogram");
        assertThat(c.payerOpenId()).isNull();
        assertThat(c.confirmationRef()).isNull();
        assertThat(c.present()).isTrue();
        verify(auth, never()).openidOf(org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void mobileBrowserPassesH5SoAlipayUsesWapPayAndWechatStaysNative() {
        CheckoutApi.PaymentMethodConfirmation alipay =
                payer.enrich(new CheckoutApi.PaymentMethodConfirmation("ALIPAY", null, null, false), 7L, client("h5"));
        assertThat(alipay.clientType()).isEqualTo("h5");
        CheckoutApi.PaymentMethodConfirmation wechat =
                payer.enrich(new CheckoutApi.PaymentMethodConfirmation("WECHAT_PAY", null), 7L, client("h5"));
        assertThat(wechat.clientType()).isEqualTo("h5");
        assertThat(wechat.payerOpenId()).isNull();
        verify(auth, never()).openidOf(org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.any());
    }

    static MockHttpServletRequest wechatOnPhone() {
        MockHttpServletRequest r = client("h5");
        r.addHeader("User-Agent", "Mozilla/5.0 (iPhone) AppleWebKit/605.1.15 MicroMessenger/8.0.50");
        return r;
    }

    @Test
    void wechatBrowserOnPhoneUsesTheOfficialAccountOpenidOfTheAccount() {
        when(auth.openidOf(7L, "wxH5")).thenReturn(Optional.of("oOA"));

        CheckoutApi.PaymentMethodConfirmation c =
                payer.enrich(new CheckoutApi.PaymentMethodConfirmation("WECHAT_PAY", null), 7L, wechatOnPhone());

        assertThat(c.payerOpenId()).isEqualTo("oOA");
        assertThat(c.clientType()).isEqualTo("wechat-h5");
        assertThat(payer.officialAccountPayer(7L, wechatOnPhone())).isEqualTo(WechatPayer.OfficialAccountPayer.READY);
    }

    @Test
    void wechatBrowserOnPhoneFallsBackToTheSilentlyAuthorizedPayerInTheSession() {
        when(auth.openidOf(7L, "wxH5")).thenReturn(Optional.empty());
        MockHttpServletRequest http = wechatOnPhone();
        assertThat(payer.officialAccountPayer(7L, http)).isEqualTo(WechatPayer.OfficialAccountPayer.NEEDS_AUTH);

        WechatPayer.rememberPayer(http, "oSESSION");

        assertThat(payer.officialAccountPayer(7L, http)).isEqualTo(WechatPayer.OfficialAccountPayer.READY);
        assertThat(payer.enrich(new CheckoutApi.PaymentMethodConfirmation("WECHAT_PAY", null), 7L, http)
                        .payerOpenId())
                .isEqualTo("oSESSION");
    }

    @Test
    void withoutAnOfficialAccountWechatBrowserCannotPayWithWechat() {
        WechatPayer noOa = new WechatPayer(
                auth,
                new WechatConfiguration.WechatProperties(
                        null, null, new WechatConfiguration.WechatProperties.App("wxMINI", "secret"), null, null));
        assertThat(noOa.officialAccountPayer(7L, wechatOnPhone()))
                .isEqualTo(WechatPayer.OfficialAccountPayer.UNAVAILABLE);
        assertThat(noOa.enrich(new CheckoutApi.PaymentMethodConfirmation("WECHAT_PAY", null), 7L, wechatOnPhone())
                        .payerOpenId())
                .isNull();
    }

    @Test
    void otherMethodsAreUntouched() {
        CheckoutApi.PaymentMethodConfirmation card = new CheckoutApi.PaymentMethodConfirmation("CARD", "ctoken");
        assertThat(payer.enrich(card, 7L, client("miniprogram"))).isSameAs(card);
        assertThat(payer.enrich(null, 7L, client("web"))).isNull();
    }
}
