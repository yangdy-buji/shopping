package com.yuanyuan.common.web;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/** 客户端头与最低版本（中国站设计 §5.9 第 4 条，变更 cn-#28）。 */
class ClientHeadersTest {

    static MockHttpServletRequest req(String type, String version) {
        MockHttpServletRequest r = new MockHttpServletRequest("GET", "/api/buyer/v1/cart");
        if (type != null) {
            r.addHeader(ClientHeaders.CLIENT_TYPE, type);
        }
        if (version != null) {
            r.addHeader(ClientHeaders.APP_VERSION, version);
        }
        return r;
    }

    @Test
    void clientTypeAndVersionAreNormalized() {
        assertThat(ClientHeaders.clientType(req(null, null))).isEqualTo("web");
        assertThat(ClientHeaders.clientType(req(" MiniProgram ", null))).isEqualTo("miniprogram");
        assertThat(ClientHeaders.clientType(req("app", null))).isEqualTo("app");
        assertThat(ClientHeaders.clientType(req("ios", null))).isEqualTo("web");
        // 手机浏览器（cn-#44）：单独记下，但不是原生客户端
        assertThat(ClientHeaders.clientType(req(" H5 ", null))).isEqualTo("h5");
        assertThat(ClientHeaders.nativeClient(req("h5", null))).isFalse();
        assertThat(ClientHeaders.nativeClient(req("app", null))).isTrue();
        assertThat(ClientHeaders.appVersion(req("app", "2.10.3"))).isEqualTo("2.10.3");
        assertThat(ClientHeaders.appVersion(req("app", "2.10.3-beta"))).isNull();
        assertThat(ClientHeaders.appVersion(req("app", "1.2.3.4.5"))).isNull();
    }

    @Test
    void versionsCompareNumericallyBySegment() {
        assertThat(ClientHeaders.compareVersions("1.10.0", "1.9")).isPositive();
        assertThat(ClientHeaders.compareVersions("1.2", "1.2.0")).isZero();
        assertThat(ClientHeaders.compareVersions("1.2", "1.2.1")).isNegative();
    }

    @Test
    void deviceIdOnlyFromNativeClientsAndWellFormed() {
        MockHttpServletRequest app = req("app", null);
        app.addHeader(ClientHeaders.DEVICE_ID, "dev_0123456789abcdef");
        assertThat(ClientHeaders.deviceId(app)).isEqualTo("dev_0123456789abcdef");
        MockHttpServletRequest browser = req(null, null);
        browser.addHeader(ClientHeaders.DEVICE_ID, "dev_0123456789abcdef");
        assertThat(ClientHeaders.deviceId(browser)).isNull();
        MockHttpServletRequest shortId = req("app", null);
        shortId.addHeader(ClientHeaders.DEVICE_ID, "short");
        assertThat(ClientHeaders.deviceId(shortId)).isNull();
    }

    static MockHttpServletResponse run(ClientHeaderFilter f, MockHttpServletRequest r, String[] mdcSeen)
            throws Exception {
        MockHttpServletResponse res = new MockHttpServletResponse();
        f.doFilter(r, res, new MockFilterChain() {
            @Override
            public void doFilter(jakarta.servlet.ServletRequest request, jakarta.servlet.ServletResponse response) {
                mdcSeen[0] = MDC.get(ClientHeaderFilter.MDC_CLIENT_TYPE);
                mdcSeen[1] = MDC.get(ClientHeaderFilter.MDC_APP_VERSION);
            }
        });
        return res;
    }

    @Test
    void nativeClientsBelowTheMinimumOrWithoutAVersionGet426() throws Exception {
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        ClientHeaderFilter f = new ClientHeaderFilter(Map.of("miniprogram", "1.4.0", "app", ""), meters, null, null);
        String[] seen = new String[2];
        assertThat(run(f, req("miniprogram", "1.4"), seen).getStatus()).isEqualTo(200);
        assertThat(seen).containsExactly("miniprogram", "1.4");
        assertThat(MDC.get(ClientHeaderFilter.MDC_CLIENT_TYPE)).isNull();

        MockHttpServletResponse old = run(f, req("miniprogram", "1.3.9"), new String[2]);
        assertThat(old.getStatus()).isEqualTo(426);
        assertThat(old.getContentAsString()).contains("COMMON_CLIENT_UPGRADE_REQUIRED");
        assertThat(run(f, req("miniprogram", null), new String[2]).getStatus()).isEqualTo(426);
        // App 未配置下限、浏览器不检查
        assertThat(run(f, req("app", null), new String[2]).getStatus()).isEqualTo(200);
        assertThat(run(f, req(null, null), new String[2]).getStatus()).isEqualTo(200);
        assertThat(meters.counter("shop_client_requests_total", "client_type", "miniprogram")
                        .count())
                .isEqualTo(3);
        assertThat(meters.counter("shop_client_requests_total", "client_type", "web")
                        .count())
                .isEqualTo(1);
    }
}
