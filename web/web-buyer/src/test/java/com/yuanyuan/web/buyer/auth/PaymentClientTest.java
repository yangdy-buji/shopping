package com.yuanyuan.web.buyer.auth;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class PaymentClientTest {

    static MockHttpServletRequest request(String clientType, String userAgent) {
        MockHttpServletRequest http = new MockHttpServletRequest();
        if (clientType != null) {
            http.addHeader("X-Client-Type", clientType);
        }
        if (userAgent != null) {
            http.addHeader("User-Agent", userAgent);
        }
        return http;
    }

    static final String WECHAT_UA = "Mozilla/5.0 (Linux; Android 14) Mobile Safari/537.36 MicroMessenger/8.0.50.2701";

    @Test
    void browsersInsideWechatAreTheWechatBrowser() {
        assertThat(PaymentClient.of(request("h5", WECHAT_UA))).isEqualTo("wechat-h5");
        assertThat(PaymentClient.of(request(null, "Mozilla/5.0 (Windows NT 10.0) WindowsWechat MicroMessenger/7.0")))
                .isEqualTo("wechat-web");
    }

    @Test
    void otherClientsKeepTheirHeaderValue() {
        assertThat(PaymentClient.of(request("h5", "Mozilla/5.0 (iPhone) Mobile/15E148 Safari/604.1")))
                .isEqualTo("h5");
        assertThat(PaymentClient.of(request(null, null))).isEqualTo("web");
        // 小程序 WebView 的 UA 也含 MicroMessenger：原生发起端以请求头为准
        assertThat(PaymentClient.of(request("miniprogram", WECHAT_UA + " miniProgram")))
                .isEqualTo("miniprogram");
        assertThat(PaymentClient.of(request("app", null))).isEqualTo("app");
    }
}
