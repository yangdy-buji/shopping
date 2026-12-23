package com.yuanyuan.web.buyer.site;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuanyuan.payment.api.PaymentApi;
import com.yuanyuan.payment.api.PaymentMethodType;
import com.yuanyuan.web.buyer.auth.WechatPayer;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;

/** 购物车展示的支付方式（cn-#99）：与收银台同一判定，只列本发起端真能付的；游客可用、不可缓存。 */
class SitePaymentMethodControllerTest {

    static final String WECHAT_ON_PHONE = "Mozilla/5.0 (iPhone) AppleWebKit/605.1.15 MicroMessenger/8.0.50";

    final PaymentApi payment = mock(PaymentApi.class);
    final WechatPayer wechatPayer = mock(WechatPayer.class);
    final SitePaymentMethodController controller = new SitePaymentMethodController(payment, wechatPayer);

    @BeforeEach
    void setUp() {
        when(payment.paymentOptions(anyLong(), any()))
                .thenReturn(List.of(
                        new PaymentApi.PaymentOptionView(PaymentMethodType.WECHAT_PAY, "wechatpay", Map.of()),
                        new PaymentApi.PaymentOptionView(PaymentMethodType.ALIPAY, "alipay", Map.of())));
    }

    List<String> methods(String clientType, String userAgent) {
        MockHttpServletRequest http = new MockHttpServletRequest();
        http.addHeader("X-Client-Type", clientType);
        if (userAgent != null) {
            http.addHeader("User-Agent", userAgent);
        }
        var response = controller.methods(http);
        assertThat(response.getHeaders().getFirst(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
        return response.getBody();
    }

    @Test
    void listsOnlyWhatThisClientCanPayWith() {
        assertThat(methods("web", null)).containsExactly("WECHAT_PAY", "ALIPAY");
        assertThat(methods("h5", null)).containsExactly("ALIPAY");
    }

    @Test
    void wechatBrowserListsWechatPayOnlyWhenTheOfficialAccountIsConfigured() {
        assertThat(methods("h5", WECHAT_ON_PHONE)).isEmpty();
        when(wechatPayer.officialAccountConfigured()).thenReturn(true);
        assertThat(methods("h5", WECHAT_ON_PHONE)).containsExactly("WECHAT_PAY");
    }
}
