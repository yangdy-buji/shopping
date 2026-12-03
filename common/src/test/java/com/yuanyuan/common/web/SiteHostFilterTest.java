package com.yuanyuan.common.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/** 买家接口 Host 校验（中国站设计 §5.3，变更 cn-#4）。 */
class SiteHostFilterTest {

    private final SiteHostFilter cn =
            new SiteHostFilter(List.of("www.vsshop.cn", " API.vsshop.cn ", "web:8080", "localhost:8080"), null, null);

    @Test
    void emptyListDoesNotCheck() {
        SiteHostFilter us = new SiteHostFilter(List.of(), null, null);
        assertThat(us.enabled()).isFalse();
        assertThat(us.allowed("anything.example", 443)).isTrue();
        assertThat(new SiteHostFilter(List.of(" ", ""), null, null).enabled()).isFalse();
    }

    @Test
    void hostWithoutPortMatchesAnyPortAndHostWithPortMatchesOnlyThatPort() {
        assertThat(cn.allowed("www.vsshop.cn", 443)).isTrue();
        assertThat(cn.allowed("WWW.VSSHOP.CN", 80)).isTrue();
        assertThat(cn.allowed("api.vsshop.cn", 443)).isTrue();
        assertThat(cn.allowed("web", 8080)).isTrue();
        assertThat(cn.allowed("web", 9000)).isFalse();
        assertThat(cn.allowed("localhost", 8080)).isTrue();
        assertThat(cn.allowed("www.vsmall.cc", 443)).isFalse();
        assertThat(cn.allowed(null, 443)).isFalse();
    }

    @Test
    void unknownHostGets421WithErrorBody() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/buyer/v1/site/settings");
        request.setServerName("www.vsmall.cc");
        request.setServerPort(443);
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();
        cn.doFilter(request, response, chain);
        assertThat(response.getStatus()).isEqualTo(421);
        assertThat(response.getContentAsString())
                .contains("\"code\":\"COMMON_SITE_HOST_UNKNOWN\"")
                .contains("This site is not served here.");
        assertThat(chain.getRequest()).isNull();
    }

    @Test
    void knownHostPassesThrough() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/buyer/v1/site/settings");
        request.setServerName("web");
        request.setServerPort(8080);
        MockFilterChain chain = new MockFilterChain();
        cn.doFilter(request, new MockHttpServletResponse(), chain);
        assertThat(chain.getRequest()).isSameAs(request);
    }
}
